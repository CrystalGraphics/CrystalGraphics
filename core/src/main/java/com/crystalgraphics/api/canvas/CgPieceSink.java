package com.crystalgraphics.api.canvas;

/**
 * Takes the pieces of {@link CgCanvas#pieces}: where each lands in the canvas's units, and the rect of the brush's
 * image it shows, in the image's pixels from the corner of the brush's region (of the image, with none).
 */
@FunctionalInterface
public interface CgPieceSink {

    void piece(float x, float y, float w, float h, float sx, float sy, float sw, float sh);
}
