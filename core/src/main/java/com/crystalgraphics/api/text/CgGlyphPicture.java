package com.crystalgraphics.api.text;

import com.crystalgraphics.util.io.CgTextureIO.CgImageData;

/**
 * A glyph that is a picture of its own colours: a pack's emoji, or a colour font's stored or painted glyph (which has
 * no pixels of its own: the atlas paints it). A layout's
 * {@link CgBakedGlyphs#emoji} names one per glyph; the glyph atlas draws it.
 *
 * <pre>{@code
 * CgGlyphPicture p = layout.baked().emoji()[i];
 * if (p != null) draw(CgFontRegistry.get().resolveEmoji(p, emPx, frame));
 * }</pre>
 *
 * <p>An animated one has {@link #frames} of them, one cell each; {@link #frameAt} says which shows now.</p>
 *
 * <ul>
 *   <li>Cached by {@link #serial}: distinct for every picture, so a font or pack read again is not the old one. An
 *       animated one owns {@code serial() .. serial() + frames() - 1}, from {@link CgGlyphSerials}.</li>
 *   <li>{@link #pixels} and {@link #framePixels} run on a worker, perhaps more than once; the rest are free to
 *       call.</li>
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

    /**
     * Whether {@link #pixels} are drawn for this very size and need no scaling: they cover the box rounded outward to
     * whole pixels at {@code emPx}, so they go at {@code floor(boxLeft * emPx)}, {@code ceil(boxTop * emPx)}.
     */
    default boolean pixelAligned() {
        return false;
    }

    /** Its pixels for an em of {@code emPx}: RGBA8, straight alpha, rows top first; null where it will not decode. */
    CgImageData pixels(int emPx);

    /** Frames it shows; 1 for a still. */
    default int frames() {
        return 1;
    }

    /** The frame showing at {@code now} seconds of the frame clock; 0 for a still. */
    default int frameAt(double now) {
        return 0;
    }

    /** Whether it will show another frame on its own after {@code now}. */
    default boolean animatingAt(double now) {
        return false;
    }

    /** Every frame as {@link #pixels} gives one, {@link #frames} of them; null where it will not decode. */
    default CgImageData[] framePixels(int emPx) {
        CgImageData still = pixels(emPx);
        return still == null ? null : new CgImageData[]{still};
    }
}
