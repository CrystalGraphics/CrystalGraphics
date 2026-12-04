package com.crystalgraphics.api.emoji;

import com.crystalgraphics.asset.kind.CgLookKinds;
import com.crystalgraphics.asset.load.CgAssetCompiler;
import com.crystalgraphics.asset.load.CgAssetRef;
import com.crystalgraphics.asset.load.CgAssetState;
import com.crystalgraphics.asset.load.CgLoadPriority;
import com.crystalgraphics.asset.load.CgVfxAssets;
import com.crystalgraphics.asset.registry.CgAssetEntry;
import com.crystalgraphics.asset.registry.CgAssetRegistry;
import com.crystalgraphics.platform.service.CgGameDirectory;
import com.crystalgraphics.util.io.CgDirectoryWatcher;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/**
 * The emoji packs of the process's assets, one a namespace: the {@code emoji_pack} assets that have loaded.
 *
 * <pre>{@code
 * for (CgEmojiPack pack : CgEmojiPacks.all()) ...                 // mods' and the player's, loaded ones
 * CgEmoji kek = CgEmojiPacks.find("pakacord", "kek");             // null where none, or not loaded yet
 *
 * CgEmojiPacks.mount(Paths.get("run/test-packs/pakacord.zip"));   // a folder or zip of your own, namespace from its name
 * }</pre>
 *
 * <p>A mod registers nothing: its {@code assets/<namespace>/ui/emoji/} is mounted and loaded with its other assets. A
 * player's packs, each a zip or folder in {@code <game>/crystalgraphics/emoji/}, are mounted as the client loads, and
 * follow what the player drops in, changes or removes there.</p>
 *
 * <ul>
 *   <li>A pack under a namespace that already has one is refused.</li>
 *   <li>A resource pack's emoji are not found.</li>
 *   <li>What is drawn from the packs is keyed on {@link #generation}: it rises with every change.</li>
 * </ul>
 */
public final class CgEmojiPacks {

    private static final Logger LOGGER = LogManager.getLogger("CrystalGraphics");

    /** The id's path of a namespace's pack: {@code <namespace>:pack}, its file {@code ui/emoji/pack.yaml}. */
    public static final String PACK = "pack";

    /** What {@code CgVfxAssets.saved} takes as "this pack's files changed". */
    private static final String CHANGED = "ui/emoji/";

    static {
        CgAssetCompiler.register(CgLookKinds.EMOJI_PACK, new CgEmojiPackCompiler());
    }

    /** The packs as last looked: what they were read from, and what each held. */
    private record State(CgVfxAssets assets, int entries, int churned, List<CgAssetRef<CgEmojiPack>> refs, CgEmojiPack[] loaded,
                         List<CgEmojiPack> all, int generation) {

        boolean current(CgVfxAssets now) {
            if (now != assets || churn != churned || now.registry().size() != entries) return false;
            for (int i = 0; i < loaded.length; i++) {
                if (refs.get(i).loaded() != loaded[i]) return false;
            }
            return true;
        }
    }

    private static volatile State state;
    /** Packs mounted or taken away by this class, which a registry of the same size would not show. */
    private static volatile int churn;

    private CgEmojiPacks() {
    }

    /** Sets the kind's compiler, which must be done before a pack loads. The asset mount calls it. */
    public static void install() {
        // The static block
    }

    /** The player's packs' folder, whether or not it exists. */
    public static Path playerFolder() {
        return CgGameDirectory.game().resolve("crystalgraphics").resolve("emoji");
    }

    /** Every loaded pack, in namespace order. Unmodifiable, and a new list after a change. */
    public static List<CgEmojiPack> all() {
        return state().all;
    }

    /** The loaded pack of {@code namespace}, or null. */
    @Nullable
    public static CgEmojiPack pack(String namespace) {
        List<CgEmojiPack> all = all();
        for (int i = 0, n = all.size(); i < n; i++) {
            if (all.get(i).namespace().equals(namespace)) return all.get(i);
        }
        return null;
    }

    /** The emoji {@code <:name:namespace>} names, or null. */
    @Nullable
    public static CgEmoji find(String namespace, String name) {
        CgEmojiPack pack = pack(namespace);
        return pack == null ? null : pack.find(name);
    }

    /** Rises with every change to what is loaded. */
    public static int generation() {
        return state().generation;
    }

    /**
     * Mounts a folder or zip of a pack's files as a player's is, under the namespace its name gives, and asks for it to
     * load. The asset loop's thread.
     *
     * @return its ref, or null where its name makes no namespace
     * @throws com.crystalgraphics.asset.tree.CgAssetException where the namespace has a pack
     */
    @Nullable
    public static CgAssetRef<CgEmojiPack> mount(Path folderOrZip) {
        install();
        Path name = folderOrZip.getFileName();
        String namespace = name == null ? null : CgEmojiPack.namespaceFor(name.toString());
        if (namespace == null) return null;
        CgVfxAssets assets = CgVfxAssets.instance();
        assets.registry().addPlayerPack(namespace, folderOrZip);
        churn++;
        CgAssetRef<CgEmojiPack> ref = assets.declare(CgLookKinds.EMOJI_PACK, namespace + ":" + PACK);
        // One taken away and put back is still compiled from what it was: read it again
        if (ref.state() == CgAssetState.REGISTERED) assets.load(Collections.singletonList(ref), CgLoadPriority.PREFETCH);
        else assets.saved(namespace + ":" + CHANGED);
        return ref;
    }

    /** The player's folder, watched from {@link #mountPlayerPacks}. Asset loop's thread, as everything below. */
    private static CgDirectoryWatcher watcher;
    /** What is mounted from it, by file, and its namespace. */
    private static final Map<Path, String> PLAYER = new LinkedHashMap<>();
    private static long checked;

    private static final CgDirectoryWatcher.Listener CHANGES = new CgDirectoryWatcher.Listener() {
        @Override
        public void changed(Path file) {
            Path relative = watcher.root().relativize(file.toAbsolutePath());
            changedPack(watcher.root().resolve(relative.getName(0)));
        }

        @Override
        public void overflowed() {
            scan();
        }
    };

    /**
     * Mounts every zip and folder in {@link #playerFolder}, making it where it does not exist, and watches it: what is
     * then dropped in, changed or removed follows at a later {@link #pollPlayerFolder}. One that will not mount is
     * logged and left out. The asset loop's thread.
     */
    public static void mountPlayerPacks() {
        Path folder = playerFolder().toAbsolutePath();
        try {
            Files.createDirectories(folder);
            watcher = CgDirectoryWatcher.open(folder, 250);
        } catch (IOException e) {
            LOGGER.warn("[crystalgraphics] emoji: cannot watch {}: {}", folder, e.toString());
        }
        scan();
    }

    /** What {@link #mountPlayerPacks} watches, taken in: once a frame, on the asset loop's thread. */
    public static void pollPlayerFolder() {
        if (watcher == null) return;
        watcher.poll(CHANGES);
        // The watcher says nothing of a deletion
        long now = System.nanoTime();
        if (now - checked < 1_000_000_000L || PLAYER.isEmpty()) return;
        checked = now;
        for (Iterator<Map.Entry<Path, String>> it = PLAYER.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Path, String> e = it.next();
            if (Files.exists(e.getKey())) continue;
            CgVfxAssets.instance().registry().remove(CgLookKinds.EMOJI_PACK, e.getValue() + ":" + PACK);
            churn++;
            LOGGER.info("[crystalgraphics] emoji: {} removed", e.getValue());
            it.remove();
        }
    }

    private static void scan() {
        Path folder = playerFolder().toAbsolutePath();
        if (!Files.isDirectory(folder)) return;
        TreeSet<Path> files = new TreeSet<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
            for (Path entry : entries) files.add(entry);
        } catch (IOException e) {
            LOGGER.warn("[crystalgraphics] emoji: cannot list {}: {}", folder, e.toString());
        }
        for (Path file : files) changedPack(file);
    }

    /** {@code pack}, directly in the player's folder, was made or written. */
    private static void changedPack(Path pack) {
        if (!Files.isDirectory(pack) && !pack.toString().toLowerCase(Locale.ROOT).endsWith(".zip")) return;
        String mounted = PLAYER.get(pack);
        if (mounted != null) {
            CgVfxAssets.instance().saved(mounted + ":" + CHANGED);
            return;
        }
        try {
            CgAssetRef<CgEmojiPack> ref = mount(pack);
            if (ref == null) LOGGER.warn("[crystalgraphics] emoji: {} left out: its name makes no namespace", pack);
            else PLAYER.put(pack, ref.id().substring(0, ref.id().indexOf(':')));
        } catch (RuntimeException e) {
            LOGGER.warn("[crystalgraphics] emoji: {} left out: {}", pack, e.getMessage());
        }
    }

    private static State state() {
        CgVfxAssets assets = CgVfxAssets.instance();
        State s = state;
        return s != null && s.current(assets) ? s : look(assets);
    }

    private static synchronized State look(CgVfxAssets assets) {
        State was = state;
        if (was != null && was.current(assets)) return was;
        CgAssetRegistry registry = assets.registry();
        int entries = registry.size(), churned = churn;
        List<CgAssetRef<CgEmojiPack>> refs = new ArrayList<>();
        for (CgAssetEntry e : registry.entries(CgLookKinds.EMOJI_PACK)) {
            if (e.id().endsWith(":" + PACK)) refs.add(assets.declare(CgLookKinds.EMOJI_PACK, e.id()));
        }
        CgEmojiPack[] loaded = new CgEmojiPack[refs.size()];
        List<CgEmojiPack> all = new ArrayList<>(refs.size());
        for (int i = 0; i < loaded.length; i++) {
            loaded[i] = refs.get(i).loaded();
            if (loaded[i] != null) all.add(loaded[i]);
        }
        // A look that found the same packs is not a change
        int generation = was == null ? 1 : all.equals(was.all) ? was.generation : was.generation + 1;
        List<CgEmojiPack> list = was != null && generation == was.generation ? was.all : Collections.unmodifiableList(all);
        return state = new State(assets, entries, churned, refs, loaded, list, generation);
    }
}
