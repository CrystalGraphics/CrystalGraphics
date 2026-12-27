package com.crystalgraphics.api.text;

/**
 * Which way characters face in a line meant for vertical writing, CSS {@code text-orientation}. The layout stays along
 * the line: draw it under a quarter turn, clockwise, and upright glyphs come out upright.
 *
 * <pre>{@code
 * CgTextLayout column = CgTextLayout.of("Tokyo 東京", family).orientation(CgTextOrientation.MIXED).build();
 * pose.translate(x, y, 0).rotateZ((float) Math.PI / 2);   // the column runs down from (x, y)
 * }</pre>
 *
 * <p>Upright text is centred on the middle of the font's em box, and advances by its vertical metrics.</p>
 */
public enum CgTextOrientation {
    /** Horizontal text, and CSS {@code sideways}: every glyph turns with its line. */
    HORIZONTAL,
    /** CJK characters and emoji stand upright, the rest turns with the line (UAX #50). */
    MIXED,
    /** Every character stands upright. */
    UPRIGHT
}
