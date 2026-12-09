package com.crystalgraphics.api.paint.effect;

import java.util.Locale;
import java.util.Objects;

import javax.annotation.Nullable;

/**
 * How a shape is raised and lit: Photoshop's Bevel &amp; Emboss. {@link CgEffect#bevel} turns one into the two steps that
 * draw it, a highlight and a shadow, lit by the effect's {@linkplain CgEffect#light light}.
 *
 * <pre>{@code
 * CgEffect gold = CgEffect.of(CgEffect.fill("fill").paint(0xFFD9A020))
 *         .then(CgEffect.bevel(CgBevel.inner(6f).chisel().gloss(CgContour.RING)));
 * CgEffect pressed = CgEffect.bevel(CgBevel.emboss(8f).down().soften(2f));
 * }</pre>
 *
 * <ul>
 *   <li>Sizes are in the effect's units, as a stroke's width is. A glyph's distance field reaches only a little past its
 *       edge, so a bevel on text stays thin; a picture's reaches a quarter of its size.</li>
 *   <li>{@code depth} is how steep, 1 being Photoshop's 100%.</li>
 * </ul>
 *
 * <p>The height profiles and the shading are Photocraft's ({@code compose/effects/bevel.rs}, MIT/Apache-2.0), taken
 * from the distance field where Photocraft blurs a mask.</p>
 *
 * @param style   where the slope is
 * @param smooth  true for a rounded slope, false for a chisel's flat facet
 * @param depth   how steep, 0 to 10
 * @param size    how wide the slope is
 * @param up      raised, or sunk
 * @param soften  how far corners and edges of facets are rounded off
 * @param gloss   the shading through a curve, or null
 * @param profile the slope's own shape through a curve, or null for straight
 */
public record CgBevel(Style style, boolean smooth, float depth, float size, boolean up, float soften,
                      @Nullable CgContour gloss, @Nullable CgContour profile) {

    /** Where a bevel's slope is. */
    public enum Style {
        /** Inside the edge. */
        INNER,
        /** Outside the edge, onto what is behind. */
        OUTER,
        /** Half in, half out: the shape stands off the page. */
        EMBOSS,
        /** Half in, half out, the outside sloping back: the edge is a groove. */
        PILLOW,
        /** Inside the effect's first stroke. */
        STROKE;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public CgBevel {
        Objects.requireNonNull(style, "style");
        if (!(depth >= 0f && depth <= 10f)) throw new IllegalArgumentException("a bevel's depth is 0 to 10: " + depth);
        if (!(size > 0f) || Float.isInfinite(size)) throw new IllegalArgumentException("a bevel's size: " + size);
        if (!(soften >= 0f) || Float.isInfinite(soften)) throw new IllegalArgumentException("a bevel's soften: " + soften);
        if (CgContour.LINEAR.equals(gloss)) gloss = null;
        if (CgContour.LINEAR.equals(profile)) profile = null;
    }

    private static CgBevel of(Style style, float size) {
        return new CgBevel(style, true, 1f, size, true, 0f, null, null);
    }

    public static CgBevel inner(float size) {
        return of(Style.INNER, size);
    }

    public static CgBevel outer(float size) {
        return of(Style.OUTER, size);
    }

    public static CgBevel emboss(float size) {
        return of(Style.EMBOSS, size);
    }

    public static CgBevel pillow(float size) {
        return of(Style.PILLOW, size);
    }

    public static CgBevel strokeEmboss(float size) {
        return of(Style.STROKE, size);
    }

    /** Flat facets, mitred at corners. */
    public CgBevel chisel() {
        return new CgBevel(style, false, depth, size, up, soften, gloss, profile);
    }

    public CgBevel depth(float depth) {
        return new CgBevel(style, smooth, depth, size, up, soften, gloss, profile);
    }

    /** Sunk rather than raised. */
    public CgBevel down() {
        return new CgBevel(style, smooth, depth, size, false, soften, gloss, profile);
    }

    public CgBevel soften(float soften) {
        return new CgBevel(style, smooth, depth, size, up, soften, gloss, profile);
    }

    public CgBevel gloss(@Nullable CgContour gloss) {
        return new CgBevel(style, smooth, depth, size, up, soften, gloss, profile);
    }

    public CgBevel profile(@Nullable CgContour profile) {
        return new CgBevel(style, smooth, depth, size, up, soften, gloss, profile);
    }

    /** How far past the shape's edge it draws. */
    public float outward() {
        return switch (style) {
            case INNER, STROKE -> 0f;
            case OUTER -> size;
            case EMBOSS, PILLOW -> size / 2f;
        };
    }
}
