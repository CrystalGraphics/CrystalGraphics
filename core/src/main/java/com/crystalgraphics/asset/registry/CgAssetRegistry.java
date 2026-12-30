package com.crystalgraphics.asset.registry;

import com.crystalgraphics.media.image.codec.CgImageFormat;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.annotation.Nullable;

import com.crystalgraphics.api.material.CgShadingModels;
import com.crystalgraphics.media.audio.library.CgKitSounds;
import com.crystalgraphics.media.audio.subtitle.CgSubtitleStyle;
import com.crystalgraphics.vfx.look.CgVfxKitLook;
import com.crystalgraphics.widget.CgUiScale;
import com.crystalgraphics.i18n.CgKitStrings;
import com.crystalgraphics.asset.codec.CgAssetYaml;
import com.crystalgraphics.asset.kind.CgAssetKinds;
import com.crystalgraphics.asset.kind.CgLookKinds;
import com.crystalgraphics.asset.kind.CgModuleTypes;
import com.crystalgraphics.asset.kind.CgParticleKinds;
import com.crystalgraphics.asset.kind.CgSequenceKinds;
import com.crystalgraphics.asset.tree.CgAssetChildren;
import com.crystalgraphics.asset.tree.CgAssetException;
import com.crystalgraphics.asset.tree.CgAssetReferences;
import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;
import com.crystalgraphics.loading.task.CgLoadPlan;
import com.crystalgraphics.loading.task.CgLoadTask;
import com.crystalgraphics.job.reply.CgPendingReply;
import com.crystalgraphics.job.reply.CgReply;
import com.crystalgraphics.job.reply.CgReplyError;
import com.crystalgraphics.object.CgProperty;
import com.crystalgraphics.object.CgPropertyFlag;
import com.crystalgraphics.object.CgPropertyPath;
import com.crystalgraphics.object.CgType;
import com.crystalgraphics.object.CgValueType;
import com.crystalgraphics.object.value.CgUnits;
import com.crystalgraphics.sequence.clip.CgClipMarkers;
import com.crystalgraphics.tag.CgTagException;
import com.crystalgraphics.tag.CgTagRegistry;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Every asset by kind and id, with what each refers to: Unreal's {@code IAssetRegistry}. A dev run fills it from its
 * source folders; a builder's assets register themselves. A dedicated server builds the same registry, so both sides
 * agree on every id before the first connection.
 *
 * <p>An id is unique within its kind, not across kinds: a reference's field declares the kind, so a cue and the
 * sequence it plays may share {@code mymod:nova_cannon}. A binary's id keeps its folder and extension, so it is
 * unique on its own.</p>
 *
 * <pre>{@code
 * CgAssetRegistry registry = new CgAssetRegistry();
 * registry.cache(gameDir.resolve("crystalgraphics/asset-registry.bin"));     // optional: unchanged files are not read again
 * registry.registerCode("mymod:kamehameha/charge", CgParticleKinds.SYSTEM);   // a builder's, at init
 * for (File root : CgDevResourceRoots.discover(System::getProperty, System::getenv)) registry.scanResources(root);
 *
 * CgAssetEntry e = registry.resolve(CgParticleKinds.SYSTEM, "mymod:old/charge");   // a redirect followed, warned once
 * e.references();                                                             // what its file names, parent first
 * registry.referencers(CgParticleKinds.EMITTER, "mymod:kamehameha/core");     // every entry naming it
 * registry.binary("mymod:textures/fx/noise.png");
 * registry.hash("mymod");                                                     // what a client compares with its server's
 * }</pre>
 *
 * Listening: a scan's {@code ADDED}s come to {@link #onEvents} as one list, then to {@link #onEvent} one by one, then
 * {@code SCANNED}:
 *
 * <pre>{@code
 * registry.onEvents(batch -> browser.addAll(batch));                         // OnAssetsAdded
 * registry.onEvent(e -> { if (e.type() == CgAssetRegistryEvent.Type.SCANNED) browser.refresh(e.namespace()); });
 * }</pre>
 *
 * <ul>
 *   <li>A scan reads every YAML file once, on the workers, for its redirect and references; a cached file whose
 *       modification time and kind are unchanged is not read.</li>
 *   <li>A scan adds all its entries or none: a builder's id and a file's id colliding is an error naming both.</li>
 *   <li>Files that are not the format's (an importer's report, a stray) are kept in {@link #strays()}, never
 *       registered.</li>
 *   <li>Events run on the thread that registers.</li>
 * </ul>
 */
public final class CgAssetRegistry {

    /** A namespace's files that are not assets: its units, content index and preload list. */
    private static final Set<String> ROOT_FILES = new HashSet<>(Arrays.asList("units.yaml", "content.yaml", "preload.yaml",
            "carried.json", "ruled.json", "subtitle_style.yaml", "look.yaml"));
    /** A namespace's folders that hold no assets: an importer's reports, a game's data kept for gameplay. */
    private static final Set<String> NOT_ASSETS = new HashSet<>(Arrays.asList("import", "roles", "strings", "fonts"));
    /** Where an emoji pack's manifest and pictures are, under its namespace. */
    private static final String EMOJI_FOLDER = "ui/emoji/";
    /** A namespace's emoji pack, {@code <namespace>:pack}. */
    private static final String EMOJI_PACK_PATH = "pack";
    /** Binary folders and the extensions they hold. */
    private static final Map<String, List<String>> BINARIES = new HashMap<>();
    private static final String REDIRECT = "redirect";
    private static final Logger LOGGER = LogManager.getLogger("CrystalGraphics");

    static {
        BINARIES.put("models/", Arrays.asList(".glb", ".gltf"));
        BINARIES.put("geo/", Collections.singletonList(".geo.json"));
        BINARIES.put("textures/", Collections.singletonList(".png"));
        BINARIES.put("fields/", Collections.singletonList(".fga"));
        BINARIES.put("sounds/", Collections.singletonList(".ogg"));
        BINARIES.put(EMOJI_FOLDER, pictureSuffixes());
    }

    private static List<String> pictureSuffixes() {
        List<String> suffixes = new ArrayList<>();
        for (CgImageFormat format : CgImageFormat.values()) {
            for (String extension : format.extensions()) suffixes.add("." + extension);
        }
        return suffixes;
    }

    /** A YAML file the listing found, before it is read. */
    private record Listed(String id, CgType kind, Path file, long modified) {
    }

    private final Map<String, CgAssetEntry> entries = new ConcurrentHashMap<>();
    /** Each referenced key to the keys of the entries naming it. */
    private final Map<String, Set<String>> referencers = new ConcurrentHashMap<>();
    private final Map<String, Map<String, String>> contentIndex = new ConcurrentHashMap<>();
    /** Each namespace's {@code units.yaml}; a namespace without one is in the host's units. */
    private final Map<String, CgUnits> units = new ConcurrentHashMap<>();
    private final List<Path> strays = new CopyOnWriteArrayList<>();
    private final List<Consumer<CgAssetRegistryEvent>> listeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<List<CgAssetRegistryEvent>>> batchListeners = new CopyOnWriteArrayList<>();
    private final Set<String> warned = ConcurrentHashMap.newKeySet();
    /** Every root scanned or scanning, by its real path: a folder reached through a link is scanned once. */
    private final Set<Path> scannedRoots = ConcurrentHashMap.newKeySet();
    @Nullable private Path cacheFile;
    /** The cache, read from {@link #cacheFile} on a background worker; a scan waits for it, its caller does not. */
    @Nullable private CompletableFuture<CgAssetRegistryCache> cache;

    // ── Filling it ───────────────────────────────────────────────────────────────────────

    /**
     * Registers every namespace under {@code resources}{@code /assets/}: a dev run's source folder, as
     * {@code CgDevResourceRoots} finds them.
     */
    public void scanResources(File resources) {
        File[] namespaces = new File(resources, "assets").listFiles(File::isDirectory);
        if (namespaces == null) return;
        Arrays.sort(namespaces);
        for (File ns : namespaces) scan(ns.getName(), ns.toPath(), CgAssetSource.DEV);
    }

    /**
     * Registers every asset of {@code namespace} under {@code root}, its {@code assets/<namespace>/} folder, then
     * announces them: Unreal's gatherer. The listing is walked, each YAML file's redirect and references are read on
     * the workers, or taken from the cache, and nothing is added unless every id is free. The gameplay tags its
     * assets declare (a cue's {@code tag}, a rig's {@code tags}) are declared in {@code CgTagRegistry.global()}.
     *
     * <p>A root already scanned, under any path that resolves to the same folder (a symbolic link, a junction), is not
     * scanned again: its assets are registered once.</p>
     *
     * @throws CgAssetException if an id is already registered from another file or by a builder
     */
    public synchronized void scan(String namespace, Path root, CgAssetSource source) {
        CgAssetKinds.register();
        Path real = realRoot(root);
        if (!scannedRoots.add(real)) return;
        try {
            commit(gather(namespace, root, source, cacheLoad(), null));
        } catch (RuntimeException e) {
            scannedRoots.remove(real);
            throw e;
        }
        saveCache();
    }

    /**
     * {@link #scan} with its reading on a worker: the listing walked and every YAML file read there, then registered and
     * announced on this thread at its job loop's next drain, as Unreal's gatherer hands its results to the game thread's
     * tick. A loading screen keeps drawing meanwhile.
     *
     * <pre>{@code
     * registry.scanAsync("mykit", kitFolder, CgAssetSource.DEV)
     *         .then(() -> assets.load(refs, CgLoadPriority.MOVE))       // its ids are registered now
     *         .onError(e -> LOGGER.warn("mykit: {}", e.detail()));      // a collision or an unreadable file
     * }</pre>
     *
     * <ul>
     *   <li>Start it on a thread that drains its job loop (Minecraft's client thread, the harness's frame).</li>
     *   <li>Nothing of the namespace is registered until it settles: declare refs to it in {@code then}.</li>
     *   <li>A root already scanned or scanning, under any path to the same folder, settles at once.</li>
     * </ul>
     */
    public CgReply<Void> scanAsync(String namespace, Path root, CgAssetSource source) {
        CgAssetKinds.register();
        Path real = realRoot(root);
        if (!scannedRoots.add(real)) return CgReply.of(null);
        CompletableFuture<CgAssetRegistryCache> records;
        synchronized (this) {
            records = cacheLoad();
        }
        CgPendingReply<Void> scanned = new CgPendingReply<>(null);
        // The loading screen's record names the kit scanning, and its progress is the walk's and the reads'
        CgLoadTask task = CgLoadPlan.get().track(namespace + ":scan", scanned);
        CgJob.run(() -> gather(namespace, root, source, records, task)).named("asset scan " + namespace)
                .then(gathered -> {
                    try {
                        synchronized (this) {
                            commit(gathered);
                        }
                        saveCacheLater();
                        scanned.resolve(null);
                    } catch (RuntimeException e) {
                        scannedRoots.remove(real);
                        scanned.fail(CgReplyError.failed(e));
                    }
                })
                .onError(e -> {
                    scannedRoots.remove(real);
                    scanned.fail(e);
                });
        return scanned;
    }

    /** {@code root} as the folder it is: its real path, links resolved; absolute and normalized where it is not there. */
    private static Path realRoot(Path root) {
        Path real;
        try {
            real = root.toRealPath();
        } catch (IOException e) {
            real = null;
        }
        // Forge 1.17.1's jar filesystem answers null rather than throwing
        if (real == null) real = root.toAbsolutePath().normalize();
        return real != null ? real : root;
    }

    /** What a scan read of one namespace: every entry, its content index and units, nothing registered yet. */
    private record Gathered(String namespace, Path root, List<CgAssetEntry> found, String[] keys,
                            Map<String, List<String>> links, @Nullable Map<String, String> index, @Nullable CgUnits units) {
    }

    /** The listing walked and each YAML file read, on the workers: touches nothing of the registry's but strays. */
    private Gathered gather(String namespace, Path root, CgAssetSource source, CompletableFuture<CgAssetRegistryCache> cache,
                            @Nullable CgLoadTask task) {
        // The walk needs no cache: it runs while the cache file is still being read
        List<Listed> yaml = new ArrayList<>();
        List<CgAssetEntry> found = new ArrayList<>();
        int[] lastTime = {0};   // the files the last scan read under root, once the cache is in; -1 for none
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.MISC, SCAN_WALK)) {
            Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    Path rel = root.relativize(dir);
                    return rel.getNameCount() == 1 && NOT_ASSETS.contains(rel.toString()) ? FileVisitResult.SKIP_SUBTREE
                            : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    String rel = root.relativize(file).toString().replace('\\', '/');
                    long modified = attrs.lastModifiedTime().toMillis();
                    CgType kind = rel.endsWith(".yaml") ? kindOf(rel) : null;
                    if (CgClipMarkers.isClipFile(rel)) {
                        // A GeckoLib clip's markers: a sequence per animation, the file left as the library reads it
                        String json = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                        for (String id : CgClipMarkers.ids(namespace, rel, json)) {
                            found.add(new CgAssetEntry(id, CgSequenceKinds.SEQUENCE, source, file, null, null,
                                    Collections.emptyList(), modified, Collections.emptyMap()));
                        }
                    } else if (kind != null) {
                        String id = namespace + ":" + rel.substring(kind.folder().length() + 1, rel.length() - ".yaml".length());
                        yaml.add(new Listed(id, kind, file, modified));
                        if (task != null && (yaml.size() & 255) == 0) walked(task, cache, root, yaml.size(), lastTime);
                    } else if (isBinary(rel)) {
                        found.add(new CgAssetEntry(namespace + ":" + rel, null, source, file, null, null,
                                Collections.emptyList(), modified, Collections.emptyMap()));
                    } else if (!(rel.indexOf('/') < 0 && ROOT_FILES.contains(rel))) {
                        strays.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException("scanning " + namespace + " at " + root, e);
        }

        CgAssetRegistryCache records = awaited(cache);
        // Read from the cache, the reads are cheap and the walk was most of it; with nothing cached they are nearly all
        float walkShare = records.countUnder(root) > 0 ? SCAN_WALKED : SCAN_WALKED_COLD;
        records.scanning(root);
        if (task != null) task.progress(walkShare);
        @SuppressWarnings("unchecked")
        List<CgAssetEntry>[] gathered = new List[yaml.size()];
        AtomicReference<RuntimeException> failed = new AtomicReference<>();
        AtomicInteger read = new AtomicInteger();
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.MISC, SCAN_READ)) {
            CgJob.forEach(yaml.size(), i -> {
                try {
                    gathered[i] = gather(yaml.get(i), source, records);
                } catch (RuntimeException e) {
                    failed.compareAndSet(null, e);
                }
                int n = read.incrementAndGet();
                if (task != null && (n & 255) == 0) task.progress(walkShare + (1f - walkShare) * n / yaml.size());
            });
        }
        if (failed.get() != null) throw failed.get();
        for (List<CgAssetEntry> file : gathered) found.addAll(file);
        CgAssetEntry bare = barePack(namespace, root, source, found);
        if (bare != null) found.add(bare);
        found.sort((a, b) -> a.id().compareTo(b.id()));
        for (int i = 1; i < found.size(); i++) {
            CgAssetEntry a = found.get(i - 1), b = found.get(i);
            if (a.kind() == b.kind() && a.id().equals(b.id())) {
                throw new CgAssetException(key(b.kind(), b.id()) + " is registered twice: " + where(a) + " and " + where(b));
            }
        }
        unique(found, Collections.emptyList());
        // Each entry's key and the reverse links its references add, built here so the commit only merges them
        String[] keys = new String[found.size()];
        Map<String, List<String>> links = new HashMap<>();
        for (int i = 0; i < keys.length; i++) {
            CgAssetEntry e = found.get(i);
            keys[i] = key(e.kind(), e.id());
            for (CgAssetReferences.Reference r : e.references()) {
                links.computeIfAbsent(key(r.kind(), r.id()), k -> new ArrayList<>()).add(keys[i]);
            }
        }
        // The kit's tables, read here as each registry is safe on any thread: before any cue or sequence compiles, a
        // cue's tag must be declared, a game's cue name resolves through its sound table, a subtitle through its strings,
        // a material through its shading models
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.MISC, SCAN_TABLES)) {
            declareTags(found, CgTagRegistry.global());
            CgKitSounds.registerKit(root);
            CgKitStrings.registerKit(namespace, root);
            CgSubtitleStyle.registerKit(namespace, root);
            CgShadingModels.registerKit(namespace, root);
        }
        Path index = root.resolve("content.yaml"), unitsFile = root.resolve("units.yaml");
        CgUnits kitUnits = Files.isRegularFile(unitsFile) ? readUnits(unitsFile) : null;
        CgVfxKitLook.registerKit(namespace, root);
        CgUiScale.registerKit(namespace, root);
        return new Gathered(namespace, root, found, keys, links, Files.isRegularFile(index) ? readIndex(index) : null,
                kitUnits);
    }

    /**
     * The pack of a folder holding emoji pictures and no {@code pack.yaml}: an entry whose file is the folder, which the
     * pipeline loads as an empty manifest. Null where there are no pictures, or the manifest is among {@code found}.
     */
    @Nullable
    private static CgAssetEntry barePack(String namespace, Path root, CgAssetSource source, List<CgAssetEntry> found) {
        String id = namespace + ":" + EMOJI_PACK_PATH, pictures = namespace + ":" + EMOJI_FOLDER;
        long modified = -1;
        for (CgAssetEntry e : found) {
            if (e.kind() == CgLookKinds.EMOJI_PACK && e.id().equals(id)) return null;
            if (e.kind() == null && e.id().startsWith(pictures)) modified = Math.max(modified, e.modified());
        }
        return modified < 0 ? null : new CgAssetEntry(id, CgLookKinds.EMOJI_PACK, source, root.resolve("ui").resolve("emoji"),
                null, null, Collections.emptyList(), modified, Collections.emptyMap());
    }

    /** The share of a scan its walk takes: 1.2 s of Kakarot's 1.7. */
    private static final float SCAN_WALKED = 0.6f;
    /** The same with nothing cached under the root: every file is read, and Kakarot's scan grows from 1.7 s to 13.8. */
    private static final float SCAN_WALKED_COLD = 0.1f;

    /** The walk's progress: YAML files listed against those the last scan read under {@code root}, once the cache is in. */
    private static void walked(CgLoadTask task, CompletableFuture<CgAssetRegistryCache> cache, Path root, int listed,
                               int[] lastTime) {
        if (lastTime[0] == 0) {
            CgAssetRegistryCache c = cache.getNow(null);
            if (c == null) return;
            int n = c.countUnder(root);
            lastTime[0] = n > 0 ? n : -1;
        }
        if (lastTime[0] > 0) task.progress(SCAN_WALKED * Math.min(1f, listed / (float) lastTime[0]));
    }

    private static final int SCAN_WALK = CgTrace.name("registry.scan.walk"), SCAN_READ = CgTrace.name("registry.scan.read"),
            SCAN_TABLES = CgTrace.name("registry.scan.tables");
    private static final int COMMIT = CgTrace.name("registry.commit"), COMMIT_ADD = CgTrace.name("registry.commit.add"), COMMIT_BROADCAST = CgTrace.name("registry.commit.broadcast");

    /** A gathered namespace registered and announced: all of it, or nothing where an id is taken. Registry's lock held. */
    private void commit(Gathered g) {
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.MISC, COMMIT)) {
            String namespace = g.namespace();
            Path root = g.root();
            List<CgAssetEntry> found = g.found();
            String[] keys = g.keys();
            for (int i = 0; i < keys.length; i++) {
                CgAssetEntry was = entries.get(keys[i]);
                if (was != null) throw new CgAssetException(keys[i] + " is registered twice: " + where(was) + " and " + where(found.get(i)));
            }
            unique(found, entries.values());
            if (g.index() != null) contentIndex.put(namespace, g.index());
            if (g.units() != null) units.put(namespace, g.units());
            List<CgAssetRegistryEvent> added = new ArrayList<>(found.size());
            try (CgTrace.Zone z = CgTrace.zone(CgChannels.MISC, COMMIT_ADD)) {
                for (int i = 0; i < keys.length; i++) {
                    entries.put(keys[i], found.get(i));
                    added.add(new CgAssetRegistryEvent(CgAssetRegistryEvent.Type.ADDED, namespace, found.get(i), null));
                }
                for (Map.Entry<String, List<String>> l : g.links().entrySet()) {
                    referencers.computeIfAbsent(l.getKey(), k -> ConcurrentHashMap.newKeySet()).addAll(l.getValue());
                }
            }
            try (CgTrace.Zone z = CgTrace.zone(CgChannels.MISC, COMMIT_BROADCAST)) {
                broadcast(added);
                broadcast(Collections.singletonList(new CgAssetRegistryEvent(CgAssetRegistryEvent.Type.SCANNED, namespace, null, null)));
            }
            // Its references resolve only now that the kit's entries are in
            CgSubtitleStyle.prefetch(namespace);
        }
    }

    /** The cache written on a background worker: what the commit's frame need not wait for. One write at a time. */
    private void saveCacheLater() {
        if (cacheFile == null) return;
        CgJob.executor(CgJobLane.BACKGROUND).execute(() -> {
            synchronized (CACHE_WRITE) {
                saveCache();
            }
        });
    }

    private static final Object CACHE_WRITE = new Object();

    /**
     * Keeps what a scan reads in {@code file}, so the next run reads only the files that changed: Unreal's
     * {@code CachedAssetRegistry.bin}. Set it before the first scan; without one, the cache lasts as long as the
     * registry. Returns at once: the file is read on a background worker, and the first scan waits for it.
     */
    public synchronized void cache(Path file) {
        cacheFile = Objects.requireNonNull(file);
        cache = CompletableFuture.supplyAsync(() -> {
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.MISC, CACHE_READ)) {
                return CgAssetRegistryCache.load(file);
            }
        }, CgJob.executor(CgJobLane.BACKGROUND));
    }

    private static final int CACHE_READ = CgTrace.name("registry.cacheRead"), CACHE_WAIT = CgTrace.name("registry.cacheWait");

    /**
     * Registers a builder's asset, which has no file.
     *
     * @throws CgAssetException if {@code id} is already registered
     */
    public synchronized CgAssetEntry registerCode(String id, CgType kind) {
        return registerCode(id, kind, null);
    }

    /**
     * Registers a builder's asset whose definition code makes, compiled by calling {@code definition} on a worker:
     * the engine's built-in modules, declared in Java. A null {@code definition} is a builder's tree.
     *
     * @throws CgAssetException if {@code id} is already registered
     */
    public synchronized CgAssetEntry registerCode(String id, CgType kind, @Nullable Supplier<?> definition) {
        CgAssetEntry e = new CgAssetEntry(id, Objects.requireNonNull(kind), CgAssetSource.CODE, null, null, definition,
                Collections.emptyList(), 0, Collections.emptyMap());
        CgAssetEntry was = entries.putIfAbsent(key(kind, id), e);
        if (was != null) throw new CgAssetException(key(kind, id) + " is registered twice: " + where(was) + " and " + where(e));
        fire(new CgAssetRegistryEvent(CgAssetRegistryEvent.Type.ADDED, e.namespace(), e, null));
        return e;
    }

    /**
     * Registers one emoji pack a player installed: {@code folderOrZip}, whose files are the pack's. The pack is the one
     * entry registered, whatever else it holds, and is left out of {@link #hash}; its compiler reads the files.
     *
     * <pre>{@code
     * registry.addPlayerPack("pakacord", game.resolve("crystalgraphics/emoji/pakacord.zip"));   // pakacord:pack
     * registry.remove(CgLookKinds.EMOJI_PACK, "pakacord:pack");                                  // taken away again
     * }</pre>
     *
     * @throws CgAssetException if the namespace has a pack already
     */
    public synchronized void addPlayerPack(String namespace, Path folderOrZip) {
        CgAssetKinds.register();
        String id = namespace + ":" + EMOJI_PACK_PATH;
        CgAssetEntry e = new CgAssetEntry(id, CgLookKinds.EMOJI_PACK, CgAssetSource.PLAYER, folderOrZip, null, null,
                Collections.emptyList(), 0, Collections.emptyMap());
        if (entries.putIfAbsent(key(CgLookKinds.EMOJI_PACK, id), e) != null) {
            throw new CgAssetException("there is already an emoji pack " + namespace);
        }
        fire(new CgAssetRegistryEvent(CgAssetRegistryEvent.Type.ADDED, namespace, e, null));
    }

    /** Registers the engine's own assets: its built-in modules, each compiled to its {@code CgModuleTypes.Module}. */
    public synchronized void registerEngine() {
        CgModuleTypes modules = CgModuleTypes.builtIn();
        for (CgModuleTypes.Module m : modules.all()) registerCode(m.id(), CgParticleKinds.MODULE, () -> m);
    }

    /** Drops {@code id} of {@code kind} (null: a binary), its file deleted; nothing if it is not registered. */
    public synchronized void remove(@Nullable CgType kind, String id) {
        CgAssetEntry e = entries.remove(key(kind, id));
        if (e == null) return;
        link(e, false);
        fire(new CgAssetRegistryEvent(CgAssetRegistryEvent.Type.REMOVED, e.namespace(), e, null));
    }

    /** Drops everything of {@code namespace}, scanned from {@code root}, which a scan reads again from then on. */
    public synchronized void forget(String namespace, Path root) {
        for (CgAssetEntry e : entries(namespace)) remove(e.kind(), e.id());
        contentIndex.remove(namespace);
        units.remove(namespace);
        strays.removeIf(file -> file.startsWith(root));
        scannedRoots.remove(realRoot(root));
    }

    /**
     * Reads {@code id}'s file again, for its redirect and references, and announces the new entry; nothing if it is
     * not registered. A builder's asset or a binary is announced as it is.
     */
    public synchronized void changed(@Nullable CgType kind, String id) {
        CgAssetEntry e = entries.get(key(kind, id));
        if (e == null) return;
        if (kind == null || e.file() == null) {
            fire(new CgAssetRegistryEvent(CgAssetRegistryEvent.Type.CHANGED, e.namespace(), e, null));
            return;
        }
        // The file's own asset and every child it writes inline, read again together
        String fileId = e.inlineIn() != null ? e.inlineIn() : id;
        long modified;
        try {
            modified = Files.getLastModifiedTime(e.file()).toMillis();
        } catch (IOException missing) {
            throw new UncheckedIOException(missing);
        }
        List<CgAssetEntry> now = gather(new Listed(fileId, kind, e.file(), modified), e.source(), cache());
        List<CgAssetEntry> was = new ArrayList<>();
        for (CgAssetEntry o : entries.values()) {
            if (o.kind() == kind && (o.id().equals(fileId) || fileId.equals(o.inlineIn()))) was.add(o);
        }
        for (CgAssetEntry n : now) {
            CgAssetEntry other = entries.get(key(kind, n.id()));
            if (other != null && !was.contains(other)) {
                throw new CgAssetException(key(kind, n.id()) + " is registered twice: " + where(other) + " and " + where(n));
            }
        }
        List<CgAssetEntry> others = new ArrayList<>(entries.values());
        others.removeAll(was);
        unique(now, others);
        declareTags(now, CgTagRegistry.global());
        Set<String> kept = new HashSet<>();
        for (CgAssetEntry n : now) kept.add(n.id());
        List<CgAssetRegistryEvent> events = new ArrayList<>();
        for (CgAssetEntry o : was) {
            link(o, false);
            if (!kept.contains(o.id())) {
                entries.remove(key(kind, o.id()));
                events.add(new CgAssetRegistryEvent(CgAssetRegistryEvent.Type.REMOVED, o.namespace(), o, null));
            }
        }
        for (CgAssetEntry n : now) {
            CgAssetEntry old = entries.put(key(kind, n.id()), n);
            link(n, true);
            events.add(new CgAssetRegistryEvent(old != null ? CgAssetRegistryEvent.Type.CHANGED : CgAssetRegistryEvent.Type.ADDED,
                    n.namespace(), n, null));
        }
        for (CgAssetRegistryEvent ev : events) fire(ev);
    }

    /**
     * Registers {@code file}, an asset saved under {@code root} (its namespace's {@code assets/<namespace>/} folder) since
     * that folder was scanned, as the scan would have, and announces it: hot reload's new file. Answers whether it
     * registered one; a file that is no asset, or one already registered, registers nothing.
     *
     * @throws CgAssetException if the file declares an id or a unique value another file holds
     */
    public synchronized boolean added(String namespace, Path root, Path file, CgAssetSource source) {
        String rel = root.relativize(file).toString().replace('\\', '/');
        CgType kind = rel.endsWith(".yaml") ? kindOf(rel) : null;
        if (kind == null) return false;
        String id = namespace + ":" + rel.substring(kind.folder().length() + 1, rel.length() - ".yaml".length());
        if (entries.containsKey(key(kind, id))) return false;
        long modified;
        try {
            modified = Files.getLastModifiedTime(file).toMillis();
        } catch (IOException missing) {
            throw new UncheckedIOException(missing);
        }
        List<CgAssetEntry> now = gather(new Listed(id, kind, file, modified), source, cache());
        for (CgAssetEntry n : now) {
            CgAssetEntry other = entries.get(key(kind, n.id()));
            if (other != null) throw new CgAssetException(key(kind, n.id()) + " is registered twice: " + where(other) + " and " + where(n));
        }
        unique(now, entries.values());
        declareTags(now, CgTagRegistry.global());
        for (CgAssetEntry n : now) {
            entries.put(key(kind, n.id()), n);
            link(n, true);
            fire(new CgAssetRegistryEvent(CgAssetRegistryEvent.Type.ADDED, n.namespace(), n, null));
        }
        return true;
    }

    /**
     * Refuses a {@link CgPropertyFlag#UNIQUE} value {@code adding} shares with itself or with {@code registered}: a cue
     * tag two cues declare. Names both.
     */
    private static void unique(List<CgAssetEntry> adding, Collection<CgAssetEntry> registered) {
        Map<String, CgAssetEntry> seen = null;
        for (CgAssetEntry e : adding) {
            if (e.kind() == null || e.redirect() != null || e.searchable().isEmpty()) continue;
            for (CgProperty p : e.kind().properties()) {
                String v = p.has(CgPropertyFlag.UNIQUE) ? e.searchable().get(p.name()) : null;
                if (v == null) continue;
                if (seen == null) seen = uniqueValues(registered);
                CgAssetEntry was = seen.put(e.kind().id() + '|' + p.name() + '|' + v, e);
                if (was != null && was != e) {
                    throw new CgAssetException(e.kind().id() + " " + p.name() + " " + v + " is declared twice: by "
                            + was.id() + " (" + where(was) + ") and " + e.id() + " (" + where(e) + ")");
                }
            }
        }
    }

    private static Map<String, CgAssetEntry> uniqueValues(Collection<CgAssetEntry> registered) {
        Map<String, CgAssetEntry> out = new HashMap<>();
        for (CgAssetEntry e : registered) {
            if (e.kind() == null || e.redirect() != null || e.searchable().isEmpty()) continue;
            for (CgProperty p : e.kind().properties()) {
                String v = p.has(CgPropertyFlag.UNIQUE) ? e.searchable().get(p.name()) : null;
                if (v != null) out.put(e.kind().id() + '|' + p.name() + '|' + v, e);
            }
        }
        return out;
    }

    /**
     * Moves {@code from} to {@code to}, at {@code file}.
     *
     * @throws CgAssetException if {@code from} is not registered or {@code to} is
     */
    public synchronized CgAssetEntry rename(@Nullable CgType kind, String from, String to, @Nullable Path file) {
        CgAssetEntry old = entries.get(key(kind, from));
        if (old == null) throw new CgAssetException("rename: " + from + " is not registered");
        if (entries.containsKey(key(kind, to))) throw new CgAssetException("rename: " + to + " is already registered");
        CgAssetEntry moved = new CgAssetEntry(to, old.kind(), old.source(), file, null, old.definition(), old.references(),
                old.modified(), old.searchable(), old.tags(), old.inlineIn());
        entries.remove(key(kind, from));
        link(old, false);
        entries.put(key(kind, to), moved);
        link(moved, true);
        fire(new CgAssetRegistryEvent(CgAssetRegistryEvent.Type.RENAMED, moved.namespace(), moved, from));
        return moved;
    }

    // ── Reading it ───────────────────────────────────────────────────────────────────────

    /** The {@code kind} asset {@code id} names, or null; a redirect's own entry, not followed. */
    @Nullable
    public CgAssetEntry entry(CgType kind, String id) {
        return entries.get(key(Objects.requireNonNull(kind), id));
    }

    /** The binary {@code id} names ({@code mymod:textures/fx/noise.png}), or null. */
    @Nullable
    public CgAssetEntry binary(String id) {
        return entries.get(key(null, id));
    }

    /**
     * The {@code kind} asset {@code id} names, redirects followed.
     *
     * @throws CgAssetException if it is not registered, or its redirects end nowhere or loop
     */
    public CgAssetEntry resolve(CgType kind, String id) {
        CgAssetEntry e = entries.get(key(kind, id));
        for (int hops = 0; e != null && e.redirect() != null; hops++) {
            if (hops == 16) throw new CgAssetException(id + ": its redirects loop");
            if (warned.add(key(kind, e.id()))) LOGGER.warn("{} has moved to {}: update what refers to it", e.id(), e.redirect());
            e = entries.get(key(kind, e.redirect()));
        }
        if (e == null) {
            throw new CgAssetException(kind.id() + " " + id + (entries.containsKey(key(kind, id))
                    ? " redirects to an id that is not registered" : " is not registered"));
        }
        return e;
    }

    /**
     * Every entry whose file names the {@code kind} asset {@code id}, hard or soft, by id: Unreal's
     * {@code GetReferencers}. The asset need not be registered; a redirect's referencers are its own, not followed.
     */
    public List<CgAssetEntry> referencers(CgType kind, String id) {
        Set<String> keys = referencers.get(key(Objects.requireNonNull(kind), id));
        List<CgAssetEntry> out = new ArrayList<>();
        if (keys != null) {
            for (String k : keys) {
                CgAssetEntry e = entries.get(k);
                if (e != null) out.add(e);
            }
        }
        out.sort((a, b) -> a.id().compareTo(b.id()));
        return out;
    }

    /** Every entry of {@code namespace}, by id. */
    public List<CgAssetEntry> entries(String namespace) {
        List<CgAssetEntry> out = new ArrayList<>();
        for (CgAssetEntry e : entries.values()) if (e.namespace().equals(namespace)) out.add(e);
        out.sort((a, b) -> a.id().compareTo(b.id()));
        return out;
    }

    /** Every entry of {@code kind} in every namespace, by id: one pass, sorting only those. */
    public List<CgAssetEntry> entries(CgType kind) {
        List<CgAssetEntry> out = new ArrayList<>();
        for (CgAssetEntry e : entries.values()) if (e.kind() == kind) out.add(e);
        out.sort((a, b) -> a.id().compareTo(b.id()));
        return out;
    }

    /** How many entries it holds. */
    public int size() {
        return entries.size();
    }

    /** Every namespace with an entry, sorted. */
    public List<String> namespaces() {
        Set<String> out = new HashSet<>();
        for (CgAssetEntry e : entries.values()) out.add(e.namespace());
        List<String> sorted = new ArrayList<>(out);
        Collections.sort(sorted);
        return sorted;
    }

    /**
     * The binary a namespace's content index holds under {@code hash} (SHA-1's first 16 hex digits), or null: a copy
     * a game made under another name resolves to the first file holding it.
     */
    @Nullable
    public String binaryByHash(String namespace, String hash) {
        Map<String, String> index = contentIndex.get(namespace);
        return index == null ? null : index.get(hash);
    }

    /** The units a namespace's assets are written in ({@code core.md} § Units): its {@code units.yaml}, else the host's. */
    public CgUnits units(String namespace) {
        return units.getOrDefault(namespace, CgUnits.HOST);
    }

    /** Files a scan found that are not the format's, in the order found. */
    public List<Path> strays() {
        return Collections.unmodifiableList(strays);
    }

    /**
     * A namespace's registry hash: its ids, kinds and redirects, which a client compares with its server's at login.
     * It sees an asset added, removed, moved or retyped; a changed file's bytes are the cook's hash. A player's own
     * packs are not in it.
     */
    public String hash(String namespace) {
        Map<String, String> lines = new TreeMap<>();
        for (CgAssetEntry e : entries(namespace)) {
            if (e.source() == CgAssetSource.PLAYER) continue;
            lines.put(key(e.kind(), e.id()), e.redirect() == null ? "" : "-> " + e.redirect());
        }
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-1");
            for (Map.Entry<String, String> l : lines.entrySet()) {
                sha.update((l.getKey() + '\t' + l.getValue() + '\n').getBytes(StandardCharsets.UTF_8));
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : sha.digest()) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 is missing from this JVM", e);
        }
    }

    /** Hears every event one at a time, on the registering thread; run the answer to stop. */
    public Runnable onEvent(Consumer<CgAssetRegistryEvent> listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    /**
     * Hears events in batches, before {@link #onEvent}'s listeners hear them one by one: a scan's {@code ADDED}s as
     * one list, anything else as a list of one. Unreal's {@code OnAssetsAdded}. Run the answer to stop.
     */
    public Runnable onEvents(Consumer<List<CgAssetRegistryEvent>> listener) {
        batchListeners.add(listener);
        return () -> batchListeners.remove(listener);
    }

    // ── Internals ────────────────────────────────────────────────────────────────────────

    /** A {@code kind}'s {@code id}, or a binary's: ids are unique within a kind. */
    private static String key(@Nullable CgType kind, String id) {
        return (kind == null ? "binary" : kind.id()) + '|' + id;
    }

    private static String where(CgAssetEntry e) {
        if (e.file() == null) return "a builder (" + e.source() + ")";
        return e.inlineIn() != null ? "a child in " + e.file() : e.file().toString();
    }

    private void link(CgAssetEntry e, boolean add) {
        String from = key(e.kind(), e.id());
        for (CgAssetReferences.Reference r : e.references()) {
            String to = key(r.kind(), r.id());
            if (add) {
                referencers.computeIfAbsent(to, k -> ConcurrentHashMap.newKeySet()).add(from);
            } else {
                Set<String> s = referencers.get(to);
                if (s != null) s.remove(from);
            }
        }
    }

    private void fire(CgAssetRegistryEvent event) {
        broadcast(Collections.singletonList(event));
    }

    /** Unreal's broadcast order: the batch, then each event alone. */
    private void broadcast(List<CgAssetRegistryEvent> events) {
        if (events.isEmpty()) return;
        List<CgAssetRegistryEvent> batch = Collections.unmodifiableList(events);
        for (Consumer<List<CgAssetRegistryEvent>> l : batchListeners) l.accept(batch);
        for (CgAssetRegistryEvent e : events) {
            for (Consumer<CgAssetRegistryEvent> l : listeners) l.accept(e);
        }
    }

    private CgAssetRegistryCache cache() {
        return awaited(cacheLoad());
    }

    private static CgAssetRegistryCache awaited(CompletableFuture<CgAssetRegistryCache> load) {
        if (load.isDone()) return load.join();
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.MISC, CACHE_WAIT)) {
            return load.join();
        }
    }

    private CompletableFuture<CgAssetRegistryCache> cacheLoad() {
        if (cache == null) cache = CompletableFuture.completedFuture(CgAssetRegistryCache.load(null));
        return cache;
    }

    private void saveCache() {
        if (cacheFile == null) return;
        try {
            cache().save(cacheFile);
        } catch (IOException e) {
            LOGGER.warn("The asset registry's cache could not be written to {}: {}", cacheFile, e.toString());
        }
    }

    /** Whether {@code rel} is a binary: a file of a binary folder with that folder's extension. */
    private static boolean isBinary(String rel) {
        for (Map.Entry<String, List<String>> b : BINARIES.entrySet()) {
            if (!rel.startsWith(b.getKey())) continue;
            for (String ext : b.getValue()) if (rel.endsWith(ext)) return true;
        }
        return false;
    }

    /** The kind whose folder starts {@code rel}; the longest when two do. */
    @Nullable
    private static CgType kindOf(String rel) {
        CgType best = null;
        for (CgType kind : CgAssetKinds.all()) {
            if (rel.startsWith(kind.folder() + "/") && (best == null || kind.folder().length() > best.folder().length())) {
                best = kind;
            }
        }
        return best;
    }

    /**
     * A YAML file's entries, its own and each child it writes inline: redirect and references from the cache while its
     * file is unchanged, else read.
     */
    private static List<CgAssetEntry> gather(Listed f, CgAssetSource source, CgAssetRegistryCache records) {
        String key = f.file().toAbsolutePath().normalize().toString();   // one key a file, however its root was spelled
        CgAssetRegistryCache.Record r = records.find(key, f.modified(), f.kind());
        if (r == null) {
            r = read(f);
            if (r != null) {
                records.put(key, r);
            } else {
                // Uncached, so every scan names it until it is fixed.
                r = new CgAssetRegistryCache.Record(f.modified(), f.kind().id(), null, Collections.emptyList(),
                        Collections.emptyMap(), Collections.emptyList(), Collections.emptyList());
            }
        }
        CgAssetEntry own = new CgAssetEntry(f.id(), f.kind(), source, f.file(), r.redirect(), null, r.references(),
                f.modified(), r.searchable(), r.tags(), null);
        if (r.children().isEmpty()) return Collections.singletonList(own);
        List<CgAssetEntry> out = new ArrayList<>(1 + r.children().size());
        out.add(own);
        for (CgAssetRegistryCache.Child c : r.children()) {
            out.add(new CgAssetEntry(c.id(), f.kind(), source, f.file(), null, null, c.references(), f.modified(),
                    c.searchable(), c.tags(), f.id()));
        }
        return out;
    }

    /**
     * What {@code f} says of itself: a redirect, hard on where it points as Unreal's redirector is, or its references;
     * null, logged by file, when it does not parse.
     */
    private static CgAssetRegistryCache.Record read(Listed f) {
        String text;
        try {
            text = new String(Files.readAllBytes(f.file()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        try {
            Object tree = CgAssetYaml.read(text);
            if (tree instanceof Map) {
                Map<?, ?> file = (Map<?, ?>) tree;
                Object to = file.get(REDIRECT);
                if (to instanceof String) {
                    return new CgAssetRegistryCache.Record(f.modified(), f.kind().id(), (String) to, Collections.singletonList(
                            new CgAssetReferences.Reference(f.kind(), (String) to, CgValueType.Strength.HARD,
                                    CgPropertyPath.of(f.id()).key(REDIRECT))), Collections.emptyMap(), Collections.emptyList(),
                            Collections.emptyList());
                }
                // Its inline children, each as its own file would read, gathered with its own asset
                Map<String, Map<String, Object>> trees = CgAssetChildren.expand(f.id(), f.kind(), file);
                Map<String, Object> own = trees.get(f.id());
                List<CgAssetRegistryCache.Child> children = trees.size() == 1 ? Collections.emptyList() : new ArrayList<>();
                for (Map.Entry<String, Map<String, Object>> t : trees.entrySet()) {
                    if (t.getKey().equals(f.id())) continue;
                    children.add(new CgAssetRegistryCache.Child(t.getKey(),
                            Collections.unmodifiableList(CgAssetReferences.ofFile(t.getKey(), f.kind(), t.getValue())),
                            searchable(f.kind(), t.getValue()), tags(t.getKey(), f.kind(), t.getValue())));
                }
                return new CgAssetRegistryCache.Record(f.modified(), f.kind().id(), null,
                        Collections.unmodifiableList(CgAssetReferences.ofFile(f.id(), f.kind(), own)),
                        searchable(f.kind(), own), tags(f.id(), f.kind(), own), children);
            }
            // A cue is found by the tag read here, so one that never parses is never loaded to fail by name.
            LOGGER.error("{} {} ({}) is not a YAML map, so nothing finds it by what it declares",
                    f.kind().id(), f.id(), f.file());
        } catch (CgAssetException named) {
            // What the format refuses (a bad child, a bad tag) fails the scan, naming the file
            throw new CgAssetException(f.file() + ": " + named.getMessage());
        } catch (RuntimeException unreadable) {
            LOGGER.error("{} {} ({}) does not parse, so nothing finds it by what it declares: {}",
                    f.kind().id(), f.id(), f.file(), unreadable.getMessage());
        }
        return null;
    }

    /** {@code kind}'s {@code SEARCHABLE} properties as {@code file} writes them: Unreal's asset registry tags. */
    private static Map<String, String> searchable(CgType kind, Map<?, ?> file) {
        Map<String, String> out = null;
        for (CgProperty p : kind.properties()) {
            if (!p.has(CgPropertyFlag.SEARCHABLE)) continue;
            Object v = file.get(p.name());
            if (v instanceof String || v instanceof Number || v instanceof Boolean) {
                if (out == null) out = new LinkedHashMap<>();
                out.put(p.name(), String.valueOf(v));
            }
        }
        return out == null ? Collections.emptyMap() : Collections.unmodifiableMap(out);
    }

    /** The gameplay tags {@code tree}'s {@code DECLARES_TAG} properties hold: a tag, or a list of them. */
    private static List<String> tags(String id, CgType kind, Map<?, ?> tree) {
        List<String> out = null;
        for (CgProperty p : kind.properties()) {
            if (!p.has(CgPropertyFlag.DECLARES_TAG)) continue;
            Object v = tree.get(p.name());
            List<?> values = v instanceof List<?> l ? l : v == null ? Collections.emptyList() : Collections.singletonList(v);
            for (Object t : values) {
                if (!(t instanceof String)) throw new CgAssetException(id + ": " + p.name() + " holds " + t + ", not a gameplay tag");
                if (out == null) out = new ArrayList<>();
                out.add((String) t);
            }
        }
        return out == null ? Collections.emptyList() : Collections.unmodifiableList(out);
    }

    /**
     * Declares every tag {@code found} declares in {@code tags}, with its ancestors: before anything compiles, a cue's tag
     * and every reference to one resolve.
     *
     * @throws CgAssetException naming the asset, for a malformed tag or one outside the asset's namespace
     */
    private static void declareTags(List<CgAssetEntry> found, CgTagRegistry tags) {
        for (CgAssetEntry e : found) {
            for (String t : e.tags()) {
                if (!t.startsWith(e.namespace() + ":")) {
                    throw new CgAssetException(where(e) + ": " + e.id() + " declares the tag " + t + ", outside its namespace "
                            + e.namespace());
                }
                try {
                    tags.register(t);
                } catch (CgTagException bad) {
                    throw new CgAssetException(where(e) + ": " + e.id() + ": " + bad.getMessage());
                }
            }
        }
    }

    private static CgUnits readUnits(Path file) {
        try {
            Object tree = CgAssetYaml.read(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
            return CgUnits.of(tree instanceof Map<?, ?> m ? m.get("units") : null, CgUnits.HOST);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (IllegalArgumentException e) {
            throw new CgAssetException(file + ": " + e.getMessage());
        }
    }

    private static Map<String, String> readIndex(Path index) {
        try {
            Object tree = CgAssetYaml.read(new String(Files.readAllBytes(index), StandardCharsets.UTF_8));
            Map<String, String> out = new HashMap<>();
            if (tree instanceof Map) {
                for (Map.Entry<?, ?> e : ((Map<?, ?>) tree).entrySet()) {
                    if (e.getValue() instanceof String) out.put(String.valueOf(e.getKey()), (String) e.getValue());
                }
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
