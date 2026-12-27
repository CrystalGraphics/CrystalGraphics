package com.crystalgraphics.mc;

import com.crystalgraphics.util.io.CgDirectoryWatcher;
import com.crystalgraphics.util.io.CgIO;

import javax.annotation.Nullable;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Watches the folder of every mounted editor project ({@link CgIO#isProject}) and says which files were saved, as
 * {@code @project:path}. {@link CgHotReload} polls it; it follows {@link CgIO#mounts()} by itself.
 *
 * <ul>
 *   <li>A folder that isn't there yet is looked for once a second, and its files are reported when it is.</li>
 *   <li>A name mounted from another folder than before, as another world's project is, reports everything in the new one:
 *       what was loaded from the old one is out of date.</li>
 *   <li>Only the thread that polls it touches it, but for {@link Opener}'s worker.</li>
 * </ul>
 */
final class CgProjectWatch {

    /** Opens a watcher away from the frame, as it walks a whole tree, and hands it back on the polling thread. */
    interface Opener {
        /** {@code then} with the watcher, or with null where the folder can't be watched. */
        void open(Path folder, boolean report, Consumer<CgDirectoryWatcher> then);
    }

    private static final long LOOK_NANOS = 1_000_000_000L;

    private static final class Project implements CgDirectoryWatcher.Listener {
        final String namespace;
        final Path folder;
        final Consumer<String> saved;
        final Runnable overflowed;
        /** Whether what is already there is news. */
        boolean report;
        boolean opening, closed;
        @Nullable
        CgDirectoryWatcher watcher;

        Project(String namespace, Path folder, Consumer<String> saved, Runnable overflowed) {
            this.namespace = namespace;
            this.folder = folder;
            this.saved = saved;
            this.overflowed = overflowed;
        }

        @Override
        public void changed(Path file) {
            saved.accept(namespace + ":" + watcher.root().relativize(file).toString().replace(File.separatorChar, '/'));
        }

        @Override
        public void overflowed() {
            overflowed.run();
        }
    }

    private final Opener opener;
    private final Consumer<String> saved;
    private final Runnable overflowed;
    private final List<Project> projects = new ArrayList<>();
    /** The folder each name last had, kept once it is unmounted. */
    private final Map<String, Path> last = new HashMap<>();
    private int revision = -1;
    private long nextLook;

    CgProjectWatch(Opener opener, Consumer<String> saved, Runnable overflowed) {
        this.opener = opener;
        this.saved = saved;
        this.overflowed = overflowed;
    }

    /** Reports every file saved since. With nothing mounted or saved, it allocates nothing and makes no system call. */
    void poll(long nanos) {
        int now = CgIO.mountRevision();
        if (now != revision) {
            revision = now;
            follow(CgIO.mounts());
            nextLook = nanos;
        }
        boolean look = nanos - nextLook >= 0;
        for (int i = 0; i < projects.size(); i++) {
            Project project = projects.get(i);
            if (project.watcher != null) {
                project.watcher.poll(project);
                if (project.watcher.watchedDirectories() > 0) continue;
                // The folder itself was deleted, and may be made again
                project.watcher.close();
                project.watcher = null;
                project.report = true;
            }
            if (look && !project.opening) open(project);
        }
        if (look) nextLook = nanos + LOOK_NANOS;
    }

    private void open(Project project) {
        if (!Files.isDirectory(project.folder)) {
            project.report = true;
            return;
        }
        project.opening = true;
        opener.open(project.folder, project.report, watcher -> {
            project.opening = false;
            if (watcher != null && project.closed) watcher.close();
            else project.watcher = watcher;
        });
    }

    private void follow(Map<String, Path> mounts) {
        for (int i = projects.size() - 1; i >= 0; i--) {
            Project project = projects.get(i);
            if (project.folder.equals(mounts.get(project.namespace))) continue;
            projects.remove(i);
            project.closed = true;
            if (project.watcher != null) project.watcher.close();
        }
        mounts.forEach((namespace, folder) -> {
            if (!CgIO.isProject(namespace)) return;
            for (Project each : projects) if (each.namespace.equals(namespace)) return;
            Project project = new Project(namespace, folder, saved, overflowed);
            Path before = last.put(namespace, folder);
            project.report = before != null && !before.equals(folder);
            projects.add(project);
        });
    }
}
