package com.crystalgraphics.api.canvas;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.crystalgraphics.api.paint.effect.CgBackdropFilter;
import com.crystalgraphics.api.paint.effect.CgFilter;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.platform.rhi.CgRHI;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.platform.rhi.nulldrv.CgNullRHI;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRecording;

/** A portable chunk keeps layers, glass and the ordinary chunks inside it, and replays them in another recording. */
public class CgCanvasPortableChunkTest {

    private CgNullRHI device;
    private final CgCanvas canvas = new CgCanvas();

    @Before
    public void device() {
        if (CgRHI.installed()) return;
        device = new CgNullRHI(64, 64).withoutLog();
        CgRHI.install(device);
    }

    @After
    public void closed() {
        if (device == null) return;
        device.close();
        CgRHI.install(null);
    }

    private void begin(String target) {
        canvas.begin(new CgRecording(), CgGraphTexture.requested(target, CgTextureDesc.of(256, 256, CgFormat.RGBA8_UNORM)),
                CgLoad.CLEAR, new CgCamera().screenLens(256, 256), 1f);
    }

    private void window(CgPaintChunk inner) {
        canvas.box(0, 0, 200, 120).fill(0xFF202020).radius(8).draw();
        canvas.save().translate(10, 10);
        canvas.clip(0, 0, 180, 100);
        try (CgCanvasLayer layer = canvas.layer(0, 0, 80, 40).opacity(0.5f)) {
            canvas.fill(0, 0, 40, 40, 0xFFFF0000);
        }
        canvas.box(20, 50, 60, 30).backdropFilter(CgBackdropFilter.of(CgFilter.blur(4f))).fill(0x40FFFFFF).draw();
        canvas.restore();
        canvas.beginChunk();
        canvas.fill(0, 130, 50, 20, 0xFF00FF00);
        canvas.endChunk(inner);
    }

    @Test
    public void layersAndGlassAreKeptAndReplayedElsewhere() {
        CgPaintChunk kept = new CgPaintChunk(), inner = new CgPaintChunk(), again = new CgPaintChunk();
        begin("taken");
        canvas.beginPortableChunk();
        window(inner);
        assertEquals(CgPaintChunk.Refusal.NONE, canvas.endChunk(kept));
        canvas.end();
        assertTrue(kept.kept());

        begin("replayed");
        canvas.save().translate(16, 16);
        canvas.beginPortableChunk();
        assertTrue(canvas.replay(kept));
        // What was replayed is itself kept: it drew the same kinds of things again
        assertEquals(CgPaintChunk.Refusal.NONE, canvas.endChunk(again));
        canvas.restore();
        assertTrue(canvas.replay(again));
        canvas.end();
    }
}
