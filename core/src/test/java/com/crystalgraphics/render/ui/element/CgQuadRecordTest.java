package com.crystalgraphics.render.ui.element;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The glyph quad record's layout, which {@code quad.glsl} reads. */
public class CgQuadRecordTest {

    /** A step's index sits in {@code right}'s std430 tail, so every quad carries one at no size. */
    @Test
    public void theStepIndexCostsNoSize() {
        assertEquals(36, CgQuadRecord.FLOATS);
        assertEquals(CgQuadRecord.UP + 3, CgQuadRecord.PAINT_ASPECT);
        assertEquals(CgQuadRecord.RIGHT + 3, CgQuadRecord.STEP);
        assertEquals(CgQuadRecord.STEP + 1, CgQuadRecord.UP);
    }
}
