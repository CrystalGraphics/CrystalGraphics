package com.crystalgraphics.api.paint.effect;

import javax.annotation.Nullable;

import com.crystalgraphics.api.material.CgMaterialInterface;

/**
 * A box's shadow, as CSS's {@code box-shadow} draws one: the box's shape offset, grown by a spread, blurred, in a colour;
 * outside the box, or inset inside it. Drawn analytically: no layer, no blur pass.
 *
 * <pre>{@code
 * static final CgShadow LIFT = CgShadow.of(0, 2, 8, 0x60000000);
 * static final CgShadow WELL = CgShadow.of(0, 1, 3, 0x80000000).inset();
 *
 * canvas.box(x, y, w, h).radius(6).fill(card).shadow(LIFT).draw();
 * // Coloured by a #domain ui material of Primitive Element, softened as the plain one is
 * canvas.box(x, y, w, h).radius(6).fill(card).shadow(CgShadow.of(0, 0, 12, 4, 0xFFFFFFFF).material(aura)).draw();
 * }</pre>
 *
 * <ul>
 *   <li>{@code blur} is CSS's blur radius, twice the Gaussian's sigma; 0 is a hard shadow.</li>
 *   <li>A negative spread shrinks the shape before blurring.</li>
 *   <li>An outer shadow draws only outside the box, an inset one only inside its border, as CSS clips them.</li>
 *   <li>A corner radius smaller than the spread grows by less than the spread, and a square corner stays square.</li>
 *   <li>Several on one box: {@code CgCanvasBox.shadows}, the first on top.</li>
 *   <li>A {@link #material} is given the shadow's colour as {@code i.color} and, premultiplied, as {@code s.color}, and
 *       in {@code i.distance} the signed distance to the shadow's edge, + where it is solid ({@code x}, {@code y}),
 *       screen pixels per unit ({@code z}) and the softness there ({@code w}). The softness and the box's clip multiply
 *       what it answers, so it draws no further than the blur reaches.</li>
 *   <li>The box's own material never draws its shadows.</li>
 * </ul>
 *
 * @param dx     offset right, in the box's units
 * @param dy     offset down
 * @param blur   CSS's blur radius; 0 for a hard edge
 * @param spread how much larger the shadow's shape is than the box's
 * @param argb   its colour, straight {@code 0xAARRGGBB}
 * @param inside inside the box rather than outside: an inset shadow
 * @param material what colours it; null for its colour alone
 */
public record CgShadow(float dx, float dy, float blur, float spread, int argb, boolean inside,
                       @Nullable CgMaterialInterface material) {

    public CgShadow {
        if (!Float.isFinite(dx) || !Float.isFinite(dy) || !Float.isFinite(spread)) {
            throw new IllegalArgumentException("offset and spread must be finite: " + dx + ", " + dy + ", " + spread);
        }
        if (!(blur >= 0f) || Float.isInfinite(blur)) throw new IllegalArgumentException("blur must be >= 0: " + blur);
    }

    /** A shadow of its colour alone. */
    public CgShadow(float dx, float dy, float blur, float spread, int argb, boolean inside) {
        this(dx, dy, blur, spread, argb, inside, null);
    }

    /** An outer shadow offset by ({@code dx}, {@code dy}), blurred by {@code blur}, no spread. */
    public static CgShadow of(float dx, float dy, float blur, int argb) {
        return new CgShadow(dx, dy, blur, 0f, argb, false);
    }

    /** An outer shadow with a spread. */
    public static CgShadow of(float dx, float dy, float blur, float spread, int argb) {
        return new CgShadow(dx, dy, blur, spread, argb, false);
    }

    /** This shadow inside the box. */
    public CgShadow inset() {
        return new CgShadow(dx, dy, blur, spread, argb, true, material);
    }

    /** This shadow coloured by {@code material}, a {@code #domain ui} one of {@code Primitive Element}. */
    public CgShadow material(@Nullable CgMaterialInterface material) {
        return new CgShadow(dx, dy, blur, spread, argb, inside, material);
    }

    /** The Gaussian's sigma for its blur: CSS's blur radius is two sigma. */
    public float sigma() {
        return blur * 0.5f;
    }
}
