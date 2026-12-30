package com.crystalgraphics.text.render;

import static org.junit.Assert.assertEquals;

import org.joml.Matrix4f;
import org.junit.Test;

/** A still bitmap glyph is drawn pixel for pixel, whatever fraction the pose's scale leaves on its size. */
public class CgTextBitmapScaleTest {

    private static float onScreen(float base, float sx, float sy, boolean moving) {
        Matrix4f pose = new Matrix4f().scaling(sx, sy, 1f);
        float px = CgTextRaster.screenPx(base, CgTextRaster.maxScale(pose), -1);
        return CgTextRaster.bitmapScale(base, px, pose, moving) * sx;
    }

    @Test
    public void aStillGlyphIsNotStretched() {
        assertEquals(1f, onScreen(10, 1.6667f, 1.6667f, false), 1e-5f);
        assertEquals(1f, onScreen(12, 1.3333f, 1.3333f, false), 1e-5f);
        assertEquals(1f, onScreen(13.3f, 1f, 1f, false), 1e-5f);
        assertEquals(1f, onScreen(13, 1f, 1f, false), 1e-5f);
    }

    @Test
    public void whatIsMeantToStretchStill() {
        assertEquals(16.667f / 16.75f, onScreen(10, 1.6667f, 1.6667f, true), 1e-3f);
        assertEquals(16.667f / 16.75f, onScreen(10, 1.6667f, 1f, false), 1e-3f);
        assertEquals(400f / 256f, onScreen(100, 4f, 4f, false), 1e-3f);
    }
}
