package com.crystalgraphics.media;

import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class CgMediaTypesTest {

    @Test
    public void tellsContainersApart() throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/media/flash-beep.mp4")) {
            assertEquals("mp4", CgMediaTypes.extension(in.readNBytes(CgMediaTypes.HEAD)));
        }
        assertEquals("webm", of("\u001a\u0045\u00df\u00a3....webm"));
        assertEquals("mkv", of("\u001a\u0045\u00df\u00a3....matroska"));
        assertEquals("wav", of("RIFF....WAVEfmt "));
        assertEquals("ogg", of("OggS\u0000"));
        assertEquals("mp3", of("ID3\u0004\u0000"));
        assertEquals("mp3", of("\u00ff\u00fb\u0090d"));
        assertEquals("m4a", of("....ftypM4A "));
        assertNull(of("....ftypavif"));
        assertNull(of("\u00ff\u00d8\u00ff\u00e0"));
        assertNull(of("<!DOCTYPE html>"));
        assertNull(CgMediaTypes.extension(new byte[0]));
    }

    private static String of(String bytes) {
        return CgMediaTypes.extension(bytes.getBytes(StandardCharsets.ISO_8859_1));
    }
}
