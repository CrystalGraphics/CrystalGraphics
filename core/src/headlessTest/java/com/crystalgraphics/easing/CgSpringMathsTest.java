package com.crystalgraphics.easing;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** The spring at any time against Flutter's own spring tests, its settle time, and the spring easing. */
public class CgSpringMathsTest {

    /** Flutter's {@code SpringDescription.withDampingRatio}. */
    private static double damping(double mass, double stiffness, double ratio) {
        return ratio * 2 * Math.sqrt(mass * stiffness);
    }

    /** A Flutter {@code SpringSimulation} from {@code start} to {@code end}: the target plus the displacement. */
    private static double x(double damping, double start, double end, double t) {
        return end + CgSmoothing.springPosition(1, 100, damping, start - end, 0, t);
    }

    private static double dx(double damping, double start, double end, double t) {
        return CgSmoothing.springVelocity(1, 100, damping, start - end, 0, t);
    }

    @Test
    public void criticalMatchesFlutter() {
        double c = damping(1, 100, 1);
        assertEquals(0, x(c, 0, 500, 0), 1e-9);
        assertEquals(0, dx(c, 0, 500, 0), 1e-9);
        assertEquals(356, Math.floor(x(c, 0, 500, 0.25)), 0);
        assertEquals(479, Math.floor(x(c, 0, 500, 0.50)), 0);
        assertEquals(497, Math.floor(x(c, 0, 500, 0.75)), 0);
        assertEquals(1026, Math.floor(dx(c, 0, 500, 0.25)), 0);
        assertEquals(168, Math.floor(dx(c, 0, 500, 0.50)), 0);
        assertEquals(20, Math.floor(dx(c, 0, 500, 0.75)), 0);
        assertTrue(Math.abs(x(c, 0, 500, 1.5) - 500) < 1);
        assertTrue(dx(c, 0, 500, 1.5) < 0.1);
    }

    @Test
    public void overdampedMatchesFlutter() {
        double c = damping(1, 100, 1.25);
        assertEquals(0, x(c, 0, 500, 0), 1e-9);
        assertEquals(0, dx(c, 0, 500, 0), 1e-9);
        assertEquals(445, Math.floor(x(c, 0, 500, 0.5)), 0);
        assertEquals(495, Math.floor(x(c, 0, 500, 1.0)), 0);
        assertEquals(499, Math.floor(x(c, 0, 500, 1.5)), 0);
        assertEquals(273, Math.floor(dx(c, 0, 500, 0.5)), 0);
        assertEquals(22, Math.floor(dx(c, 0, 500, 1.0)), 0);
        assertEquals(1, Math.floor(dx(c, 0, 500, 1.5)), 0);
    }

    @Test
    public void underdampedMatchesFlutter() {
        double c = damping(1, 100, 0.25);
        assertEquals(0, x(c, 0, 300, 0), 1e-9);
        assertEquals(0, dx(c, 0, 300, 0), 1e-9);
        assertEquals(325, Math.floor(x(c, 0, 300, 1.0)), 0);      // overshot, coming back
        assertEquals(-65, Math.floor(dx(c, 0, 300, 1.0)), 0);
        assertEquals(0, Math.floor(dx(c, 0, 300, 6.0)), 0);
        assertEquals(299, Math.floor(x(c, 0, 300, 6.0)), 0);
    }

    @Test
    public void settledStaysSettled() {
        double[][] cases = {
                {1, 100, damping(1, 100, 1), -500, 0},          // Flutter's critical case
                {1, 100, damping(1, 100, 1.25), -500, 0},
                {1, 100, damping(1, 100, 0.25), -300, 0},
                {1, 170, 26, 300, -1200},                          // flung toward rest, overshooting
                {1, 100, damping(1, 100, 1), 0.001, 40},          // critical, rising before it falls
                {2, 50, 1, 10, 0},                                 // barely damped
        };
        for (double[] k : cases) {
            double settle = CgSmoothing.springSettleTime(k[0], k[1], k[2], k[3], k[4], 0.01, 0.01);
            assertTrue("finite", settle > 0 && settle < 1e4);
            for (int i = 0; i <= 2000; i++) {
                double t = settle + i * 0.005;
                assertTrue("within the distance at " + t, Math.abs(CgSmoothing.springPosition(k[0], k[1], k[2], k[3], k[4], t)) <= 0.01);
                assertTrue("within the speed at " + t, Math.abs(CgSmoothing.springVelocity(k[0], k[1], k[2], k[3], k[4], t)) <= 0.01);
            }
        }
        assertTrue("Flutter's critical case is done by 1.6 s", CgSmoothing.springSettleTime(1, 100, 20, -500, 0, 0.01, 0.01) < 2.2);
        assertEquals(0, CgSmoothing.springSettleTime(1, 100, 20, 0, 0, 0.01, 0.01), 0);
        assertEquals(Double.POSITIVE_INFINITY, CgSmoothing.springSettleTime(1, 100, 0, 1, 0, 0.01, 0.01), 0);
    }

    @Test
    public void aDampingRatioOfOneThroughARootIsCritical() {
        double c = damping(1, 3, 1);        // sqrt(3) * 2, squared, lands a hair off 12
        double critical = 3 + CgSmoothing.springPosition(1, 3, c, -3, 0, 0.7);
        double nudged = 3 + CgSmoothing.springPosition(1, 3, c * (1 - 1e-9), -3, 0, 0.7);
        assertEquals(nudged, critical, 1e-6);
    }

    @Test
    public void bounceMapsAsSwiftUIDoes() {
        assertEquals(1, CgEasings.dampingRatio(0), 0);
        assertEquals(0.7, CgEasings.dampingRatio(0.3), 1e-12);
        assertEquals(2, CgEasings.dampingRatio(-0.5), 1e-12);
        assertEquals(0.05, CgEasings.dampingRatio(1), 0);
        assertEquals(20, CgEasings.dampingRatio(-1), 1e-9);
    }

    @Test
    public void theSpringEasingSettlesByTheEndAndLandsOnOne() {
        for (double bounce : new double[]{-0.5, 0, 0.2, 0.5, 0.9}) {
            CgSpringEasing spring = CgEasings.spring(bounce);
            assertEquals(0, spring.ease(0), 0);
            assertEquals(1, spring.ease(1), 0);
            assertEquals("settled by the end: " + bounce, 1, spring.ease(0.9999), 1.1e-3);
            assertEquals(0, spring.velocity(0), 1e-12);
        }
    }

    @Test
    public void bounceZeroNeverOvershootsAndBounceDoes() {
        CgSpringEasing settle = CgEasings.spring(0), lively = CgEasings.spring(0.5);
        double previous = 0, peak = 0;
        for (int i = 1; i <= 1000; i++) {
            double p = i / 1000.0, k = settle.ease(p);
            assertTrue(k >= previous - 1e-12);
            assertTrue(k <= 1 + 1e-12);
            previous = k;
            peak = Math.max(peak, lively.ease(p));
        }
        assertTrue("overshoots", peak > 1.05);
    }

    @Test
    public void aStartingVelocityIsKeptAndStillSettles() {
        CgSpringEasing carried = CgEasings.spring(0.2, 3);
        assertEquals(3, carried.velocity(0), 1e-9);
        assertEquals(1, carried.ease(0.9999), 1e-3);
        CgSpringEasing backwards = CgEasings.spring(0, -2);
        assertTrue("first moves the wrong way", backwards.ease(0.02) < 0);
        assertEquals(1, backwards.ease(0.9999), 1e-3);
    }

    @Test
    public void theSpringEasingsSlopeIsItsDerivative() {
        CgSpringEasing spring = CgEasings.spring(0.3, 1.5);
        for (int i = 1; i < 100; i++) {
            double p = i / 100.0, h = 1e-6;
            double measured = (spring.ease(p + h) - spring.ease(p - h)) / (2 * h);
            assertEquals(measured, spring.velocity(p), 1e-4 * Math.max(1, Math.abs(measured)));
        }
    }
}
