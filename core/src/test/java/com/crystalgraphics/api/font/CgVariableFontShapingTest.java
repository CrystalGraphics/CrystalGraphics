package com.crystalgraphics.api.font;

import com.crystalgraphics.harfbuzz.HBBuffer;
import com.crystalgraphics.harfbuzz.HBShape;
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

/** An instance of a variable font shapes with its own advances, whatever its face has rasterised since. */
public class CgVariableFontShapingTest {

    private static final String PLEX = "src/test/resources/fonts/IBMPlexSans-Variable.ttf";

    private static int width(CgFont font) {
        HBBuffer buffer = HBBuffer.create();
        buffer.addUTF8("Wolves");
        buffer.guessSegmentProperties();
        HBShape.shape(font.getHbFontInternal(), buffer);
        int[] info = new int[60], positions = new int[80];
        int count = buffer.getGlyphData(info, positions), sum = 0;
        for (int i = 0; i < count; i++) sum += positions[i * 4];
        buffer.destroy();
        return sum;
    }

    /** Plex asks FreeType for whole pixels to the em; the advances still have to be the fractional size's. */
    @Test
    public void advancesAtAFractionalSizeSurviveRasters() throws Exception {
        CgFont font = CgFont.load("src/test/resources/fonts/IBMPlexSans-Regular.ttf", CgFontStyle.REGULAR, 17.33f);
        int before = width(font);
        for (int raster = 0; raster < 2; raster++) {
            synchronized (font.faceLock()) {
                font.getFtFace().setPixelSizes(0, 37);
                font.restoreBaseFontSizeForShaping();
            }
        }
        assertEquals(before, width(font), 2);
        font.dispose();
    }

    @Test
    public void advancesSurviveARasterAtAnotherSize() throws Exception {
        CgFont plain = CgFont.load(PLEX, CgFontStyle.REGULAR, 128);
        CgFontAxisInfo axis = plain.getVariationAxes().get(0);
        float value = axis.getDefaultValue() == axis.getMaxValue() ? axis.getMinValue() : axis.getMaxValue();
        CgFont font = CgFont.load(PLEX, CgFontStyle.REGULAR, 128,
                Collections.singletonList(new CgFontVariation(axis.getTag(), value)));
        int before = width(font);
        assertNotEquals("the axis has to move the advances for this to test anything", width(plain), before);
        synchronized (font.faceLock()) {
            font.getFtFace().setPixelSizes(0, 37);
            font.getFtFace().loadGlyph(font.getGlyphIndex('W'), 0);
            font.restoreBaseFontSizeForShaping();
        }
        assertEquals(before, width(font));
        font.dispose();
        plain.dispose();
    }
}
