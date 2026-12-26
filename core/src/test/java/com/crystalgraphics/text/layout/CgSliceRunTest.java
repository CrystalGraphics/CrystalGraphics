package com.crystalgraphics.text.layout;

import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.text.CgShapedRun;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class CgSliceRunTest {

    @Test
    public void aSliceKeepsItsColours() {
        CgShapedRun run = new CgShapedRun()
                .fontKey(new CgFontKey("test-font.ttf", CgFontStyle.REGULAR, 12)).rtl(false)
                .glyphIds(new int[]{1, 2}).clusterIds(new int[]{0, 1})
                .advancesX(new float[]{5f, 5f}).offsetsX(new float[2]).offsetsY(new float[2])
                .totalAdvance(10f).sourceStart(0).sourceEnd(2).safeToBreakBefore(new boolean[]{true, true})
                .argbColor(0xFF112233).decorationArgb(0xFF008000);

        CgShapedRun tail = CgLineBreaker.sliceRun(run, 1, 2, 1, 2);

        assertEquals(0xFF112233, tail.argbColor());
        assertEquals(0xFF008000, tail.decorationArgb());
    }
}
