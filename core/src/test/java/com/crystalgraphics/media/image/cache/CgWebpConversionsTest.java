package com.crystalgraphics.media.image.cache;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.media.image.codec.CgImageFormat;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

/** A GIF is converted once, kept under its hash, and converted again if what was kept does not read. */
public class CgWebpConversionsTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private static final CgDecodeRequest REQUEST = CgDecodeRequest.of("bounce.gif");

    @Test
    public void convertedOnceThenReadBack() throws Exception {
        byte[] gif = fixture();
        Path cache = folder.newFolder("webp").toPath();

        byte[] webp = CgWebpConversions.of(gif, REQUEST, cache);

        assertEquals(CgImageFormat.WEBP, CgImageCodecs.info(webp, REQUEST).format());
        assertEquals(30, CgImageCodecs.info(webp, REQUEST).frames());
        File[] kept = cache.toFile().listFiles();
        assertEquals(1, kept.length);
        // What is kept is what is given: stamp it and see the stamp come back
        byte[] stamped = CgWebpConversions.of(fixtureOf("png-c0-d2.png"), CgDecodeRequest.of("png"), null);
        Files.write(kept[0].toPath(), stamped);
        assertArrayEquals(stamped, CgWebpConversions.of(gif, REQUEST, cache));
    }

    @Test
    public void whatDoesNotReadBackIsConvertedAgain() throws Exception {
        byte[] gif = fixture();
        Path cache = folder.newFolder("webp").toPath();
        byte[] webp = CgWebpConversions.of(gif, REQUEST, cache);
        File kept = cache.toFile().listFiles()[0];
        Files.write(kept.toPath(), new byte[]{1, 2, 3});

        assertArrayEquals(webp, CgWebpConversions.of(gif, REQUEST, cache));
        assertArrayEquals(webp, Files.readAllBytes(kept.toPath()));
    }

    private static byte[] fixture() throws IOException {
        return fixtureOf("emoji-bounce.gif");
    }

    private static byte[] fixtureOf(String name) throws IOException {
        try (InputStream in = CgWebpConversionsTest.class.getResourceAsStream("/images/" + name)) {
            return in.readAllBytes();
        }
    }
}
