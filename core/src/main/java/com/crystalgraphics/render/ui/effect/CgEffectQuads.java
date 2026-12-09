package com.crystalgraphics.render.ui.effect;

import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.api.paint.effect.CgEffect;
import com.crystalgraphics.api.paint.effect.CgEffectPaint;
import com.crystalgraphics.text.render.CgTextGamma;
import com.crystalgraphics.text.render.CgTextMaterials;

import java.util.List;

/**
 * The quad contract of {@code shaders/ui/primitives/text.glsl}, the primitive every distance-field shape draws through:
 * what a {@link CgEffect} step's {@code CgQuadRecord} carries, for text's glyphs and a picture's silhouette alike.
 *
 * <pre>{@code
 * q[CUSTOM0 + 3] = CgEffectQuads.KIND_FIELD_OUTER;                                  // a shadow or glow from the field
 * q[CUSTOM1 + 1] = CgEffectQuads.alignCode(CgEffectQuads.alignOf(stroke), round);   // a stroke's align and join
 * int argb = CgEffectQuads.stepArgb(tint, step);                                    // its colour and opacity
 * }</pre>
 *
 * <ul>
 *   <li>The shader's table of kinds and slots is in {@code text.glsl}'s header: change both together.</li>
 * </ul>
 */
public final class CgEffectQuads {

    /** text.shader's instance kinds, carried as a negative custom0.w. @see text.glsl's header */
    public static final float KIND_FIELD_OUTER = -1f, KIND_FIELD_INSET = -2f, KIND_CELL = -3f,
            KIND_RECT_OUTER = -4f, KIND_RECT_INSET = -5f, KIND_PICTURE = -6f, KIND_BEVEL = -7f, KIND_SATIN = -8f;

    /** text.shader's stroke align codes: on the edge, outside it, inside it. */
    public static final float ALIGN_CENTER = 0f, ALIGN_OUTSET = 1f, ALIGN_INSET = 2f;

    private CgEffectQuads() {
    }

    /**
     * Whether step {@code i}, a stroke, draws as the ring alone: over a fill, or with no fill above it. Under a fill it
     * is Slate's grown shape, the fill covering its inside; over one, a grown shape would cover it.
     */
    public static boolean ring(List<CgEffect.Step> steps, int i) {
        for (int j = 0; j < i; j++) if (steps.get(j).kind() == CgEffect.Kind.FILL) return true;
        for (int j = i + 1; j < steps.size(); j++) if (steps.get(j).kind() == CgEffect.Kind.FILL) return false;
        return true;
    }

    /** {@code step}'s colour over {@code tint}: the paint's colour (white under a gradient or a material) times it, and its opacity. */
    public static int stepArgb(int tint, CgEffect.Step step) {
        int paint = step.paint().kind() == CgEffectPaint.Kind.COLOUR ? step.paint().colour() : 0xFFFFFFFF;
        int argb = multiply(tint, paint);
        int a = Math.round((argb >>> 24) * step.opacity());
        return a << 24 | argb & 0xFFFFFF;
    }

    /** {@code text.shader}'s align code for a stroke. */
    public static float alignOf(CgEffect.Step stroke) {
        return switch (stroke.align()) {
            case CENTRE -> ALIGN_CENTER;
            case INSIDE -> ALIGN_INSET;
            default -> ALIGN_OUTSET;
        };
    }

    /** {@code text.shader}'s align slot: the align, plus 3 for a round join. */
    public static float alignCode(float align, boolean round) {
        return round ? align + 3f : align;
    }

    /** The material a distance-field step draws under: a colour or gradient step's, as text's fields take. */
    public static CgMaterialInstance fieldMaterial(boolean screen, CgTextGamma gamma, CgBlendMode blend, boolean linear) {
        return CgTextMaterials.of(true, screen, gamma, blend, linear);
    }

    /** The material a blurred shadow cell ({@link #KIND_CELL}) draws under: the bitmap form, its coverage the cell's. */
    public static CgMaterialInstance cellMaterial(boolean screen, CgTextGamma gamma, CgBlendMode blend, boolean linear) {
        return CgTextMaterials.of(false, screen, gamma, blend, linear);
    }

    /** Two {@code 0xAARRGGBB} colours multiplied channel by channel, rounded. */
    public static int multiply(int a, int b) {
        int out = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            int ca = a >>> shift & 0xFF, cb = b >>> shift & 0xFF;
            out |= (ca * cb + 127) / 255 << shift;
        }
        return out;
    }
}
