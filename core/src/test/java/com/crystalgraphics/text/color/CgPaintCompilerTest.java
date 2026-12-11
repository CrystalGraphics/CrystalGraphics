package com.crystalgraphics.text.color;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.text.CgFontPalette;
import com.crystalgraphics.api.text.CgGlyphPicture;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.text.font.CgColourFontPaintTest;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** COLR version 1 compiled for the GPU: a font's paintings through the layout, and what a program may nest. */
public class CgPaintCompilerTest {

    @Test
    public void aPaintedEmojiCompilesAndAnOrdinaryGlyphIsNoPicture() {
        for (String name : new String[] {"openmoji-colr1", "noto-gfonts"}) {
            CgFont font = CgFont.load(CgColourFontPaintTest.font(name), "paint-" + name, CgFontStyle.REGULAR, 32);
            try {
                CgGlyphPicture picture =
                        CgTextLayout.of("😀", CgFontFamily.of(font)).build().baked().emoji()[0];
                assertNotNull(name, picture);
                assertTrue(name, picture.pixelAligned());
                assertNull(name + " has no pixels", picture.pixels(64));
                CgPaintProgram program = ((CgPaintedPicture) picture).program(64);
                assertNotNull(name, program);
                assertTrue(name + " " + program.width() + "x" + program.height(),
                        program.width() >= 56 && program.height() >= 56);
                assertTrue(name + " ops " + program.opCount, program.opCount >= 6);
                assertEquals(name, program.opCount * CgPaintProgram.OP_WORDS, program.ops.length);
                CgColorFont colour = CgColorFont.of(font);
                assertNull(name + " space", colour.picture(font.getGlyphIndex(' '), CgFontPalette.NORMAL));
            } finally {
                font.dispose();
            }
        }
    }

    @Test
    public void aClipKeepsOnlyItsRowsLines() {
        CgPaintProgram.Builder out = new CgPaintProgram.Builder(32, 32);
        // A square from row 2 to row 30: its two upright sides, in each of four bands of 8
        out.moveTo(1f, 2f);
        out.lineTo(9f, 2f);
        out.lineTo(9f, 30f);
        out.lineTo(1f, 30f);
        out.pushClip(false);
        CgPaintProgram program = out.build();
        assertEquals(4, program.bands.length / CgPaintProgram.BAND_WORDS);
        for (int band = 0; band < 4; band++) assertEquals(2, program.bands[band * CgPaintProgram.BAND_WORDS + 1]);
    }

    @Test
    public void whatNestsPastTheKernelsStacksIsNoProgram() {
        CgPaintProgram.Builder out = new CgPaintProgram.Builder(4, 4);
        for (int i = 0; i <= CgPaintProgram.MAX_GROUPS; i++) out.pushGroup();
        assertNull(out.build());
    }
}
