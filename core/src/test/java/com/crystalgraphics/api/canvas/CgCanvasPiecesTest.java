package com.crystalgraphics.api.canvas;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.crystalgraphics.api.paint.brush.CgBrush;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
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

/** {@link CgCanvas#pieces}: each piece lands where it was laid, showing the image's pixels it named. */
public class CgCanvasPiecesTest {

    private CgNullRHI device;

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

    private static CgGraphTexture texture(int w, int h) {
        return CgGraphTexture.requested("pieces", CgTextureDesc.of(w, h, CgFormat.RGBA8_UNORM));
    }

    /** Each element recorded, as {x0, y0, x1, y1, u0, v0, u1, v1}. */
    private static List<float[]> record(Consumer<CgCanvas> paint) {
        CgRecording recording = new CgRecording();
        CgGraphTexture target = texture(256, 256);
        CgCanvas canvas = new CgCanvas();
        canvas.begin(recording, target, CgLoad.CLEAR, new CgCamera().screenLens(256, 256), 1f);
        paint.accept(canvas);
        canvas.end();
        List<float[]> out = new ArrayList<>();
        for (int p = 0; p < recording.passCount(); p++) {
            if (!(recording.pass(p) instanceof CgRasterPass raster)) continue;
            for (CgDrawChunk chunk : raster.chunks()) {
                for (int d = 0; d < chunk.draws(); d++) {
                    if (chunk.kind(d) != CgInstanceKind.ELEMENT) continue;
                    float[] data = chunk.data(CgInstanceKind.ELEMENT);
                    for (int r = chunk.first(d), end = r + chunk.instances(d); r < end; r++) {
                        int o = r * CgUiElements.FLOATS, rect = o + CgUiElements.RECT, uv = o + CgUiElements.UV;
                        out.add(new float[] {data[rect], data[rect + 1], data[rect + 2], data[rect + 3],
                                data[uv], data[uv + 1], data[uv + 2], data[uv + 3]});
                    }
                }
            }
        }
        return out;
    }

    @Test
    public void aPieceShowsTheImagesPixelsItNamed() {
        List<float[]> drawn = record(c -> c.pieces(CgBrush.texture(texture(32, 16)), 10, 20, 100, 50, sink -> {
            sink.piece(10, 20, 8, 8, 0, 0, 8, 4);
            sink.piece(18, 20, 92, 8, 8, 4, 16, 12);
        }));
        assertEquals(2, drawn.size());
        assertArrayEquals(new float[] {10, 20, 18, 28, 0, 0, 0.25f, 0.25f}, drawn.get(0), 1e-5f);
        assertArrayEquals(new float[] {18, 20, 110, 28, 0.25f, 0.25f, 0.75f, 1f}, drawn.get(1), 1e-5f);
    }

    @Test
    public void aRegionIsWhereSourcePixelsCountFrom() {
        List<float[]> drawn = record(c -> c.pieces(CgBrush.texture(texture(32, 32)).region(16, 8, 16, 16),
                0, 0, 40, 40, sink -> sink.piece(0, 0, 40, 40, 4, 4, 8, 8)));
        assertArrayEquals(new float[] {0, 0, 40, 40, 20f / 32, 12f / 32, 28f / 32, 20f / 32}, drawn.get(0), 1e-5f);
    }

    @Test
    public void emptyPiecesDrawNothing() {
        List<float[]> drawn = record(c -> c.pieces(CgBrush.texture(texture(8, 8)), 0, 0, 40, 40, sink -> {
            sink.piece(0, 0, 0, 10, 0, 0, 4, 4);
            sink.piece(0, 0, 10, -1, 0, 0, 4, 4);
            sink.piece(0, 0, 10, 10, 0, 0, 0, 4);
        }));
        assertEquals(0, drawn.size());
    }

    @Test
    public void aBrushWithoutAnImageIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> record(c -> c.pieces(CgBrush.svg("crystalgraphics:test/none.svg"), 0, 0, 10, 10, sink -> { })));
    }
}
