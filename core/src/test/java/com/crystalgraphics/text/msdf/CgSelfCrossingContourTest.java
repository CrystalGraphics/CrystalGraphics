package com.crystalgraphics.text.msdf;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.font.CgFontVariation;
import com.crystalgraphics.api.font.CgGlyphKey;
import com.crystalgraphics.text.cache.CgGlyphGenerationResult;
import com.crystalgraphics.text.cache.CgMsdfAtlasKey;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.List;

import static org.junit.Assert.assertEquals;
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

    /**
     * Where contours overlap, the sign pass flips texels, and a flipped texel's channels sampled against its neighbours'
     * once dipped outside between them. JetBrains Mono Bold's "m" had four such specks.
     */
    @Test
    public void noSpecksOfBackgroundBetweenTexelsWhereContoursOverlap() throws IOException {
        CgFont regular = CgFont.load(bytes("/fonts/JetBrainsMono-Variable.ttf"), "specks", CgFontStyle.REGULAR, 80);
        CgFont bold = regular.withVariations(List.of(new CgFontVariation("wght", 700)));
        try {
            CgMsdfAtlasConfig config = CgMsdfAtlasConfig.defaultConfig();
            CgFontKey fontKey = bold.getKey();
            for (char c : "mhad".toCharArray()) {
                CgGlyphKey key = new CgGlyphKey(fontKey, bold.getGlyphIndex(c), true, 0, false, 0);
                CgGlyphGenerationResult glyph = CgMsdfGenerator.prepareGlyph(key, fontKey, bold.getMsdfFont(),
                        new CgMsdfAtlasKey(fontKey, config), config);
                assertNotNull(glyph);
                assertEquals("specks in " + c, 0, specks(glyph));
            }
        } finally {
            bold.dispose();
            regular.dispose();
        }
    }

    /** Small areas read as background and closed in by ink, sampling four times a texel each way. */
    private static int specks(CgGlyphGenerationResult glyph) {
        int scale = 4, width = glyph.getWidth() * scale, height = glyph.getHeight() * scale;
        boolean[] outside = new boolean[width * height];
        for (int i = 0; i < outside.length; i++) {
            float u = (i % width + 0.5f) / scale - 0.5f, v = (i / width + 0.5f) / scale - 0.5f;
            outside[i] = medianOfTexels(glyph, u, v) < 0.5f;
        }
        int specks = 0;
        boolean[] seen = new boolean[outside.length];
        ArrayDeque<Integer> open = new ArrayDeque<>();
        for (int start = 0; start < outside.length; start++) {
            if (!outside[start] || seen[start]) continue;
            seen[start] = true;
            open.push(start);
            int area = 0;
            boolean reachesBorder = false;
            while (!open.isEmpty()) {
                int at = open.pop(), x = at % width, y = at / width;
                area++;
                reachesBorder |= x == 0 || y == 0 || x == width - 1 || y == height - 1;
                for (int next : new int[] {x > 0 ? at - 1 : at, x < width - 1 ? at + 1 : at,
                        y > 0 ? at - width : at, y < height - 1 ? at + width : at}) {
                    if (outside[next] && !seen[next]) {
                        seen[next] = true;
                        open.push(next);
                    }
                }
            }
            // A counter is far larger than six texels
            if (!reachesBorder && area < 6 * scale * scale) specks++;
        }
        return specks;
    }

    /** The field's median at a point in atlas pixels from the pen, sampled bilinearly as the shader samples it. */
    private static float medianAt(CgGlyphGenerationResult glyph, float x0, float y0) {
        float u = (x0 - glyph.getPlaneLeft()) / (glyph.getPlaneRight() - glyph.getPlaneLeft()) * glyph.getWidth() - 0.5f;
        float v = (glyph.getPlaneTop() - y0) / (glyph.getPlaneTop() - glyph.getPlaneBottom()) * glyph.getHeight() - 0.5f;
        return medianOfTexels(glyph, u, v);
    }

    /** The same, at a point in texels. */
    private static float medianOfTexels(CgGlyphGenerationResult glyph, float u, float v) {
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
        x = Math.max(0, Math.min(x, glyph.getWidth() - 1));
        y = Math.max(0, Math.min(y, glyph.getHeight() - 1));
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
