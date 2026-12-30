package com.crystalgraphics.api.text;

import com.crystalgraphics.api.font.CgFontMetrics;

/**
 * How much of a line a range of text takes, about its own baseline: its font's height with half its leading above and
 * half below, as a CSS inline box has. A line is as tall as its tallest reach above and below its baseline, so small
 * print with a big {@code line-height} makes its line taller.
 *
 * <pre>{@code
 * // A 13px code word in a paragraph whose lines are 24 high
 * CgInlineExtent code = CgInlineExtent.of(mono.getLayoutMetrics(), 20f, scale);
 * CgStyleSpan.builder().start(4).end(8).family(mono).extent(code).build();
 * }</pre>
 *
 * @param above     how far it reaches above its baseline, in the layout's units
 * @param below     how far below
 * @param usedFonts whether a fallback font's own line counts too, as with CSS {@code line-height: normal}
 */
public record CgInlineExtent(float above, float below, boolean usedFonts) {

    /**
     * Text in {@code font} on a line {@code lineHeight} high, or the font's own where that is 0.
     *
     * @param pixelsPerUnit above 0, whole device pixels: {@link CgTextLayout.Request#wholePixelLines}'s
     */
    public static CgInlineExtent of(CgFontMetrics font, float lineHeight, float pixelsPerUnit) {
        CgFontMetrics metrics = pixelsPerUnit > 0f ? font.wholePixels(pixelsPerUnit) : font;
        float height = lineHeight > 0f ? lineHeight : metrics.getLineHeight();
        float above = metrics.halfLeading(height, pixelsPerUnit) + metrics.getAscender();
        return new CgInlineExtent(above, height - above, lineHeight <= 0f);
    }

    /** Both, with {@code other}'s baseline {@code lower} units below this one's. */
    public CgInlineExtent with(CgInlineExtent other, float lower) {
        return new CgInlineExtent(Math.max(above, other.above - lower), Math.max(below, other.below + lower), usedFonts);
    }
}
