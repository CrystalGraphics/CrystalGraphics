package com.crystalgraphics.render.ui.effect;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * Where a GPU field reads its picture: the region an image shows, as its first pixel and the steps across and down, and
 * the field's shape, the CPU field's.
 */
public class CgPictureFieldKernelsTest {

    private static String rows(CgPictureFieldKernels.Source s) {
        return s.x() + "," + s.y() + " " + s.stepX() + "," + s.stepY() + " " + s.width() + "x" + s.height();
    }

    @Test
    public void aBottomUpTextureIsReadFromItsLastRowUp() {
        // A canvas's or a GL picture's: the top as shown is the texture's last row
        assertEquals("0,63 1,-1 64x64", rows(CgPictureFieldKernels.Source.region(null, 64, 64, 0f, 1f, 1f, 0f)));
    }

    @Test
    public void aTopDownTextureAndACellOfAPageAreReadDownFromTheirFirstRow() {
        assertEquals("0,0 1,1 64x64", rows(CgPictureFieldKernels.Source.region(null, 64, 64, 0f, 0f, 1f, 1f)));
        // A 16x16 cell at (32, 48) of a 256 page, bottom-up: its top row is row 63, its left column 32
        assertEquals("32,63 1,-1 16x16", rows(CgPictureFieldKernels.Source.region(null, 256, 256, 32f / 256f,
                64f / 256f, 48f / 256f, 48f / 256f)));
    }

    @Test
    public void aMirroredRegionStepsLeftFromItsRightColumn() {
        assertEquals("63,0 -1,1 64x64", rows(CgPictureFieldKernels.Source.region(null, 64, 64, 1f, 0f, 0f, 1f)));
    }

    @Test
    public void anEmptyRegionHasNoSource() {
        assertNull(CgPictureFieldKernels.Source.region(null, 64, 64, 0.5f, 0f, 0.5f, 1f));
    }

    @Test
    public void theShapeIsTheCpuFieldsShape() {
        byte[] alpha = new byte[200 * 120];
        CgAlphaDistanceField cpu = CgAlphaDistanceField.of(alpha, 200, 120, 96, 48f);
        CgAlphaDistanceField.Size size = CgAlphaDistanceField.Size.of(200, 120, 96, 48f);
        assertEquals(cpu.width(), size.width());
        assertEquals(cpu.height(), size.height());
        assertEquals(cpu.pad(), size.pad());
        assertEquals(cpu.scale(), size.scale());
        assertEquals("200 pixels at most 96 texels: 3 each way", 3, size.scale());
    }
}
