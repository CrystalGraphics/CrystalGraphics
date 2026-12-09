package com.crystalgraphics.render.ui.effect;

import com.crystalgraphics.api.paint.effect.CgBevel;
import com.crystalgraphics.api.paint.effect.CgContour;
import com.crystalgraphics.api.paint.effect.CgEffect;
import com.crystalgraphics.platform.rhi.CgRHI;
import com.crystalgraphics.platform.rhi.nulldrv.CgNullRHI;
import com.sun.management.ThreadMXBean;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertTrue;

/** A step's record is looked up every draw, so a made one costs no allocation. */
public class CgEffectStepAllocationTest {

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
    public void lookingUpAMadeRecordAllocatesNothing() {
        List<CgEffect.Step> steps = new ArrayList<>(CgEffect.bevel(CgBevel.inner(4f).gloss(CgContour.RING)).steps());
        steps.add(CgEffect.outerGlow("glow").blur(4f).contour(CgContour.CONE).noise(0.2f).range(0.5f).build());
        steps.add(CgEffect.satin("satin").offset(4f, 0f).blur(2f).contour(CgContour.RING).build());
        CgEffect.Step[] all = steps.toArray(new CgEffect.Step[0]);
        ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long id = Thread.currentThread().getId();
        look(all, 20_000);
        long before = threads.getThreadAllocatedBytes(id);
        look(all, 1_000);
        long bytes = threads.getThreadAllocatedBytes(id) - before;
        assertTrue(bytes + " bytes for " + 1_000 * all.length + " lookups", bytes < 4_096);
    }

    private static void look(CgEffect.Step[] steps, int times) {
        for (int i = 0; i < times; i++) {
            for (CgEffect.Step step : steps) CgEffectPaintQuads.falloff(0, step);
        }
    }
}
