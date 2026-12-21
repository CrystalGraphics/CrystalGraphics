package com.crystalgraphics.easing;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Inertialization of plain values: the clock, the deficit and Unreal's quintic, on a scalar and a vector. */
public class CgInertializationTest {

    @Test
    public void theQuinticStartsAtTheOffsetAndEndsAtRestWithoutOvershooting() {
        assertEquals(10f, CgInertialization.inertialFloat(10f, 0f, 0f, 0.5f), 1e-6f);
        assertEquals(0f, CgInertialization.inertialFloat(10f, 0f, 0.5f, 0.5f), 0f);
        float previous = 10f;
        for (int i = 1; i <= 100; i++) {
            float x = CgInertialization.inertialFloat(10f, -30f, i * 0.005f, 0.5f);
            assertTrue("never below zero", x >= -1e-5f);
            assertTrue("never back up", x <= previous + 1e-5f);
            previous = x;
        }
        // Mirrored for a negative offset
        assertEquals(-CgInertialization.inertialFloat(4f, -6f, 0.1f, 0.4f), CgInertialization.inertialFloat(-4f, 6f, 0.1f, 0.4f), 0f);
        // A fast start shortens the end: -5·x0/v0 = 0.05 s
        assertEquals(0f, CgInertialization.inertialFloat(1f, -100f, 0.06f, 1f), 0f);
        assertEquals(0f, CgInertialization.inertialFloat(Float.NaN, 0f, 0.1f, 1f), 0f);
    }

    @Test
    public void aScalarJumpDecaysOverTheRequest() {
        CgInertialization smooth = new CgInertialization(1);
        assertFalse("nothing asked", smooth.update(1 / 60f, true));
        assertEquals(0f, smooth.offset(0), 0f);
        smooth.request(0.25f);
        assertTrue(smooth.update(1 / 60f, true));
        smooth.start(0, 80f, 0f);
        assertTrue(smooth.active());
        assertEquals(1 / 60f, smooth.elapsed(), 0f);
        assertEquals(CgInertialization.inertialFloat(80f, 0f, 1 / 60f, 0.25f), smooth.offset(0), 0f);
        float t = 1 / 60f;
        while (smooth.active()) {
            assertFalse("starts once", smooth.update(1 / 60f, true));
            t += 1 / 60f;
        }
        assertEquals(0.25f, t, 1 / 60f);
        assertEquals(0f, smooth.offset(0), 0f);
    }

    @Test
    public void aRequestWaitsUntilThereIsAFrameToTakeTheJumpFrom() {
        CgInertialization smooth = new CgInertialization(1);
        smooth.request(0.2f);
        assertFalse(smooth.update(0.01f, false));
        assertFalse("taken and dropped, as Unreal's queue", smooth.update(0.01f, true));
    }

    @Test
    public void requestsInOneFrameMergeToTheShortest() {
        CgInertialization smooth = new CgInertialization(1);
        smooth.request(0.4f);
        smooth.request(0.15f);
        smooth.request(0.4f);
        assertTrue(smooth.update(0f, true));
        assertEquals(0.15f, smooth.duration(), 0f);
    }

    @Test
    public void interruptionsRunShorterByTheDeficit() {
        CgInertialization smooth = new CgInertialization(1);
        smooth.request(0.5f);
        smooth.update(0.1f, true);                 // 0.4 left
        smooth.request(0.5f);
        smooth.update(0.1f, true);                 // first interruption: no deficit yet, but 0.4 is owed
        assertEquals(0.5f, smooth.duration(), 1e-6f);
        smooth.request(0.5f);
        smooth.update(0f, true);                   // owed and still interrupted: short by the 0.4 the last one lost
        assertEquals(0.5f - 0.4f, smooth.duration(), 1e-6f);
    }

    @Test
    public void aVectorDecaysPerComponent() {
        // A position that jumps from (0, 0) to (100, 40) while moving at (0, 300) px/s: x had no speed, y did
        CgInertialization smooth = new CgInertialization(2);
        smooth.request(0.3f);
        assertTrue(smooth.update(0f, true));
        smooth.start(0, 0f - 100f, 0f);
        smooth.start(1, 0f - 40f, 300f);
        float x = 100f + smooth.offset(0), y = 40f + smooth.offset(1);
        assertEquals(0f, x, 1e-4f);
        assertEquals(0f, y, 1e-4f);
        smooth.update(0.1f, true);
        assertEquals(100f + CgInertialization.inertialFloat(-100f, 0f, 0.1f, 0.3f), 100f + smooth.offset(0), 0f);
        assertEquals(40f + CgInertialization.inertialFloat(-40f, 300f, 0.1f, 0.3f), 40f + smooth.offset(1), 0f);
        assertTrue("each component on its own curve", smooth.offset(0) / -100f != smooth.offset(1) / -40f);
    }

    @Test
    public void clearDropsRequestsAndTheRunningOne() {
        CgInertialization smooth = new CgInertialization(1);
        smooth.request(0.3f);
        smooth.update(0f, true);
        smooth.request(0.3f);
        smooth.clear();
        assertFalse(smooth.active());
        assertFalse(smooth.update(0.01f, true));
    }
}
