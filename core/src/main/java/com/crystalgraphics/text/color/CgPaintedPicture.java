package com.crystalgraphics.text.color;

import com.crystalgraphics.api.text.CgGlyphPicture;

import javax.annotation.Nullable;

/**
 * A colour glyph that is a painting or a document: the atlas draws it on the GPU at the size asked.
 *
 * <pre>{@code
 * if (picture instanceof CgPaintedPicture painted) {
 *     CgPaintProgram program = painted.program(emPx);      // on a worker; CgPaintKernel draws it
 * }
 * }</pre>
 */
public interface CgPaintedPicture extends CgGlyphPicture {

    /**
     * The picture at an em of {@code emPx}, covering the box rounded outward to whole pixels; null where it will not
     * read.
     */
    @Nullable
    CgPaintProgram program(int emPx);
}
