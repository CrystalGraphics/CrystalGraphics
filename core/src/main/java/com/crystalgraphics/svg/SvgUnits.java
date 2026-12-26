package com.crystalgraphics.svg;

/**
 * How many pixels a CSS length unit is, for the units that do not depend on anything.
 *
 * <pre>{@code
 * float px = 2f * SvgUnits.pixels("cm");     // 75.59
 * float same = 12f * SvgUnits.pixels("");    // 12: no unit, and "px", are pixels
 * }</pre>
 *
 * <p>{@code %}, {@code em} and {@code rem} are relative and answer 1: the caller works them out first.</p>
 */
public final class SvgUnits {

    /** {@code unit} in lower case; 1 for one not in the table. */
    public static float pixels(String unit) {
        return switch (unit) {
            case "in" -> 96f;
            case "cm" -> 96f / 2.54f;
            case "mm" -> 96f / 25.4f;
            case "q" -> 96f / 101.6f;
            case "pt" -> 4f / 3f;
            case "pc" -> 16f;
            default -> 1f;
        };
    }

    private SvgUnits() {
    }
}
