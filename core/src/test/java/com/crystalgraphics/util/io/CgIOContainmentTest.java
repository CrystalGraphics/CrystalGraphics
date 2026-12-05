package com.crystalgraphics.util.io;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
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
