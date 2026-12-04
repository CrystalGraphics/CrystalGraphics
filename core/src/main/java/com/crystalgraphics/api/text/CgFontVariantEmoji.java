package com.crystalgraphics.api.text;

/**
 * Which presentation a character that can be either takes: CSS's {@code font-variant-emoji}. A variation selector in
 * the text ({@code U+FE0E}, {@code U+FE0F}) wins over it.
 *
 * <pre>{@code
 * CgTextLayout.of("I ❤ Minecraft", family).variantEmoji(CgFontVariantEmoji.EMOJI).build();   // a colour heart
 * }</pre>
 *
 * <p>An emoji presentation takes the first font of the family, or a fallback, that draws the character in colour; a
 * text presentation the first that draws it plain. Where none does, the family's order decides, as for any character.</p>
 */
public enum CgFontVariantEmoji {
    /** The family's order decides. */
    NORMAL,
    /** Every character that has a text form takes it. */
    TEXT,
    /** Every character that has an emoji form takes it. */
    EMOJI,
    /** Unicode's default: emoji where {@code Emoji_Presentation}, text otherwise. */
    UNICODE
}
