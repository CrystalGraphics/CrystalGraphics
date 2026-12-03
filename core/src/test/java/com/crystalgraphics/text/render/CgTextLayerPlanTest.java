package com.crystalgraphics.text.render;

import com.crystalgraphics.render.ui.effect.CgEffectQuads;
import com.crystalgraphics.api.paint.effect.CgEffect;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static com.crystalgraphics.text.render.CgTextBatch.STEP_OVER;
import static com.crystalgraphics.text.render.CgTextBatch.STEP_UNDER;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The order a style's layers paint in, where its decorations go, and which outlines are rings. */
public class CgTextLayerPlanTest {

    private static final CgEffect.Step SHADOW = CgEffect.dropShadow("shadow").offset(2f, 2f).paint(0x80000000).build();
    private static final CgEffect.Step OUTLINE = CgEffect.stroke("outline").width(2f).paint(0xFF000000).build();
    private static final CgEffect.Step FILL = CgEffect.fill("fill").build();

    @Test
    public void slatesOrderDecoratesUnderTheOutlineAndOverTheFill() {
        assertArrayEquals(new int[]{0, STEP_UNDER, 1, 2, STEP_OVER}, steps(SHADOW, OUTLINE, FILL));
    }

    @Test
    public void aStrokeOverItsFillComesAfterTheLineThrough() {
        assertArrayEquals(new int[]{0, STEP_UNDER, 1, STEP_OVER, 2}, steps(SHADOW, FILL, OUTLINE));
    }

    @Test
    public void hollowTextDecoratesAroundItsOutline() {
        assertArrayEquals(new int[]{STEP_UNDER, 0, STEP_OVER}, steps(OUTLINE));
    }

    @Test
    public void shadowsAloneStillDrawTheirDecorationsOverThem() {
        assertArrayEquals(new int[]{0, STEP_UNDER, STEP_OVER}, steps(SHADOW));
    }

    @Test
    public void anOutlineUnderAFillIsTheGrownGlyphAndOverItTheRing() {
        assertFalse("Slate's: the fill covers its inside", CgEffectQuads.ring(List.of(SHADOW, OUTLINE, FILL), 1));
        assertTrue("CSS's stroke over its fill", CgEffectQuads.ring(List.of(FILL, OUTLINE), 1));
        assertTrue("nothing fills it", CgEffectQuads.ring(List.of(OUTLINE), 0));
    }

    @Test
    public void anOutlinesWidthReachesTheFieldAtEverySize() {
        // 0 sent an outline as a second fill; 1 at 48px drew a 5px outline 3px wide.
        assertEquals(80f / 48f, CgTextBatch.texelsPerLocal(80, 48), 1e-6f);
        assertEquals(1f, CgTextBatch.texelsPerLocal(80, 80), 1e-6f);
        assertEquals(80f / 96f, CgTextBatch.texelsPerLocal(80, 96), 1e-6f);
        assertEquals(80f / 200f, CgTextBatch.texelsPerLocal(80, 200), 1e-6f);
    }

    private static int[] steps(CgEffect.Step... layers) {
        int[] out = new int[layers.length + 2];
        return Arrays.copyOf(out, CgTextBatch.steps(List.of(layers), out));
    }
}
