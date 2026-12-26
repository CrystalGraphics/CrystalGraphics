package com.crystalgraphics.api.text;

import com.crystalgraphics.api.font.CgFontKey;

/**
 * A single baked underline/strikethrough/overline rectangle, in the same layout-origin-relative
 * coordinate space as {@link CgBakedGlyphs#penX()}/{@link CgBakedGlyphs#penY()} — one per
 * contiguous {@link CgShapedRun}'s {@link CgShapedRun#getDecorations()} — one per
 * simultaneously-active decoration, so an underlined-and-struck-through run produces two
 * of these, not one.
 *
 * <h3>Formulas</h3>
 * <p>Blink's ({@code text_decoration_info.cc}), with {@code y} the middle of the line:</p>
 * <ul>
 *   <li>{@code thickness}: as asked, else {@code fontSizePx / 10}; floored to whole pixels, at least 1, and the
 *       top of the line snapped to a pixel</li>
 *   <li>underline {@code y = baseline + max(1, ceil(thickness / 2)) + thickness / 2}, or
 *       {@code baseline + offset + thickness / 2} with an offset</li>
 *   <li>strikethrough {@code y = baseline - ascent / 3}</li>
 *   <li>overline {@code y = baseline - ascent - thickness / 2}: it grows up from the text's top</li>
 * </ul>
 *
 * @param x0        left edge, layout-origin-relative
 * @param x1        right edge, layout-origin-relative
 * @param y         vertical center of the decoration line, layout-origin-relative
 *                  (baseline + downward offset, matching {@link CgBakedGlyphs#penY()}'s
 *                  down-positive convention)
 * @param thickness line thickness in pixels
 * @param argbColor resolved color for this segment (run override, or the draw's default)
 * @param fontKey   the run's font — lets the renderer sample this segment's flat fill from
 *                  the exact atlas/page this run's own glyphs are already resident on
 * @param underText painted beneath the glyphs rather than over them: CSS Text Decoration 3 paints underline
 *                  and overline under the text, stroke included, and line-through over it
 */
public record CgTextDecorationRect(float x0, float x1, float y, float thickness, int argbColor, CgFontKey fontKey,
                                   boolean underText) {

    /** A rect painted over the text, as a line-through is. */
    public CgTextDecorationRect(float x0, float x1, float y, float thickness, int argbColor, CgFontKey fontKey) {
        this(x0, x1, y, thickness, argbColor, fontKey, false);
    }

    /** Shared empty array for layouts with no decorated runs. */
    public static final CgTextDecorationRect[] NONE = new CgTextDecorationRect[0];
}
