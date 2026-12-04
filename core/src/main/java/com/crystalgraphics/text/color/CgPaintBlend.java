package com.crystalgraphics.text.color;

/**
 * W3C Compositing and Blending over premultiplied RGBA floats, for HarfBuzz's composite modes.
 *
 * <pre>{@code
 * CgPaintBlend.composite(CgPaintBlend.SRC_IN, source, backdrop);   // backdrop takes the result
 * }</pre>
 */
final class CgPaintBlend {

    // hb_paint_composite_mode_t, in its order
    static final int CLEAR = 0, SRC = 1, DEST = 2, SRC_OVER = 3, DEST_OVER = 4, SRC_IN = 5, DEST_IN = 6, SRC_OUT = 7,
            DEST_OUT = 8, SRC_ATOP = 9, DEST_ATOP = 10, XOR = 11, PLUS = 12, SCREEN = 13, OVERLAY = 14, DARKEN = 15,
            LIGHTEN = 16, COLOR_DODGE = 17, COLOR_BURN = 18, HARD_LIGHT = 19, SOFT_LIGHT = 20, DIFFERENCE = 21,
            EXCLUSION = 22, MULTIPLY = 23, HSL_HUE = 24, HSL_SATURATION = 25, HSL_COLOR = 26, HSL_LUMINOSITY = 27;

    private CgPaintBlend() {
    }

    static void composite(int mode, float[] source, float[] backdrop) {
        float[] cs = new float[3], cb = new float[3], mixed = new float[3];
        for (int at = 0; at < backdrop.length; at += 4) {
            float sa = source[at + 3], ba = backdrop[at + 3];
            if (mode >= SCREEN) {
                for (int c = 0; c < 3; c++) {
                    cs[c] = sa > 0f ? source[at + c] / sa : 0f;
                    cb[c] = ba > 0f ? backdrop[at + c] / ba : 0f;
                }
                blend(mode, cs, cb, mixed);
                for (int c = 0; c < 3; c++) {
                    backdrop[at + c] = source[at + c] * (1f - ba) + backdrop[at + c] * (1f - sa) + sa * ba * mixed[c];
                }
                backdrop[at + 3] = sa + ba - sa * ba;
                continue;
            }
            // Porter-Duff: result = source * fs + backdrop * fb
            float fs, fb;
            switch (mode) {
                case CLEAR -> { fs = 0f; fb = 0f; }
                case SRC -> { fs = 1f; fb = 0f; }
                case DEST -> { fs = 0f; fb = 1f; }
                case SRC_OVER -> { fs = 1f; fb = 1f - sa; }
                case DEST_OVER -> { fs = 1f - ba; fb = 1f; }
                case SRC_IN -> { fs = ba; fb = 0f; }
                case DEST_IN -> { fs = 0f; fb = sa; }
                case SRC_OUT -> { fs = 1f - ba; fb = 0f; }
                case DEST_OUT -> { fs = 0f; fb = 1f - sa; }
                case SRC_ATOP -> { fs = ba; fb = 1f - sa; }
                case DEST_ATOP -> { fs = 1f - ba; fb = sa; }
                case XOR -> { fs = 1f - ba; fb = 1f - sa; }
                case PLUS -> { fs = 1f; fb = 1f; }
                default -> { fs = 1f; fb = 1f - sa; }
            }
            for (int c = 0; c < 4; c++) {
                backdrop[at + c] = Math.min(1f, source[at + c] * fs + backdrop[at + c] * fb);
            }
        }
    }

    private static void blend(int mode, float[] cs, float[] cb, float[] out) {
        switch (mode) {
            case HSL_HUE -> setLum(setSat(cs, sat(cb), out), lum(cb), out);
            case HSL_SATURATION -> setLum(setSat(cb, sat(cs), out), lum(cb), out);
            case HSL_COLOR -> setLum(cs, lum(cb), out);
            case HSL_LUMINOSITY -> setLum(cb, lum(cs), out);
            default -> {
                for (int c = 0; c < 3; c++) out[c] = separable(mode, cs[c], cb[c]);
            }
        }
    }

    private static float separable(int mode, float s, float b) {
        return switch (mode) {
            case SCREEN -> b + s - b * s;
            case OVERLAY -> separable(HARD_LIGHT, b, s);
            case DARKEN -> Math.min(b, s);
            case LIGHTEN -> Math.max(b, s);
            case COLOR_DODGE -> b == 0f ? 0f : s >= 1f ? 1f : Math.min(1f, b / (1f - s));
            case COLOR_BURN -> b >= 1f ? 1f : s <= 0f ? 0f : 1f - Math.min(1f, (1f - b) / s);
            case HARD_LIGHT -> s <= 0.5f ? b * 2f * s : b + (2f * s - 1f) - b * (2f * s - 1f);
            case SOFT_LIGHT -> {
                if (s <= 0.5f) yield b - (1f - 2f * s) * b * (1f - b);
                float d = b <= 0.25f ? ((16f * b - 12f) * b + 4f) * b : (float) Math.sqrt(b);
                yield b + (2f * s - 1f) * (d - b);
            }
            case DIFFERENCE -> Math.abs(b - s);
            case EXCLUSION -> b + s - 2f * b * s;
            case MULTIPLY -> b * s;
            default -> s;
        };
    }

    private static float lum(float[] c) {
        return 0.3f * c[0] + 0.59f * c[1] + 0.11f * c[2];
    }

    private static float sat(float[] c) {
        return Math.max(c[0], Math.max(c[1], c[2])) - Math.min(c[0], Math.min(c[1], c[2]));
    }

    /** {@code c} with saturation {@code s}, into {@code out}. */
    private static float[] setSat(float[] c, float s, float[] out) {
        float max = Math.max(c[0], Math.max(c[1], c[2])), min = Math.min(c[0], Math.min(c[1], c[2]));
        for (int i = 0; i < 3; i++) out[i] = max > min ? (c[i] - min) * s / (max - min) : 0f;
        return out;
    }

    /** {@code c} with luminosity {@code l}, into {@code out}, which may be {@code c}. */
    private static void setLum(float[] c, float l, float[] out) {
        float d = l - lum(c);
        float r = c[0] + d, g = c[1] + d, b = c[2] + d;
        float lum = 0.3f * r + 0.59f * g + 0.11f * b;
        float min = Math.min(r, Math.min(g, b)), max = Math.max(r, Math.max(g, b));
        if (min < 0f) {
            r = lum + (r - lum) * lum / (lum - min);
            g = lum + (g - lum) * lum / (lum - min);
            b = lum + (b - lum) * lum / (lum - min);
        }
        if (max > 1f) {
            r = lum + (r - lum) * (1f - lum) / (max - lum);
            g = lum + (g - lum) * (1f - lum) / (max - lum);
            b = lum + (b - lum) * (1f - lum) / (max - lum);
        }
        out[0] = r;
        out[1] = g;
        out[2] = b;
    }
}
