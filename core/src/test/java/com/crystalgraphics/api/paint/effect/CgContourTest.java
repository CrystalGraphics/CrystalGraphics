package com.crystalgraphics.api.paint.effect;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Contours and the effect's light. */
public class CgContourTest {

    @Test
    public void aSplinePassesThroughItsPointsAndStaysInRange() {
        for (String name : new String[]{"linear", "cone", "cone-inverted", "gaussian", "half-round", "ring",
                "ring-double", "rolling-slope", "rounded-steps", "sawtooth", "cove-deep", "cove-shallow"}) {
            CgContour c = CgContour.named(name);
            for (int i = 0; i < c.size(); i++) {
                // Two points a hair apart are a jump, which a table of 256 cannot sit on
                if (i > 0 && c.in(i) - c.in(i - 1) < 0.02f || i + 1 < c.size() && c.in(i + 1) - c.in(i) < 0.02f) continue;
                assertEquals(name + " at " + c.in(i), c.out(i), c.at(c.in(i)), 0.03f);
            }
            for (float v : c.table()) assertTrue(name, v >= 0f && v <= 1f);
        }
        assertEquals("a straight line", 0.3f, CgContour.LINEAR.at(0.3f), 1e-4f);
    }

    @Test
    public void aCornerBreaksTheCurve() {
        CgContour smooth = CgContour.of(0, 0, 0.5f, 1, 1, 0), sharp = smooth.corners(1);
        assertEquals("a corner leaves straight sides", 0.5f, sharp.at(0.25f), 0.01f);
        assertTrue("through it the spline bulges", smooth.at(0.25f) > 0.65f);
    }

    @Test
    public void textRoundTrips() {
        CgContour own = CgContour.of(0, 0, 0.5f, 1, 1, 0).corners(1);
        assertEquals(CgContour.CONE, own);
        CgContour other = CgContour.parse("0 0, 30% 80% corner, 1 0.2");
        assertEquals(other, CgContour.parse(other.text()));
        assertEquals("ring", CgContour.RING.text());
        assertNull(CgContour.parse("0 0"));
        assertNull(CgContour.parse("0 0, 2 1"));
        assertNull(CgContour.parse("nothing"));
        assertThrows(IllegalArgumentException.class, () -> CgContour.of(0.5f, 0, 0.2f, 1));
    }

    @Test
    public void aStepCastByTheLightTurnsWithIt() {
        CgEffect effect = CgEffect.of(CgEffect.dropShadow("cast").distance(10f), CgEffect.fill("fill"));
        CgEffect.Step cast = effect.steps().get(0);
        // Photoshop's 120 degrees, from the upper left: the shadow falls right and down
        assertEquals(5f, cast.offsetX(), 1e-3f);
        assertEquals(8.6603f, cast.offsetY(), 1e-3f);
        CgEffect above = effect.light(90f, 30f);
        assertEquals(0f, above.steps().get(0).offsetX(), 1e-3f);
        assertEquals(10f, above.steps().get(0).offsetY(), 1e-3f);
        assertEquals("a light a step does not follow changes only the light", 5f,
                CgEffect.of(CgEffect.dropShadow("own").offset(5f, 5f)).light(90f, 30f).steps().get(0).offsetX(), 0f);
        assertEquals("reach follows the cast", 10f, above.reach(), 1e-3f);
    }

    @Test
    public void contourAndNoiseAreAShadows() {
        assertThrows(IllegalArgumentException.class, () -> CgEffect.fill("f").contour(CgContour.RING).build());
        assertThrows(IllegalArgumentException.class, () -> CgEffect.outerGlow("g").distance(3f).build());
        assertThrows(IllegalArgumentException.class, () -> CgEffect.dropShadow("d").offset(1, 1).distance(3f).build());
        assertNull("a linear contour is none", CgEffect.outerGlow("g").contour(CgContour.LINEAR).build().contour());
    }
}
