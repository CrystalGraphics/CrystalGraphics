package com.crystalgraphics.text.color;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontFamilyGroup;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.text.CgBakedGlyphs;
import com.crystalgraphics.api.text.CgFontPalette;
import com.crystalgraphics.api.text.CgStyleSpan;
import com.crystalgraphics.api.text.CgStyledText;
import com.crystalgraphics.api.text.CgFontVariantEmoji;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.text.font.CgColourFontPaintTest;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.List;
import java.util.Map;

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
    public void aSpansPaletteIsItsOwn() {
        CgStyleSpan green = CgStyleSpan.builder().start(1).end(2).palette(allGreen()).build();
        int[] colours = CgTextLayout.of(new CgStyledText("❤❤", List.of(green)),
                CgFontFamilyGroup.of(Map.of(CgFontStyle.REGULAR, CgFontFamily.of(layered)))).build().baked().argbColor();
        int greens = 0;
        for (int argb : colours) if (argb == 0xFF00FF00) greens++;
        assertTrue(greens > 0 && greens < colours.length / 2 + 1);
    }

    @Test
    public void aMixsColoursReachLayers() {
        CgFontPalette blue = CgFontPalette.NORMAL;
        for (int i = 0; i < 15; i++) blue = blue.override(i, 0xFF0000FF);
        CgFontPalette half = CgFontPalette.mix(allGreen(), blue, "srgb", 0.5f, 0.5f);
        boolean mixed = false;
        for (int argb : CgTextLayout.of("❤", CgFontFamily.of(layered)).palette(half).build().baked().argbColor()) {
            mixed |= argb == 0xFF008080;
        }
        assertTrue(mixed);
    }

    @Test
    public void overriddenColoursReachPaintings() {
        int green = greens(painting(CgFontPalette.NORMAL)), after = greens(painting(allGreen()));
        assertTrue(after + " green fills, " + green + " before", after > 0 && green == 0);
    }

    private static CgPaintProgram painting(CgFontPalette palette) {
        return ((CgPaintedPicture) CgTextLayout.of("❤", CgFontFamily.of(painted)).palette(palette).build().baked()
                .emoji()[0]).program(64);
    }

    /** Solid fills and gradient stops of pure green. */
    private static int greens(CgPaintProgram program) {
        int found = 0;
        for (int at = 0; at < program.ops.length; at += CgPaintProgram.OP_WORDS) {
            if (program.ops[at] == CgPaintProgram.OP_SOLID && program.ops[at + 1] == 0xFF00FF00) found++;
        }
        for (int at = 0; at < program.stops.length; at += CgPaintProgram.STOP_WORDS) {
            if (Float.intBitsToFloat(program.stops[at]) == 0f && Float.intBitsToFloat(program.stops[at + 1]) == 1f
                    && Float.intBitsToFloat(program.stops[at + 2]) == 0f) found++;
        }
        return found;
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
