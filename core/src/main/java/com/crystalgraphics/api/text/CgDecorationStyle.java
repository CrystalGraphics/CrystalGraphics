package com.crystalgraphics.api.text;

/**
 * CSS {@code text-decoration-style}: how an underline, overline or line-through is drawn.
 *
 * <pre>
 * CgTextLayout.of(text, family).decorationStyle(CgDecorationStyle.WAVY).build();
 * </pre>
 */
public enum CgDecorationStyle {
    SOLID,
    /** Two lines, one thickness apart. */
    DOUBLE,
    DOTTED,
    DASHED,
    WAVY
}
