package com.crystalgraphics.api.canvas;

import com.crystalgraphics.api.font.CgGlyphPlacement;

/**
 * A picture's shadow or glow, blurred: its silhouette grown by a spread and blurred by a Gaussian, as CSS's
 * {@code drop-shadow} and Photoshop's Softer glow are, so the light of two edges adds in a corner. Held in the atlas
 * beside the picture's field; {@link CgPictureFields#shadow} gives one, and {@code CgCanvas.pictureEffects} draws its
 * blurred steps from it.
 *
 * <pre>{@code
 * CgPictureShadow glow = CgPictureFields.shadow(field, false, spreadTexels, sigmaTexels, 0f, 0f);
 * // null until built: draw the step from the field meanwhile
 * }</pre>
 *
 * @param placement where the cell is in the atlas: the field's rect and {@code margin} texels round it
 * @param margin    texels past the field's own rect on each side, where an outer blur reaches past its padding; 0 for
 *                  an inset one
 */
public record CgPictureShadow(CgGlyphPlacement placement, int margin) {
}
