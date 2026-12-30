package com.crystalgraphics.media.image;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgImageCaps;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.media.image.codec.CgImageException;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.zip.CRC32;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Every fixture of each format, broken many thousand ways: the answer is frames or a {@link CgImageException}, within
 * the caps and in time, and nothing else. The seed is fixed; {@code -Dcrystalgraphics.fuzz.iterations} runs longer.
 */
public class CgImageFuzzTest {

    private static final int ITERATIONS = Integer.getInteger("crystalgraphics.fuzz.iterations", 4000);
    private static final CgImageCaps CAPS = new CgImageCaps(2048, 16L << 20, 200, 1 << 20, 2000);

    @Test
    public void png() throws IOException {
        fuzz("png");
    }

    @Test
    public void gif() throws IOException {
        fuzz("gif");
    }

    @Test
    public void webp() throws IOException {
        fuzz("webp");
    }

    @Test
    public void avif() throws IOException {
        fuzz("avif");
    }

    @Test
    public void iconsAndCursors() throws IOException {
        fuzz("ico", "cur");
    }

    @Test
    public void jxl() throws IOException {
        fuzz("jxl");
    }

    @Test
    public void jpegAndBmp() throws IOException {
        fuzz("jpg", "bmp");
    }

    private static void fuzz(String... extensions) throws IOException {
        List<byte[]> seeds = new ArrayList<>();
        for (CgImageFixtures.Fixture fixture : CgImageFixtures.of(extensions)) {
            byte[] bytes = fixture.bytes();
            if (bytes.length < 1 << 17) seeds.add(bytes);
        }
        assertTrue(!seeds.isEmpty());
        Random random = new Random(20261204);
        int decoded = 0;
        for (int i = 0; i < ITERATIONS; i++) {
            byte[] file = mutate(seeds.get(i % seeds.size()), random);
            long start = System.nanoTime();
            try {
                CgImageCodecs.decode(file, CgDecodeRequest.of("fuzz").caps(CAPS));
                decoded++;
            } catch (CgImageException expected) {
                // refused by name
            } catch (Throwable t) {
                throw new AssertionError("iteration " + i + " of " + Arrays.toString(extensions), t);
            }
            long ms = (System.nanoTime() - start) / 1_000_000;
            if (ms > 10_000) fail("iteration " + i + " took " + ms + " ms");
        }
        // Mutations that never decode test only the header checks
        assertTrue("decoded " + decoded, decoded > ITERATIONS / 20);
    }

    private static byte[] mutate(byte[] seed, Random random) {
        byte[] file = seed.clone();
        int edits = 1 + random.nextInt(4);
        for (int e = 0; e < edits && file.length > 8; e++) {
            int at = random.nextInt(file.length);
            switch (random.nextInt(6)) {
                case 0:
                    file[at] ^= (byte) (1 << random.nextInt(8));
                    break;
                case 1:
                    file[at] = (byte) random.nextInt(256);
                    break;
                case 2:
                    file = Arrays.copyOf(file, Math.max(1, at));
                    break;
                case 3: {   // a length or a count rewritten
                    int[] values = {0, 1, -1, Integer.MAX_VALUE, Integer.MIN_VALUE, 0xFFFF, random.nextInt()};
                    int value = values[random.nextInt(values.length)];
                    for (int k = 0; k < 4 && at + k < file.length; k++) file[at + k] = (byte) (value >> (24 - 8 * k));
                    break;
                }
                case 4: {   // a stretch removed
                    int length = Math.min(file.length - at, 1 + random.nextInt(32));
                    byte[] less = new byte[file.length - length];
                    System.arraycopy(file, 0, less, 0, at);
                    System.arraycopy(file, at + length, less, at, less.length - at);
                    file = less;
                    break;
                }
                default: {  // a stretch repeated
                    int length = Math.min(file.length - at, 1 + random.nextInt(32));
                    byte[] more = new byte[file.length + length];
                    System.arraycopy(file, 0, more, 0, at + length);
                    System.arraycopy(file, at, more, at + length, file.length - at);
                    file = more;
                }
            }
        }
        // Half the PNGs get their checksums mended, or the walk stops at the first
        if (file.length > 8 && (file[0] & 0xFF) == 0x89 && random.nextBoolean()) mendChecksums(file);
        return file;
    }

    private static void mendChecksums(byte[] file) {
        for (int at = 8; at + 12 <= file.length; ) {
            int length = (file[at] & 0xFF) << 24 | (file[at + 1] & 0xFF) << 16 | (file[at + 2] & 0xFF) << 8
                    | file[at + 3] & 0xFF;
            if (length < 0 || length > file.length - at - 12) return;
            CRC32 crc = new CRC32();
            crc.update(file, at + 4, length + 4);
            int value = (int) crc.getValue();
            for (int k = 0; k < 4; k++) file[at + 8 + length + k] = (byte) (value >> (24 - 8 * k));
            at += 12 + length;
        }
    }
}
