package com.crystalgraphics.text.render;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

/**
 * A material's run uv: the 0 to 1 across the whole text that {@code cg_text_run_uv} reads, for a shadow as for the
 * letters (a shadow's own custom0 is spent, so its uv rides the paint rect).
 */
public class CgTextRunUvTest {

    private static final float[] OUT = new float[4];

    @Test
    public void aQuadAtTheOriginStartsAtZeroAndSpansItsShareOfTheText() {
        CgTextBatch.runUv(10f, 20f, 50f, 25f, 10f, 20f, 200f, 100f, OUT);
        assertArrayEquals(new float[]{0f, 0f, 0.25f, 0.25f}, OUT, 1e-6f);
    }

    @Test
    public void aQuadAtTheFarCornerEndsAtOne() {
        CgTextBatch.runUv(160f, 95f, 40f, 5f, 0f, 0f, 200f, 100f, OUT);
        assertEquals(1f, OUT[0] + OUT[2], 1e-6f);
        assertEquals(1f, OUT[1] + OUT[3], 1e-6f);
    }

    @Test
    public void anOffsetShadowGetsTheLettersUvWhenItsOriginMovesWithIt() {
        float[] letters = new float[4];
        CgTextBatch.runUv(30f, 40f, 12f, 16f, 10f, 20f, 200f, 100f, letters);
        // the shadow's quad is drawn 6 right and 4 down of the glyph, and its origin is moved by the same
        CgTextBatch.runUv(36f, 44f, 12f, 16f, 16f, 24f, 200f, 100f, OUT);
        assertArrayEquals(letters, OUT, 1e-6f);
    }

    @Test
    public void anEmptyTextDoesNotDivideByZero() {
        CgTextBatch.runUv(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, OUT);
        for (float v : OUT) assertEquals(0f, v, 0f);
    }
}
