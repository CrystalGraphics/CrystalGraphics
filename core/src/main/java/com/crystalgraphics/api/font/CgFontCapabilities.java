package com.crystalgraphics.api.font;

/**
 * The weights and slants one face of a family can draw, which {@link CgFontFamilyGroup} matches a CSS request against.
 * A static face has one of each; a variable one a range, from its {@code wght} and {@code slnt} axes or from an
 * {@code @font-face} rule's {@code font-weight: 100 900}.
 *
 * <pre>{@code
 * CgFontCapabilities bold     = CgFontCapabilities.of(700, 0);           // a static bold face
 * CgFontCapabilities italic   = CgFontCapabilities.of(400, 14);          // an italic face
 * CgFontCapabilities variable = new CgFontCapabilities(100, 900, 0, 0);  // every weight, upright
 * CgFontCapabilities fromFile = CgFontCapabilities.of(font);             // what the file itself says
 * }</pre>
 *
 * <ul>
 *   <li>Slope is in CSS's degrees, positive leaning right: {@code italic} is {@link #ITALIC_SLOPE}. OpenType's
 *       {@code slnt} runs the other way, so {@link #of(CgFont)} negates it.</li>
 *   <li>A minimum above its maximum is refused.</li>
 * </ul>
 *
 * @param minWeight the lightest CSS weight, 1 to 1000
 * @param maxWeight the heaviest
 * @param minSlope  the leftmost slant in degrees
 * @param maxSlope  the rightmost
 */
public record CgFontCapabilities(float minWeight, float maxWeight, float minSlope, float maxSlope) {

    /** The slant CSS's {@code italic} asks for, and the least one that counts as italic: Blink's 14 degrees. */
    public static final float ITALIC_SLOPE = 14f;

    /** A regular upright face. */
    public static final CgFontCapabilities NORMAL = of(400, 0);

    public CgFontCapabilities {
        if (minWeight > maxWeight || minSlope > maxSlope) {
            throw new IllegalArgumentException("a minimum above its maximum: " + minWeight + "-" + maxWeight + " weight, "
                    + minSlope + "-" + maxSlope + " slope");
        }
    }

    /** One weight and one slant. */
    public static CgFontCapabilities of(float weight, float slope) {
        return new CgFontCapabilities(weight, weight, slope, slope);
    }

    /** What a style's face draws: 400 or 700, upright or {@link #ITALIC_SLOPE}. */
    public static CgFontCapabilities of(CgFontStyle style) {
        boolean bold = style == CgFontStyle.BOLD || style == CgFontStyle.BOLD_ITALIC;
        boolean italic = style == CgFontStyle.ITALIC || style == CgFontStyle.BOLD_ITALIC;
        return of(bold ? 700 : 400, italic ? ITALIC_SLOPE : 0);
    }

    /**
     * What {@code font}'s file can draw: its {@code wght} axis's range, else its style's weight; its {@code slnt} axis's
     * range negated, upright to {@link #ITALIC_SLOPE} with an {@code ital} axis, else its style's slant.
     */
    public static CgFontCapabilities of(CgFont font) {
        CgFontCapabilities style = of(font.getStyle());
        CgFontAxisInfo wght = font.axis("wght");
        CgFontAxisInfo slnt = font.axis("slnt");
        CgFontAxisInfo ital = font.axis("ital");
        float minWeight = wght != null ? wght.getMinValue() : style.minWeight;
        float maxWeight = wght != null ? wght.getMaxValue() : style.maxWeight;
        float minSlope = style.minSlope;
        float maxSlope = style.maxSlope;
        if (slnt != null) {
            minSlope = Math.min(minSlope, -slnt.getMaxValue());
            maxSlope = Math.max(maxSlope, -slnt.getMinValue());
        }
        if (ital != null) {
            maxSlope = Math.max(maxSlope, ITALIC_SLOPE);
        }
        return new CgFontCapabilities(minWeight, maxWeight, minSlope, maxSlope);
    }

    /** {@code weight} moved into this face's weights. */
    public float clampWeight(float weight) {
        return Math.max(minWeight, Math.min(maxWeight, weight));
    }

    /** Whether this face can draw {@code slope} itself. */
    public boolean includesSlope(float slope) {
        return slope >= minSlope && slope <= maxSlope;
    }

    /** The smallest set holding both. */
    CgFontCapabilities union(CgFontCapabilities other) {
        return new CgFontCapabilities(Math.min(minWeight, other.minWeight), Math.max(maxWeight, other.maxWeight),
                Math.min(minSlope, other.minSlope), Math.max(maxSlope, other.maxSlope));
    }
}
