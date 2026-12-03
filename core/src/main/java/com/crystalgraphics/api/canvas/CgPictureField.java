package com.crystalgraphics.api.canvas;

import com.crystalgraphics.api.font.CgGlyphPlacement;

/**
 * A picture's silhouette, placed: its distance field in an atlas, and where the picture sits inside it.
 * {@link CgPictureFields#of} gives one; {@code CgCanvas.pictureEffects} draws from it.
 *
 * @param placement where the field is, as a glyph's would be
 * @param pad       texels of field on each side of the picture
 * @param width     the field's width in texels, padding included
 * @param height    its height
 */
public record CgPictureField(CgGlyphPlacement placement, int pad, int width, int height) {

    /** How many local units the padding is across, for a picture drawn {@code pictureWidth} wide. */
    public float padX(float pictureWidth) {
        return pad * pictureWidth / (width - 2f * pad);
    }

    /** How many local units the padding is down, for a picture drawn {@code pictureHeight} tall. */
    public float padY(float pictureHeight) {
        return pad * pictureHeight / (height - 2f * pad);
    }
}
