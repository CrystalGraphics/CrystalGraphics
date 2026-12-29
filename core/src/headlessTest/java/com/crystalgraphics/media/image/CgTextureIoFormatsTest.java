package com.crystalgraphics.media.image;

import com.crystalgraphics.util.io.CgTextureIO;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/** {@link CgTextureIO} gives a GIF's and a WebP's first frame composed, rows top first, as the codecs decode it. */
public class CgTextureIoFormatsTest {

    @Test
    public void gifAndWebpLoadTheirFirstFrame() throws IOException {
        for (String name : new String[]{"gif-dispose-2.gif", "webp-anim-lossless.webp", "webp-lossy.webp"}) {
            CgImageFixtures.Fixture fixture = fixture(name);
            File file = CgImageFixtures.folder().resolve(name).toAbsolutePath().toFile();
            CgTextureIO.CgImageData loaded = CgTextureIO.load(file.getPath());
            assertNotNull(name, loaded);
            assertEquals(name, fixture.width(), loaded.width());
            assertEquals(name, fixture.height(), loaded.height());
            assertEquals(name, 4, loaded.channels());
            byte[] expected = fixture.reference(0);
            ByteBuffer pixels = loaded.pixels();
            for (int i = 0; i < expected.length; i += 4) {
                if (expected[i + 3] == 0) continue;
                for (int k = 0; k < 4; k++) {
                    assertEquals(name + " at " + i / 4, expected[i + k] & 0xFF, pixels.get(i + k) & 0xFF,
                            fixture.tolerance());
                }
            }
        }
    }

    private static CgImageFixtures.Fixture fixture(String name) throws IOException {
        for (CgImageFixtures.Fixture fixture : CgImageFixtures.of("gif", "webp")) {
            if (fixture.name().equals(name)) return fixture;
        }
        throw new AssertionError("no fixture " + name);
    }
}
