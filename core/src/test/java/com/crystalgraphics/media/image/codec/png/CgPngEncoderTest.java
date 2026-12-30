package com.crystalgraphics.media.image.codec.png;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.media.image.codec.CgImageException;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.util.Random;

import static org.junit.Assert.*;

public class CgPngEncoderTest {

    @Test
    public void whatIsWrittenIsReadBack() throws CgImageException {
        // Noise, so the data spans several IDAT chunks
        int width = 301, height = 207;
        byte[] rgba = new byte[width * height * 4];
        new Random(7).nextBytes(rgba);

        ByteBuffer read = CgImageCodecs.decode(CgPngEncoder.encode(rgba, width, height), CgDecodeRequest.of("t.png"))
                .frames().pixels(0);

        byte[] pixels = new byte[read.remaining()];
        read.duplicate().get(pixels);
        for (int i = 0; i < rgba.length; i += 4) {
            assertEquals("alpha at " + i, rgba[i + 3], pixels[i + 3]);
            if (rgba[i + 3] != 0) {
                for (int c = 0; c < 3; c++) assertEquals("colour at " + (i + c), rgba[i + c], pixels[i + c]);
            }
        }
    }
}
