package com.crystalgraphics.text.render;

import static org.junit.Assert.assertEquals;

import com.crystalgraphics.api.paint.effect.CgEffectPaint;
import com.crystalgraphics.api.paint.effect.CgEffectPaint.Space;

import org.junit.Test;

/** A text gradient's colours, as CSS mixes them, and its ramp as the shader samples it. */
public class CgTextGradientsTest {

    /** CSS mixes premultiplied: halfway to transparent is the same red, half as opaque, never a darker one. */
    @Test
    public void aFadeToTransparentOnlyFades() {
        CgEffectPaint fade = CgEffectPaint.gradient(Space.LINE, 90f, 0f, 0xFFFF0000, 1f, 0x00000000);
        assertEquals(0x80FF0000, fade.at(0.5f));
        assertEquals("held past the last stop", 0x00000000, fade.at(1f));

        CgEffectPaint plain = CgEffectPaint.gradient(Space.LINE, 90f, 0f, 0xFF000000, 1f, 0xFFFFFFFF);
        assertEquals("opaque stops mix as before", 0xFF808080, plain.at(0.5f));
    }

    /** A transparent texel keeps its nearest visible neighbour's colour, so the linear filter fades without greying. */
    @Test
    public void transparentTexelsTakeTheirNeighboursColour() {
        CgEffectPaint cover = CgEffectPaint.gradient(Space.LINE, 90f, 0f, 0x00000000, 0.25f, 0xFFFFFFC0, 0.5f, 0xFFFF2000,
                0.75f, 0x00000000);
        int[] ramp = CgTextGradients.ramp(cover);
        assertEquals(0x00FFFFC0, ramp[0]);
        assertEquals(0x00FF2000, ramp[CgTextGradients.WIDTH - 1]);
        for (int argb : ramp) {
            if ((argb >>> 24) != 0) continue;
            assertEquals("no transparent texel is black: " + Integer.toHexString(argb), true, (argb & 0xFFFFFF) != 0);
        }
    }
}
