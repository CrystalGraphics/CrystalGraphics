package com.crystalgraphics.api.text;

/**
 * Room a line reserves for something that is not text, such as a button or a picture in a sentence: it wraps as a word
 * does and raises the line that holds it. The text holds one {@code U+FFFC} where it goes, covered by a span naming it.
 *
 * <pre>{@code
 * // "press [a 40x20 button] now": 40 wide, 16 above the baseline and 4 below
 * CgStyledText text = new CgStyledText("press ￼ now", List.of(
 *         CgStyleSpan.builder().start(6).end(7).box(new CgInlineBox(40f, 16f, 4f)).build()));
 *
 * // CSS vertical-align: top -- 20 wide, 50 high, its top on the line's top
 * CgInlineBox tall = new CgInlineBox(20f, 50f, 0f, CgInlineBox.Edge.TOP);
 * }</pre>
 *
 * <p>Nothing is drawn for it: the caller draws its content where the layout put it. The line holds it as CSS does: what
 * stands above the baseline and what hangs below it are each the larger of the box's and the text's, half the leading
 * included.</p>
 *
 * @param ascent  how far it reaches above the line's baseline, in the layout's units
 * @param descent how far below
 * @param edge    the side of the line it sits against, or null to sit on the baseline. With one, only
 *                {@code ascent + descent}, its height, counts
 */
public record CgInlineBox(float width, float ascent, float descent, Edge edge) {

    public enum Edge {
        TOP,
        BOTTOM
    }

    public CgInlineBox(float width, float ascent, float descent) {
        this(width, ascent, descent, null);
    }
}
