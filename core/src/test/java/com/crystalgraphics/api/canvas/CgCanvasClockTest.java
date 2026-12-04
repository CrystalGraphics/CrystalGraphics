package com.crystalgraphics.api.canvas;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import com.crystalgraphics.render.CgFrameClock;

import org.junit.Test;

/**
 * A UI canvas records with the frame's time, as a world pass does: a material reading {@code CG_TIME} animates in it.
 * Its layers take the canvas's time as they are placed, which needs a device to show.
 */
public class CgCanvasClockTest {

    @Test
    public void aCanvasRecordsWithTheFrameClock() {
        CgFrameClock.advance();
        double now = CgFrameClock.seconds();
        assumeTrue("the clock has moved since start", now > 0.0);
        CgCanvas canvas = new CgCanvasRecorder().begin(64, 64);
        assertEquals("the canvas's camera", now, canvas.camera.time(), 0.0);
    }
}
