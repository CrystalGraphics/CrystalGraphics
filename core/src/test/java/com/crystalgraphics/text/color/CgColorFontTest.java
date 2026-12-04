package com.crystalgraphics.text.color;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.text.CgBakedGlyphs;
import com.crystalgraphics.api.text.CgGlyphPicture;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.text.font.CgColourFontPaintTest;
import com.crystalgraphics.util.io.CgTextureIO.CgImageData;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** A colour font's glyphs as pictures: loading a face of pictures alone, laying it out, decoding its glyphs. */
public class CgColorFontTest {

    private static CgFont load(String name) {
        return CgFont.load(CgColourFontPaintTest.font(name), "test-" + name, CgFontStyle.REGULAR, 32);
    }

    @Test
    public void storedPicturesLoadSizeAndLayOut() {
        for (String name : new String[] {"openmoji-cbdt", "openmoji-sbix"}) {
            CgFont font = load(name);
            try {
                assertTrue(name, font.isPictureOnly());
                assertTrue(name + " ascender", font.getMetrics().getAscender() > 10f);
                CgBakedGlyphs baked = CgTextLayout.of("😀", CgFontFamily.of(font)).build().baked();
                CgGlyphPicture picture = baked.emoji()[0];
                assertNotNull(name, picture);
                assertTrue(name + " advance", CgTextLayout.of("😀", CgFontFamily.of(font)).build().totalWidth() > 16f);
                assertTrue(name + " box", picture.boxWidth() > 0.5f && picture.boxHeight() > 0.5f);
                CgImageData pixels = picture.pixels(32);
                assertNotNull(name, pixels);
                assertTrue(name, pixels.width() >= 32 && pixels.channels() == 4);
            } finally {
                font.dispose();
            }
        }
    }

    @Test
    public void aCodePointWithoutAPictureIsAnotherFacesJob() {
        CgFont font = load("openmoji-cbdt");
        try {
            assertTrue(font.canDisplayCodePoint(0x1F600));
            assertTrue("joiners are invisible anyway", font.canDisplayCodePoint(0x200D) || font.getGlyphIndex(0x200D) == 0);
            assertFalse(font.canDisplayCodePoint('A'));
        } finally {
            font.dispose();
        }
    }

    @Test
    public void aLayeredFontIsLeftToItsLayers() {
        CgFont font = load("openmoji-colr0");
        try {
            assertFalse(font.isPictureOnly());
            assertNull(CgColorFont.of(font));
            assertNull(CgTextLayout.of("❤", CgFontFamily.of(font)).build().baked().emoji());
        } finally {
            font.dispose();
        }
    }

    @Test
    public void severalSizesShareOneReader() {
        CgFont font = load("openmoji-sbix");
        try {
            assertEquals(CgColorFont.of(font), CgColorFont.of(font.atSize(64)));
        } finally {
            font.dispose();
        }
    }
}
