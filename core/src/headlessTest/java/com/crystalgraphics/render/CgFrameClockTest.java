package com.crystalgraphics.render;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** The frame interval and the predicted present, on a driven clock. */
public class CgFrameClockTest {

    private double at;

    @Before
    public void fresh() {
        CgFrameClock.reset();
    }

    @After
    public void restore() {
        CgFrameClock.reset();
    }

    private void frames(int count, double step) {
        for (int i = 0; i < count; i++) {
            at += step;
            CgFrameClock.set(at);
            CgFrameClock.advance();
        }
    }

    @Test
    public void sixtyHertzBeforeTwoFrames() {
        assertEquals(1 / 60.0, CgFrameClock.interval(), 1e-12);
        frames(1, 0.1);
        assertEquals("one frame has no step", 1 / 60.0, CgFrameClock.interval(), 1e-12);
    }

    @Test
    public void theIntervalSettlesOnTheFramesRate() {
        frames(80, 1 / 144.0);
        assertEquals(1 / 144.0, CgFrameClock.interval(), 1e-5);
        frames(80, 1 / 30.0);
        assertEquals("a slower rate, held, is taken", 1 / 30.0, CgFrameClock.interval(), 1e-4);
    }

    @Test
    public void aLoneHitchLeavesTheIntervalAlone() {
        frames(80, 1 / 60.0);
        double before = CgFrameClock.interval();
        frames(1, 0.25);
        assertEquals(before, CgFrameClock.interval(), 1e-12);
        frames(1, 1 / 60.0);
        assertEquals(before, CgFrameClock.interval(), 1e-6);
    }

    @Test
    public void thePresentIsOneIntervalAfterTheFrame() {
        frames(80, 1 / 120.0);
        assertEquals(CgFrameClock.seconds() + CgFrameClock.interval(), CgFrameClock.presentSeconds(), 1e-12);
        assertTrue(CgFrameClock.presentSeconds() > CgFrameClock.seconds());
    }

    @Test
    public void aFrameThatDoesNotMoveTheTimeTeachesNothing() {
        frames(80, 1 / 60.0);
        double before = CgFrameClock.interval();
        frames(5, 0);
        assertEquals(before, CgFrameClock.interval(), 1e-12);
    }
}
