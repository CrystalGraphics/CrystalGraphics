package com.crystalgraphics.api.text;

import com.crystalgraphics.api.font.CgFontMetrics;
import javax.annotation.Nullable;

/**
 * Paragraph-level layout knobs — the fixed configuration a {@link CgTextLayout.Request}
 * captures at {@code shape()} time and a {@link CgShapedParagraph} retains for every
 * subsequent {@code layout(maxWidth, maxHeight)} re-wrap.
 *
 * <h3>Shape-time vs. layout-time knobs</h3>
 * <p>{@link #direction()} and {@link #tabStopWidth()} affect BiDi analysis and paragraph
 * splitting, so they only make sense applied once, at shaping time. {@link #align()},
 * {@link #maxLines()}, {@link #ellipsisMarker()}, and {@link #lineHeightOverride()} are
 * applied fresh on every {@code layout(maxWidth, maxHeight)} call, since they depend on
 * (or at least may need to be re-evaluated against) the width/height being wrapped to.</p>
 *
 * @param direction         overall paragraph direction; {@link CgTextDirection#AUTO} preserves
 *                          today's {@link com.crystalgraphics.text.unicode.CgBidi}-based auto-detection
 * @param tabStopWidth      {@code \t} expansion width in logical pixels; {@code <= 0} disables
 *                          expansion (tabs shape as whatever glyph the font has for U+0009).
 *                          <strong>v1 limitation:</strong> only implemented for the plain-text
 *                          overload ({@link CgTextLayout#of(String, com.crystalgraphics.api.font.CgFontFamily)}),
 *                          not the styled-text one; and tab-stop columns are computed assuming
 *                          the paragraph is not yet line-wrapped (a genuine simplification —
 *                          real column position after a soft-wrap is not tracked)
 * @param align             per-line horizontal alignment within the paragraph's box
 * @param maxLines          maximum visible lines; {@code <= 0} means unbounded
 * @param ellipsisMarker    marker text (e.g. {@code "…"}) to append to the last visible line
 *                          when {@code maxLines} truncates content; {@code null} means no
 *                          ellipsis (truncated content is simply dropped)
 * @param lineHeightOverride when {@code > 0}, replaces every line's computed height uniformly
 *                          instead of the real per-line max-over-metrics computation
 * @param letterSpacing     logical pixels added after each character, as Slate's {@code LetterSpacing} is added to
 *                          each advance as it shapes; 0 is none, negative tightens
 * @param wordSpacing       logical pixels added to each space between words, CSS {@code word-spacing}
 * @param emoji             draws a {@code <namespace:name>} naming a loaded emoji as its picture ({@code api.emoji});
 *                          false leaves it as written, as a code editor does
 * @param palette           which palette colour fonts draw in, CSS {@code font-palette}
 * @param variantEmoji      which presentation a character with both takes, CSS {@code font-variant-emoji}
 * @param underlineThickness logical pixels a decoration line is thick; 0 is a tenth of the font size, a negative
 *                           number the font's own thickness
 * @param underlineOffset   logical pixels from the baseline down to an underline's top; {@code NaN} takes the
 *                          font's place
 * @param wordBreak         where a line may break, CSS {@code word-break}
 * @param breakLongWords    whether a word wider than a whole line is split, or left to overflow
 * @param decorationStyle   how decoration lines are drawn, CSS {@code text-decoration-style}
 * @param flow              indent and justification
 * @param orientation       which way characters face in a line meant for vertical writing
 * @param pixelsPerUnit     above 0, every line's metrics are whole device pixels, this many to a layout unit
 *                          ({@link com.crystalgraphics.api.font.CgFontMetrics#wholePixels}); 0 keeps the font's own
 * @param strut           the font every line holds open, glyph or not; null takes the text's own family
 */
public record CgParagraphKnobs(
        CgTextDirection direction,
        float tabStopWidth,
        CgTextAlign align,
        int maxLines,
        String ellipsisMarker,
        float lineHeightOverride,
        float letterSpacing,
        boolean emoji,
        CgFontPalette palette,
        CgFontVariantEmoji variantEmoji,
        float underlineThickness,
        float underlineOffset,
        float wordSpacing,
        CgWordBreak wordBreak,
        boolean breakLongWords,
        CgDecorationStyle decorationStyle,
        CgTextFlow flow,
        CgTextOrientation orientation,
        float pixelsPerUnit,
        @Nullable CgFontMetrics strut
) {
    public static final CgParagraphKnobs DEFAULT = new CgParagraphKnobs(CgTextDirection.AUTO, 0f, CgTextAlign.LEFT, 0,
            null, 0f, 0f, true, CgFontPalette.NORMAL, CgFontVariantEmoji.NORMAL, 0f,
            Float.NaN, 0f, CgWordBreak.NORMAL, true, CgDecorationStyle.SOLID, CgTextFlow.DEFAULT,
            CgTextOrientation.HORIZONTAL, 0f, null);

    public CgParagraphKnobs {
        if (direction == null) direction = CgTextDirection.AUTO;
        if (align == null) align = CgTextAlign.LEFT;
        if (palette == null) palette = CgFontPalette.NORMAL;
        if (variantEmoji == null) variantEmoji = CgFontVariantEmoji.NORMAL;
        if (wordBreak == null) wordBreak = CgWordBreak.NORMAL;
        if (decorationStyle == null) decorationStyle = CgDecorationStyle.SOLID;
        if (flow == null) flow = CgTextFlow.DEFAULT;
        if (orientation == null) orientation = CgTextOrientation.HORIZONTAL;
    }
}
