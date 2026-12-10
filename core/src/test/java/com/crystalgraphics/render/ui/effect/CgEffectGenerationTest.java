package com.crystalgraphics.render.ui.effect;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import com.crystalgraphics.api.paint.effect.CgEffectPaint;
import com.crystalgraphics.api.paint.gradient.CgGradient;
import com.crystalgraphics.platform.rhi.CgRHI;
import com.crystalgraphics.platform.rhi.nulldrv.CgNullRHI;
import com.crystalgraphics.render.CgFrameClock;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/** Ramp rows and step records are cleared between frames before they run out, and never within one. */
public class CgEffectGenerationTest {

    private static CgNullRHI rhi;

    @BeforeClass
    public static void install() {
        rhi = new CgNullRHI(64, 64).withoutLog();
        CgRHI.install(rhi);
    }

    @AfterClass
    public static void uninstall() {
        CgEffectPaintQuads.releaseAll();
        rhi.close();
        CgRHI.install(null);
    }

    @Test
    public void aFullTableClearsAtTheNextFrame() {
        CgFrameClock.advance();
        long kept = CgEffectPaintQuads.generation();
        for (int i = 0; i < CgEffectPaintQuads.ROW_LIMIT; i++) gradient(i);
        int last = gradient(CgEffectPaintQuads.ROW_LIMIT);
        assertEquals("nothing is cleared under a frame's own quads", kept, CgEffectPaintQuads.generation());

        CgFrameClock.advance();
        assertNotEquals("quads kept from before are stale", kept, CgEffectPaintQuads.generation());
        assertEquals(0, CgEffectRamps.used());
        assertEquals("a gradient takes the first record again", 1, gradient(CgEffectPaintQuads.ROW_LIMIT));
        assertNotEquals(1, last);
    }

    private static int gradient(int i) {
        return CgEffectPaintQuads.gradient(CgEffectPaint.gradient(CgEffectPaint.Space.RUN,
                CgGradient.linear(90f).stop(0f, 0xFF000000 | i).stop(1f, 0xFFFFFFFF)));
    }
}
