package com.crystalgraphics.api.canvas;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.crystalgraphics.api.paint.CgPaint;
import com.crystalgraphics.api.vector.CgVectorPath;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.platform.rhi.CgRHI;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.platform.rhi.nulldrv.CgNullRHI;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRasterPass;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.render.ui.path.CgPathCache;

/** Small paths off the pixel grid: many share one coverage pass, and one that stands still needs none. */
public class CgCanvasPathPassesTest {

    private CgNullRHI device;
    private final StringBuilder names = new StringBuilder();
    private final CgCanvas canvas = new CgCanvas();
    private final CgVectorPath star = CgVectorPath.builder().addCircle(7, 7, 6.3f).build();

    @Before
    public void device() {
        if (CgRHI.installed()) return;
        device = new CgNullRHI(64, 64).withoutLog();
        CgRHI.install(device);
    }

    @After
    public void closed() {
        CgPathCache.SHARED.abandon(canvas);
        if (device == null) return;
        device.close();
        CgRHI.install(null);
    }

    /** Raster passes that a frame of fifty stars takes, each moved by {@code shift} pixels. */
    private int passes(float shift) {
        CgRecording recording = new CgRecording();
        canvas.begin(recording, CgGraphTexture.requested("stars", CgTextureDesc.of(256, 256, CgFormat.RGBA8_UNORM)),
                CgLoad.CLEAR, new CgCamera().screenLens(256, 256), 1f);
        canvas.pixelSnap(false);
        for (int i = 0; i < 50; i++) {
            canvas.save();
            canvas.translate(i % 10 * 20 + 0.3f + shift, i / 10 * 20 + 0.6f);
            canvas.fill(star, CgPaint.color(0xFFFFD257));
            canvas.restore();
        }
        canvas.end();
        int rasters = 0;
        names.setLength(0);
        for (int p = 0; p < recording.passCount(); p++) {
            if (recording.pass(p) instanceof CgRasterPass r) {
                rasters++;
                names.append(r).append("; ");
            }
        }
        return rasters;
    }

    @Test
    public void manyShareAPassAndStillOnesHaveNone() {
        int first = passes(0f);
        assertEquals("the sheet and the canvas: " + names, 2, first);
        assertEquals("moved, so drawn for this frame again", 2, passes(0.21f));
        assertEquals(2, passes(0.42f));
        int built = passes(0.42f);
        assertTrue("seen in place: its cells are built, " + built, built >= 2 && built <= 4);
        assertEquals("standing still, it needs no coverage pass", 1, passes(0.42f));
    }
}
