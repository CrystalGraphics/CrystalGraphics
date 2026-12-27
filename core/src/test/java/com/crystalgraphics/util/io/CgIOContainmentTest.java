package com.crystalgraphics.util.io;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/** A namespaced path stays inside its namespace: a mounted folder gives only what it holds. */
public class CgIOContainmentTest {

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    private Path secret;

    @Before
    public void mount() throws IOException {
        Path folder = temp.newFolder("mounted").toPath();
        Files.createDirectories(folder.resolve("ui"));
        Files.write(folder.resolve("ok.txt"), "ok".getBytes(StandardCharsets.UTF_8));
        secret = temp.getRoot().toPath().resolve("secret.txt");
        Files.write(secret, "secret".getBytes(StandardCharsets.UTF_8));
        CgIO.mount("cgiotest", folder);
    }

    @After
    public void unmount() {
        CgIO.unmount("cgiotest");
        CgIO.unmount("@cgiotest");
        CgIO.unmount("@crystalgraphics");
    }

    /** A project's name is its folder's alone: a file the engine has under the same name is not the project's. */
    @Test
    public void nothingButItsFolderAnswersForAProject() throws IOException {
        String engine = "shaders/lib/math.glsl";
        assertNotNull(CgIO.loadSource("crystalgraphics:" + engine));
        assertNull("not mounted", CgIO.loadSource("@crystalgraphics:" + engine));
        assertEquals(List.of(), CgIO.list("@crystalgraphics", "shaders", ".glsl"));

        Path project = temp.newFolder("project").toPath();
        Files.createDirectories(project.resolve("ui/styles"));
        Files.write(project.resolve("ui/styles/a.css"), "a".getBytes(StandardCharsets.UTF_8));
        CgIO.mount("@crystalgraphics", project);
        assertNull("mounted, and without it", CgIO.loadSource("@crystalgraphics:" + engine));
        assertEquals("a", CgIO.loadSource("@crystalgraphics:ui/styles/a.css"));
        assertEquals(List.of("@crystalgraphics:ui/styles/a.css"), CgIO.list("@crystalgraphics", "ui", ".css"));
        assertNull("the mod's own is untouched", CgIO.loadSource("crystalgraphics:ui/styles/a.css"));
        assertNull(CgIO.loadSource("@crystalgraphics:../secret.txt"));
    }

    @Test
    public void whatIsInsideIsRead() {
        assertEquals("ok", CgIO.loadSource("cgiotest:ok.txt"));
        assertEquals("ok", CgIO.loadSource("cgiotest:ui/../ok.txt"));
    }

    @Test
    public void nothingOutsideIsRead() {
        String absolute = secret.toAbsolutePath().toString().replace(File.separatorChar, '/');
        for (String path : new String[] {"cgiotest:../secret.txt", "cgiotest:ui/../../secret.txt",
                "cgiotest:..\\secret.txt", "cgiotest:" + absolute, "cgiotest:/" + absolute,
                "assets/cgiotest/../secret.txt"}) {
            assertNull(path, CgIO.loadSource(path));
        }
    }
}
