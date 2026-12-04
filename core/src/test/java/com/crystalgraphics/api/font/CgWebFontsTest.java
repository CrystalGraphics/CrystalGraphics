package com.crystalgraphics.api.font;

import com.crystalgraphics.api.text.CgFontPalette;
import com.crystalgraphics.harfbuzz.HBFont;
import com.crystalgraphics.text.color.CgColorFont;
import com.crystalgraphics.text.font.CgColorGlyphs;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class CgWebFontsTest {

    private static byte[] bytes(String path) {
        try (InputStream in = CgWebFontsTest.class.getResourceAsStream(path)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static byte[] subset(String extension) {
        return bytes("/web-fonts/noto-sans-subset." + extension);
    }

    /** Every glyph's outline and advance, as HarfBuzz reads them. */
    private static void assertSameGlyphs(byte[] expected, byte[] actual) {
        HBFont a = HBFont.createFromMemory(expected, 0), b = HBFont.createFromMemory(actual, 0);
        try {
            a.setScale(a.upem(), a.upem());
            b.setScale(b.upem(), b.upem());
            assertEquals(a.glyphCount(), b.glyphCount());
            int outlined = 0;
            for (int glyph = 0; glyph < a.glyphCount(); glyph++) {
                float[] outline = a.drawGlyph(glyph);
                if (outline.length > 0) outlined++;
                assertArrayEquals("glyph " + glyph, outline, b.drawGlyph(glyph), 0f);
                assertEquals("advance " + glyph, a.glyphAdvance(glyph), b.glyphAdvance(glyph));
            }
            assertTrue("outlines " + outlined, outlined > a.glyphCount() / 2);
        } finally {
            a.destroy();
            b.destroy();
        }
    }

    @Test
    public void webFontsDecodeToTheirTrueTypeGlyphs() {
        byte[] ttf = subset("ttf");
        for (String extension : new String[] {"woff", "woff2"}) {
            byte[] decoded = CgWebFonts.decode(subset(extension));
            assertNotEquals(extension, 'w', decoded[0]);
            assertSameGlyphs(ttf, decoded);
        }
        assertSameGlyphs(ttf, CgWebFonts.sanitize(ttf));
        assertTrue("a plain font is not touched", CgWebFonts.decode(ttf) == ttf);
    }

    @Test
    public void fontsLoadFromWebFontBytesAndFiles() throws IOException {
        CgFont plain = CgFont.load(subset("ttf"), "web:ttf", CgFontStyle.REGULAR, 32);
        CgFont fromBytes = CgFont.load(subset("woff2"), "web:woff2", CgFontStyle.REGULAR, 32);
        Path file = Files.createTempFile("cg-web-font", ".woff2");
        Files.write(file, subset("woff2"));
        CgFont fromFile = CgFont.load(file.toString(), CgFontStyle.REGULAR, 32);
        try {
            for (CgFont font : new CgFont[] {fromBytes, fromFile}) {
                assertEquals(plain.getGlyphIndex('g'), font.getGlyphIndex('g'));
                assertEquals(plain.getMetrics().getLineHeight(), font.getMetrics().getLineHeight(), 0f);
            }
        } finally {
            plain.dispose();
            fromBytes.dispose();
            fromFile.dispose();
            Files.deleteIfExists(file);
        }
    }

    @Test
    public void colourSurvivesSanitising() {
        for (String name : new String[] {"openmoji-colr0", "openmoji-colr1", "openmoji-cbdt", "openmoji-sbix",
                "openmoji-svg", "noto-gfonts", "noto-svg"}) {
            byte[] original = bytes("/colour-fonts/" + name + ".ttf");
            CgFont before = CgFont.load(original, "web:before-" + name, CgFontStyle.REGULAR, 32);
            CgFont after = CgFont.load(CgWebFonts.sanitize(original), "web:after-" + name, CgFontStyle.REGULAR, 32);
            try {
                int[] heart = {before.getGlyphIndex(0x2764), after.getGlyphIndex(0x2764)};
                assertEquals(name, heart[0], heart[1]);
                assertEquals(name, colourOf(before), colourOf(after));
            } finally {
                before.dispose();
                after.dispose();
            }
        }
    }

    /** How many of a font's glyphs are layered, and how many are pictures. */
    private static String colourOf(CgFont font) {
        CgColorGlyphs layers = CgColorGlyphs.of(font);
        CgColorFont pictures = CgColorFont.of(font);
        HBFont hb = HBFont.createFromMemory(font.getData().bytes(), 0);
        int layered = 0, pictured = 0;
        for (int glyph = 0; glyph < hb.glyphCount(); glyph++) {
            if (layers.find(glyph) >= 0) layered++;
            if (pictures != null && pictures.picture(glyph, CgFontPalette.NORMAL) != null) pictured++;
        }
        hb.destroy();
        assertTrue(layered + pictured > 0);
        return layered + " layered, " + pictured + " pictures";
    }

    private static void assertRefused(String what, byte[] font) {
        try {
            CgWebFonts.sanitize(font);
            fail(what + " was taken");
        } catch (IllegalArgumentException refused) {
            assertNotNull(refused.getMessage());
            assertTrue(refused.getMessage(), refused.getMessage().startsWith("font refused: "));
        }
    }

    @Test
    public void corruptAndOversizedFontsAreRefusedByName() {
        byte[] woff2 = subset("woff2"), ttf = subset("ttf");
        assertRefused("truncated WOFF2", Arrays.copyOf(woff2, woff2.length / 2));
        assertRefused("truncated TTF", Arrays.copyOf(ttf, ttf.length / 2));
        assertRefused("truncated WOFF", Arrays.copyOf(subset("woff"), 200));
        assertRefused("not a font", "<html>404</html>".getBytes());
        assertRefused("empty", new byte[0]);
        byte[] huge = woff2.clone();
        ByteBuffer.wrap(huge).putInt(16, 0x7FFF0000);   // totalSfntSize
        assertRefused("a WOFF2 claiming 2 GB", huge);
        huge = ttf.clone();
        ByteBuffer.wrap(huge).putInt(12 + 12, 0x7FFF0000);   // the first table's length
        assertRefused("a table past the file's end", huge);
    }

    @Test
    public void randomDamageNeverCrashes() {
        java.util.Random random = new java.util.Random(7);
        for (String extension : new String[] {"ttf", "woff", "woff2"}) {
            byte[] good = subset(extension);
            for (int run = 0; run < 400; run++) {
                byte[] bad = good.clone();
                for (int flip = random.nextInt(8); flip >= 0; flip--) {
                    bad[4 + random.nextInt(bad.length - 4)] = (byte) random.nextInt(256);
                }
                try {
                    CgWebFonts.sanitize(bad);
                } catch (IllegalArgumentException refused) {
                    // most are
                }
            }
        }
    }
}
