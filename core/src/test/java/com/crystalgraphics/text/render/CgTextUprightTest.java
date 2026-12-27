package com.crystalgraphics.text.render;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.material.CgMaterialInterface;
import com.crystalgraphics.api.state.CgRenderState;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.api.text.CgTextOrientation;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.platform.rhi.CgRHI;
import com.crystalgraphics.platform.rhi.nulldrv.CgNullRHI;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.ui.element.CgQuadRecord;
import com.crystalgraphics.text.cache.CgFontRegistry;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.junit.Test;

/** A line laid out sideways and drawn a quarter turn round: CJK stays upright in it and Latin turns with it. */
public class CgTextUprightTest {

    /** Each quad's right and up vectors, x and y. */
    private static final class Quads implements CgTextBatch.Target {
        final List<float[]> drawn = new ArrayList<>();
        private final CgCamera camera = new CgCamera().screenLens(400, 400);

        @Override
        public CgCamera camera() {
            return camera;
        }

        @Override
        public boolean visible(Matrix4fc pose, float x0, float y0, float x1, float y1) {
            return true;
        }

        @Override
        public CgGraphTexture target() {
            return null;
        }

        @Override
        public void textQuads(CgMaterialInterface material, CgRenderState state, CgTexture texture, float[] records,
                              int from, int count, int spatial) {
            for (int q = from; q < from + count; q++) {
                int at = q * CgQuadRecord.FLOATS;
                drawn.add(new float[] { records[at + CgQuadRecord.RIGHT], records[at + CgQuadRecord.RIGHT + 1],
                        records[at + CgQuadRecord.UP], records[at + CgQuadRecord.UP + 1] });
            }
        }
    }

    @Test
    public void aTurnedLineKeepsItsCjkUprightAndTurnsItsLatin() throws Exception {
        CgNullRHI device = CgRHI.installed() ? null : new CgNullRHI(400, 400).withoutLog();
        if (device != null) CgRHI.install(device);
        try (InputStream in = getClass().getResourceAsStream("/fonts/MPLUS1p-Regular.ttf")) {
            CgFont font = CgFont.load(in.readAllBytes(), "upright", CgFontStyle.REGULAR, 40);
            CgTextLayout layout = CgTextLayout.of("東a", CgFontFamily.of(font))
                    .orientation(CgTextOrientation.MIXED).build();
            Quads quads = new Quads();
            CgTextBatch batch = new CgTextBatch(quads);
            // A quarter turn clockwise, y down: along the line is down the screen
            Matrix4f turned = new Matrix4f().translate(200f, 0f, 0f).rotateZ((float) (Math.PI / 2));
            // Glyphs build on workers: drawn again until both are there
            for (int i = 0; i < 500; i++) {
                quads.drawn.clear();
                CgFontRegistry.get().tickFrame(i + 1);
                boolean whole = batch.draw(turned, 0, 0, 0, 1f).layout(layout).at(10f, 10f).submit();
                if (whole && quads.drawn.size() == 2) break;
                Thread.sleep(10);
            }
            assertEquals(2, quads.drawn.size());
            float[] cjk = quads.drawn.get(0), latin = quads.drawn.get(1);
            assertTrue("東 reads left to right", cjk[0] > 1f && Math.abs(cjk[1]) < 0.01f);
            assertTrue("東 is the right way up", cjk[3] > 1f && Math.abs(cjk[2]) < 0.01f);
            assertTrue("a reads down the screen", latin[1] > 1f && Math.abs(latin[0]) < 0.01f);
            assertTrue("a's top faces right", latin[2] < -1f && Math.abs(latin[3]) < 0.01f);
            font.dispose();
        } finally {
            if (device != null) {
                device.close();
                CgRHI.install(null);
            }
        }
    }
}
