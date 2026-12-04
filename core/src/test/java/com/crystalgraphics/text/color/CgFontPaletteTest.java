package com.crystalgraphics.text.color;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.text.CgBakedGlyphs;
import com.crystalgraphics.api.text.CgFontPalette;
import com.crystalgraphics.api.text.CgFontVariantEmoji;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.text.font.CgColourFontPaintTest;
import com.crystalgraphics.util.io.CgTextureIO.CgImageData;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** {@code font-palette} and {@code font-variant-emoji} through the layout. */
public class CgFontPaletteTest {

    private static CgFont plain, layered, painted;

    @BeforeClass
    public static void load() {
        plain = load("openmoji-plain");
        layered = load("openmoji-colr0");
        painted = load("openmoji-colr1");
    }

    @AfterClass
    public static void dispose() {
        plain.dispose();
        layered.dispose();
        painted.dispose();
    }

    private static CgFont load(String name) {
        return CgFont.load(CgColourFontPaintTest.font(name), "palette-" + name, CgFontStyle.REGULAR, 32);
    }

    private static CgFontPalette allGreen() {
        CgFontPalette palette = CgFontPalette.NORMAL;
        for (int i = 0; i < 15; i++) palette = palette.override(i, 0xFF00FF00);
        return palette;
    }

    @Test
    public void overriddenColoursReachLayers() {
        CgBakedGlyphs baked = CgTextLayout.of("❤", CgFontFamily.of(layered)).palette(allGreen()).build().baked();
        boolean green = false;
        for (int argb : baked.argbColor()) green |= argb == 0xFF00FF00;
        assertTrue(green);
        for (int argb : CgTextLayout.of("❤", CgFontFamily.of(layered)).build().baked().argbColor()) {
            assertTrue("the plain palette is untouched", argb != 0xFF00FF00);
        }
    }

    @Test
    public void overriddenColoursReachPaintings() {
        CgImageData normal = painting(CgFontPalette.NORMAL), green = painting(allGreen());
        int greens = 0, before = 0;
        for (int i = 0; i < green.width() * green.height(); i++) {
            if (isGreen(green, i)) greens++;
            if (isGreen(normal, i)) before++;
        }
        assertTrue(greens + " green pixels, " + before + " before", greens > 100 && before < greens / 10);
    }

    private static CgImageData painting(CgFontPalette palette) {
        return CgTextLayout.of("❤", CgFontFamily.of(painted)).palette(palette).build().baked().emoji()[0].pixels(64);
    }

    private static boolean isGreen(CgImageData data, int pixel) {
        return (data.pixels().get(pixel * 4) & 255) < 40 && (data.pixels().get(pixel * 4 + 1) & 255) > 200
                && (data.pixels().get(pixel * 4 + 3) & 255) > 200;
    }

    @Test
    public void presentationPicksTheFace() {
        CgFontFamily plainFirst = CgFontFamily.of(plain, layered);
        assertEquals(plain.getKey(), face(plainFirst, "❤", CgFontVariantEmoji.NORMAL));
        assertEquals(layered.getKey(), face(plainFirst, "❤️", CgFontVariantEmoji.NORMAL));
        assertEquals(layered.getKey(), face(plainFirst, "❤", CgFontVariantEmoji.EMOJI));
        assertEquals("a selector wins over the property", plain.getKey(),
                face(plainFirst, "❤︎", CgFontVariantEmoji.EMOJI));
        CgFontFamily colourFirst = CgFontFamily.of(layered, plain);
        assertEquals(plain.getKey(), face(colourFirst, "❤", CgFontVariantEmoji.TEXT));
        assertEquals("U+2764 is text by default", plain.getKey(), face(colourFirst, "❤", CgFontVariantEmoji.UNICODE));
    }

    private static Object face(CgFontFamily family, String text, CgFontVariantEmoji variant) {
        return CgTextLayout.of(text, family).variantEmoji(variant).build().baked().fontKeys()[0];
    }

    @Test
    public void aPaletteAFontLacksIsItsFirst() {
        assertNotNull(painting(CgFontPalette.base(9)));
        assertNull(CgFontPalette.NORMAL.overrides());
        assertEquals(0, CgFontPalette.DARK.select(new int[] {1, 0, 0}));
    }
}
