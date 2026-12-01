package com.crystalgraphics.api.canvas;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertThrows;

import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgRecording;
import org.junit.Test;

/** How a kept layer's damage takes in the glass it touches, and what it may skip. */
public class CgKeptLayerGlassTest {

    /** {@code damage} grown over panes reading {@code rects}, four ints each. */
    private static int[] grown(int[] damage, int... rects) {
        int count = rects.length / 4;
        int[] glass = new int[count * CgKeptLayer.GLASS_INTS];
        for (int i = 0; i < count; i++) System.arraycopy(rects, i * 4, glass, i * CgKeptLayer.GLASS_INTS, 4);
        CgKeptLayer.growOverGlass(damage, glass, count);
        return damage;
    }

    @Test
    public void damageTakesInAllThatAPaneItTouchesReads() {
        assertArrayEquals(new int[]{20, 20, 80, 60}, grown(new int[]{70, 30, 72, 40}, 20, 20, 80, 60));
        assertArrayEquals(new int[]{10, 20, 80, 70}, grown(new int[]{10, 50, 25, 70}, 20, 20, 80, 60));
    }

    @Test
    public void damageThatMissesAPaneOrOnlyMeetsItsEdgeIsLeftAlone() {
        assertArrayEquals(new int[]{0, 0, 10, 10}, grown(new int[]{0, 0, 10, 10}, 20, 20, 80, 60));
        assertArrayEquals(new int[]{0, 20, 20, 60}, grown(new int[]{0, 20, 20, 60}, 20, 20, 80, 60));
    }

    @Test
    public void growingOverOnePaneReachesTheNextWhateverTheirOrder() {
        int[] first = {0, 0, 40, 40}, second = {30, 30, 90, 90}, third = {80, 80, 120, 120}, apart = {200, 0, 220, 20};
        int[] all = {0, 0, 120, 120};
        assertArrayEquals(all, grown(new int[]{5, 5, 6, 6}, join(first, second, third, apart)));
        assertArrayEquals(all, grown(new int[]{5, 5, 6, 6}, join(apart, third, second, first)));
    }

    @Test
    public void noDamageTouchesNothing() {
        assertArrayEquals(new int[]{30, 30, 30, 40}, grown(new int[]{30, 30, 30, 40}, 0, 0, 100, 100));
    }

    @Test
    public void onlyPassesThatWriteTransientsMayBeSkipped() {
        CgTextureDesc desc = CgTextureDesc.of(64, 64, CgFormat.RGBA16_FLOAT);
        CgGraphTexture picture = CgGraphTexture.requested("picture", desc);
        CgRecording rec = new CgRecording();
        CgGraphTexture behind = rec.scratch("behind", 64, 64, CgFormat.RGBA16_FLOAT);
        rec.copy(picture, 0, 0, 64, 64, behind, 0, 0, 64, 64, false);
        rec.skipUndamaged(0, 1);
        rec.copy(behind, 0, 0, 64, 64, CgGraphTexture.requested("kept", desc), 0, 0, 64, 64, false);
        assertThrows(IllegalStateException.class, () -> rec.skipUndamaged(1, 2));
    }

    private static int[] join(int[]... rects) {
        int[] all = new int[rects.length * 4];
        for (int i = 0; i < rects.length; i++) System.arraycopy(rects[i], 0, all, i * 4, 4);
        return all;
    }
}
