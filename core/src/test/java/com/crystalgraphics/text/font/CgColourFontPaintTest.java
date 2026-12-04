package com.crystalgraphics.text.font;

import com.crystalgraphics.harfbuzz.HBFont;
import com.crystalgraphics.harfbuzz.HBPaintList;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** HarfBuzz paints a glyph of every colour format into one op list: the natives behind colour fonts. */
public class CgColourFontPaintTest {

    /** The small fonts under {@code colour-fonts/}: OpenMoji (CC BY-SA 4.0) and Noto Color Emoji (OFL), subset. */
    public static byte[] font(String name) {
        try (InputStream in = CgColourFontPaintTest.class.getResourceAsStream("/colour-fonts/" + name + ".ttf")) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static HBFont open(String name) {
        HBFont font = HBFont.createFromMemory(font(name), 0);
        font.setScale(font.upem(), font.upem());
        font.setPpem(64, 64);
        return font;
    }

    /** Every op code in the list, in order, walking each one's operands. */
    private static List<Integer> ops(HBPaintList paint) {
        int[] o = paint.ops();
        List<Integer> codes = new ArrayList<>();
        int at = 0;
        while (at < o.length) {
            int code = o[at++];
            codes.add(code);
            switch (code) {
                case HBPaintList.PUSH_TRANSFORM -> at += 6;
                case HBPaintList.PUSH_CLIP_GLYPH, HBPaintList.POP_GROUP -> at += 1;
                case HBPaintList.PUSH_CLIP_RECT -> at += 4;
                case HBPaintList.SOLID -> at += 2;
                case HBPaintList.LINEAR, HBPaintList.RADIAL -> at = colorLine(o, at + 6);
                case HBPaintList.SWEEP -> at = colorLine(o, at + 4);
                case HBPaintList.IMAGE -> at += 10;
                case HBPaintList.POP_TRANSFORM, HBPaintList.POP_CLIP, HBPaintList.PUSH_GROUP -> {
                }
                default -> throw new AssertionError("unknown op " + code + " at " + (at - 1));
            }
        }
        assertEquals("the walk ends at the list's end", o.length, at);
        return codes;
    }

    private static int colorLine(int[] o, int at) {
        int count = o[at + 1];
        return at + 2 + count * 3;
    }

    private static HBPaintList grin(HBFont font) {
        int glyph = font.nominalGlyph(0x1F600);
        assertTrue("no glyph for U+1F600", glyph > 0);
        return font.paintGlyph(glyph, 0, 0xFF000000, null);
    }

    @Test
    public void layersPaintSolidsClippedToGlyphs() {
        HBFont font = open("openmoji-colr0");
        try {
            assertEquals(HBFont.LAYERS, font.colourFormats());
            List<Integer> codes = ops(grin(font));
            assertTrue(codes.contains(HBPaintList.PUSH_CLIP_GLYPH));
            assertTrue(codes.contains(HBPaintList.SOLID));
            assertTrue("palettes", font.palettes()[0] >= 1);
        } finally {
            font.destroy();
        }
    }

    @Test
    public void versionOnePaintsGradients() {
        HBFont font = open("noto-gfonts");
        try {
            assertTrue((font.colourFormats() & HBFont.PAINT) != 0);
            List<Integer> codes = ops(grin(font));
            assertTrue(codes.toString(), codes.contains(HBPaintList.LINEAR) || codes.contains(HBPaintList.RADIAL));
        } finally {
            font.destroy();
        }
    }

    @Test
    public void storedPicturesArriveAsPng() {
        for (String name : new String[] {"openmoji-cbdt", "openmoji-sbix"}) {
            HBFont font = open(name);
            try {
                HBPaintList paint = grin(font);
                assertTrue(name + " " + ops(paint), ops(paint).contains(HBPaintList.IMAGE));
                byte[] png = paint.image(0);
                assertEquals(name, 'P', png[1]);
                assertEquals(name, 'N', png[2]);
            } finally {
                font.destroy();
            }
        }
    }

    @Test
    public void svgGlyphsArriveAsDocuments() {
        for (String name : new String[] {"openmoji-svg", "noto-svg"}) {
            HBFont font = open(name);
            try {
                assertTrue(name, (font.colourFormats() & HBFont.SVG) != 0);
                HBPaintList paint = grin(font);
                assertTrue(name + " " + ops(paint), ops(paint).contains(HBPaintList.IMAGE));
                assertTrue(name, paint.image(0).length > 20);
            } finally {
                font.destroy();
            }
        }
    }

    @Test
    public void outlinesAndMetricsComeFromHarfBuzz() {
        HBFont font = open("openmoji-colr0");
        try {
            int upem = font.upem();
            assertTrue(upem >= 1000);
            int glyph = font.nominalGlyph(0x2764);
            assertTrue(font.glyphAdvance(glyph) > 0);
            int[] extents = new int[4];
            assertTrue(font.glyphExtents(glyph, extents));
            assertTrue(extents[2] > 0 && extents[3] < 0);
            HBPaintList paint = font.paintGlyph(glyph, 0, 0xFF000000, null);
            int[] o = paint.ops();
            int clip = 0;
            for (int i = 0; i < o.length - 1; i++) {
                if (o[i] == HBPaintList.PUSH_CLIP_GLYPH) {
                    clip = o[i + 1];
                    break;
                }
            }
            assertTrue("the layer has an outline", font.drawGlyph(clip).length > 3);
        } finally {
            font.destroy();
        }
    }
}
