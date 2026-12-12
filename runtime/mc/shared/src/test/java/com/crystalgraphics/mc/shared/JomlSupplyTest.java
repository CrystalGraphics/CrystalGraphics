package com.crystalgraphics.mc.shared;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class JomlSupplyTest {

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    private static String sha1(byte[] bytes) throws Exception {
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-1").digest(bytes)) hex.append(String.format("%02x", b & 0xFF));
        return hex.toString();
    }

    private File jarWith(String entry) throws IOException {
        File jar = temp.newFile();
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar.toPath()))) {
            out.putNextEntry(new JarEntry(entry));
            out.write(1);
            out.closeEntry();
        }
        return jar;
    }

    @Test
    public void theJarIsFetchedOnceAndKeptUnderItsPin() throws Exception {
        File source = jarWith("marker.txt");
        byte[] bytes = Files.readAllBytes(source.toPath());
        JomlSupply.Pin pin = new JomlSupply.Pin(Collections.singletonList(source.toURI().toString()), sha1(bytes));
        File directory = temp.newFolder();

        File fetched = JomlSupply.fetch(pin, directory);
        assertArrayEquals(bytes, Files.readAllBytes(fetched.toPath()));

        // a launch after the first reads the cache: the source can be gone
        assertTrue(source.delete());
        assertTrue(JomlSupply.fetch(pin, directory).equals(fetched));
    }

    @Test
    public void bytesThatAreNotTheOnesPinnedAreRefusedAndNotKept() throws Exception {
        File source = jarWith("marker.txt");
        JomlSupply.Pin pin = new JomlSupply.Pin(Collections.singletonList(source.toURI().toString()), sha1(new byte[]{9}));
        File directory = temp.newFolder();
        try {
            JomlSupply.fetch(pin, directory);
            fail("a wrong digest was accepted");
        } catch (IOException expected) {
            // refused
        }
        assertFalse(new File(new File(directory, pin.sha1.substring(0, 12)), source.getName()).exists());
    }

    /** What LaunchWrapper's {@code LaunchClassLoader} has: a public {@code addURL}. */
    private static final class Growable extends URLClassLoader {
        Growable() {
            super(new URL[0], null);
        }

        @Override
        public void addURL(URL url) {
            super.addURL(url);
        }
    }

    @Test
    public void aJarIsPutOnTheClasspathOfALoaderThatTakesURLs() throws Exception {
        Growable loader = new Growable();
        assertTrue(JomlSupply.canAdd(loader));
        assertFalse(JomlSupply.canAdd(new ClassLoader() { }));

        JomlSupply.add(loader, jarWith("marker.txt"));
        assertNotNull(loader.getResource("marker.txt"));
    }

    @Test
    public void thePinIsReadFromTheEnginesOwnLocationsFile() throws Exception {
        File locations = new File("../../../core/src/main/resources/assets/crystalgraphics/download/locations.json");
        assertTrue(locations.getAbsolutePath(), locations.isFile());
        ClassLoader jar = new ClassLoader(null) {
            @Override
            public java.io.InputStream getResourceAsStream(String name) {
                try {
                    return name.equals("assets/crystalgraphics/download/locations.json") ? Files.newInputStream(locations.toPath()) : null;
                } catch (IOException e) {
                    return null;
                }
            }
        };

        JomlSupply.Pin pin = JomlSupply.pin(jar);
        assertTrue(pin.urls.get(0).endsWith("/joml-1.10.5.jar"));
        assertTrue(pin.sha1.matches("[0-9a-f]{40}"));
    }

    @Test
    public void jomlIsFoundByItsClassFileAndAMissIsNotRemembered() throws Exception {
        Growable loader = new Growable();
        assertFalse(JomlSupply.loaded(loader));

        // the jar goes on after the probe, and the class is there: nothing was cached against it
        JomlSupply.add(loader, jarWith("org/joml/Matrix4f.class"));
        assertTrue(JomlSupply.loaded(loader));
    }
}
