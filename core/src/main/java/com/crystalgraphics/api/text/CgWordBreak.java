package com.crystalgraphics.api.text;

/**
 * CSS {@code word-break}: where a line may break besides at spaces and punctuation.
 *
 * <pre>
 * CgTextLayout.of(text, family).wordBreak(CgWordBreak.BREAK_ALL).maxWidth(120).build();
 * </pre>
 */
public enum CgWordBreak {
    /** Between words, and between CJK characters. */
    NORMAL,
    /** Between any two characters, filling each line. */
    BREAK_ALL,
    /** Between words only, CJK included. */
    KEEP_ALL
}
