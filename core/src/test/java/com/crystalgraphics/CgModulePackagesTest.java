package com.crystalgraphics;

import com.crystalgraphics.freetype.FreeTypeLibrary;
import com.crystalgraphics.media.CgMedia;
import com.crystalgraphics.media.ffmpeg.Ffmpeg;
import com.crystalgraphics.natives.NativeLibrary;
import com.crystalgraphics.platform.CgPlatform;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;

/*
 * No two of our libraries hold classes in one package: loaded as Java modules, as a Forge or NeoForge 1.17+ dev run
 * loads them, all but one of the two lose theirs.
 */
public class CgModulePackagesTest {

    /* A class of each library a dev run loads apart */
    private static final Class<?>[] LIBRARIES = {
            CgMedia.class, CgPlatform.class, Ffmpeg.class, NativeLibrary.class, FreeTypeLibrary.class,
    };

    @Test
    public void noPackageIsSplitBetweenLibraries() throws IOException, URISyntaxException {
        Map<String, String> owners = new TreeMap<>();
        List<String> split = new ArrayList<>();
        for (Class<?> library : LIBRARIES) {
            Path at = Paths.get(library.getProtectionDomain().getCodeSource().getLocation().toURI());
            String name = library.getSimpleName();
            for (String packaged : packages(at)) {
                String other = owners.putIfAbsent(packaged, name);
                if (other != null && !other.equals(name)) split.add(packaged + " is in " + other + "'s and " + name + "'s");
            }
        }
        assertEquals("[]", split.toString());
    }

    private static List<String> packages(Path at) throws IOException {
        List<String> classes = new ArrayList<>();
        if (Files.isDirectory(at)) {
            try (Stream<Path> files = Files.walk(at)) {
                files.forEach(file -> classes.add(at.relativize(file).toString().replace(File.separatorChar, '/')));
            }
        } else {
            try (JarFile jar = new JarFile(at.toFile())) {
                jar.stream().forEach(entry -> classes.add(entry.getName()));
            }
        }
        List<String> packages = new ArrayList<>();
        for (String file : classes) {
            if (file.endsWith(".class") && file.startsWith("com/")) packages.add(file.substring(0, file.lastIndexOf('/')));
        }
        return packages;
    }
}
