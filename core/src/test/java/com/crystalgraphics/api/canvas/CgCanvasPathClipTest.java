package com.crystalgraphics.api.canvas;

import static org.junit.Assert.assertEquals;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.crystalgraphics.api.vector.CgVectorPath;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.platform.rhi.CgRHI;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.platform.rhi.nulldrv.CgNullRHI;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.render.ui.path.CgPathCache;

/** A path's clip stays where it was made, though its mask is only drawn as the clip closes. */
public class CgCanvasPathClipTest {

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
        CgPathCache.SHARED.abandon(canvas);
        if (device == null) return;
        device.close();
        CgRHI.install(null);
    }

    @Test
    public void aTransformSetAfterAClipDoesNotMoveIt() {
        canvas.begin(new CgRecording(), CgGraphTexture.requested("clip", CgTextureDesc.of(256, 256, CgFormat.RGBA8_UNORM)),
                CgLoad.CLEAR, new CgCamera().screenLens(256, 256), 1f);
        canvas.save().translate(100f, 60f);
        canvas.clip(CgVectorPath.builder().addCircle(20, 20, 20).build());
        // As a group's opacity does: its layer is opened in the canvas's own space
        canvas.setTransform(1f, 0f, 0f, 1f, 0f, 0f);
        canvas.fill(100f, 60f, 40f, 40f, 0xFFFFFFFF);
        canvas.restore();
        assertEquals(99f, canvas.layers.maskX0, 0.01f);
        assertEquals(59f, canvas.layers.maskY0, 0.01f);
        assertEquals(141f, canvas.layers.maskX1, 0.01f);
        canvas.end();
    }
}
