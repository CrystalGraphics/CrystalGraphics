package com.crystalgraphics.text.color;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.text.CgGlyphPicture;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.render.ui.svg.CgSvgRaster;
import com.crystalgraphics.render.ui.svg.CgSvgResolver;
import com.crystalgraphics.render.ui.svg.CgSvgScanner;
import com.crystalgraphics.render.ui.svg.CgSvgScene;
import com.crystalgraphics.render.ui.svg.CgSvgTransform;
import com.crystalgraphics.text.font.CgColourFontPaintTest;
import com.crystalgraphics.util.io.CgTextureIO.CgImageData;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** {@code SVG} table glyphs drawn on the CPU. */
public class CgSvgGlyphsTest {

    @Test
    public void aSvgEmojiDraws() {
        for (String name : new String[] {"openmoji-svg", "noto-svg"}) {
            CgFont font = CgFont.load(CgColourFontPaintTest.font(name), "svg-" + name, CgFontStyle.REGULAR, 32);
            try {
                CgGlyphPicture[] pictures = CgTextLayout.of("😀", CgFontFamily.of(font)).build().baked().emoji();
                assertNotNull(name, pictures);
                CgImageData data = pictures[0].pixels(64);
                int opaque = 0;
                for (int i = 0; i < data.width() * data.height(); i++) {
                    if ((data.pixels().get(i * 4 + 3) & 255) > 250) opaque++;
                }
                assertTrue(name + " opaque " + opaque, opaque > 64 * 64 / 4);
            } finally {
                font.dispose();
            }
        }
    }

    /** A radial gradient stretched twice across: its edge is twice as far along x as along y. */
    @Test
    public void aStretchedRadialGradientStaysStretched() {
        String svg = "<svg xmlns='http://www.w3.org/2000/svg'><radialGradient id='g' gradientUnits='userSpaceOnUse'"
                + " cx='0' cy='0' r='10' gradientTransform='matrix(2 0 0 1 20 20)'><stop offset='0' stop-color='#000'/>"
                + "<stop offset='1' stop-color='#fff'/></radialGradient>"
                + "<rect x='0' y='0' width='40' height='40' fill='url(#g)'/></svg>";
        CgSvgScene scene = CgSvgResolver.resolve(CgSvgScanner.scan(svg), 4);
        byte[] rgba = CgSvgRaster.draw(scene, CgSvgTransform.IDENTITY, 40, 40, 0xFF000000);
        // Half way out: five units down, ten across
        int down = rgba[(25 * 40 + 20) * 4] & 255;
        int across = rgba[(20 * 40 + 30) * 4] & 255;
        assertEquals(down, across, 24);
        assertTrue("mid grey " + across, across > 90 && across < 170);
    }

    @Test
    public void paletteVariablesTakeThePalettesColour() throws Exception {
        byte[] document = ("<svg xmlns='http://www.w3.org/2000/svg'><g id='glyph7'>"
                + "<rect width='8' height='8' fill='var(--color0, #00f)'/></g></svg>").getBytes(StandardCharsets.UTF_8);
        CgSvgScene scene = new CgSvgGlyphs().glyph(0, () -> document, 7, 8, 4, new int[] {0xFFFF0000});
        byte[] rgba = CgSvgRaster.draw(scene, CgSvgTransform.IDENTITY, 8, 8, 0xFF000000);
        assertEquals(255, rgba[0] & 255);
        assertEquals(0, rgba[2] & 255);
    }
}
