package com.crystalgraphics.text.render;

import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.font.CgGlyphKey;
import com.crystalgraphics.api.font.CgGlyphPlacement;
import com.crystalgraphics.render.ui.element.CgQuadRecord;
import com.crystalgraphics.text.atlas.CgGlyphAtlas;
import com.crystalgraphics.text.cache.CgPictureField;
import com.crystalgraphics.text.style.CgTextLayer;
import com.crystalgraphics.text.style.CgTextPaint;
import com.crystalgraphics.text.style.CgTextStyle;
import org.joml.Matrix4f;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** A picture's effects as quads: which layers go under and over the picture, and what each quad tells text.glsl. */
public class CgPictureEffectsTest {

    /** A field of 100 by 60 texels with 20 of padding: the picture is the middle 60 by 20. */
    private static final CgPictureField FIELD = new CgPictureField(new CgGlyphPlacement(
            new CgGlyphKey(new CgFontKey("picture:test", CgFontStyle.REGULAR, 100), 0, true), 0, 2,
            CgGlyphAtlas.Type.MTSDF, 0, 0, 100, 60, 0, 0, 100, 60, 0.1f, 0.2f, 0.3f, 0.4f, 40f), 20, 100, 60);

    private List<float[]> draw(CgTextStyle style, boolean over) {
        // The picture drawn 120 by 40 at (10, 20): 2 local units a texel
        CgPictureEffects effects = new CgPictureEffects();
        int n = effects.write(new Matrix4f(), 0, 0, FIELD, 10f, 20f, 120f, 40f, style, 0xFFFFFFFF, over);
        List<float[]> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(Arrays.copyOfRange(effects.quads(), i * CgQuadRecord.FLOATS, (i + 1) * CgQuadRecord.FLOATS));
        }
        return out;
    }

    private static final CgTextStyle STACK = CgTextStyle.builder(null)
            .layer(CgTextLayer.shadow("drop").offset(4f, 6f).blur(2f).spread(1f).paint(0x80000000))
            .layer(CgTextLayer.outline("stroke").width(3f).paint(0xFFFFD700).align(CgTextLayer.Align.OUTSIDE))
            .layer(CgTextLayer.fill("picture"))
            .layer(CgTextLayer.shadow("inner").inset(true).offset(2f, 4f).blur(1f).paint(0xFF000000))
            .layer(CgTextLayer.fill("tint").paint(0x40FF0000)).build();

    @Test
    public void theFirstFillIsThePictureAndSplitsTheStack() {
        assertEquals("a shadow, then the outline", 2, draw(STACK, false).size());
        assertEquals("the inset shadow, then the silhouette tint", 2, draw(STACK, true).size());
    }

    @Test
    public void eachQuadCoversTheFieldAndCarriesItsLayer() {
        List<float[]> under = draw(STACK, false);
        float[] drop = under.get(0), stroke = under.get(1);
        // The quad is the picture grown by the padding (20 texels, 40 local across, 40 down), moved by the offset
        assertEquals(10f - 40f + 4f, drop[CgQuadRecord.ORIGIN], 1e-4f);
        assertEquals(20f - 40f + 6f, drop[CgQuadRecord.ORIGIN + 1], 1e-4f);
        assertEquals(120f + 80f, drop[CgQuadRecord.RIGHT], 1e-4f);
        assertEquals(CgTextBatch.KIND_FIELD_OUTER, drop[CgQuadRecord.CUSTOM0 + 3], 0f);
        assertEquals("the blur in texels", 1f, drop[CgQuadRecord.CUSTOM0 + 2], 1e-4f);
        assertEquals("the spread in texels", 0.5f, drop[CgQuadRecord.CUSTOM1 + 2], 1e-4f);
        assertEquals(40f, drop[CgQuadRecord.CUSTOM1 + 3], 0f);
        assertEquals(0.1f, drop[CgQuadRecord.UV0], 0f);
        assertEquals(2f, drop[CgQuadRecord.ATLAS_LAYER], 0f);

        assertEquals("the width in texels", 1.5f, stroke[CgQuadRecord.CUSTOM1], 1e-4f);
        assertEquals("under the picture: the grown shape", 0f, stroke[CgQuadRecord.CUSTOM1 + 2], 0f);

        float[] inset = draw(STACK, true).get(0);
        assertEquals(CgTextBatch.KIND_FIELD_INSET, inset[CgQuadRecord.CUSTOM0 + 3], 0f);
        assertEquals("the offset in uv: 2 of 200 local across 0.2 uv", 0.002f, inset[CgQuadRecord.CUSTOM0], 1e-6f);
        assertEquals(10f - 40f, inset[CgQuadRecord.ORIGIN], 1e-4f);
    }

    @Test
    public void onlyColoursPaintAPicturesEffects() {
        CgTextStyle gradient = CgTextStyle.builder(null)
                .layer(CgTextLayer.outline("stroke").width(2f).paint(CgTextPaint.gradient(CgTextPaint.Space.RUN, 0f,
                        new float[]{0f, 1f}, new int[]{0xFFFF0000, 0xFF0000FF})))
                .layer(CgTextLayer.fill("picture")).build();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> draw(gradient, false));
        assertTrue(e.getMessage(), e.getMessage().contains("stroke"));
    }

    @Test
    public void withNoFillThePictureGoesUnderTheFirstInsetShadow() {
        CgTextStyle noFill = CgTextStyle.builder(null)
                .layer(CgTextLayer.shadow("glow").blur(3f).paint(0xFF00FFFF))
                .layer(CgTextLayer.shadow("inner").inset(true).paint(0xFF000000)).build();
        assertEquals(1, draw(noFill, false).size());
        assertEquals(1, draw(noFill, true).size());
        assertEquals(CgTextBatch.KIND_FIELD_INSET, draw(noFill, true).get(0)[CgQuadRecord.CUSTOM0 + 3], 0f);
    }
}
