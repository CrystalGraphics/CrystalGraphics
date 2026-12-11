package com.crystalgraphics.api.text;

import lombok.Builder;

/**
 * How Chinese and Japanese text breaks, spaces and hangs: CSS {@code line-break}, {@code text-autospace},
 * {@code text-spacing-trim} and {@code hanging-punctuation}. The hanging ones act on any script.
 *
 * <pre>{@code
 * CgTextFlow.builder().cjk(CgCjkRules.builder().autospaceAlpha(true).autospaceNumeric(true).trim(true).build())
 * CgCjkRules.builder().hangFirst(true).hangLast(true).build()     // quotes outside the margin
 * }</pre>
 *
 * @param lineBreak        which breaks round small kana and the like are allowed
 * @param autospaceAlpha   room between an ideograph and a letter of another script
 * @param autospaceNumeric room between an ideograph and a digit
 * @param trim             halves the blank of adjacent fullwidth punctuation
 * @param trimStart        halves an opening bracket's blank at the start of every line
 * @param spaceFirst       the same, but not of the first line after a newline
 * @param hangFirst        an opening bracket or quote starting the text sits outside the margin
 * @param hangLast         a closing one ending it does
 * @param forceEnd         a comma or stop ending any line hangs outside it
 * @param allowEnd         one that would not fit hangs rather than wrapping
 */
@Builder(toBuilder = true)
public record CgCjkRules(LineBreak lineBreak, boolean autospaceAlpha, boolean autospaceNumeric,
                         boolean trim, boolean trimStart, boolean spaceFirst, boolean hangFirst, boolean hangLast, boolean forceEnd,
                         boolean allowEnd) {

    public enum LineBreak { AUTO, LOOSE, NORMAL, STRICT, ANYWHERE }

    public static final CgCjkRules DEFAULT = builder().build();

    public CgCjkRules {
        if (lineBreak == null) lineBreak = LineBreak.AUTO;
    }

    /** Whether a comma or stop ending a line may hang. */
    public boolean hangsEnd() {
        return forceEnd || allowEnd;
    }
}
