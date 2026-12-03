package com.crystalgraphics.render.ui.effect;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** A picture's field: the transform against Photocraft's own expectations, then the signed field's edge and range. */
public class CgAlphaDistanceFieldTest {

    @Test
    public void theTransformIsExact() {
        // Photocraft's edt_is_exact
        int w = 7, h = 5;
        boolean[] inside = new boolean[w * h];
        inside[2 * w + 3] = true;
        float[] d = CgAlphaDistanceField.edt(inside, w, h);
        assertEquals(0f, d[2 * w + 3], 0f);
        assertEquals(3f, d[2 * w + 6], 1e-6f);
        assertEquals((float) Math.sqrt(13), d[0], 1e-5f);
        assertEquals((float) Math.sqrt(8), d[4 * w + 5], 1e-5f);
    }

    @Test
    public void twoSeedsMeetHalfway() {
        // Photocraft's edt_two_seeds
        boolean[] inside = new boolean[10];
        inside[0] = inside[9] = true;
        assertArrayEquals(new float[]{0, 1, 2, 3, 4, 4, 3, 2, 1, 0}, CgAlphaDistanceField.edt(inside, 10, 1), 0f);
    }

    @Test
    public void anEdgeTexelPlacesTheEdgeByItsCoverage() {
        // A row: covered, a quarter covered, then empty. The edge is a quarter of the way into texel 3, at x = 3.25
        float[] cover = {1, 1, 1, 0.25f, 0, 0, 0};
        float[] d = CgAlphaDistanceField.signedDistance(cover, 7, 1);
        float[] fromEdge = {2.75f, 1.75f, 0.75f, -0.25f, -1.25f, -2.25f, -3.25f};   // 3.25 less each centre
        assertArrayEquals(fromEdge, d, 1e-6f);
        // Three quarters covered: the edge three quarters in, so its centre is a quarter texel inside
        assertEquals(0.25f, CgAlphaDistanceField.signedDistance(new float[]{1, 0.75f, 0}, 3, 1)[1], 1e-6f);
    }

    @Test
    public void aPictureIsShrunkPaddedAndEncodedAsAGlyphFieldIs() {
        int w = 64, h = 32;
        byte[] alpha = new byte[w * h];
        for (int y = 8; y < 24; y++) for (int x = 16; x < 48; x++) alpha[y * w + x] = (byte) 0xFF;
        CgAlphaDistanceField f = CgAlphaDistanceField.of(alpha, w, h, 32, 8f);
        assertEquals(2, f.scale());
        assertEquals(4, f.pad());
        assertEquals(32 + 8, f.width());
        assertEquals(16 + 8, f.height());
        // The rectangle's middle is deep inside, the padding's corner far outside, every channel alike
        int mid = (f.height() / 2 * f.width() + f.width() / 2) * 4;
        assertTrue("4 texels deep in a range of 8 saturates", (f.texels()[mid] & 0xFF) >= 0xEF);
        assertEquals(0, f.texels()[0]);
        for (int c = 1; c < 4; c++) assertEquals(f.texels()[mid], f.texels()[mid + c]);
        // Just inside the rectangle's left edge (picture x 16, texel 8 + pad 4): half a texel in, so 0.5 + 0.5 / 8
        int edge = ((f.height() / 2) * f.width() + 12) * 4;
        float v = (f.texels()[edge] & 0xFF) / 255f;
        assertTrue("inside, half a texel past the edge: " + v, Math.abs(v - (0.5f + 0.5f / 8f)) < 1.5f / 255f);
    }
}
