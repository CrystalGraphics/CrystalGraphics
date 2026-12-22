package com.crystalgraphics.api.canvas;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.joml.Matrix3f;
import org.junit.Test;

public class CgPlaneClipTest {

    private final CgPlaneClip clip = new CgPlaneClip();

    /** A floor through (960, 900) of a 1920 by 1080 target, tilted 70 degrees and seen from 1500 units away. */
    private static Matrix3f floor() {
        float sin = (float) Math.sin(Math.toRadians(70)), cos = (float) Math.cos(Math.toRadians(70)), eye = 1500f;
        return new Matrix3f(1f, 0f, 0f, -960f * sin / eye, cos - 900f * sin / eye, -sin / eye, 960f, 900f, 1f);
    }

    private boolean cut(Matrix3f to, float x, float y, float w, float h) {
        return clip.cut(to, x, y, w, h, 0f, 0f, 1920f, 1080f);
    }

    @Test
    public void aPlaneWhollyShownIsKeptWhole() {
        assertTrue(cut(floor(), -300f, -300f, 600f, 600f));
        assertFalse(clip.cropped);
        assertEquals(-300f, clip.x0, 0f);
        assertEquals(300f, clip.y1, 0f);
    }

    @Test
    public void whatRunsPastTheTargetIsCutWhereTheTargetEnds() {
        assertTrue(cut(floor(), -1400f, -1400f, 2800f, 2800f));
        assertTrue(clip.cropped);
        assertEquals(-1400f, clip.y0, 0f);
        // The near bound shows on the target's bottom edge
        Matrix3f to = floor();
        float w = to.m02 * 0f + to.m12 * clip.y1 + to.m22;
        assertEquals(1080f, (to.m11 * clip.y1 + to.m21) / w, 0.5f);
        assertTrue("magnified " + clip.magnification(), clip.magnification() < 1.5f);
    }

    @Test
    public void aPlaneRunningBehindTheEyeIsStillBounded() {
        assertTrue(cut(floor(), -5000f, -5000f, 10000f, 10000f));
        assertTrue("near edge " + clip.y1, clip.y1 < 500f);
    }

    @Test
    public void aPlaneOffTheTargetShowsNothing() {
        assertFalse(cut(new Matrix3f().m20(3000f), 0f, 0f, 100f, 100f));
    }

    @Test
    public void withNothingToCutByOnlyTheEyeCuts() {
        float none = Float.MAX_VALUE;
        assertTrue(clip.cut(floor(), -300f, -300f, 600f, 600f, -none, -none, none, none));
        assertFalse(clip.cropped);
    }
}
