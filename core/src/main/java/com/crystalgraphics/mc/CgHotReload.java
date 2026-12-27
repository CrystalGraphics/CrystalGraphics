package com.crystalgraphics.mc;

import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;
import com.crystalgraphics.util.io.CgDirectoryWatcher;
import com.crystalgraphics.util.io.CgIO;
import com.crystalgraphics.variable.CgVar;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Hot reload: watches each resource override root's {@code assets/}, and every mounted editor project
 * ({@link CgIO#isProject}), and hands every file edited there to {@link CgAssetReloader#changed}, so the next frame draws
 * with it. On in every dev run with nothing to set up: the override roots default to the run's own source resource folders
 * ({@link CgIO#overrideRoots}). A production client has none, but a project's files are watched there too.
 *
 * <pre>{@code
 * ./gradlew runClient      # any consumer's dev run, unchanged
 * # edit src/main/resources/assets/mymod/shaders/glow.shader, save: the next frame draws with it
 * }</pre>
 *
 * <ul>
 *   <li>A file counts once its writes have been quiet for {@link #QUIET_MILLIS}: a save is several events.</li>
 *   <li>A shader or kernel that no longer compiles keeps drawing with its last good program; the log names the file
 *       and the error. Fix it and save again.</li>
 *   <li>While it is on, the shader preprocessor caches includes again (each edited one is evicted), so a compile
 *       does not re-read every library from disk: from launch, its watchers opening on a worker.</li>
 *   <li>Lost events (the platform's queue overflowed) reload everything, as F3+T does.</li>
 *   <li>{@code -Dcrystalgraphics.hotReload=false} keeps the override roots without watching them;
 *       {@code -Dcrystalgraphics.resourceOverrideDirs=<dirs>} adds folders the run does not load from;
 *       {@code -Dcrystalgraphics.hotReload.unwatched=<dirs>} reads those roots without watching them.</li>
 * </ul>
 */
public final class CgHotReload {

    private static final Logger LOGGER = LogManager.getLogger("CrystalGraphics");

    private static final boolean ENABLED = CgVar.bool("crystalgraphics.hotReload", true, CgVar.DEV | CgVar.RESTART,
            "Watch each resource override root's assets/ and reload what an edited file reaches at the next frame.").get();
    private static final CgVar.Text UNWATCHED = CgVar.text("crystalgraphics.hotReload.unwatched", "",
            CgVar.DEV | CgVar.RESTART, "Override roots read but not watched, separated by the platform's path separator:"
                    + " a tree of thousands of folders takes seconds to watch. Ctrl+R or F3+T still reloads them.");

    /** How long a file's events must be quiet before it is read. */
    public static final long QUIET_MILLIS = 120;

    private static final List<Root> ROOTS = new ArrayList<>();
    private static boolean started;
    private static volatile boolean watching;
    private static boolean overflowed;

    private CgHotReload() {}

    /** Whether a watcher is open on at least one override root. */
    public static boolean watching() {
        return watching;
    }

    /**
     * Whether edits reach the engine through the watch, from launch: what lets the shader preprocessor cache includes
     * while its watchers are still opening, since an edit before they open goes unseen either way.
     */
    public static boolean watches() {
        return ENABLED;
    }

    /**
     * Polls the watchers and applies every queued change. Render thread, once a frame:
     * {@code CgGraphicsLifecycle.tickFrame}. With nothing edited it allocates nothing and makes no system call: a poll
     * reads the queue the JDK's own watch thread fills.
     */
    public static void tick() {
        if (!started) start();   // once per process: the watchers live until it exits
        for (int i = 0; i < ROOTS.size(); i++) ROOTS.get(i).watcher.poll(ROOTS.get(i));
        if (ENABLED) PROJECTS.poll(System.nanoTime());
        if (overflowed) {
            overflowed = false;
            LOGGER.warn("[hot reload] the watcher dropped events: reloading every asset");
            CgAssetReloader.reload();
        }
        CgAssetReloader.applyChanges();
    }

    private static final CgProjectWatch PROJECTS = new CgProjectWatch((folder, report, then) ->
            CgJob.lane(CgJobLane.BACKGROUND).named("project watch").run(() -> {
                try {
                    CgDirectoryWatcher watcher = CgDirectoryWatcher.open(folder, QUIET_MILLIS, report);
                    LOGGER.info("[hot reload] watching {} ({} directories)", folder, watcher.watchedDirectories());
                    return Optional.of(watcher);
                } catch (IOException | RuntimeException e) {
                    LOGGER.warn("[hot reload] cannot watch {}: {}", folder, e.toString());
                    return Optional.<CgDirectoryWatcher>empty();
                }
            }).then(watcher -> then.accept(watcher.orElse(null))), CgAssetReloader::changed, () -> overflowed = true);

    /**
     * A file of a mounted editor project was just saved, so what uses it is refreshed at the next frame instead of
     * once the watch has waited {@link #QUIET_MILLIS}. For whoever wrote it. Any thread.
     *
     * <pre>{@code
     * Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
     * CgHotReload.saved("@orrery:ui/styles/orrery.css");
     * }</pre>
     *
     * <ul>
     *   <li>Only once the file is whole: it is read as it is then.</li>
     *   <li>The watch does not report the same save again. Without this call it finds it by itself.</li>
     * </ul>
     */
    public static void saved(String id) {
        if (ENABLED && CgIO.isProject(id)) PROJECTS.saved(id);
    }

    /** Opens the watchers on a worker: walking the roots' trees to register them holds a frame 100 ms and more. */
    private static void start() {
        started = true;
        if (!ENABLED) return;
        CgJob.lane(CgJobLane.BACKGROUND).named("hot reload watch").run(CgHotReload::open).then(roots -> {
            ROOTS.addAll(roots);
            watching = !ROOTS.isEmpty();
        });
    }

    private static List<Root> open() {
        List<Root> roots = new ArrayList<>();
        List<Path> unwatched = new ArrayList<>();
        for (String dir : UNWATCHED.get().split(File.pathSeparator)) {
            if (!dir.trim().isEmpty()) unwatched.add(new File(dir.trim()).getAbsoluteFile().toPath().normalize());
        }
        for (File root : CgIO.overrideRoots()) {
            File assets = new File(root, "assets");
            if (!assets.isDirectory()) continue;
            if (unwatched.contains(root.getAbsoluteFile().toPath().normalize())) {
                LOGGER.info("[hot reload] not watching {} (crystalgraphics.hotReload.unwatched)", assets);
                continue;
            }
            try {
                CgDirectoryWatcher watcher = CgDirectoryWatcher.open(assets.toPath(), QUIET_MILLIS);
                roots.add(new Root(watcher));
                LOGGER.info("[hot reload] watching {} ({} directories)", assets, watcher.watchedDirectories());
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("[hot reload] cannot watch {}: {}", assets, e.toString());
            }
        }
        return roots;
    }

    /** One watched {@code assets/} directory. */
    private static final class Root implements CgDirectoryWatcher.Listener {
        final CgDirectoryWatcher watcher;

        Root(CgDirectoryWatcher watcher) {
            this.watcher = watcher;
        }

        @Override
        public void changed(Path file) {
            Path relative = watcher.root().relativize(file.toAbsolutePath().normalize());
            if (relative.getNameCount() < 2) return;   // directly in assets/: no namespace
            StringBuilder path = new StringBuilder("assets");
            for (int i = 0; i < relative.getNameCount(); i++) path.append('/').append(relative.getName(i));
            CgAssetReloader.changed(path.toString());
        }

        @Override
        public void overflowed() {
            overflowed = true;
        }
    }
}
