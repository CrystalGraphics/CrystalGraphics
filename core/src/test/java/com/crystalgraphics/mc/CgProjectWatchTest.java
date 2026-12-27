package com.crystalgraphics.mc;

import com.crystalgraphics.util.io.CgDirectoryWatcher;
import com.crystalgraphics.util.io.CgIO;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** A project's saves are reported under its name, from when it is mounted until it is not. */
public class CgProjectWatchTest {

    private static final String PROJECT = "@watched";

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    private final Set<String> saved = new LinkedHashSet<>();
    private final CgProjectWatch watch = new CgProjectWatch((folder, report, then) -> {
        try {
            then.accept(CgDirectoryWatcher.open(folder, 0, report));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }, saved::add, () -> { });

    /** Moves on by itself, so nothing waits a second to be looked for. */
    private long clock;

    @After
    public void unmount() {
        CgIO.unmount(PROJECT);
        CgIO.unmount("watchedkit");
    }

    @Test
    public void aSaveIsReportedByItsName() throws Exception {
        Path folder = temp.newFolder("a").toPath();
        write(folder.resolve("ui/styles/orrery.css"), "a");
        CgIO.mount(PROJECT, folder);
        CgIO.mount("watchedkit", temp.newFolder("kit").toPath());
        poll();
        assertEquals("what was there is not news", Set.of(), saved);

        write(folder.resolve("ui/styles/orrery.css"), "b");
        assertTrue(pollFor("@watched:ui/styles/orrery.css"));
        write(temp.getRoot().toPath().resolve("kit/other.css"), "x");
        write(folder.resolve("ui/new/picture.svg"), "c");
        assertTrue("in a folder made since", pollFor("@watched:ui/new/picture.svg"));
        assertTrue("only a project is watched: " + saved, saved.stream().allMatch(id -> id.startsWith("@watched:")));

        CgIO.unmount(PROJECT);
        poll();
        saved.clear();
        write(folder.resolve("ui/styles/orrery.css"), "d");
        for (int i = 0; i < 10; i++) {
            poll();
            Thread.sleep(20);
        }
        assertEquals("no longer mounted", Set.of(), saved);
    }

    /** One the editor announces is heard at once, and the watcher adds nothing until something else saves it. */
    @Test
    public void anAnnouncedSaveIsReportedOnce() throws Exception {
        Path folder = temp.newFolder("announced").toPath(), file = folder.resolve("a.css");
        write(file, "a");
        CgIO.mount(PROJECT, folder);
        poll();
        write(file, "b");
        watch.saved("@watched:a.css");
        assertEquals(Set.of("@watched:a.css"), saved);
        saved.clear();
        for (int i = 0; i < 10; i++) {
            poll();
            Thread.sleep(20);
        }
        assertEquals("the same save", Set.of(), saved);
        write(file, "c");
        assertTrue(pollFor("@watched:a.css"));
    }

    @Test
    public void aFolderMadeLaterIsFound() throws Exception {
        Path folder = temp.getRoot().toPath().resolve("later/src/main/resources");
        CgIO.mount(PROJECT, folder);
        poll();
        write(folder.resolve("a.json"), "{}");
        assertTrue(pollFor("@watched:a.json"));

        saved.clear();
        Files.delete(folder.resolve("a.json"));
        Files.delete(folder);
        for (int i = 0; i < 5; i++) {
            poll();
            Thread.sleep(20);
        }
        write(folder.resolve("b.json"), "{}");
        assertTrue("deleted and made again", pollFor("@watched:b.json"));
    }

    /** Another world's project of the same name. */
    @Test
    public void anotherFolderUnderTheNameIsAllNews() throws Exception {
        Path one = temp.newFolder("one").toPath(), two = temp.newFolder("two").toPath();
        write(one.resolve("a.css"), "a");
        write(two.resolve("a.css"), "b");
        CgIO.mount(PROJECT, one);
        poll();
        CgIO.unmount(PROJECT);
        poll();
        CgIO.mount(PROJECT, one);
        poll();
        poll();
        assertEquals("the same one again", Set.of(), saved);
        CgIO.mount(PROJECT, two);
        assertTrue(pollFor("@watched:a.css"));
    }

    private void poll() {
        watch.poll(clock += 2_000_000_000L);
    }

    private boolean pollFor(String id) throws InterruptedException {
        long until = System.nanoTime() + 5_000_000_000L;
        while (!saved.contains(id) && System.nanoTime() < until) {
            poll();
            Thread.sleep(20);
        }
        return saved.contains(id);
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
    }
}
