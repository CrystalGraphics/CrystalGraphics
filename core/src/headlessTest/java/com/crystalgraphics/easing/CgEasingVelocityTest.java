package com.crystalgraphics.easing;

import org.junit.Test;

import java.lang.management.ManagementFactory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Every curve's slope, steps, the retarget, and evaluation allocating nothing. */
public class CgEasingVelocityTest {

    private static double measured(CgEasing easing, double p) {
        double h = 1e-4;     // above the solve's precision, below the curve's bend
        return (easing.ease(p + h) - easing.ease(p - h)) / (2 * h);
    }

    @Test
    public void aBeziersSlopeIsItsDerivative() {
        for (CgCubicBezier curve : new CgCubicBezier[]{CgEasings.EASE, CgEasings.EASE_IN, CgEasings.EASE_OUT,
                CgEasings.EASE_IN_OUT, CgEasings.cubicBezier(0.3, -0.6, 0.6, 1.8)}) {
            for (int i = 1; i < 50; i++) {
                double p = i / 50.0;
                assertEquals(curve + " at " + p, measured(curve, p), curve.velocity(p), 1e-5);
            }
        }
    }

    @Test
    public void aBeziersSlopeAtItsEnds() {
        // Chromium: the line to the nearest control point is the tangent
        assertEquals(0.1 / 0.25, CgEasings.EASE.velocity(0), 1e-9);
        assertEquals("both derivatives 0: Chromium answers 0", 0, CgEasings.EASE_IN.velocity(1), 0);
        assertEquals(0, CgEasings.EASE.velocity(1.5), 0);
    }

    @Test
    public void aBezierWhoseXIsLinearEasesByItsY() {
        CgCubicBezier smooth = CgEasings.cubicBezier(1 / 3.0, 0, 2 / 3.0, 1);   // y = 3t² − 2t³, x = t
        assertEquals(0.15625, smooth.ease(0.25), 1e-12);
        assertEquals(1.125, smooth.velocity(0.25), 1e-9);
    }

    @Test
    public void straightCurvesKnowTheirSlopes() {
        assertEquals(90, CgEasings.linear(10, 100).velocity(0.4), 0);
        assertEquals(0, CgEasings.linear(42).velocity(0.4), 0);
        CgEasing stops = CgEasings.linear(0, 0, 0.25, 0.8, 1, 1);
        assertEquals(3.2, stops.velocity(0.1), 1e-12);
        assertEquals(0.2 / 0.75, stops.velocity(0.5), 1e-12);
        assertEquals("a lambda's is measured", 1, ((CgEasing) t -> t).velocity(0.5), 1e-9);
    }

    @Test
    public void stepsKeepCssEasingsAlgorithm() {
        CgStepsEasing end = CgEasings.steps(4, CgStepsEasing.Jump.END);
        assertEquals(0, end.ease(0), 0);
        assertEquals(0.25, end.ease(0.3), 0);
        assertEquals(0.75, end.ease(0.99), 0);
        assertEquals(1, end.ease(1), 0);
        CgStepsEasing both = CgEasings.steps(4, CgStepsEasing.Jump.BOTH);
        assertEquals(0.2, both.ease(0), 1e-12);
        assertEquals(0.8, both.ease(0.99), 1e-12);
        CgStepsEasing none = CgEasings.steps(3, CgStepsEasing.Jump.NONE);
        assertEquals(0, none.ease(0.2), 0);
        assertEquals(0.5, none.ease(0.5), 0);
        assertEquals(1, none.ease(0.9), 0);
        assertEquals(1, CgEasings.steps(1, CgStepsEasing.Jump.START).ease(0), 0);
        assertEquals(0, both.velocity(0.5), 0);
    }

    @Test(expected = IllegalArgumentException.class)
    public void jumpNoneNeedsTwoSteps() {
        CgEasings.steps(1, CgStepsEasing.Jump.NONE);
    }

    @Test
    public void aRetargetLeavesAtTheOldSpeed() {
        // Chromium: slope = velocity · duration / distance, through the first control point
        CgCubicBezier next = CgEasings.retarget(CgEasings.EASE_IN_OUT, 1800, 600, 0.25);
        assertEquals(1800 * 0.25 / 600, next.velocity(0), 1e-9);
        assertEquals(1, next.ease(1), 0);
        assertEquals(1000, CgEasings.withInitialSlope(CgEasings.EASE_IN_OUT, 5000).velocity(0), 1e-6);
        assertEquals(-0.5, CgEasings.retarget(CgEasings.EASE_IN_OUT, -1200, 600, 0.25).velocity(0), 1e-9);
        assertTrue(CgEasings.retarget(CgEasings.EASE_IN_OUT, 10, 0, 0.25) == CgEasings.EASE_IN_OUT);
    }

    @Test
    public void namedEasingsKeepTheirIndices() {
        assertEquals(CgEasings.EASE_IN_OUT, CgEasings.byIndex(CgEasings.indexOf(CgEasings.EASE_IN_OUT)));
        assertTrue(CgEasings.indexOf(CgEasings.EASE) >= 0);
        assertTrue(CgEasings.indexOf(CgEasings.LINEAR) >= 0);
    }

    @Test
    public void evaluatingAllocatesNothing() {
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        CgSpringEasing spring = CgEasings.spring(0.3, 1.2);
        CgCubicBezier bezier = CgEasings.retarget(CgEasings.EASE_IN_OUT, 1800, 600, 0.25);
        CgStepsEasing steps = CgEasings.steps(5, CgStepsEasing.Jump.BOTH);
        double sink = 0;
        for (int warm = 0; warm < 3; warm++) {
            long before = threads.getCurrentThreadAllocatedBytes();
            for (int i = 0; i < 200_000; i++) {
                double p = (i % 1000) / 1000.0;
                sink += spring.ease(p) + spring.velocity(p) + bezier.ease(p) + bezier.velocity(p) + steps.ease(p)
                        + CgSmoothing.springPosition(1, 170, 26, 300, -1200, p);
            }
            long allocated = threads.getCurrentThreadAllocatedBytes() - before;
            if (warm == 2) assertTrue("allocated " + allocated + " bytes", allocated < 1024);
        }
        assertTrue(Double.isFinite(sink));
    }
}
