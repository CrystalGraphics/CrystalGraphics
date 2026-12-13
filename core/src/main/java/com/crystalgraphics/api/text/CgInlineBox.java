package com.crystalgraphics.api.text;

/**
 * Room a line reserves for something that is not text, such as a button or a picture in a sentence: it wraps as a word
 * does and raises the line that holds it. The text holds one {@code U+FFFC} where it goes, covered by a span naming it.
 *
 * <pre>{@code
 * // "press [a 40x20 button] now": 40 wide, 16 above the baseline and 4 below
 * CgStyledText text = new CgStyledText("press ￼ now", List.of(
 *         CgStyleSpan.builder().start(6).end(7).box(new CgInlineBox(40f, 16f, 4f)).build()));
 * }</pre>
 *
 * <p>Nothing is drawn for it: the caller draws its content where the layout put it.</p>
 *
 * @param ascent  how far it reaches above the line's baseline, in the layout's units
 * @param descent how far below
 */
public record CgInlineBox(float width, float ascent, float descent) {
}
