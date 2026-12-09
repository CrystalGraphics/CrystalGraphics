package com.crystalgraphics.render.ui.effect;

import static org.junit.Assert.assertArrayEquals;

import com.crystalgraphics.api.paint.effect.CgEffectPaint;
import com.crystalgraphics.api.paint.effect.CgEffectPaint.Space;
import com.crystalgraphics.api.paint.gradient.CgGradient;

import org.junit.Test;

/** How a quad's corners map onto what its gradient or picture spans, as {@code Effect.primitive} reads them. */
public class CgEffectPaintQuadsTest {

    private final float[] out = new float[5];

    private float[] map(CgEffectPaint paint) {
        // A 100 x 50 box at (10, 20); a quad over its middle half
        CgEffectPaintQuads.map(paint, 10f, 20f, 100f, 50f, 35f, 20f, 50f, 50f, out);
        return out.clone();
    }

    private static CgEffectPaint paint(CgGradient shape) {
        return CgEffectPaint.gradient(Space.RUN, shape.stop(0f, 0xFF000000).stop(1f, 0xFFFFFFFF));
    }

    @Test
    public void aLineIsItsTAcrossTheQuad() {
        assertArrayEquals("rightward: a quarter in, half the box across", new float[] {0.25f, 0.5f, 0f, 0f, 2f},
                map(paint(CgGradient.linear(90f))), 1e-5f);
        assertArrayEquals("downward: all the box down", new float[] {0f, 0f, 1f, 0f, 2f},
                map(paint(CgGradient.linear(180f))), 1e-5f);
        assertArrayEquals("two points, the box's middle half", new float[] {0f, 1f, 0f, 0f, 2f},
                map(paint(CgGradient.between(0.25f, 0f, 0.75f, 0f))), 1e-5f);
    }

    @Test
    public void anyOtherShapeIsTheQuadInFractionsOfTheBox() {
        assertArrayEquals(new float[] {0.25f, 0f, 0.5f, 1f, 2f}, map(paint(CgGradient.conic(0.5f, 0.5f, 0f))), 1e-5f);
        assertArrayEquals(new float[] {0.25f, 0f, 0.5f, 1f, 2f}, map(CgEffectPaint.image("a:b.png")), 1e-5f);
    }

    @Test
    public void aTiledPictureIsTheQuadInUnits() {
        assertArrayEquals(new float[] {25f, 0f, 50f, 50f, 2f},
                map(CgEffectPaint.image("a:b.png").tiled(1f, 0f, 0f, 0f)), 1e-5f);
    }
}
