package com.crystalgraphics.media.image;

import com.crystalgraphics.media.image.codec.webp.CgWebpMux;
import com.crystalgraphics.media.image.frames.CgImagePlayback;
import com.crystalgraphics.media.image.frames.CgImageTimeline;
import com.crystalgraphics.render.CgFrameClock;
import com.crystalgraphics.settings.CgGraphicsSettings;
import com.crystalgraphics.variable.CgVar;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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

    @Test
    public void aSpeedCarriesOnFromTheFrameShowing() throws IOException {
        CgImage image = CgImages.of("loop.webp", animation(64, 3, 0));
        CgImagePlayback playback = image.playback();
        assertTrue(image.ready());
        assertEquals(0, image.frameAt(100.0));
        assertEquals(1, image.frameAt(100.1));
        playback.speed(0.5, 100.1);
        assertEquals("at once, where it was", 100, playback.elapsedMs(100.1));
        assertEquals(150, playback.elapsedMs(100.2));
        assertEquals(2, image.frameAt(100.3));
        playback.pause(100.3);
        playback.speed(2.0, 105.0);
        playback.play(110.0);
        assertEquals(200, playback.elapsedMs(110.0));
        assertEquals(300, playback.elapsedMs(110.05));
        image.release();
    }

    /** Its frame arrives later, and only being drawn again shows it. */
    @Test
    public void aPausedSeekIsDrawnUntilItsFrameArrives() throws IOException {
        CgImages.RESIDENT_BYTES.set(CgVar.Source.CODE, 0);
        Deque<Runnable> later = new ArrayDeque<>();
        CgImage image = CgImages.of("film.webp", animation(64, 40, 0));
        assertTrue(image.ready());
        CgImagePlayback playback = image.playback();
        playback.pause();
        image.currentFrame();
        assertFalse(image.animating());
        CgImages.workers = later::add;
        for (int frame : new int[] {30, 12, 11, 10}) {
            playback.seek(frame * 100L);
            assertEquals("what was showing stays, not one decoded ahead of it", 0, image.currentFrame());
            assertTrue("still to be shown", image.animating());
        }
        while (!later.isEmpty()) later.poll().run();
        assertEquals(10, image.currentFrame());
        assertFalse("and then it rests", image.animating());

        playback.seek(1100);
        assertEquals("the next is decoded already", 11, image.currentFrame());
        assertFalse(image.animating());
        for (int back = 10; back > 5; back--) {
            while (!later.isEmpty()) later.poll().run();
            playback.seek(back * 100L);
            assertTrue("a step back never goes on first", image.currentFrame() <= back + 1);
            while (!later.isEmpty()) later.poll().run();
            assertEquals(back, image.currentFrame());
        }
        CgImages.workers = Runnable::run;
        image.release();
    }

    /** Asked for another before each arrives, it shows where it has got to, forward and back. */
    @Test
    public void aFastDragShowsFramesOnTheWay() throws Exception {
        CgImages.RESIDENT_BYTES.set(CgVar.Source.CODE, 0);
        CgImage image = CgImages.of("film.webp", animation(1400, 40, 0));
        assertTrue(image.ready());
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CgImages.workers = worker;
        try {
            CgImagePlayback playback = image.playback();
            playback.pause();
            image.currentFrame();
            for (int by : new int[] {7, -7}) {
                int asked = 0, was = image.currentFrame(), changes = 0;
                long until = System.nanoTime() + 1_500_000_000L;
                while (changes < 6 && System.nanoTime() < until) {
                    asked = Math.floorMod(asked + by, 40);
                    playback.seek(asked * 100L);
                    int now = image.currentFrame();
                    if (now != was) changes++;
                    was = now;
                    Thread.sleep(1);
                }
                assertTrue("by " + by + " it changed " + changes + " times", changes >= 6);
            }
        } finally {
            image.release();
            worker.shutdown();
            CgImages.workers = Runnable::run;
        }
    }

    /** The frames before are decoded while it is stepped back through, and the ones after once it plays on. */
    @Test
    public void steppingBackFindsItsFramesWaiting() throws IOException {
        CgImages.RESIDENT_BYTES.set(CgVar.Source.CODE, 0);
        CgImage image = CgImages.of("film.webp", animation(64, 40, 0));
        assertTrue(image.ready());
        CgImagePlayback playback = image.playback();
        playback.pause();
        playback.seek(400);
        image.currentFrame();
        assertEquals("a seek before it is first drawn", 4, image.currentFrame());
        playback.seek(300);
        image.currentFrame();
        assertEquals(3, image.currentFrame());
        for (int frame : new int[] {2, 1, 0, 39, 38, 37}) {
            playback.seek(frame * 100L);
            assertEquals("waiting for it", frame, image.currentFrame());
        }
        playback.seek(3800);
        image.currentFrame();
        assertEquals("and forward again", 38, image.currentFrame());
        playback.seek(3700);
        image.currentFrame();
        playback.seek(3600);
        assertEquals(36, image.currentFrame());

        playback.play();
        double now = CgFrameClock.seconds();
        int last = 36;
        Set<Integer> played = new LinkedHashSet<>();
        for (double t = 0.0; t < 0.95; t += 0.01) {
            int frame = image.frameAt(now + t);
            assertTrue("never back: " + last + " then " + frame, frame == last || frame == (last + 1) % 40);
            played.add(last = frame);
        }
        assertTrue("it plays on: " + played, played.size() > 7);
        image.release();
    }

    /** Held whole and streamed alike. */
    @Test
    public void aLoopCanBeTurnedOffAndOn() throws IOException {
        for (boolean streamed : new boolean[] {false, true}) {
            if (streamed) CgImages.RESIDENT_BYTES.set(CgVar.Source.CODE, 0);
            CgImage image = CgImages.of("loop.webp", animation(64, 3, 0));
            assertTrue(image.ready());
            assertTrue(image.loops());
            image.playback().pause();
            image.playback().seek(750);
            image.loop(false);
            assertFalse(image.loops());
            assertEquals("in its last play", 150, image.playback().positionMs());
            image.playback().play();
            double now = CgFrameClock.seconds();
            for (double t = 0.0; t < 1.0; t += 0.01) image.frameAt(now + t);
            assertEquals(2, image.frameAt(now + 1.0));
            assertFalse(image.animatingAt(now + 1.0));
            image.loop(true);
            image.playback().restart();
            now = CgFrameClock.seconds();
            for (double t = 0.0; t < 0.35; t += 0.01) image.frameAt(now + t);
            assertTrue(image.animatingAt(now + 0.35));
            assertEquals(0, image.frameAt(now + 0.35));
            image.release();
        }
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

    @Test
    public void pausingHoldsTheFrameAndPlayingGoesOn() throws IOException {
        CgImage image = CgImages.of("pause.webp", animation(8, 4, 0));
        assertTrue(image.ready());
        assertEquals(0, image.frameAt(20.0));
        CgImagePlayback playback = image.playback();
        playback.pause(20.15);
        assertTrue(playback.paused());
        assertEquals("held", 1, image.frameAt(25.0));
        assertEquals(150, playback.positionMs());
        assertFalse("a held picture is not live", image.animatingAt(25.0));
        playback.play(30.0);
        assertEquals("on from where it was", 1, image.frameAt(30.0));
        assertEquals(2, image.frameAt(30.06));
        assertTrue(image.animatingAt(30.06));
        image.release();
    }

    @Test
    public void seekingMovesAPausedAndAPlayingPicture() throws IOException {
        CgImage image = CgImages.of("seek.webp", animation(8, 4, 1));
        assertTrue(image.ready());
        CgImagePlayback playback = image.playback();
        playback.seek(250, 40.0, false);
        assertEquals(2, image.frameAt(40.0));
        assertEquals(3, image.frameAt(40.06));
        assertEquals("a finite one holds its last", 3, image.frameAt(45.0));
        assertFalse(image.animatingAt(45.0));
        playback.seek(0, 50.0, false);
        assertEquals("played again from the start", 0, image.frameAt(50.0));
        assertTrue(image.animatingAt(50.0));
        playback.pause(50.0);
        playback.seek(350);
        assertTrue("a seek keeps it paused", playback.paused());
        assertEquals(3, image.frameAt(60.0));
        playback.restart();
        assertFalse(playback.paused());
        image.release();
    }

    @Test
    public void aStreamedSeekDecodesItsWayThere() throws IOException {
        CgImages.RESIDENT_BYTES.set(CgVar.Source.CODE, 0);
        CgImage image = CgImages.of("seek-stream.webp", animation(8, 30, 0));
        assertTrue(image.ready());
        assertTrue(image.stream() != null);
        assertEquals(0, image.frameAt(70.0));
        image.playback().seek(2050, 70.0, true);
        int frame = 0;
        for (int asks = 0; asks < 40 && frame != 20; asks++) frame = image.frameAt(70.0);
        assertEquals("a long seek is not cut short by the gap rule", 20, frame);
        image.playback().seek(550, 80.0, true);
        for (int asks = 0; asks < 40 && frame != 5; asks++) frame = image.frameAt(80.0);
        assertEquals("and back", 5, frame);
        image.release();
    }

    /** Every frame's time is known from the header, at every size, streamed or not: what a player's timeline is. */
    @Test
    public void theTimelineIsTheFilesWhateverIsDecoded() throws IOException {
        CgImages.RESIDENT_BYTES.set(CgVar.Source.CODE, 0);
        CgImage image = CgImages.of("times.webp", animation(8, 30, 0));
        image.width();
        assertFalse("nothing decoded", image.loaded());
        assertEquals(30, image.timeline().count());
        assertEquals(3000, image.timeline().totalMs());
        assertEquals(30, image.sized(4, 4).timeline().count());
        image.release();
    }

    /** Stepping back and forth lands on each frame asked for, and a drag never waits on a place already passed. */
    @Test
    public void aStreamedPictureStepsToAnyFrame() throws IOException {
        CgImages.RESIDENT_BYTES.set(CgVar.Source.CODE, 0);
        CgImage image = CgImages.of("step-stream.webp", animation(8, 30, 0));
        assertTrue(image.ready());
        assertEquals(0, image.frameAt(70.0));
        CgImagePlayback playback = image.playback();
        for (int frame : new int[] {1, 2, 1, 0, 29, 28, 12, 13}) {
            playback.seek(image.timeline().startMs(frame), 70.0, true);
            assertEquals("in one ask, the decoding being done at once here", frame, image.frameAt(70.0));
            assertEquals("and it stays", frame, image.frameAt(90.0));
        }
        playback.play(100.0);
        assertEquals("plays on from there", 14, image.frameAt(100.101));
        assertEquals(15, image.frameAt(100.201));
        image.release();
    }

    @Test
    public void everyControlMovesTheEpoch() throws IOException {
        CgImage image = CgImages.of("epoch.webp", animation(8, 3, 0));
        assertTrue(image.ready());
        CgImagePlayback playback = image.playback();
        int at = CgImagePlayback.epoch();
        image.frameAt(1.0);
        assertEquals("playing alone moves nothing", at, CgImagePlayback.epoch());
        playback.pause();
        assertTrue(CgImagePlayback.epoch() != at);
        at = CgImagePlayback.epoch();
        playback.pause();
        assertEquals("pausing the paused is nothing", at, CgImagePlayback.epoch());
        playback.seek(100);
        assertTrue(CgImagePlayback.epoch() != at);
        at = CgImagePlayback.epoch();
        playback.play();
        assertTrue(CgImagePlayback.epoch() != at);
        image.release();
    }

    /** The player's "never": every picture shows its first frame, still. */
    @Test
    public void animationTurnedOffShowsTheFirstFrame() throws IOException {
        CgImage image = CgImages.of("off.webp", animation(8, 3, 0));
        assertTrue(image.ready());
        assertEquals(0, image.frameAt(90.0));
        int at = CgImagePlayback.epoch();
        CgGraphicsSettings.ANIMATE_PICTURES.var().set(CgVar.Source.CONSOLE, false);
        try {
            assertTrue("what was kept redraws", CgImagePlayback.epoch() != at);
            assertEquals(0, image.frameAt(90.15));
            assertFalse(image.animatingAt(90.15));
        } finally {
            CgGraphicsSettings.ANIMATE_PICTURES.var().clear(CgVar.Source.CONSOLE);
        }
        assertEquals("on again, the clock carried on", 1, image.frameAt(90.15));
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
