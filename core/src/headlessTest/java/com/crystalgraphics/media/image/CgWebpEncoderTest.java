package com.crystalgraphics.media.image;

import com.crystalgraphics.media.image.frames.CgImageFrames;
import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgDecodedImage;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.media.image.codec.webp.CgWebpEncoder;
import com.crystalgraphics.media.image.codec.webp.CgWebpMux;
import org.junit.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** {@link CgWebpEncoder} and {@link CgWebpMux} give back, through the decoder, exactly the pictures they were given. */
public class CgWebpEncoderTest {

    private static final int[][] SIZES = {{1, 1}, {1, 17}, {17, 1}, {2, 2}, {9, 7}, {16, 16}, {17, 33}, {64, 48}, {131, 90}};
    private static final int[] COLOURS = {1, 2, 3, 4, 5, 16, 17, 200, 256, 257, 0};

    @Test
    public void randomPicturesRoundTrip() throws IOException {
        int rounds = Integer.getInteger("crystalgraphics.fuzz.iterations", 0) > 0 ? 40 : 4;
        for (int round = 0; round < rounds; round++) {
            for (int[] size : SIZES) {
                for (int colours : COLOURS) {
                    long seed = round * 1_000_003L + size[0] * 31L + size[1] * 131L + colours;
                    byte[] rgba = picture(new Random(seed), size[0], size[1], colours);
                    check("seed " + seed + " " + size[0] + "x" + size[1] + " " + colours + " colours",
                            rgba, size[0], size[1]);
                }
            }
        }
    }

    /** Skewed counts give codes past 15 bits, so lengths are limited; one long flat run takes the longest matches. */
    @Test
    public void skewedAndFlatPicturesRoundTrip() throws IOException {
        Random random = new Random(5);
        int width = 640, height = 400;
        byte[] rgba = new byte[width * height * 4];
        int value = 0;
        for (int i = 0; i < width * height; i++) {
            if (random.nextInt(3) == 0) value = Math.min(255, Integer.numberOfTrailingZeros(random.nextInt() | 1 << 18) * 13
                    + random.nextInt(random.nextInt(random.nextInt(6) + 1) + 1));
            set(rgba, i, 255 << 24 | value << 16 | (i % 7 == 0 ? value / 2 : value) << 8 | (value ^ 3));
        }
        check("skewed", rgba, width, height);
        byte[] flat = new byte[1920 * 1080 * 4];
        for (int i = 0; i < 1920 * 1080; i++) set(flat, i, 0xFF204060);
        byte[] file = CgWebpEncoder.encode(flat, 1920, 1080);
        assertTrue("a flat 1080p picture took " + file.length + " bytes", file.length < 2000);
        check("flat", flat, 1920, 1080);
    }

    @Test
    public void animatedFixturesConvertAndPlayTheSame() throws IOException {
        int converted = 0;
        for (CgImageFixtures.Fixture fixture : CgImageFixtures.of("gif", "png", "webp")) {
            if (!fixture.expect().equals("ok") || fixture.durations().length < 2) continue;
            if (4L * fixture.width() * fixture.height() * fixture.durations().length > 1 << 27) continue;
            byte[] file = CgWebpMux.convert(fixture.bytes(), CgDecodeRequest.of(fixture.name()));
            CgDecodedImage before = CgImageCodecs.decode(fixture.bytes(), CgDecodeRequest.of(fixture.name()));
            CgDecodedImage after = CgImageCodecs.decode(file, CgDecodeRequest.of(fixture.name() + " as webp"));
            assertEquals(fixture.name(), null, after.problem());
            same(fixture.name(), timeline(before.frames()), timeline(after.frames()));
            if (after.frames().count() > 1) {
                assertEquals(fixture.name() + " plays", before.frames().loopCount(), after.frames().loopCount());
            }
            converted++;
        }
        assertTrue("only " + converted + " animations converted", converted >= 20);
    }

    @Test
    public void unchangedFramesMergeAndPixelsCanBecomeTransparent() throws IOException {
        int width = 11, height = 9;
        byte[] a = picture(new Random(1), width, height, 4);
        for (int i = 0; i < width * height; i++) a[i * 4 + 3] = -1;
        byte[] b = a.clone();
        set(b, 5 * width + 7, 0xFF112233);                       // one opaque change: blendable
        byte[] c = b.clone();
        for (int i = 0; i < 20; i++) set(c, i, 0);               // erased: must replace
        byte[] d = c.clone();
        set(d, 4 * width + 3, 0x80FF0000);                       // translucent over opaque: must replace
        byte[] file = new CgWebpMux(width, height)
                .add(a, 10).add(a, 20).add(b, 30).add(c, 40).add(d, 50).add(d, 60).finish(3);

        CgDecodedImage image = CgImageCodecs.decode(file, CgDecodeRequest.of("mux"));
        assertEquals(3, image.frames().loopCount());
        assertEquals(4, image.frames().count());
        int[] durations = {30, 30, 40, 110};
        byte[][] canvases = {a, b, c, d};
        for (int i = 0; i < 4; i++) {
            assertEquals("frame " + i, durations[i], image.frames().durationMs(i));
            visible("frame " + i, canvases[i], image.frames().pixels(i));
        }
    }

    @Test
    public void oneFrameIsAStillPicture() throws IOException {
        byte[] a = picture(new Random(2), 20, 10, 30);
        CgDecodedImage image = CgImageCodecs.decode(new CgWebpMux(20, 10).add(a, 40).add(a, 40).finish(0),
                CgDecodeRequest.of("still"));
        assertEquals(1, image.frames().count());
        assertEquals(0, image.frames().durationMs(0));
        visible("still", a, image.frames().pixels(0));
    }

    private static void check(String name, byte[] rgba, int width, int height) throws IOException {
        byte[] given = rgba.clone();
        byte[] file = CgWebpEncoder.encode(rgba, width, height);
        assertArrayEquals(name + ": the input was changed", given, rgba);
        CgDecodedImage image = CgImageCodecs.decode(file, CgDecodeRequest.of(name));
        assertEquals(name, width, image.frames().width());
        assertEquals(name, height, image.frames().height());
        visible(name, rgba, image.frames().pixels(0));
    }

    /** Equal where it shows: a transparent pixel's colour is not kept. */
    private static void visible(String name, byte[] expected, ByteBuffer got) {
        for (int i = 0; i < expected.length; i += 4) {
            for (int k = 3; k >= 0; k--) {
                if (k < 3 && expected[i + 3] == 0) break;
                if (expected[i + k] != got.get(i + k)) {
                    throw new AssertionError(name + ": pixel " + i / 4 + " channel " + k + " is "
                            + (got.get(i + k) & 0xFF) + ", not " + (expected[i + k] & 0xFF));
                }
            }
        }
    }

    private record Shown(byte[] pixels, long ms) {
    }

    /** What shows and for how long: neighbouring frames that look the same are one. */
    private static List<Shown> timeline(CgImageFrames frames) {
        List<Shown> shown = new ArrayList<>();
        for (int i = 0; i < frames.count(); i++) {
            byte[] pixels = new byte[frames.width() * frames.height() * 4];
            ByteBuffer from = frames.pixels(i);
            for (int p = 0; p < pixels.length; p += 4) {
                if (from.get(p + 3) != 0) {
                    for (int k = 0; k < 4; k++) pixels[p + k] = from.get(p + k);
                }
            }
            Shown last = shown.isEmpty() ? null : shown.get(shown.size() - 1);
            if (last != null && java.util.Arrays.equals(last.pixels(), pixels)) {
                shown.set(shown.size() - 1, new Shown(pixels, last.ms() + frames.durationMs(i)));
            } else {
                shown.add(new Shown(pixels, frames.durationMs(i)));
            }
        }
        return shown;
    }

    private static void same(String name, List<Shown> before, List<Shown> after) {
        assertEquals(name + " pictures", before.size(), after.size());
        for (int i = 0; i < before.size(); i++) {
            assertArrayEquals(name + " picture " + i, before.get(i).pixels(), after.get(i).pixels());
            // A whole animation of one picture is a still, which has no delay
            if (before.size() > 1) assertEquals(name + " delay " + i, before.get(i).ms(), after.get(i).ms());
        }
    }

    private static void set(byte[] rgba, int pixel, int argb) {
        rgba[pixel * 4] = (byte) (argb >> 16);
        rgba[pixel * 4 + 1] = (byte) (argb >> 8);
        rgba[pixel * 4 + 2] = (byte) argb;
        rgba[pixel * 4 + 3] = (byte) (argb >>> 24);
    }

    /** Runs, repeats of the rows above and fresh pixels, from a palette of {@code colours}, or any colour for 0. */
    private static byte[] picture(Random random, int width, int height, int colours) {
        int[] palette = new int[colours];
        for (int i = 0; i < colours; i++) {
            palette[i] = random.nextInt(4) == 0 ? random.nextInt() : random.nextInt() | 0xFF000000;
        }
        int[] pixels = new int[width * height];
        int style = random.nextInt(3);
        for (int i = 0; i < pixels.length; ) {
            int run = style == 0 ? 1 : 1 + random.nextInt(style * 9);
            if (i >= width && random.nextInt(4) == 0) {
                int back = width * (1 + random.nextInt(Math.min(8, i / width)));
                for (int k = 0; k < run * 3 && i < pixels.length; k++, i++) pixels[i] = pixels[i - back];
                continue;
            }
            int colour = colours == 0 ? random.nextInt() : palette[random.nextInt(colours)];
            boolean ramp = colours == 0 && style == 2;
            for (int k = 0; k < run && i < pixels.length; k++, i++) pixels[i] = ramp ? colour + k * 0x010101 : colour;
        }
        byte[] rgba = new byte[pixels.length * 4];
        for (int i = 0; i < pixels.length; i++) set(rgba, i, pixels[i]);
        return rgba;
    }
}
