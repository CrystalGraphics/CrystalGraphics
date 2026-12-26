package com.crystalgraphics.api.text;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontMetrics;
import com.crystalgraphics.api.font.CgFontStyle;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;

import static org.junit.Assert.*;

public class CgTextOrientationTest {

    private static final float SIZE = 40f;
    private CgFont font;
    private CgFontFamily family;

    @Before
    public void load() throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/fonts/MPLUS1p-Regular.ttf")) {
            font = CgFont.load(in.readAllBytes(), "orientation", CgFontStyle.REGULAR, (int) SIZE);
        }
        family = CgFontFamily.of(font);
    }

    @After
    public void dispose() {
        font.dispose();
    }

    @Test
    public void horizontalMarksNothing() {
        assertNull(layout("a漢", CgTextOrientation.HORIZONTAL).baked().upright());
    }

    @Test
    public void mixedStandsCjkUprightAndLeavesLatinTurningWithTheLine() {
        CgBakedGlyphs mixed = layout("a漢字b", CgTextOrientation.MIXED).baked();
        CgBakedGlyphs flat = layout("a漢字b", CgTextOrientation.HORIZONTAL).baked();
        assertArrayEquals(new boolean[]{false, true, true, false}, mixed.upright());
        assertEquals(flat.penX()[0], mixed.penX()[0], 0.01f);
        assertEquals(flat.penY()[0], mixed.penY()[0], 0.01f);
    }

    @Test
    public void anUprightGlyphAdvancesAnEmAndIsCentredOnTheEmBox() {
        CgTextLayout upright = layout("漢漢", CgTextOrientation.UPRIGHT);
        CgBakedGlyphs baked = upright.baked();
        CgFontMetrics metrics = font.getMetrics();
        assertEquals(2 * SIZE, upright.totalWidth(), 1f);
        // Its left edge is half an em to one side of the box's middle, which turning puts across the line
        float offsetY = upright.lines().get(0).get(0).offsetsY()[0];
        assertEquals(SIZE / 2f, offsetY - (metrics.getDescender() - metrics.getAscender()) / 2f, 1f);
        // And its own left edge, along the line, is the baseline's distance into the square
        assertEquals(SIZE * 0.88f, baked.penX()[0], SIZE * 0.1f);
    }

    @Test
    public void aWrappedUprightLineKeepsItsGlyphsUpright() {
        CgTextLayout layout = CgTextLayout.of("漢字漢字", family).orientation(CgTextOrientation.MIXED)
                .maxWidth(SIZE * 2.5f).build();
        assertEquals(2, layout.lines().size());
        assertArrayEquals(new boolean[]{true, true, true, true}, layout.baked().upright());
    }

    private CgTextLayout layout(String text, CgTextOrientation orientation) {
        return CgTextLayout.of(text, family).orientation(orientation).build();
    }
}
