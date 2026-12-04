package com.crystalgraphics.text.color;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.text.CgFontPalette;
import com.crystalgraphics.api.text.CgGlyphPicture;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.render.ui.path.CgPathCoverage;
import com.crystalgraphics.text.font.CgColourFontPaintTest;
import com.crystalgraphics.util.io.CgTextureIO.CgImageData;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** COLR version 1 painted into pixels: coverage, compositing, and a font's paintings through the layout. */
public class CgPaintRasterTest {

    @Test
    public void coverageIsTheAreaCovered() {
        CgPathCoverage path = new CgPathCoverage(4, 4);
        float[] out = new float[16];
        // Half a pixel of column 0, whole pixels 1 and 2, and a hole wound the other way
        path.moveTo(0.5f, 0f);
        path.lineTo(3f, 0f);
        path.lineTo(3f, 4f);
        path.lineTo(0.5f, 4f);
        path.resolve(out, new int[4], false);
        assertEquals(0.5f, out[0], 1e-4f);
        assertEquals(1f, out[1], 1e-4f);
        assertEquals(1f, out[2], 1e-4f);
        assertEquals(0f, out[3], 1e-4f);
    }

    @Test
    public void whatIsOutsideTheGridStillWindsItsRows() {
        CgPathCoverage path = new CgPathCoverage(4, 4);
        float[] out = new float[16];
        // A triangle far larger than the grid, covering it
        path.moveTo(-20f, -20f);
        path.lineTo(60f, -20f);
        path.lineTo(-20f, 60f);
        path.resolve(out, new int[4], false);
        for (float value : out) assertEquals(1f, value, 1e-4f);
    }

    @Test
    public void compositeModesFollowW3c() {
        float[] backdrop = {0.5f, 0f, 0f, 0.5f};
        CgPaintBlend.composite(CgPaintBlend.SRC_IN, new float[] {0f, 1f, 0f, 1f}, backdrop);
        assertEquals(0.5f, backdrop[1], 1e-4f);
        assertEquals(0.5f, backdrop[3], 1e-4f);
        float[] multiply = {0.5f, 1f, 1f, 1f};
        CgPaintBlend.composite(CgPaintBlend.MULTIPLY, new float[] {0.5f, 0.5f, 0f, 1f}, multiply);
        assertEquals(0.25f, multiply[0], 1e-4f);
        assertEquals(0.5f, multiply[1], 1e-4f);
        assertEquals(0f, multiply[2], 1e-4f);
    }

    @Test
    public void aPaintedEmojiHasColoursAndAnOrdinaryGlyphIsNoPicture() {
        for (String name : new String[] {"openmoji-colr1", "noto-gfonts"}) {
            CgFont font = CgFont.load(CgColourFontPaintTest.font(name), "paint-" + name, CgFontStyle.REGULAR, 32);
            try {
                CgGlyphPicture picture =
                        CgTextLayout.of("😀", CgFontFamily.of(font)).build().baked().emoji()[0];
                assertNotNull(name, picture);
                assertTrue(name, picture.pixelAligned());
                CgImageData pixels = picture.pixels(64);
                int opaque = 0, yellow = 0;
                for (int i = 0; i < pixels.width() * pixels.height(); i++) {
                    int r = pixels.pixels().get(i * 4) & 255, g = pixels.pixels().get(i * 4 + 1) & 255;
                    int b = pixels.pixels().get(i * 4 + 2) & 255, a = pixels.pixels().get(i * 4 + 3) & 255;
                    if (a > 250) opaque++;
                    if (a > 250 && r > 200 && g > 150 && b < 120) yellow++;
                }
                // A face fills most of an em square, mostly yellow
                assertTrue(name + " opaque " + opaque, opaque > 64 * 64 / 3);
                assertTrue(name + " yellow " + yellow, yellow > opaque / 3);
                CgColorFont colour = CgColorFont.of(font);
                assertNull(name + " space", colour.picture(font.getGlyphIndex(' '), CgFontPalette.NORMAL));
            } finally {
                font.dispose();
            }
        }
    }
}
