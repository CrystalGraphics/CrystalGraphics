package com.crystalgraphics.api.canvas;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.media.image.CgImage;
import com.crystalgraphics.media.image.CgImages;
import com.crystalgraphics.media.image.codec.webp.CgWebpMux;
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

/** {@link CgCanvas#hold}: an animated picture draws its held layer, neither live nor redrawn, and a still is unaffected. */
public class CgCanvasFrameHoldTest {

    private CgNullRHI device;
    private CgImage image;

    @Before
    public void load() throws Exception {
        if (!CgRHI.installed()) {
            device = new CgNullRHI(64, 64).withoutLog();
            CgRHI.install(device);
        }
        image = CgImages.of("frame-hold.webp", animation(3));
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!image.ready()) {
            assertNull(image.error());
            assertTrue("did not decode", System.nanoTime() < deadline);
            Thread.sleep(1);
        }
        image.playback().pause();
    }

    @After
    public void forget() {
        image.release();
        if (device != null) {
            device.close();
            CgRHI.install(null);
        }
    }

    /** The array layer each picture element read, in order. */
    private static List<Integer> layers(Consumer<CgCanvas> paint, CgCanvas[] used) {
        CgRecording recording = new CgRecording();
        CgGraphTexture target = CgGraphTexture.requested("hold", CgTextureDesc.of(64, 64, CgFormat.RGBA8_UNORM));
        CgCanvas canvas = new CgCanvas();
        canvas.begin(recording, target, CgLoad.CLEAR, new CgCamera().screenLens(64, 64), 1f);
        paint.accept(canvas);
        canvas.end();
        used[0] = canvas;
        List<Integer> out = new ArrayList<>();
        for (int p = 0; p < recording.passCount(); p++) {
            if (!(recording.pass(p) instanceof CgRasterPass raster)) continue;
            for (CgDrawChunk chunk : raster.chunks()) {
                for (int d = 0; d < chunk.draws(); d++) {
                    if (chunk.kind(d) != CgInstanceKind.ELEMENT) continue;
                    float[] data = chunk.data(CgInstanceKind.ELEMENT);
                    for (int r = chunk.first(d), end = r + chunk.instances(d); r < end; r++) {
                        out.add(Float.floatToRawIntBits(data[r * CgUiElements.FLOATS + CgUiElements.PAINT]));
                    }
                }
            }
        }
        return out;
    }

    @Test
    public void stoppedDrawsTheFirstFrameWhereverTheClockIs() {
        image.playback().seek(250);
        CgCanvas[] used = new CgCanvas[1];
        CgFrameHold hold = CgFrameHold.first();
        List<Integer> held = layers(c -> c.hold(hold).image(image, 0, 0, 8, 8), used);
        assertEquals(List.of(0), held);
        assertEquals("a held picture is not redrawn when playback moves", 0, used[0].playbackDraws());
        assertEquals(List.of(2), layers(c -> c.image(image, 0, 0, 8, 8), used));
        assertTrue(used[0].playbackDraws() > 0);
    }

    @Test
    public void pausedKeepsTheFrameShowingAtItsFirstDraw() {
        image.playback().seek(250);
        CgCanvas[] used = new CgCanvas[1];
        CgFrameHold hold = CgFrameHold.current();
        assertEquals(List.of(2), layers(c -> c.hold(hold).image(image, 0, 0, 8, 8), used));
        image.playback().seek(0);
        assertEquals("the clock moved, the held frame did not", List.of(2),
                layers(c -> c.hold(hold).image(image, 0, 0, 8, 8), used));
    }

    @Test
    public void releasingTheHoldPlaysAgain() {
        image.playback().seek(250);
        CgCanvas[] used = new CgCanvas[1];
        assertEquals(List.of(0, 2), layers(c -> {
            c.hold(CgFrameHold.first()).image(image, 0, 0, 8, 8);
            c.hold(null).image(image, 10, 0, 8, 8);
        }, used));
    }

    private static byte[] animation(int count) {
        CgWebpMux mux = new CgWebpMux(8, 8);
        for (int f = 0; f < count; f++) {
            byte[] canvas = new byte[8 * 8 * 4];
            for (int y = 2; y < 6; y++) {
                for (int x = f % 4; x < f % 4 + 4; x++) canvas[(y * 8 + x) * 4 + 3] = -1;
            }
            mux.add(canvas, 100);
        }
        return mux.finish(0);
    }
}
