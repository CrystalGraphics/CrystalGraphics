package com.crystalgraphics.api.canvas;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The size a picture's field is built at, from the size it is drawn at. */
public class CgPictureFieldsTest {

    @Test
    public void aFieldIsBuiltAtItsDrawnSizeRoundedUpToAHalfOctave() {
        assertEquals("none given: the picture's own size", 0, CgPictureFields.texels(0));
        assertEquals("drawn tiny: the fewest", 16, CgPictureFields.texels(3));
        assertEquals(16, CgPictureFields.texels(16));
        assertEquals("72 pixels: the step above, never below", 91, CgPictureFields.texels(72));
        assertEquals("72 pixels at 500%", 362, CgPictureFields.texels(360));
        assertEquals("past the most: stretched", CgPictureFields.MAX_TEXELS, CgPictureFields.texels(5000));
    }

    @Test
    public void aFieldsRangeCoversItsEffectsReachAndNoMore() {
        assertEquals("no effect, or a short one: the least", CgPictureFields.RANGE, CgPictureFields.range(0), 0f);
        assertEquals(CgPictureFields.RANGE, CgPictureFields.range(20), 0f);
        assertEquals("a glow reaching 55 pixels at 500%: twice that and its antialiasing, a step up", 136f,
                CgPictureFields.range(55), 0f);
        assertEquals("past the most: cut off", CgPictureFields.MAX_RANGE, CgPictureFields.range(1000), 0f);
    }
}
