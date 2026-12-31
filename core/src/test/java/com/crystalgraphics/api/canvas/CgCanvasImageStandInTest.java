package com.crystalgraphics.api.canvas;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;

import javax.imageio.ImageIO;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.crystalgraphics.api.paint.brush.CgBrush;
import com.crystalgraphics.api.texture.CgSampler;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.media.image.CgImage;
import com.crystalgraphics.media.image.CgImages;
import com.crystalgraphics.platform.rhi.CgRHI;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.platform.rhi.nulldrv.CgNullRHI;
import com.crystalgraphics.render.draw.CgDrawChunk;
import com.crystalgraphics.render.draw.CgInstanceKind;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRasterPass;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.render.ui.element.CgUiElements;

/** A picture asked for at a size not decoded yet draws from one that is, as a zoom crosses sizes. */
public class CgCanvasImageStandInTest {

    private CgNullRHI device;
    private CgImage image;

    @Before
    public void load() throws Exception {
        if (!CgRHI.installed()) {
            device = new CgNullRHI(64, 64).withoutLog();
            CgRHI.install(device);
        }
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB), "png", png);
        image = CgImages.of("stand-in.png", png.toByteArray());
    }

    @After
    public void forget() {
        image.release();
        if (device != null) {
            device.close();
            CgRHI.install(null);
        }
    }

    private static void decode(CgImage at) throws Exception {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!at.ready()) {
            assertNull(at.error());
            assertTrue("did not decode", System.nanoTime() < deadline);
            Thread.sleep(1);
        }
    }

    /** How many boxes sampling a picture a draw of the image over {@code side} units records; one still waiting is clear. */
    private int drawn(float side, CgSampler sampler) {
        CgRecording recording = new CgRecording();
        CgGraphTexture target = CgGraphTexture.requested("stand-in", CgTextureDesc.of(64, 64, CgFormat.RGBA8_UNORM));
        CgCanvas canvas = new CgCanvas();
        canvas.begin(recording, target, CgLoad.CLEAR, new CgCamera().screenLens(64, 64), 1f);
        canvas.image(CgBrush.image(image).sampler(sampler), 0, 0, side, side);
        canvas.end();
        int out = 0;
        for (int p = 0; p < recording.passCount(); p++) {
            if (!(recording.pass(p) instanceof CgRasterPass raster)) continue;
            for (CgDrawChunk chunk : raster.chunks()) {
                for (int d = 0; d < chunk.draws(); d++) {
                    if (chunk.kind(d) != CgInstanceKind.ELEMENT) continue;
                    float[] data = chunk.data(CgInstanceKind.ELEMENT);
                    for (int r = chunk.first(d), end = r + chunk.instances(d); r < end; r++) {
                        int flags = Float.floatToRawIntBits(data[r * CgUiElements.FLOATS + CgUiElements.FLAGS]);
                        if ((flags & 15) == CgUiElements.FILL_TEXTURE) out++;
                    }
                }
            }
        }
        return out;
    }

    @Test
    public void aSizeStillDecodingDrawsFromOneThatIsReady() throws Exception {
        decode(image.sized(32, 32));
        assertFalse("the file's own size was never asked for", image.loaded());
        assertEquals(1, drawn(200, CgSampler.BILINEAR_CLAMP));
    }

    @Test
    public void theFilesOwnSizeStillDecodingDrawsFromASmallerOne() throws Exception {
        decode(image.sized(32, 32));
        // A nearest sampler reads the file's own texels, as a picture zoomed close is drawn
        assertEquals(1, drawn(2000, CgSampler.NEAREST_CLAMP));
    }
}
