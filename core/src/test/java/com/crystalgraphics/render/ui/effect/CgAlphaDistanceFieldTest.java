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
        CgAlphaDistanceField f = CgAlphaDistanceField.of(alpha, w, h, 32, 8f, false);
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

    @Test
    public void aSlantedEdgeIsAsSmoothAsAStraightOne() {
        // A half-plane turned 15 and 30 degrees, each texel's coverage box-filtered from 12 x 12 samples: near the edge,
        // every texel's distance is the true one to within a quarter texel. Placing the edge along the way to the
        // nearest edge texel rather than across the edge's own direction was 0.76 texels out at 15 degrees.
        for (int degrees : new int[]{15, 30}) {
            double t = Math.toRadians(degrees), nx = Math.cos(t), ny = Math.sin(t);
            double edge = N / 2.0 * nx + N / 2.0 * ny + 0.3;
            float worst = worst((x, y) -> x * nx + y * ny < edge, (x, y) -> edge - (x * nx + y * ny), 4.0);
            assertTrue(degrees + " degrees, " + worst + " texels out", worst < 0.25f);
        }
    }

    @Test
    public void aDiagonalEdgeSitsWhereItsCornerOfCoverageSaysNotLinearly() {
        // At 45 degrees a texel's coverage is a corner triangle or a band: where the edge lies is the corner's square
        // root, not linear in the coverage. Within 0.06 texels (a linear offset is 0.074 out)
        double s = Math.sqrt(0.5), edge = N * s + 0.3;
        float worst = worst((x, y) -> (x + y) * s < edge, (x, y) -> edge - (x + y) * s, 4.0);
        assertTrue(worst + " texels out", worst < 0.06f);
    }

    @Test
    public void aDiscsEdgeIsRoundAllTheWay() {
        // Every direction of edge at once: within 0.3 texels of the true distance near it (0.95 out before)
        double r = 14.3, c = N / 2.0 + 0.2;
        float worst = worst((x, y) -> Math.hypot(x - c, y - c) < r, (x, y) -> r - Math.hypot(x - c, y - c), 4.0);
        assertTrue(worst + " texels out", worst < 0.3f);
    }

    private static final int N = 48, SAMPLES = 12;

    private interface Shape {
        boolean inside(double x, double y);
    }

    private interface Distance {
        double to(double x, double y);
    }

    /** The largest error of the signed field of {@code shape}, box-filtered, over texels within {@code band} of its edge. */
    private static float worst(Shape shape, Distance truth, double band) {
        float[] cover = new float[N * N];
        for (int y = 0; y < N; y++) {
            for (int x = 0; x < N; x++) {
                int in = 0;
                for (int sy = 0; sy < SAMPLES; sy++) {
                    for (int sx = 0; sx < SAMPLES; sx++) {
                        if (shape.inside(x + (sx + 0.5) / SAMPLES - 0.5, y + (sy + 0.5) / SAMPLES - 0.5)) in++;
                    }
                }
                cover[y * N + x] = in / (float) (SAMPLES * SAMPLES);
            }
        }
        float[] d = CgAlphaDistanceField.signedDistance(cover, N, N);
        float worst = 0f;
        for (int y = 4; y < N - 4; y++) {
            for (int x = 4; x < N - 4; x++) {
                double expected = truth.to(x, y);
                if (Math.abs(expected) <= band) worst = Math.max(worst, (float) Math.abs(d[y * N + x] - expected));
            }
        }
        return worst;
    }

    @Test
    public void aSmallPicturesSlantedEdgeStaysStraightDrawnLarge() {
        // 16 pixels, an antialiased edge at 20 degrees, built at 8 times its size as a picture drawn at 800%
        int w = 16, texels = 128;
        double angle = Math.toRadians(20), nx = Math.cos(angle), ny = Math.sin(angle);
        byte[] alpha = new byte[w * w];
        for (int y = 0; y < w; y++) {
            for (int x = 0; x < w; x++) {
                double d = (x + 0.5 - 8) * nx + (y + 0.5 - 8) * ny;
                alpha[y * w + x] = (byte) Math.round(Math.max(0, Math.min(1, 0.5 - d)) * 255);
            }
        }
        CgAlphaDistanceField f = CgAlphaDistanceField.of(alpha, w, w, texels, 48f, true);
        float k = (float) texels / w, worst = 0f;
        for (int ty = 16; ty < texels - 16; ty++) {
            for (int tx = 16; tx < texels - 16; tx++) {
                double want = -(((tx + 0.5) / k - 8) * nx + ((ty + 0.5) / k - 8) * ny) * k;
                if (Math.abs(want) > 6) continue;
                int i = ((ty + f.pad()) * f.width() + tx + f.pad()) * 4;
                float got = ((f.texels()[i] & 0xFF) / 255f - 0.5f) * f.range();
                worst = Math.max(worst, (float) Math.abs(got - want));
            }
        }
        // An eighth of a picture pixel: a soft edge drawn bilinearly wanders that far from the ideal line itself.
        // Enlarged without the half-alpha edge, the field was off by over 5 texels
        assertTrue("the edge within a texel of the line at 8x, worst " + worst, worst < 1f);
    }
}
