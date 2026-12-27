package com.crystalgraphics.asset.load;

import com.crystalgraphics.render.host.CgStageHost;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import javax.annotation.Nullable;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.crystalgraphics.asset.codec.CgAssetVersions;
import com.crystalgraphics.platform.service.CgCacheDirectory;
import com.crystalgraphics.loading.task.CgLoadPlan;
import com.crystalgraphics.asset.codec.CgAssetYaml;
import com.crystalgraphics.asset.kind.CgLookKinds;
import com.crystalgraphics.asset.registry.CgAssetEntry;
import com.crystalgraphics.asset.registry.CgAssetRegistry;
import com.crystalgraphics.asset.registry.CgAssetSource;
import com.crystalgraphics.asset.tree.CgAssetChildren;
import com.crystalgraphics.asset.tree.CgAssetData;
import com.crystalgraphics.asset.tree.CgAssetException;
import com.crystalgraphics.asset.tree.CgAssetReferences;
import com.crystalgraphics.asset.tree.CgChange;
import com.crystalgraphics.asset.tree.CgEdit;
import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLoop;
import com.crystalgraphics.mc.CgAssetReloader;
import com.crystalgraphics.mc.CgReloadListener;
import com.crystalgraphics.object.CgType;
import com.crystalgraphics.object.CgValueType;
import com.crystalgraphics.object.validate.CgValidation;
import com.crystalgraphics.render.stage.CgRenderStage;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.io.CgIO;
import com.crystalgraphics.util.trace.CgChannels;

/**
 * The format's assets as gameplay and plays see them: refs declared at init, bundles loaded toward READY, and every
 * definition published at the frame boundary. Unreal's {@code FStreamableManager} (StreamableManager.h:756,
 * {@code RequestAsyncLoad}; :786, {@code RequestSyncLoad}) and the asset manager's bundles (AssetManager.h:308,
 * {@code LoadPrimaryAssets}) over the registry and the pipeline.
 *
 * <pre>{@code
 * static final CgAssetRef<CgAssetData> NOVA = CgVfxAssets.ref(CgParticleKinds.SYSTEM, "novamod:nova_cannon");
 *
 * CgVfxAssets assets = CgVfxAssets.instance();
 * assets.registry().scanResources(resources);                       // at init
 * assets.preparer(CgParticleKinds.SYSTEM, systemPreparer);          // a client's GPU work per kind
 * CgLoadHandle h = assets.load(List.of(NOVA), CgLoadPriority.MOVE);  // its whole bundle
 *
 * // the frame boundary, render thread (CgFrameBoundary runs these):
 * assets.drain();      // the asset loop's results; prepare work within the frame's budgets
 * assets.publish();    // swaps
 * }</pre>
 *
 * <ul>
 *   <li>{@link #load}, {@link #drain} and {@link #publish} run on one thread, the asset loop's: the render thread at
 *       the frame boundary on a client, the server thread on a dedicated server.</li>
 *   <li>{@link #declare}, {@link #ref} and {@link #preparer} run on any thread, at init.</li>
 *   <li>A bundle is the closure of its primaries' hard and soft references; an asset in two bundles loads once.</li>
 *   <li>READY means its GPU work is done and its hard dependencies are READY. Prepare runs the most urgent load
 *       first, within {@link #budget()} and the warm budget.</li>
 *   <li>Nothing is released: a handle dropped ends nothing.</li>
 * </ul>
 */
public final class CgVfxAssets {

    private static final Logger LOGGER = LogManager.getLogger("CgVfxAssets");
    private static final int SYNC_LOADS = CgTrace.name("asset.sync-loads"), LOADING = CgTrace.name("asset.loading"),
            PREPARING = CgTrace.name("asset.preparing"), SETTLE = CgTrace.name("assets.settle"),
            PREPARE = CgTrace.name("assets.prepare"), PIPELINE = CgTrace.name("assets.pipeline"),
            HANDLES = CgTrace.name("assets.handles"), UNPLANNED = CgTrace.name("asset.unplanned-loads");
    private static final long SYNC_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static final CgLoadPriority[] PRIORITIES = CgLoadPriority.values();

    @Nullable private static volatile CgVfxAssets instance;

    private final CgAssetRegistry registry;
    private final CgAssetPipeline pipeline;
    private final Map<String, CgAssetRef<?>> refs = new HashMap<>();
    private final Map<CgType, CgAssetPreparer> preparers = new ConcurrentHashMap<>();
    private final CgPrepareBudget budget = new CgPrepareBudget();
    /** Requested, not yet compiled or failed. */
    private final List<CgAssetRef<?>> loading = new ArrayList<>();
    /** Compiled, not yet READY. */
    private final List<CgAssetRef<?>> preparing = new ArrayList<>();
    /** Handles whose ready listeners have not fired. */
    private final List<CgLoadHandle> handles = new ArrayList<>();
    /** Changes compiled, waiting on their GPU work or the next publish. */
    private final List<Swap> swaps = new ArrayList<>();
    private final CgJobLoop loop;
    /** Files saved since the last drain, as {@code ns:path}. */
    private final Queue<String> saved = new ConcurrentLinkedQueue<>();
    private final CgProjectAssets projects;
    /** Refs asked ahead from any thread, loaded at the next drain. */
    private final Queue<CgAssetRef<?>> prefetched = new ConcurrentLinkedQueue<>();
    private int compiling;
    private long syncLoads;

    /** Assets over {@code registry}, loading on a loop of their own, {@code assets}. */
    public CgVfxAssets(CgAssetRegistry registry) {
        this(registry, CgJobLoop.create("assets"));
    }

    /** Assets over {@code registry}, the pipeline reporting to {@code loop}: for tests. */
    public CgVfxAssets(CgAssetRegistry registry, CgJobLoop loop) {
        this.registry = registry;
        this.projects = new CgProjectAssets(registry);
        this.loop = loop;
        CgBuiltInCompilers.register();
        this.pipeline = new CgAssetPipeline(registry, loop);
    }

    /** The process's assets, made on first ask over a registry holding the engine's own assets. */
    public static CgVfxAssets instance() {
        CgVfxAssets a = instance;
        if (a != null) return a;
        synchronized (CgVfxAssets.class) {
            if (instance == null) {
                CgAssetRegistry registry = new CgAssetRegistry();
                // Unreal's CachedAssetRegistry.bin: a launch reads only the files that changed since the last
                Path cacheDir = CgCacheDirectory.of("assets");
                if (cacheDir != null) registry.cache(cacheDir.resolve("asset-registry.bin"));
                registry.registerEngine();      // the built-in modules every emitter file names
                install(new CgVfxAssets(registry));
            }
            return instance;
        }
    }

    /** Hot reload's saves, handed to whichever assets are the process's then. */
    private static final CgReloadListener SAVES = new CgReloadListener() {
        @Override
        public void onReload() {
        }

        @Override
        public void onChanged(String id) {
            CgVfxAssets a = instance;
            if (a != null) a.saved(id);
        }
    };

    /**
     * Replaces the process's assets: a host with a registry of its own, or a test. The assets it replaces are
     * {@linkplain #close closed}, so their loads stop and no longer keep the loading screen up. On the asset loop's
     * thread when it replaces any.
     *
     * <pre>{@code
     * CgAssetRegistry registry = new CgAssetRegistry();
     * registry.registerEngine();
     * registry.scan("mymod", kitFolder, CgAssetSource.DEV);
     * CgVfxAssets.install(new CgVfxAssets(registry));   // what the engine mounted and loaded ahead is dropped
     * }</pre>
     */
    public static synchronized void install(CgVfxAssets assets) {
        CgVfxAssets replaced = instance;
        instance = assets;
        if (replaced != null && replaced != assets) replaced.close();
        if (!listening) {
            listening = true;
            CgAssetReloader.addListener(SAVES);
        }
    }

    /** Hot reload's saves reach whichever assets are installed: registered once, by the first install. */
    private static boolean listening;

    /** {@code kind}'s {@code id} on the process's assets: {@code instance().declare(kind, id)}. */
    public static <D> CgAssetRef<D> ref(CgType kind, String id) {
        return instance().declare(kind, id);
    }

    /** The ref of {@code kind}'s {@code id}: the same ref for the same asset. Loads nothing. Any thread. */
    @SuppressWarnings("unchecked")
    public synchronized <D> CgAssetRef<D> declare(CgType kind, String id) {
        String key = kind.id() + '|' + id;
        CgAssetRef<?> ref = refs.get(key);
        if (ref == null) refs.put(key, ref = new CgAssetRef<>(this, kind, id));
        return (CgAssetRef<D>) ref;
    }

    /**
     * Adds {@code preparer} to {@code kind}'s GPU work, after any registered before it ({@link CgAssetPreparer#then}).
     * Register before the first load of the kind.
     */
    public CgVfxAssets preparer(CgType kind, CgAssetPreparer preparer) {
        preparers.merge(kind, preparer, CgAssetPreparer::then);
        return this;
    }

    /** The frame's prepare budget. */
    public CgPrepareBudget budget() {
        return budget;
    }

    public CgAssetRegistry registry() {
        return registry;
    }

    public CgAssetPipeline pipeline() {
        return pipeline;
    }

    /**
     * Loads the bundles of {@code primaries} toward READY at {@code priority}, or raises the loads already running.
     * The asset loop's thread.
     */
    public CgLoadHandle load(List<? extends CgAssetRef<?>> primaries, CgLoadPriority priority) {
        List<CgAssetRef<?>> assets = bundle(primaries);
        for (CgAssetRef<?> a : assets) {
            if (a.load == null && inPlay) unplanned(a, primaries);
            start(a, priority);
        }
        CgLoadHandle h = new CgLoadHandle(new ArrayList<>(primaries), assets, priority);
        handles.add(h);
        String owner = primaries.isEmpty() ? "assets" : namespace(primaries.get(0).id());
        tracked.computeIfAbsent(owner, ns -> new Tracked(CgLoadPlan.get().begin(ns + ":load"))).handles.add(h);
        return h;
    }

    /**
     * Whether the game is in play: the loading screen has shown and hidden, so a load now compiles in game time. The
     * loading screen sets it each frame; a dedicated server, with no screen, never does.
     */
    public static void inPlay(boolean playing) {
        inPlay = playing;
    }

    private static volatile boolean inPlay;
    /** At most this many unplanned loads are logged by name; the counter keeps counting. */
    private static final int UNPLANNED_LOGGED = 20;
    private long unplanned;

    /** Loads begun in play: {@code asset.unplanned-loads}. 0 when all a game plays is mounted, or declared in a {@code preload.yaml}. */
    public long unplannedLoads() {
        return unplanned;
    }

    /**
     * What the asset table holds now, for a log line: ready, failed and still loading, the loads begun in play, and the
     * heap in use (garbage included: an upper bound on what the assets retain). The asset loop's thread.
     */
    public String summary() {
        int ready = 0, failed = 0, pending = 0;
        for (CgAssetRef<?> r : refs.values()) {
            if (r.ready) ready++;
            else if (r.load != null && r.load.state() == CgAssetState.FAILED) failed++;
            else if (r.load != null) pending++;
        }
        Runtime rt = Runtime.getRuntime();
        return ready + " ready, " + failed + " failed, " + pending + " still loading, " + unplanned + " loaded in play; heap "
                + ((rt.totalMemory() - rt.freeMemory()) >> 20) + " MB in use of " + (rt.maxMemory() >> 20);
    }

    private void unplanned(CgAssetRef<?> a, List<? extends CgAssetRef<?>> primaries) {
        unplanned++;
        CgTrace.counter(CgChannels.MISC, UNPLANNED, unplanned);
        if (unplanned <= UNPLANNED_LOGGED) {
            String by = primaries.isEmpty() || primaries.get(0) == a ? "" : ", reached by " + primaries.get(0).id();
            LOGGER.warn("{} {} loaded in play{}: compiled in game time; declare it in its namespace's preload.yaml",
                    a.kind().id(), a.id(), by);
        }
    }

    /** Each namespace's loads as one load task, so the screen and its record name the kit loading. */
    private final Map<String, Tracked> tracked = new HashMap<>();

    private record Tracked(CgLoadPlan.Span span, List<CgLoadHandle> handles) {
        Tracked(CgLoadPlan.Span span) {
            this(span, new ArrayList<>());
        }
    }

    private static String namespace(String id) {
        int colon = id.indexOf(':');
        return colon > 0 ? id.substring(0, colon) : "assets";
    }

    /** Each namespace's task: its handles' progress, ended once all are ready or one failed. */
    private void track() {
        if (tracked.isEmpty()) return;
        for (Iterator<Tracked> it = tracked.values().iterator(); it.hasNext(); ) {
            Tracked t = it.next();
            float sum = 0f;
            boolean settled = true, failed = false;
            for (CgLoadHandle h : t.handles()) {
                sum += h.progress();
                if (h.fired) continue;
                // A failed asset fails the handle, but the rest of its bundle still loads: ended once all have
                for (CgAssetRef<?> a : h.assets()) {
                    if (a.state() == CgAssetState.FAILED) failed = true;
                    else if (!a.ready) settled = false;
                }
            }
            t.span().task().progress(sum / t.handles().size());
            if (!settled) continue;
            if (failed) t.span().fail(String.join("; ", failuresOf(t.handles())));
            else t.span().close();
            it.remove();
        }
    }

    /**
     * Stops these assets: the pipeline's jobs cancelled, and each namespace's load task ended, since nothing drains them
     * again. What {@link #install} does to the assets it replaces. The asset loop's thread.
     */
    public void close() {
        loop.close();
        if (tracked.isEmpty()) return;
        LOGGER.info("assets replaced: {} loads dropped unfinished", tracked.keySet());
        for (Tracked t : tracked.values()) t.span().close();
        tracked.clear();
    }

    private static List<String> failuresOf(List<CgLoadHandle> handles) {
        List<String> out = new ArrayList<>();
        for (CgLoadHandle h : handles) out.addAll(h.failures());
        return out.size() > 5 ? out.subList(0, 5) : out;
    }

    /** Every asset {@code primaries} reach through hard and soft references, primaries first. */
    public List<CgAssetRef<?>> bundle(List<? extends CgAssetRef<?>> primaries) {
        Set<CgAssetRef<?>> out = new LinkedHashSet<>(primaries);
        Deque<CgAssetRef<?>> open = new ArrayDeque<>(primaries);
        while (!open.isEmpty()) {
            CgAssetRef<?> a = open.poll();
            CgAssetEntry e;
            try {
                e = registry.resolve(a.kind(), a.id());
            } catch (CgAssetException missing) {
                continue;   // the pipeline fails it, naming why
            }
            for (CgAssetReferences.Reference r : e.references()) {
                if (r.id().startsWith("unreal:")) continue;
                CgAssetRef<?> d = declare(r.kind(), r.id());
                if (out.add(d)) open.add(d);
            }
        }
        return new ArrayList<>(out);
    }

    /**
     * Loads {@code refs} ahead, at {@link CgLoadPriority#PREFETCH}: asked from any thread, started at the next
     * {@link #drain}, on the loop's thread. What the engine loads as the game starts.
     *
     * <pre>{@code
     * assets.prefetch(List.of(CgVfxAssets.ref(CgGameplayKinds.CUE, "mymod:hit")));   // at init, mod loading's thread
     * }</pre>
     */
    public void prefetch(List<? extends CgAssetRef<?>> refs) {
        prefetched.addAll(refs);
    }

    /**
     * The frame boundary's drain: the pipeline's finished steps taken, compiled assets planned, prepare work run within
     * the frame's budgets, handles that became ready told. Allocates nothing when nothing finished.
     */
    public void drain() {
        if (!prefetched.isEmpty()) {
            List<CgAssetRef<?>> refs = new ArrayList<>();
            for (CgAssetRef<?> r; (r = prefetched.poll()) != null; ) refs.add(r);
            load(refs, CgLoadPriority.PREFETCH);
        }
        projects.follow(this::retryFailed);
        if (!saved.isEmpty()) {
            List<String> wait = new ArrayList<>();
            for (String id; (id = saved.poll()) != null; ) {
                if (projects.isScanning(id)) wait.add(id);
                else reread(id);
            }
            saved.addAll(wait);
        }
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.MISC, PIPELINE)) {
            pipeline.drain();
        }
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.MISC, SETTLE)) {   // each compiled asset's preparer plans here
            for (int i = loading.size() - 1; i >= 0; i--) {
                if (settle(loading.get(i))) removeAt(loading, i);
            }
        }
        budget.begin();
        for (int i = 0, n = swaps.size(); i < n; i++) {   // a change waits on nothing but its own GPU work
            Swap s = swaps.get(i);
            if (s.prepared) continue;
            boolean done = true;
            for (int k = 0; k < s.plans.size() && done; k++) done = s.plans.get(k).advance(budget);
            s.prepared = done;
        }
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.MISC, PREPARE)) {
            for (CgLoadPriority p : PRIORITIES) {
                for (int i = 0; i < preparing.size(); ) {
                    CgAssetRef<?> r = preparing.get(i);
                    if (r.priority == p && prepare(r)) preparing.remove(i);
                    else i++;
                }
            }
        }
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.MISC, HANDLES)) {
            for (int i = handles.size() - 1; i >= 0; i--) {
                CgLoadHandle h = handles.get(i);
                if (!h.planned) markPlanned(h);
                if (h.fireIfReady()) removeAt(handles, i);
            }
            track();
        }
        CgTrace.counter(CgChannels.MISC, LOADING, loading.size());
        CgTrace.counter(CgChannels.MISC, PREPARING, preparing.size());
    }

    /**
     * The frame boundary's publish, after {@link #drain}: each change whose recompiles and GPU work are done swaps its
     * definitions together, bumping each ref's generation.
     *
     * @throws IllegalStateException inside a stage firing: the frame's other firings would see another generation
     */
    public void publish() {
        if (swaps.isEmpty()) return;
        if (CgStageHost.firing()) throw new IllegalStateException("definitions publish at the frame boundary, never inside a stage firing");
        for (int i = 0; i < swaps.size(); ) {
            Swap s = swaps.get(i);
            if (!s.prepared) {
                i++;
                continue;
            }
            for (int k = 0, n = s.refs.size(); k < n; k++) {
                CgAssetRef<?> r = s.refs.get(k);
                if (s.patches != null) {
                    CgPatchable p = (CgPatchable) r.definition;
                    for (int e = 0; e < s.patches.length; e++) p.patch(s.patches[e], s.values[e]);
                } else {
                    r.definition = s.definitions.get(k);
                }
                int g = r.generation + 1;
                if (s.structural) r.structural = g;
                r.generation = g;
            }
            swaps.remove(i);
        }
    }

    /**
     * Applies {@code edits} to {@code ref}'s tree as one transaction and recompiles it and what follows it (children
     * of it, definitions inlining it); their swap publishes at a later frame boundary. A value-only edit of a
     * {@link CgPatchable} definition's table instead patches it in place at the next publish, with no recompile.
     * Answers the inverses. The asset loop's thread; the asset must have compiled from a file.
     *
     * <pre>{@code
     * assets.edit(SHURIKEN, List.of(CgEdit.set(SHURIKEN_PATH.key("delay"), 0.25)));   // VALUE: patched next step
     * }</pre>
     *
     * @throws IllegalStateException if it has not compiled, or was built by code
     * @throws CgAssetException      if an edit names nothing it can edit; the tree is then as it was
     */
    public List<CgEdit> edit(CgAssetRef<?> ref, List<CgEdit> edits) {
        CgAssetData asset = tree(ref);
        if (asset == ref.definition) {   // a kind with no compiler plays its tree: edit a copy, never what plays
            asset = CgAssetData.of(asset.id(), asset.kind(), asset.delta(), asset.parent());
            ref.load.asset = asset;
        }
        CgChange[] change = {CgChange.VALUE};
        Runnable stop = asset.onChanged(e -> change[0] = change[0].max(e.change()));
        List<CgEdit> inverses;
        try {
            inverses = asset.apply(edits);
        } finally {
            stop.run();
        }
        if (change[0] == CgChange.STRUCTURAL || !patchInPlace(ref, edits)) recompile(ref, change[0]);
        return inverses;
    }

    /**
     * A file saved, as {@code ns:path} ({@code mymod:vfx/systems/charge.yaml}): at the next drain each loaded asset read
     * from it is re-read on a worker, diffed against the file it replaces into edits, and published as {@link #edit}
     * would. A file that no longer decodes, resolves or validates keeps the last good definition, logged. Any thread;
     * {@code CgHotReload}'s saves arrive here.
     */
    public void saved(String id) {
        saved.add(id);
    }

    private void reread(String saved) {
        int emoji = saved.indexOf(":ui/emoji/");
        if (emoji > 0 && !saved.endsWith(".yaml")) {
            CgAssetRef<?> pack = declare(CgLookKinds.EMOJI_PACK, saved.substring(0, emoji) + ":pack");
            if (pack.load == null) return;
            if (pack.load.state() == CgAssetState.FAILED) retryFailed();   // half copied when first read
            else if (pack.load.asset() != null && pack.load.state().atLeast(CgAssetState.COMPILED)) {
                recompile(pack, CgChange.STRUCTURAL);
            }
            return;
        }
        List<CgAssetRef<?>> hit = new ArrayList<>();
        synchronized (this) {
            for (CgAssetRef<?> r : refs.values()) {
                if (r.load == null || r.load.asset() == null || !r.load.state().atLeast(CgAssetState.COMPILED)) continue;
                CgAssetEntry e = registry.entry(r.kind(), r.id());
                if (e != null && e.file() != null && isFile(e.file(), saved)) hit.add(r);
            }
        }
        if (hit.isEmpty()) {
            registered(saved);
            return;
        }
        for (CgAssetRef<?> r : hit) {
            CgAssetEntry entry = registry.entry(r.kind(), r.id());
            Path file = entry.file();
            CgJob.on(loop).run(() -> {
                try {
                    Map<?, ?> tree = (Map<?, ?>) CgAssetYaml.read(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
                    return CgAssetChildren.tree(r.id(), entry.inlineIn(), r.kind(), CgAssetVersions.upgrade(tree, r.kind()));
                } catch (Exception e) {
                    throw new CgAssetException(file + ": " + e);
                }
            }).then(tree -> reload(r, tree)).failed(t -> LOGGER.error(
                    "[hot reload] {} no longer decodes; the last good definition plays on: {}", r.id(), t.getMessage()));
        }
    }

    /** Whether {@code file} is what {@code saved} ({@code ns:path}) names: a project's by its folder, else by its path's end. */
    private static boolean isFile(Path file, String saved) {
        Path project = projectFile(saved);
        return project != null ? project.equals(file.normalize())
                : file.toString().replace('\\', '/').endsWith("/assets/" + saved.replace(':', '/'));
    }

    @Nullable
    private static Path projectFile(String saved) {
        int colon = saved.indexOf(':');
        if (colon <= 0 || !CgIO.isProject(saved)) return null;
        Path root = CgIO.mounts().get(saved.substring(0, colon));
        return root == null ? null : root.resolve(saved.substring(colon + 1)).normalize();
    }

    /**
     * A save no loaded asset reads ({@code <ns>:<folder>/<path>.yaml}): a new file registered under the folder its
     * namespace was scanned from, a known one read again for its references; then every failed load starts again, as
     * one may have failed for want of it (a style naming a material not yet written).
     */
    private void registered(String saved) {
        int colon = saved.indexOf(':');
        if (colon <= 0 || !saved.endsWith(".yaml")) return;
        String namespace = saved.substring(0, colon), rest = saved.substring(colon + 1);
        Path project = projectFile(saved);
        if (project != null) {
            // Its first asset has no other to find the folder by
            registered(saved, CgIO.mounts().get(namespace), project, CgAssetSource.DEV);
            return;
        }
        for (CgAssetEntry e : registry.entries(namespace)) {
            if (e.file() == null || e.kind() == null || e.inlineIn() != null) continue;
            String own = e.kind().folder() + "/" + e.id().substring(colon + 1) + ".yaml";
            if (!e.file().toString().replace('\\', '/').endsWith("/" + own)) continue;
            Path root = e.file();
            for (int i = own.split("/").length; i > 0; i--) root = root.getParent();
            registered(saved, root, root.resolve(rest), e.source());
            return;
        }
    }

    private void registered(String saved, Path root, Path file, CgAssetSource source) {
        if (!Files.isRegularFile(file)) return;
        String namespace = saved.substring(0, saved.indexOf(':'));
        try {
            if (!registry.added(namespace, root, file, source)) {
                CgAssetEntry known = registry.entries(namespace).stream().filter(k -> file.equals(k.file())).findFirst().orElse(null);
                if (known != null) registry.changed(known.kind(), known.id());
            }
        } catch (CgAssetException x) {
            LOGGER.error("[hot reload] {}: not registered: {}", saved, x.getMessage());
            return;
        }
        int retried = retryFailed();
        if (retried > 0) LOGGER.info("[hot reload] {}: {} failed load(s) started again", saved, retried);
    }

    /** Starts every failed load again, at the priority it was asked at; answers how many. Its loop's thread. */
    private int retryFailed() {
        pipeline.forgetFailed();
        int n = 0;
        synchronized (this) {
            for (CgAssetRef<?> r : refs.values()) {
                if (r.load == null || r.load.state() != CgAssetState.FAILED) continue;
                CgLoadPriority priority = r.priority != null ? r.priority : CgLoadPriority.PLAYING;
                r.load = null;
                r.priority = null;
                start(r, priority);
                n++;
            }
        }
        return n;
    }

    /** {@code ref}'s file replaced by {@code file}: its diff as edits, or the whole file where edits cannot say it. */
    void reload(CgAssetRef<?> ref, Map<?, ?> file) {
        CgAssetData live = tree(ref);
        List<CgEdit> edits = CgAssetFileDiff.diff(ref.id(), live.delta(), file);
        if (edits != null && edits.isEmpty()) return;
        if (edits != null) {
            try {
                edit(ref, edits);
                LOGGER.info("[hot reload] {} {}: {} edit(s) from its file", ref.kind().id(), ref.id(), edits.size());
                return;
            } catch (CgAssetException e) {
                LOGGER.warn("[hot reload] {}: its diff did not apply ({}); reloading it whole", ref.id(), e.getMessage());
            }
        }
        CgAssetData whole;
        try {
            whole = CgAssetData.of(ref.id(), ref.kind(), file, live.parent());
        } catch (CgAssetException e) {
            LOGGER.error("[hot reload] {} no longer resolves; the last good definition plays on: {}", ref.id(), e.getMessage());
            return;
        }
        ref.load.asset = whole;
        recompile(ref, CgChange.STRUCTURAL);
        LOGGER.info("[hot reload] {} {}: reloaded whole from its file", ref.kind().id(), ref.id());
    }

    /** {@code ref}'s editable tree: the asset its load resolved. */
    CgAssetData tree(CgAssetRef<?> ref) {
        CgAssetLoad l = ref.load;
        if (l == null || !l.state().atLeast(CgAssetState.COMPILED)) throw new IllegalStateException(ref + " has not compiled");
        if (l.asset() == null) throw new IllegalStateException(ref + " was built by code: it reloads by restarting");
        return l.asset();
    }

    /** Changes waiting on their compile or GPU work, or for the next publish. */
    public int swapsPending() {
        return swaps.size() + compiling;
    }

    /** Assets still loading or preparing: the loading screen's. */
    public int inFlight() {
        return loading.size() + preparing.size();
    }

    /** How many {@link CgAssetRef#get()} calls loaded synchronously: {@code asset.sync-loads}, 0 in a benchmark. */
    public long syncLoads() {
        return syncLoads;
    }

    // ── Loads ────────────────────────────────────────────────────────────────────────────

    private void start(CgAssetRef<?> ref, CgLoadPriority priority) {
        ref.priority = ref.priority == null ? priority : ref.priority.max(priority);
        if (ref.load != null) return;
        ref.load = pipeline.request(ref.kind(), ref.id());
        loading.add(ref);
    }

    /** Takes what {@code ref}'s load reached; answers whether it left loading, compiled or failed. */
    private boolean settle(CgAssetRef<?> ref) {
        CgAssetLoad l = ref.load;
        if (l == null) return false;
        if (l.state() == CgAssetState.FAILED) return true;
        if (!l.state().atLeast(CgAssetState.COMPILED)) return false;
        if (ref.definition == null) {
            ref.definition = l.definition();
            ref.generation = 1;
        }
        try {
            plan(ref, l);
        } catch (RuntimeException e) {
            // A preparer refusing one asset fails that asset, by name; it must not stall the loop behind it.
            fail(ref, e.getMessage() == null ? e.toString() : e.getMessage());
            return true;
        }
        preparing.add(ref);
        return true;
    }

    /** Marks {@code ref}'s load failed with {@code reason} and logs it, naming the asset. */
    private void fail(CgAssetRef<?> ref, String reason) {
        ref.load.failure = reason;
        ref.load.state = CgAssetState.FAILED;
        LOGGER.error("{} {} failed to prepare: {}", ref.kind().id(), ref.id(), reason);
    }

    /** Lists {@code ref}'s GPU work and its hard dependencies, which it waits on. */
    private void plan(CgAssetRef<?> ref, CgAssetLoad l) {
        CgPreparePlan plan = new CgPreparePlan();
        CgAssetPreparer p = preparers.get(ref.kind());
        if (p != null && ref.definition != null) p.plan(ref, ref.definition, plan);
        CgAssetData asset = l.asset();
        if (asset != null) {
            List<CgAssetRef<?>> hard = new ArrayList<>();
            for (CgAssetReferences.Reference r : CgAssetReferences.of(asset)) {
                if (r.strength() != CgValueType.Strength.HARD || r.id().startsWith("unreal:")) continue;
                CgAssetRef<?> d = declare(r.kind(), r.id());
                if (d == ref) continue;
                start(d, ref.priority);
                hard.add(d);
            }
            ref.hard = hard;
        }
        ref.plan = plan;
    }

    /** Runs {@code ref}'s prepare under the frame's budget; answers whether it is READY. */
    private boolean prepare(CgAssetRef<?> ref) {
        for (int i = 0, n = ref.hard.size(); i < n; i++) {
            CgAssetRef<?> d = ref.hard.get(i);
            if (d.load != null && d.load.state() == CgAssetState.FAILED) {
                fail(ref, "its hard dependency " + d.kind().id() + " " + d.id() + " failed");
                return true;
            }
            if (!d.ready) return false;
        }
        try {
            if (!ref.plan.advance(budget)) return false;
        } catch (RuntimeException e) {
            // A step that cannot finish (a face whose file is missing) fails the asset once, not every frame
            fail(ref, String.valueOf(e.getMessage()));
            return true;
        }
        ref.ready = true;
        return true;
    }

    /** Marks {@code h} planned once every asset of it has planned its prepare: until then it is not ready. */
    private void markPlanned(CgLoadHandle h) {
        List<CgAssetRef<?>> assets = h.assets();
        for (int i = 0, n = assets.size(); i < n; i++) if (assets.get(i).plan == null) return;
        h.planned = true;
    }

    // ── Changes ──────────────────────────────────────────────────────────────────────────

    /** One change's swaps: published together once every definition compiled and its GPU work is done. */
    private static final class Swap {
        final List<CgAssetRef<?>> refs;
        final List<Object> definitions;
        final List<CgPreparePlan> plans = new ArrayList<>();
        final boolean structural;
        boolean prepared;
        /** A patch in place instead of a new definition: each entry with its value; null for a swap. */
        @Nullable CgPatchTable.Entry[] patches;
        @Nullable double[] values;

        Swap(List<CgAssetRef<?>> refs, List<Object> definitions, boolean structural) {
            this.refs = refs;
            this.definitions = definitions;
            this.structural = structural;
        }
    }

    /**
     * Queues {@code edits} as a patch of {@code ref}'s live definition at the next publish, when they can be: a
     * {@link CgPatchable} whose table holds every edited path, set to a number, with nothing following it and no
     * recompile of it in flight. Answers whether it did.
     */
    private boolean patchInPlace(CgAssetRef<?> ref, List<CgEdit> edits) {
        if (!(ref.definition instanceof CgPatchable p) || compiling > 0) return false;
        for (Swap s : swaps) if (s.refs.contains(ref)) return false;
        if (affected(ref).size() != 1) return false;   // an inliner holds its own copy: recompile it
        CgPatchTable.Entry[] entries = new CgPatchTable.Entry[edits.size()];
        double[] values = new double[edits.size()];
        for (int i = 0; i < edits.size(); i++) {
            CgEdit e = edits.get(i);
            CgPatchTable.Entry entry = p.patches().entry(e.path());
            if (e.op() != CgEdit.Op.SET || !(e.after() instanceof Number n) || entry == null) return false;
            entries[i] = entry;
            values[i] = n.doubleValue();
        }
        Swap s = new Swap(Collections.<CgAssetRef<?>>singletonList(ref), Collections.singletonList(ref.definition), false);
        s.patches = entries;
        s.values = values;
        s.prepared = true;
        swaps.add(s);
        return true;
    }

    /**
     * Recompiles {@code root}, which changed by {@code change}, and every loaded asset that follows it, on a worker;
     * queues their swap. A set that no longer validates or compiles keeps the last good definitions, logged.
     */
    void recompile(CgAssetRef<?> root, CgChange change) {
        List<CgAssetRef<?>> order = affected(root);
        // Snapshots on this thread, so the worker never reads a tree the next edit changes.
        Map<CgAssetRef<?>, CgAssetData> fresh = new LinkedHashMap<>();
        for (CgAssetRef<?> r : order) {
            CgAssetData live = tree(r);
            CgAssetData parent = live.parent();
            if (parent != null) {
                CgAssetRef<?> p = declare(r.kind(), parent.id());
                if (fresh.containsKey(p)) parent = fresh.get(p);
            }
            fresh.put(r, CgAssetData.of(live.id(), live.kind(), live.delta(), parent));
        }
        compiling++;
        Map<CgAssetRef<?>, Path> files = new HashMap<>();
        for (CgAssetRef<?> r : order) {
            CgAssetEntry e = registry.entry(r.kind(), r.id());
            if (e != null && e.file() != null) files.put(r, e.file());
        }
        CgJob.on(loop).run(() -> {
            Map<String, Object> made = new HashMap<>();
            List<Object> definitions = new ArrayList<>();
            for (Map.Entry<CgAssetRef<?>, CgAssetData> e : fresh.entrySet()) {
                CgAssetData a = e.getValue();
                CgValidation v = a.validate(CgValidation.Usecase.LOAD);
                if (!v.valid()) throw new CgAssetException(a.id() + ": " + v.errors() + " validation errors, first " + v.issues().get(0));
                Path file = files.get(e.getKey());
                Object d = CgAssetCompiler.of(a.kind()).compile(a, new CgAssetCompiler.Dependencies() {
                    @Override
                    public Object definition(CgType kind, String id) {
                        Object m = made.get(kind.id() + '|' + id);
                        return m != null ? m : declare(kind, id).loaded();
                    }

                    @Override
                    public Path file() {
                        return file;
                    }
                });
                made.put(a.kind().id() + '|' + a.id(), d);
                definitions.add(d);
            }
            return definitions;
        }).then(definitions -> {
            compiling--;
            List<CgAssetRef<?>> refs = new ArrayList<>(fresh.keySet());
            // children re-resolve over the live parent, so the next edit of either reaches both
            for (CgAssetRef<?> r : refs) {
                if (r == root) continue;
                CgAssetData live = tree(r);
                if (live.parent() != null) {
                    CgAssetRef<?> p = declare(r.kind(), live.parent().id());
                    if (fresh.containsKey(p)) r.load.asset = CgAssetData.of(live.id(), live.kind(), live.delta(), tree(p));
                }
            }
            Swap s = new Swap(refs, definitions, change == CgChange.STRUCTURAL);
            for (int i = 0; i < refs.size(); i++) {
                CgPreparePlan plan = new CgPreparePlan();
                CgAssetPreparer p = preparers.get(refs.get(i).kind());
                if (p != null) p.plan(refs.get(i), definitions.get(i), plan);
                s.plans.add(plan);
            }
            swaps.add(s);
        }).failed(t -> {
            compiling--;
            LOGGER.error("{} {} changed and no longer compiles; the last good definition plays on: {}",
                    root.kind().id(), root.id(), t.getMessage());
        });
    }

    /** {@code root}, then every loaded asset following it (a child, an inliner), each after what it follows. */
    private List<CgAssetRef<?>> affected(CgAssetRef<?> root) {
        List<CgAssetRef<?>> loaded = new ArrayList<>();
        synchronized (this) {
            for (CgAssetRef<?> r : refs.values()) {
                if (r.load != null && r.load.state().atLeast(CgAssetState.COMPILED) && r.load.asset() != null) loaded.add(r);
            }
        }
        List<CgAssetRef<?>> post = new ArrayList<>();
        visit(root, loaded, new HashSet<CgAssetRef<?>>(), post);
        Collections.reverse(post);
        return post;
    }

    private void visit(CgAssetRef<?> at, List<CgAssetRef<?>> loaded, Set<CgAssetRef<?>> seen, List<CgAssetRef<?>> post) {
        if (!seen.add(at)) return;
        for (CgAssetRef<?> r : loaded) {
            CgAssetData parent = r.load.asset().parent();
            boolean child = parent != null && r.kind() == at.kind() && parent.id().equals(at.id());
            if (child || r.hard.contains(at)) visit(r, loaded, seen, post);
        }
        post.add(at);
    }

    /** {@link CgAssetRef#get()} on an asset not yet published. */
    @Nullable
    Object loadNow(CgAssetRef<?> ref) {
        CgAssetLoad l = ref.load;
        if (l != null && l.state() == CgAssetState.FAILED) return null;
        if (CgStageHost.firing()) {
            if (!ref.loggedRefused) {
                ref.loggedRefused = true;
                LOGGER.warn("{} {} asked for inside a stage firing before it loaded: drawn without it", ref.kind().id(), ref.id());
            }
            return null;
        }
        syncLoads++;
        CgTrace.counter(CgChannels.MISC, SYNC_LOADS, syncLoads);
        if (!ref.loggedSync) {
            ref.loggedSync = true;
            LOGGER.warn("{} {} loaded synchronously: request it ahead of its first use", ref.kind().id(), ref.id());
        }
        start(ref, CgLoadPriority.PLAYING);
        long deadline = System.nanoTime() + SYNC_TIMEOUT_NANOS;
        while (!ref.load.state().atLeast(CgAssetState.COMPILED) && ref.load.state() != CgAssetState.FAILED) {
            pipeline.drain();
            if (System.nanoTime() > deadline) throw new IllegalStateException(ref + " did not load in 30 s");
            LockSupport.parkNanos(50_000);
        }
        if (ref.load.state() == CgAssetState.FAILED) {
            LOGGER.error("{} {} failed: {}", ref.kind().id(), ref.id(), ref.load.failure());
            return null;
        }
        if (ref.definition == null) {
            ref.definition = ref.load.definition();
            ref.generation = 1;
        }
        return ref.definition;
    }

    private static <T> void removeAt(List<T> list, int i) {
        int last = list.size() - 1;
        list.set(i, list.get(last));
        list.remove(last);
    }
}
