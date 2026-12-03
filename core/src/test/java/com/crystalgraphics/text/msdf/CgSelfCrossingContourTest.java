package com.crystalgraphics.text.msdf;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.font.CgGlyphKey;
import com.crystalgraphics.text.cache.CgGlyphGenerationResult;
import com.crystalgraphics.text.cache.CgMsdfAtlasKey;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * A contour that crosses itself fills its loop by the nonzero rule, as FreeType draws it. Variable fonts keep such
 * contours: JetBrains Mono's "e" has its counter run 7 units into the stroke at the bar's right end, then back, so
 * without msdfgen's scanline sign pass the field drew that loop as a notch in the ink.
 */
public class CgSelfCrossingContourTest {

    @Test
    public void theLoopOfACounterCrossingItselfStaysInk() throws IOException {
        CgFont font = CgFont.load(bytes("/fonts/JetBrainsMono-Variable.ttf"), "self-crossing", CgFontStyle.REGULAR, 80);
        try {
            CgMsdfAtlasConfig config = CgMsdfAtlasConfig.defaultConfig();
            CgFontKey fontKey = font.getKey();
            CgGlyphKey key = new CgGlyphKey(fontKey, font.getGlyphIndex('e'), true, 0, false, 0);
            CgGlyphGenerationResult e = CgMsdfGenerator.prepareGlyph(key, fontKey, font.getMsdfFont(),
                    new CgMsdfAtlasKey(fontKey, config), config);
            assertNotNull(e);

            // In ems (1000 font units), times the atlas's pixels to the em: in the loop, and in the stroke around it
            float inLoop = medianAt(e, 0.432f * config.atlasScalePx(), 0.316f * config.atlasScalePx());
            float inStroke = medianAt(e, 0.470f * config.atlasScalePx(), 0.300f * config.atlasScalePx());
            System.out.printf("[self-crossing] median in the loop %.3f, in the stroke %.3f%n", inLoop, inStroke);
            assertTrue("the stroke itself is ink", inStroke > 0.5f);
            assertTrue("the loop a counter makes by crossing itself is ink, as FreeType fills it", inLoop > 0.5f);
        } finally {
            font.dispose();
        }
    }

    /** The field's median at a point in atlas pixels from the pen, sampled bilinearly as the shader samples it. */
    private static float medianAt(CgGlyphGenerationResult glyph, float x0, float y0) {
        float u = (x0 - glyph.getPlaneLeft()) / (glyph.getPlaneRight() - glyph.getPlaneLeft()) * glyph.getWidth() - 0.5f;
        float v = (glyph.getPlaneTop() - y0) / (glyph.getPlaneTop() - glyph.getPlaneBottom()) * glyph.getHeight() - 0.5f;
        int x = (int) Math.floor(u), y = (int) Math.floor(v);
        float fx = u - x, fy = v - y;
        float[] channels = new float[3];
        for (int c = 0; c < 3; c++) {
            float top = lerp(texel(glyph, x, y, c), texel(glyph, x + 1, y, c), fx);
            float bottom = lerp(texel(glyph, x, y + 1, c), texel(glyph, x + 1, y + 1, c), fx);
            channels[c] = lerp(top, bottom, fy);
        }
        return Math.max(Math.min(channels[0], channels[1]), Math.min(Math.max(channels[0], channels[1]), channels[2]));
    }

    private static float texel(CgGlyphGenerationResult glyph, int x, int y, int channel) {
        int stride = glyph.getMsdfData().length / (glyph.getWidth() * glyph.getHeight());
        return glyph.getMsdfData()[(y * glyph.getWidth() + x) * stride + channel];
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static byte[] bytes(String resource) throws IOException {
        try (InputStream in = CgSelfCrossingContourTest.class.getResourceAsStream(resource)) {
            assertNotNull(resource, in);
            return in.readAllBytes();
        }
    }
}
