package com.crystalgraphics.api.text;

import com.crystalgraphics.util.io.CgTextureIO.CgImageData;

/**
 * A glyph that is a picture of its own colours: a pack's emoji, or a colour font's stored or painted glyph. A layout's
 * {@link CgBakedGlyphs#emoji} names one per glyph; the glyph atlas draws it.
 *
 * <pre>{@code
 * CgGlyphPicture p = layout.baked().emoji()[i];
 * if (p != null) draw(CgFontRegistry.get().resolveEmoji(p, emPx, frame));
 * }</pre>
 *
 * <ul>
 *   <li>Cached by {@link #serial}: distinct for every picture, so a font or pack read again is not the old one.</li>
 *   <li>{@link #pixels} runs on a worker, perhaps more than once; the box and {@link #maxPx} are free to call.</li>
 * </ul>
 */
public interface CgGlyphPicture {

    int serial();

    /** The box the picture is fitted into, in ems from the glyph's origin, keeping its aspect; y up. */
    float boxLeft();

    float boxTop();

    float boxWidth();

    float boxHeight();

    /** The largest side, in pixels, worth making it at; drawn larger, it is magnified. */
    int maxPx();

    /** Its pixels for an em of {@code emPx}: RGBA8, straight alpha, rows top first; null where it will not decode. */
    CgImageData pixels(int emPx);
}
