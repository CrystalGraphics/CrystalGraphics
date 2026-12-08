package com.crystalgraphics.render.ui.effect;

import static org.junit.Assert.assertEquals;

import com.crystalgraphics.api.paint.gradient.CgGradient;

import org.junit.Test;

/** A text gradient's colours, as CSS mixes them, and its ramp as the shader samples it. */
public class CgEffectRampsTest {

    /** CSS mixes premultiplied: halfway to transparent is the same red, half as opaque, never a darker one. */
    @Test
    public void aFadeToTransparentOnlyFades() {
        CgGradient fade = CgGradient.linear(180f).stop(0f, 0xFFFF0000).stop(1f, 0x00000000);
        assertEquals(0x80FF0000, fade.colorAt(0.5f));

        CgGradient plain = CgGradient.linear(180f).stop(0f, 0xFF000000).stop(1f, 0xFFFFFFFF);
        assertEquals("opaque stops mix as before", 0xFF808080, plain.colorAt(0.5f));
    }

    /** A transparent texel keeps its nearest visible neighbour's colour, so the linear filter fades without greying. */
    @Test
    public void transparentTexelsTakeTheirNeighboursColour() {
        CgGradient cover = CgGradient.linear(180f).stop(0f, 0x00000000).stop(0.25f, 0xFFFFFFC0)
                .stop(0.5f, 0xFFFF2000).stop(0.75f, 0x00000000).repeat();
        int[] ramp = CgEffectRamps.ramp(cover);
        assertEquals(0x00FFFFC0, ramp[0]);
        assertEquals(0x00FF2000, ramp[CgEffectRamps.WIDTH - 1]);
        for (int argb : ramp) {
            if ((argb >>> 24) != 0) continue;
            assertEquals("no transparent texel is black: " + Integer.toHexString(argb), true, (argb & 0xFFFFFF) != 0);
        }
    }
}
