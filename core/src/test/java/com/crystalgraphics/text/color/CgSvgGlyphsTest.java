package com.crystalgraphics.text.color;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.text.CgGlyphPicture;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.render.ui.svg.CgSvgResolver;
import com.crystalgraphics.render.ui.svg.CgSvgScanner;
import com.crystalgraphics.render.ui.svg.CgSvgScene;
import com.crystalgraphics.text.font.CgColourFontPaintTest;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** {@code SVG} table glyphs drawn on the CPU. */
public class CgSvgGlyphsTest {

    @Test
    public void aSvgEmojiCompiles() {
        for (String name : new String[] {"openmoji-svg", "noto-svg"}) {
            CgFont font = CgFont.load(CgColourFontPaintTest.font(name), "svg-" + name, CgFontStyle.REGULAR, 32);
            try {
                CgGlyphPicture[] pictures = CgTextLayout.of("😀", CgFontFamily.of(font)).build().baked().emoji();
                assertNotNull(name, pictures);
                CgPaintProgram program = ((CgPaintedPicture) pictures[0]).program(64);
                assertNotNull(name, program);
                assertTrue(name + " " + program.width(), program.width() >= 64);
                assertTrue(name + " ops", program.opCount >= 3);
                assertTrue(name + " lines", program.segments.length > 0);
            } finally {
                font.dispose();
            }
        }
    }

    /** A radial gradient stretched twice across: pixels cross it half as fast along x as along y. */
    @Test
    public void aStretchedRadialGradientStaysStretched() {
        String svg = "<svg xmlns='http://www.w3.org/2000/svg'><radialGradient id='g' gradientUnits='userSpaceOnUse'"
                + " cx='0' cy='0' r='10' gradientTransform='matrix(2 0 0 1 20 20)'><stop offset='0' stop-color='#000'/>"
                + "<stop offset='1' stop-color='#fff'/></radialGradient>"
                + "<rect x='0' y='0' width='40' height='40' fill='url(#g)'/></svg>";
        CgSvgScene scene = CgSvgResolver.resolve(CgSvgScanner.scan(svg), 4);
        CgPaintProgram program = CgSvgGlyphs.compile(scene, 40, 40, 0, 0, 40, 40, 0xFF000000);
        int op = op(program, CgPaintProgram.OP_GRADIENT);
        assertEquals(CgPaintProgram.CIRCLE, program.ops[op + 1] & 255);
        float across = Float.intBitsToFloat(program.ops[op + 4]), down = Float.intBitsToFloat(program.ops[op + 7]);
        assertEquals(2f * across, down, 1e-4f);
    }

    @Test
    public void paletteVariablesTakeThePalettesColour() throws Exception {
        byte[] document = ("<svg xmlns='http://www.w3.org/2000/svg'><g id='glyph7'>"
                + "<rect width='8' height='8' fill='var(--color0, #00f)'/></g></svg>").getBytes(StandardCharsets.UTF_8);
        CgSvgScene scene = new CgSvgGlyphs().glyph(0, () -> document, 7, 8, 4, new int[] {0xFFFF0000});
        CgPaintProgram program = CgSvgGlyphs.compile(scene, 8, 8, 0, 0, 8, 8, 0xFF000000);
        assertEquals(0xFFFF0000, program.ops[op(program, CgPaintProgram.OP_SOLID) + 1]);
    }

    /** Where the first operation of {@code type} starts in the program's words. */
    private static int op(CgPaintProgram program, int type) {
        for (int at = 0; at < program.ops.length; at += CgPaintProgram.OP_WORDS) {
            if (program.ops[at] == type) return at;
        }
        throw new AssertionError("no operation " + type);
    }
}
