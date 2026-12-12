package com.crystalgraphics.api.canvas;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** {@link CgCanvasPaths#window}: a path far larger than its clip is rasterised through the clip, never whole. */
public class CgCanvasPathWindowTest {

    @Test
    public void aPathInsideItsClipIsWhole() {
        assertArrayEquals(new int[] {10, 40}, CgCanvasPaths.window(10, 40, 0f, 800f, true));
    }

    @Test
    public void aHugePathIsCutToTheClip() {
        // a 256 unit rect under a 75 times scale: 19,200 pixels a side, centred on the origin
        assertArrayEquals(new int[] {0, 800}, CgCanvasPaths.window(-19200, 38404, 0f, 800f, true));
    }

    @Test
    public void withoutASimpleClipTheSizeIsStillCapped() {
        int[] open = CgCanvasPaths.window(-19200, 38404, -Float.MAX_VALUE, Float.MAX_VALUE, false);
        assertTrue(open[1] <= 8192);
        int[] unbounded = CgCanvasPaths.window(0, 38404, -Float.MAX_VALUE, Float.MAX_VALUE, true);
        assertTrue(unbounded[1] <= 8192);
    }

    @Test
    public void whatLiesOutsideTheClipLeavesNothing() {
        assertTrue(CgCanvasPaths.window(1000, 50, 0f, 800f, true)[1] <= 0);
    }
}
