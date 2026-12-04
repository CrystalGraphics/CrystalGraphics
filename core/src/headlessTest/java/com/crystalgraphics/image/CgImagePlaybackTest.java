package com.crystalgraphics.image;

import com.crystalgraphics.image.codec.webp.CgWebpMux;
import com.crystalgraphics.render.CgFrameClock;
import com.crystalgraphics.variable.CgVar;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.concurrent.Executor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** {@code CgImageTimeline} and which frame a handle shows over time. */
public class CgImagePlaybackTest {

    private Executor before;

    @Before
    public void setUp() {
        before = CgImages.workers;
        CgImages.workers = Runnable::run;
    }

    @After
    public void tearDown() {
        CgImages.workers = before;
        CgImages.RESIDENT_BYTES.clear(CgVar.Source.CODE);
    }

    @Test
    public void unevenFramesShowFromTheirStartsAndLoop() {
        CgImageTimeline t = CgImageTimeline.of(new int[] {80, 120, 40}, 0);
        assertEquals(240, t.totalMs());
        assertEquals(0, t.eachMs());
        int[][] at = {{-5, 0}, {0, 0}, {79, 0}, {80, 1}, {199, 1}, {200, 2}, {239, 2}, {240, 0}, {320, 1}};
        for (int[] c : at) assertEquals("at " + c[0], c[1], t.frameAt(c[0]));
        assertEquals(1, t.frameAt(240L * 100_000 + 80));
        assertFalse(t.endedAt(Long.MAX_VALUE / 4));
    }

    @Test
    public void evenFramesDivide() {
        CgImageTimeline t = CgImageTimeline.of(new int[] {30, 30, 30}, 0);
        assertEquals(30, t.eachMs());
        assertEquals(0, t.frameAt(29));
        assertEquals(1, t.frameAt(30));
        assertEquals(2, t.frameAt(89));
        assertEquals(0, t.frameAt(90));
    }

    @Test
    public void aFiniteAnimationHoldsItsLastFrame() {
        CgImageTimeline t = CgImageTimeline.of(new int[] {80, 120, 40}, 2);
        assertEquals(0, t.frameAt(240));
        assertFalse(t.endedAt(439));
        assertEquals(1, t.frameAt(439));
        assertTrue(t.endedAt(440));
        assertEquals(2, t.frameAt(440));
        assertEquals(2, t.frameAt(480));
        assertEquals(2, t.frameAt(100_000));
    }

    @Test
    public void aStillStaysAtItsOneFrame() {
        CgImageTimeline t = CgImageTimeline.of(new int[] {0}, 0);
        assertEquals(0, t.frameAt(12345));
    }

    /** Every size of a file plays one clock, which starts at the first frame asked for. */
    @Test
    public void sizesPlayInStepFromTheFirstAsk() throws IOException {
        CgImage full = CgImages.of("loop.webp", animation(64, 3, 0));
        CgImage small = full.sized(16, 16);
        assertTrue(full.ready() && small.ready());
        assertEquals(0, full.frameAt(100.0));
        assertEquals("the bucket joins the clock", 1, small.frameAt(100.1));
        assertEquals(1, full.frameAt(100.1));
        assertEquals(2, full.frameAt(100.2));
        assertEquals(0, full.frameAt(100.3));
        assertTrue(full.animatingAt(1000.0));
        full.release();
    }

    @Test
    public void aFinitePictureStopsAnimating() throws IOException {
        CgImage once = CgImages.of("once.webp", animation(8, 3, 1));
        assertTrue(once.ready());
        assertEquals(0, once.frameAt(5.0));
        assertTrue(once.animatingAt(5.15));
        assertFalse(once.animatingAt(5.2));
        assertEquals(2, once.frameAt(5.2));
        assertEquals(2, once.frameAt(60.0));
        once.release();
    }

    /** A streamed animation steps through every frame in turn, and carries on after a long gap. */
    @Test
    public void aStreamedPictureStepsInTurn() throws IOException {
        CgImages.RESIDENT_BYTES.set(CgVar.Source.CODE, 0);
        CgImage image = CgImages.of("long.webp", animation(8, 6, 0));
        assertTrue(image.ready());
        assertTrue(image.frames() == null);
        assertEquals(0, image.frameAt(10.0));
        for (int f = 1; f < 6; f++) assertEquals(f, image.frameAt(10.0 + f * 0.1 + 0.001));
        assertEquals(0, image.frameAt(10.601));
        assertEquals("a gap does not race through the frames missed", 1, image.frameAt(10.702));
        int after = image.frameAt(30.0);
        assertTrue(image.animatingAt(30.0));
        assertEquals("after a gap, the next frame a hold later", after, image.frameAt(30.05));
        assertEquals((after + 1) % 6, image.frameAt(30.101));
        image.release();
    }

    @Test
    public void playsOnTheFrameClock() throws IOException {
        CgImage image = CgImages.of("clock.webp", animation(8, 3, 0));
        assertTrue(image.ready());
        double now = CgFrameClock.seconds();
        assertEquals(0, image.currentFrame());
        assertEquals("100 ms frames, counted from that first ask", 2, image.frameAt(now + 0.25));
        image.release();
    }

    /** {@code count} frames of {@code side} square, 100 ms each, played {@code plays} times. */
    private static byte[] animation(int side, int count, int plays) {
        CgWebpMux mux = new CgWebpMux(side, side);
        byte[] canvas = new byte[side * side * 4];
        for (int f = 0; f < count; f++) {
            for (int p = 0; p < side * side; p++) {
                canvas[p * 4] = (byte) (f * 40);
                canvas[p * 4 + 3] = -1;
            }
            mux.add(canvas, 100);
        }
        return mux.finish(plays);
    }
}
