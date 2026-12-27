package com.crystalgraphics.api.text;

import javax.annotation.Nullable;

/**
 * How a range's underline, overline and line-through are drawn, where they are not as the whole text's are.
 *
 * <pre>{@code
 * // A dotted underline in a paragraph whose other lines are solid
 * CgStyleSpan.builder().start(4).end(9).decorations(Set.of(CgTextDecoration.UNDERLINE))
 *         .decorationLook(new CgDecorationLook(CgDecorationStyle.DOTTED, 0f, Float.NaN, CgDecorationRules.DEFAULT)).build();
 * }</pre>
 *
 * @param thickness       as {@link CgParagraphKnobs#underlineThickness()}: 0 for a tenth of the font size
 * @param underlineOffset as {@link CgParagraphKnobs#underlineOffset()}: {@code NaN} for the usual place
 */
public record CgDecorationLook(CgDecorationStyle style, float thickness, float underlineOffset, CgDecorationRules rules) {

    public CgDecorationLook(@Nullable CgDecorationStyle style, float thickness, float underlineOffset, @Nullable CgDecorationRules rules) {
        this.style = style == null ? CgDecorationStyle.SOLID : style;
        this.thickness = thickness;
        this.underlineOffset = underlineOffset;
        this.rules = rules == null ? CgDecorationRules.DEFAULT : rules;
    }
}
