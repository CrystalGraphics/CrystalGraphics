package com.crystalgraphics.text.layout;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.crystalgraphics.api.text.CgFontPalette;
import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.text.CgBakedGlyphs;
import com.crystalgraphics.api.text.CgShapedRun;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.text.font.CgColorGlyphs;
import org.junit.After;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;

/**
 * A colour emoji from a COLR font bakes as its layers, each in the font's palette colour, at one pen position. The font is
 * Twemoji Mozilla cut down to six emoji and the letter A.
 */
public class CgColorGlyphLayoutTest {

    private CgFont font;

    @After
    public void dispose() {
        if (font != null) font.dispose();
    }

    private CgFontFamily twemoji() {
        try (InputStream in = CgColorGlyphLayoutTest.class.getResourceAsStream("/fonts/Twemoji-Subset.ttf")) {
            font = CgFont.load(in.readAllBytes(), "/fonts/Twemoji-Subset.ttf", CgFontStyle.REGULAR, 32);
            return CgFontFamily.of(font);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    public void theFontsLayersAndPaletteAreRead() {
        twemoji();
        CgColorGlyphs colour = CgColorGlyphs.of(font);
        int grinning = colour.find(font.getGlyphIndex(0x1F600));
        assertTrue(grinning >= 0);
        assertEquals(3, colour.layerCount(grinning));
        assertEquals("the face is Twemoji's yellow", 0xFFFFCC4D, colour.layerArgb(grinning, 0, colour.colours(CgFontPalette.NORMAL)));
        assertEquals("an ordinary glyph has no layers", -1, colour.find(font.getGlyphIndex('A')));
        assertTrue("Twemoji's base glyphs are empty, so a layer is never the base",
                colour.layerGlyph(grinning, 0) != font.getGlyphIndex(0x1F600));
    }

    @Test
    public void anEmojiBakesAsItsLayersAtOnePenPosition() {
        CgTextLayout layout = CgTextLayout.of("A😀A", twemoji()).build();
        CgBakedGlyphs baked = layout.baked();
        assertEquals("A, the face's three layers, A", 5, baked.glyphCount());
        CgShapedRun run = layout.lines().get(0).get(0);
        assertEquals(5, run.bakedGlyphCount());

        assertEquals(0, baked.colourLayer()[0]);
        for (int i = 1; i <= 3; i++) {
            assertTrue((baked.colourLayer()[i] & CgBakedGlyphs.LAYER) != 0);
            assertTrue((baked.colourLayer()[i] & CgBakedGlyphs.OWN_COLOUR) != 0);
            assertEquals("every layer at the emoji's position", baked.penX()[1], baked.penX()[i], 0f);
        }
        assertNotEquals(baked.argbColor()[1], baked.argbColor()[2]);
        assertEquals(0, baked.colourLayer()[4]);
        assertTrue("the next letter comes after the emoji's one advance", baked.penX()[4] > baked.penX()[3]);
    }

    @Test
    public void anEmojiTakesTheSameWidthAsBefore() {
        CgFontFamily family = twemoji();
        float emoji = CgTextLayout.of("😀", family).build().totalWidth();
        assertTrue(emoji > 0f);
        float two = CgTextLayout.of("😀😀", family).build().totalWidth();
        assertEquals(2f * emoji, two, 0.01f);
    }
}
