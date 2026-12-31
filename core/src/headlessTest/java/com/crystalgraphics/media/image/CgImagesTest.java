package com.crystalgraphics.media.image;

import com.crystalgraphics.media.image.frames.CgImageFrames;
import com.crystalgraphics.media.image.frames.CgImageStream;
import com.crystalgraphics.media.image.cache.CgDecodedCache;
import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.media.image.codec.webp.CgWebpEncoder;
import com.crystalgraphics.media.image.codec.webp.CgWebpMux;
import com.crystalgraphics.mc.CgAssetReloader;
import com.crystalgraphics.platform.service.CgCacheDirectory;
import com.crystalgraphics.util.io.CgIO;
import com.crystalgraphics.variable.CgVar;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Base64;
import java.util.Random;
import java.util.concurrent.Executor;
import java.util.function.IntSupplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** {@code CgImages}: sharing, size buckets, resident and streamed pictures, and {@code CgDecodedCache}. */
public class CgImagesTest {

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    private final ArrayDeque<Runnable> queued = new ArrayDeque<>();
    private Executor before;
    private Path folder;

    @Before
    public void setUp() throws IOException {
        before = CgImages.workers;
        CgImages.workers = Runnable::run;
        folder = temp.newFolder("pictures").toPath();
        // Over the build's own -D, which sends every other test's cache under build/
        CgCacheDirectory.DIR.set(CgVar.Source.CONSOLE, temp.newFolder("cache").toString());
        CgIO.mount("imagestest", folder);
    }

    @After
    public void tearDown() {
        CgImages.workers = before;
        CgCacheDirectory.DIR.clear(CgVar.Source.CONSOLE);
        CgImages.RESIDENT_BYTES.clear(CgVar.Source.CODE);
    }

    /** {@code count} frames of {@code width x height}, each its own colour with a corner that names it. */
    private static byte[] animation(int width, int height, int count) {
        CgWebpMux mux = new CgWebpMux(width, height);
        byte[] canvas = new byte[width * height * 4];
        for (int f = 0; f < count; f++) {
            for (int p = 0; p < width * height; p++) {
                boolean mark = p % width < 2 && p / width < 2;
                canvas[p * 4] = (byte) (mark ? f : f * 40);
                canvas[p * 4 + 1] = (byte) (mark ? f >> 8 : 255 - f);
                canvas[p * 4 + 2] = (byte) (p % width);
                canvas[p * 4 + 3] = -1;
            }
            mux.add(canvas, 20 + f % 3 * 10);
        }
        return mux.finish(0);
    }

    private String write(String name, byte[] file) throws IOException {
        Files.write(folder.resolve(name), file);
        return "imagestest:" + name;
    }

    private static void same(String what, ByteBuffer expected, ByteBuffer got) {
        assertNotNull(what, got);
        assertTrue(what + " differs", expected.equals(got));
    }

    @Test
    public void onePathIsOneHandleUntilItsLastRelease() throws IOException {
        String path = write("a.webp", animation(16, 8, 3));
        CgImage first = CgImages.of(path);
        CgImage second = CgImages.of(path);
        assertSame(first, second);
        assertTrue(first.ready());
        first.release();
        assertTrue(second.ready());
        second.release();
        assertNull(first.frames());
        CgImage again = CgImages.of(path);
        assertNotSame(first, again);
        again.release();
        try {
            again.release();
            throw new AssertionError("a release too many was taken");
        } catch (IllegalStateException expected) {
            // as it should
        }
    }

    @Test
    public void bytesGivenAreShownAndSharedWithNobody() throws IOException {
        byte[] file = animation(16, 8, 3);
        CgImage one = CgImages.of("given", file);
        CgImage two = CgImages.of("given", file);
        assertNotSame(one, two);
        assertTrue(one.ready());
        assertEquals(3, one.count());
        assertEquals(16, one.width());
        assertEquals(0, one.loopCount());
        one.release();
        two.release();
    }

    @Test
    public void sizeIsKnownBeforeAnythingDecodes() throws IOException {
        String path = write("a.webp", animation(40, 20, 3));
        CgImages.workers = queued::add;
        CgImage image = CgImages.of(path);
        assertEquals(0, image.width());
        queued.remove().run();
        assertEquals(40, image.width());
        assertEquals(20, image.height());
        assertEquals(3, image.count());
        assertEquals(0, image.decodedWidth());
        assertTrue("nothing asked for frames", queued.isEmpty());
        assertTrue(!image.ready());
        assertTrue(!image.ready());
        assertEquals("one decode however often asked", 1, queued.size());
        queued.remove().run();
        assertTrue(image.ready());
        image.release();
    }

    @Test
    public void drawnSmallDecodesTheHalfOctaveBucket() throws IOException {
        String path = write("big.webp", animation(128, 64, 2));
        CgImage image = CgImages.of(path);
        assertTrue(image.ready());
        CgImage small = image.sized(30, 15);
        assertSame(small, image.sized(32, 16));
        assertSame(small, image.sized(31.5f, 10));
        assertNotSame(small, image.sized(33, 16));
        assertSame("never above the file's own", image, image.sized(128, 64));
        assertSame(image, image.sized(4000, 4000));
        assertTrue(small.ready());
        assertEquals(32, small.decodedWidth());
        assertEquals(16, small.decodedHeight());
        assertEquals(128, small.width());
        CgImageFrames expected = CgImageCodecs.decode(Files.readAllBytes(folder.resolve("big.webp")),
                CgDecodeRequest.of("big").size(32, 16)).frames();
        for (int i = 0; i < 2; i++) same("frame " + i, expected.pixels(i), small.frames().pixels(i));
        assertEquals(46, image.sized(40, 40).ready() ? image.sized(40, 40).decodedWidth() : 0);
        image.release();
        assertNull("the last release frees every size", small.frames());
    }

    @Test
    public void aBucketAskedBeforeTheHeaderIsNeverAboveTheFile() throws IOException {
        CgImage image = CgImages.of(write("tiny.webp", animation(10, 6, 2)), 64, 64);
        assertTrue(image.ready());
        assertEquals(10, image.decodedWidth());
        assertEquals(6, image.decodedHeight());
        image.release();
    }

    @Test
    public void aPictureOverTheDevicesTextureLimitIsShrunkToIt() throws IOException {
        IntSupplier device = CgImage.deviceSide;
        CgImage.deviceSide = () -> 48;
        try {
            CgImage image = CgImages.of(write("wide.webp", animation(128, 64, 2)));
            assertTrue(image.ready());
            assertEquals(48, image.decodedWidth());
            assertEquals(24, image.decodedHeight());
            assertEquals("its own size is still the file's", 128, image.width());
            CgImage bucket = image.sized(100, 50);
            assertTrue(bucket.ready());
            assertEquals(48, bucket.decodedWidth());
            image.release();
        } finally {
            CgImage.deviceSide = device;
        }
    }

    @Test
    public void aLargeAnimationStreamsAndLoops() throws IOException {
        byte[] file = animation(24, 16, 11);
        CgImageFrames expected = CgImageCodecs.decode(file, CgDecodeRequest.of("s")).frames();
        CgImages.RESIDENT_BYTES.set(CgVar.Source.CODE, 0);
        CgImage image = CgImages.of(write("long.webp", file));
        assertTrue(image.ready());
        assertNull(image.frames());
        CgImageStream stream = image.stream();
        assertEquals(11, stream.count());
        assertEquals(-1, stream.shown());
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 11; i++) {
                same("round " + round + " frame " + i, expected.pixels(i), stream.frame(i));
                assertEquals(i, stream.shown());
                assertEquals(expected.durationMs(i), stream.durationMs());
                same("asked again", expected.pixels(i), stream.frame(i));
            }
        }
        // A jump is decoded towards, a ring at a time
        for (int asks = 0; stream.shown() != 7 && asks < 10; asks++) stream.frame(7);
        same("after a jump", expected.pixels(7), stream.frame(7));
        image.release();
        assertNull(stream.frame(8));
    }

    @Test
    public void aStreamBehindShowsItsNewestAndCatchesUp() throws IOException {
        byte[] file = animation(8, 8, 20);
        CgImageFrames expected = CgImageCodecs.decode(file, CgDecodeRequest.of("s")).frames();
        CgImages.RESIDENT_BYTES.set(CgVar.Source.CODE, 0);
        CgImages.workers = queued::add;
        CgImage image = CgImages.of("behind", file);
        assertTrue(!image.ready());
        queued.remove().run();
        CgImageStream stream = image.stream();
        // Only the first frame is in; the filler waits in the queue
        same("first", expected.pixels(0), stream.frame(0));
        same("not decoded yet", expected.pixels(0), stream.frame(1));
        assertEquals(0, stream.shown());
        assertEquals("one filler at a time", 1, queued.size());
        queued.remove().run();
        same("now it is", expected.pixels(1), stream.frame(1));
        // Far ahead: the newest held, and the ring moves on
        same("newest held", expected.pixels(3), stream.frame(12));
        assertEquals(3, stream.shown());
        assertEquals(1, queued.size());
        // What the consumer holds survives the filler
        ByteBuffer held = stream.frame(12);
        queued.remove().run();
        same("held pixels are not written over", expected.pixels(3), held);
        image.release();
        while (!queued.isEmpty()) queued.remove().run();
    }

    @Test
    public void moreFramesThanAnArrayHasLayersStreams() throws IOException {
        CgImage image = CgImages.of("many", animation(4, 4, 300));
        assertTrue(image.ready());
        assertNotNull(image.stream());
        assertEquals(300, image.count());
        image.release();
    }

    @Test
    public void aStillIsResidentWhateverItsSize() {
        CgImages.RESIDENT_BYTES.set(CgVar.Source.CODE, 0);
        CgImage image = CgImages.of("still", CgWebpEncoder.encode(new byte[64 * 64 * 4], 64, 64));
        assertTrue(image.ready());
        assertEquals(1, image.frames().count());
        image.release();
    }

    @Test
    public void aStreamed1080pAnimationHoldsOnlyItsRing() throws IOException {
        // 33 frames of 8 MB: more than a whole decode may hold at all
        byte[] file = animation(1920, 1080, 33);
        CgImage image = CgImages.of("hd", file);
        assertTrue(image.error(), image.ready());
        CgImageStream stream = image.stream();
        assertEquals(4L * 1920 * 1080 * 4, stream.ringBytes());
        for (int i = 0; i < 33; i++) {
            ByteBuffer pixels = stream.frame(i);
            assertEquals(i, stream.shown());
            assertEquals((byte) i, pixels.get(0));
            assertEquals((byte) (i * 40), pixels.get(8));
        }
        image.release();
    }

    @Test
    public void aBrokenOrMissingFileSaysWhy() throws IOException {
        CgImage missing = CgImages.of("imagestest:nothing.gif");
        assertTrue(!missing.ready());
        assertTrue(missing.error(), missing.error().contains("nothing.gif"));
        assertEquals(0, missing.width());
        missing.release();
        CgImage junk = CgImages.of(write("junk.gif", new byte[]{1, 2, 3, 4}));
        assertEquals(0, junk.width());
        assertTrue(!junk.ready());
        assertNotNull(junk.error());
        junk.release();
    }

    @Test
    public void aTruncatedStreamPlaysWhatItHas() throws IOException {
        byte[] file = animation(32, 32, 12);
        CgImageFrames expected = CgImageCodecs.decode(file, CgDecodeRequest.of("s")).frames();
        CgImages.RESIDENT_BYTES.set(CgVar.Source.CODE, 0);
        CgImage image = CgImages.of("cut", Arrays.copyOf(file, file.length * 2 / 3));
        assertTrue(image.error(), image.ready());
        CgImageStream stream = image.stream();
        for (int i = 0; i < 30; i++) stream.frame(i % stream.count());
        int count = stream.count();
        assertTrue("held " + count, count > 1 && count < 12);
        for (int asks = 0; stream.shown() != count - 1 && asks < 30; asks++) stream.frame(count - 1);
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < count; i++) same("frame " + i, expected.pixels(i), stream.frame(i));
        }
        image.release();
    }

    @Test
    public void aFileSavedOverReloadsInPlace() throws IOException {
        String path = write("edit.webp", animation(16, 8, 3));
        CgImage image = CgImages.of(path);
        assertTrue(image.ready());
        int version = image.version();
        write("edit.webp", animation(20, 10, 5));
        CgAssetReloader.changed(path);
        CgAssetReloader.applyChanges();
        assertTrue(image.version() != version);
        assertEquals(20, image.width());
        assertEquals(5, image.frames().count());
        image.release();
    }

    @Test
    public void releasingWhileItDecodesPublishesNothing() throws IOException {
        CgImages.workers = queued::add;
        CgImage image = CgImages.of(write("late.webp", animation(16, 8, 3)));
        image.ready();
        image.release();
        while (!queued.isEmpty()) queued.remove().run();
        assertNull(image.frames());
        assertNull(image.error());
        // Frames from the disk cache pass no cancel checkpoint on the way
        byte[] file = animation(16, 8, 3);
        CgDecodedCache cache = CgDecodedCache.shared();
        cache.offer(cache.key(file, 16, 8), CgImageCodecs.decode(file, CgDecodeRequest.of("k")).frames(),
                Long.MAX_VALUE);
        CgImage kept = CgImages.of("kept", file);
        kept.ready();
        kept.release();
        while (!queued.isEmpty()) queued.remove().run();
        assertNull(kept.frames());
    }

    @Test
    public void decodedFramesReadBackFromDisk() throws IOException {
        byte[] file = animation(48, 32, 5);
        CgImageFrames frames = CgImageCodecs.decode(file, CgDecodeRequest.of("c")).frames();
        CgDecodedCache cache = CgDecodedCache.shared();
        String key = cache.key(file, 48, 32);
        assertNull(cache.load(key));
        cache.offer(key, frames, CgDecodedCache.readBackNanos(48 * 32 * 4 * 5));
        assertNull("kept though reading it back is no quicker", cache.load(key));
        cache.offer(key, frames, Long.MAX_VALUE);
        CgImageFrames back = cache.load(key);
        assertEquals(5, back.count());
        assertEquals(frames.loopCount(), back.loopCount());
        for (int i = 0; i < 5; i++) {
            assertEquals(frames.durationMs(i), back.durationMs(i));
            same("frame " + i, frames.pixels(i), back.pixels(i));
        }
        // CgImages takes it instead of decoding: the kept frames of another picture show
        byte[] other = animation(48, 32, 4);
        cache.offer(cache.key(other, 48, 32), frames, Long.MAX_VALUE);
        CgImage image = CgImages.of("kept", other);
        assertTrue(image.ready());
        assertEquals(5, image.frames().count());
        image.release();
        assertNull("another size is another entry", cache.load(cache.key(file, 24, 16)));
    }

    @Test
    public void aDamagedCacheFileIsDroppedNeverTrusted() throws IOException {
        byte[] file = animation(12, 10, 4);
        CgImageFrames frames = CgImageCodecs.decode(file, CgDecodeRequest.of("c")).frames();
        CgDecodedCache cache = CgDecodedCache.shared();
        String key = cache.key(file, 12, 10);
        cache.offer(key, frames, Long.MAX_VALUE);
        Path kept = CgCacheDirectory.of("images").resolve("decoded").resolve(key);
        byte[] good = Files.readAllBytes(kept);
        int rounds = Math.max(2000, Integer.getInteger("crystalgraphics.fuzz.iterations", 0) / 20);
        Random random = new Random(11);
        for (int round = 0; round < rounds; round++) {
            byte[] bad = round % 4 == 0 ? Arrays.copyOf(good, random.nextInt(good.length)) : good.clone();
            for (int hits = 0; round % 4 != 0 && hits <= round % 3; hits++) {
                int at = round % 4 == 1 ? 8 + random.nextInt(16) : random.nextInt(bad.length);
                bad[at] = (byte) (round % 8 == 1 ? 0x7F : random.nextInt());
            }
            Files.write(kept, bad);
            CgImageFrames read = cache.load(key);
            if (read == null) {
                assertTrue("round " + round + " was left on disk", !Files.exists(kept));
            } else {
                assertEquals("round " + round, 12, read.width());
            }
        }
    }

    @Test
    public void aDataUrlIsAPicture() throws IOException {
        String url = "data:image/webp;base64," + Base64.getEncoder().encodeToString(animation(8, 8, 3));
        CgImage image = CgImages.of(url);
        assertTrue(image.error(), image.ready());
        assertEquals(3, image.count());
        assertEquals(8, image.width());
        assertTrue("a long URL is shortened", image.name().length() < 70);
        image.release();
        // Released, so the same URL is a new handle
        CgImage again = CgImages.of(url);
        assertNotSame(image, again);
        again.release();
    }

    @Test
    public void loadNowReadsASmallStillHereAndNothingElse() throws IOException {
        CgImages.workers = queued::add;
        CgImage still = CgImages.of(write("still.webp", animation(16, 8, 1))).loadNow(1000);
        assertTrue(still.loaded());
        assertEquals(16, still.width());
        assertEquals(1, still.frames().count());
        assertTrue(queued.isEmpty());

        CgImage large = CgImages.of(write("large.webp", animation(64, 64, 1))).loadNow(1000);
        assertFalse(large.loaded());
        assertFalse("a worker has it", queued.isEmpty());
        queued.clear();

        CgImage playing = CgImages.of(write("playing.webp", animation(16, 8, 3))).loadNow(1000);
        assertFalse(playing.loaded());
        while (!queued.isEmpty()) queued.poll().run();
        assertTrue(playing.loaded());

        CgImage missing = CgImages.of("imagestest:none.png").loadNow(1000);
        assertNotNull(missing.error());
        assertFalse(missing.loaded());

        // A still within the cap, but its file is a long string; base64 skips the padding
        String long64 = Base64.getEncoder().encodeToString(animation(16, 8, 1)) + " ".repeat(70_000);
        CgImage inline = CgImages.of("data:image/webp;base64," + long64).loadNow(1000);
        assertFalse(inline.loaded());
        assertTrue("nothing is asked for until it is drawn", queued.isEmpty());
        inline.ready();
        while (!queued.isEmpty()) queued.poll().run();
        assertTrue(inline.error(), inline.loaded());
        for (CgImage each : new CgImage[] {still, large, playing, missing, inline}) each.release();
    }
}
