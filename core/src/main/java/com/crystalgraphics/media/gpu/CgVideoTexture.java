package com.crystalgraphics.media.gpu;

import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.api.mesh.CgMesh;
import com.crystalgraphics.api.mesh.CgMeshTopology;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.api.texture.CgTextures;
import com.crystalgraphics.gpu.resource.CgTexture2D;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.media.video.CgVideoFrame;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.render.CgRenderer;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRasterPass;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.render.precache.CgPipelinePrecache;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;

/**
 * A video frame as an ordinary RGBA texture: its planes are uploaded as they are and one full-screen pass converts
 * them, with the stream's matrix, range and transfer (HDR is tone mapped). Client only, render thread.
 *
 * <pre>{@code
 * CgVideoTexture picture = new CgVideoTexture();
 * picture.show(frame);                                  // only a new frame costs anything
 * canvas.image(picture.texture(), 0, 0, w, h);
 * picture.release();
 * }</pre>
 *
 * <ul>
 *   <li>{@link #show} draws now, inside a frame: call it before whatever samples the texture executes.</li>
 *   <li>{@link #texture()} is another object after the video changes size.</li>
 * </ul>
 */
public final class CgVideoTexture {

    private static final String SHADER = "crystalgraphics:shaders/media/yuv.shader";
    private static final CgMesh FULLSCREEN = CgMesh.vertices(3, CgMeshTopology.TRIANGLES);
    private static final String[] SAMPLERS = {"_Luma", "_Cb", "_Cr", "_Alpha"};

    static {
        CgPipelinePrecache.register("crystalgraphics:media", pipelines -> pipelines.addPass(SHADER));
    }

    private final CgTexture2D[] planes = new CgTexture2D[CgVideoFrame.PLANES];
    private final CgFormat[] formats = new CgFormat[CgVideoFrame.PLANES];
    private final CgRecording recording = new CgRecording();
    private final float[] rows = new float[12];
    @Nullable
    private CgMaterialInstance material;
    @Nullable
    private CgTexture2D colour;
    @Nullable
    private CgGraphTexture target;
    private long shown = -1;

    /** Converts {@code frame} into {@link #texture()}, unless it already holds it. */
    public void show(CgVideoFrame frame) {
        if (frame.serial() == shown || frame.planes() == 0) return;
        if (material == null) material = CgMaterial.load(SHADER).instance();
        boolean wide = frame.bitDepth() > 8;
        ByteBuffer pixels = frame.pixels();
        for (int i = 0; i < frame.planes(); i++) {
            boolean pair = frame.semiPlanar() && i == 1;
            CgFormat format = wide ? pair ? CgFormat.RGBA8_UNORM : CgFormat.RG8_UNORM
                    : pair ? CgFormat.RG8_UNORM : CgFormat.R8_UNORM;
            CgTexture2D plane = planes[i];
            if (plane == null || plane.getWidth() != frame.planeWidth(i) || plane.getHeight() != frame.planeHeight(i)
                    || formats[i] != format) {
                if (plane != null) plane.release();
                plane = planes[i] = CgTexture2D.create("crystalgraphics.video.plane",
                        CgTextureDesc.of(frame.planeWidth(i), frame.planeHeight(i), format));
                formats[i] = format;
                material.sampler(SAMPLERS[i], i, plane);
            }
            int from = frame.planeOffset(i);
            pixels.limit(from + frame.planeBytes(i)).position(from);
            plane.write(0, 0, 0, frame.planeWidth(i), frame.planeHeight(i), format, pixels);
        }
        pixels.clear();
        if (colour == null || colour.getWidth() != frame.width() || colour.getHeight() != frame.height()) {
            if (colour != null) colour.release();
            colour = CgTextures.of("crystalgraphics.video", CgTextureDesc.of(frame.width(), frame.height(), CgFormat.RGBA8_UNORM));
            target = CgGraphTexture.imported("video", CgTextures.target("crystalgraphics.video", colour, null));
        }
        uniforms(frame, wide);

        recording.reset();
        CgRasterPass pass = recording.raster("media.yuv").color(target, CgLoad.CLEAR);
        pass.draw(FULLSCREEN, material);
        pass.end();
        CgRenderer.executeNow(recording);
        shown = frame.serial();
    }

    /** The picture last shown, or null before the first. */
    @Nullable
    public CgTexture texture() {
        return colour;
    }

    public void release() {
        for (int i = 0; i < planes.length; i++) {
            if (planes[i] != null) planes[i].release();
            planes[i] = null;
        }
        if (colour != null) colour.release();
        colour = null;
        target = null;
        material = null;
        shown = -1;
    }

    private void uniforms(CgVideoFrame frame, boolean wide) {
        CgVideoColour.rows(frame, rows);
        material.vec4("_RowR", rows[0], rows[1], rows[2], rows[3]);
        material.vec4("_RowG", rows[4], rows[5], rows[6], rows[7]);
        material.vec4("_RowB", rows[8], rows[9], rows[10], rows[11]);
        boolean alpha = frame.planes() > 3;
        material.vec4("_Layout", wide ? 1 : 0, frame.semiPlanar() ? 1 : 0, alpha ? 1 : 0,
                1f / ((1 << frame.bitDepth()) - 1));
        // Left-sited chroma (MPEG-2, H.264's default) sits a quarter texel right of the middle; top-left, down too
        float x = 0, y = 0;
        if (frame.planes() > 1 && frame.planeWidth(1) < frame.width() && frame.chromaLocation() != 2) {
            x = 0.25f / frame.planeWidth(1);
        }
        if (frame.planes() > 1 && frame.planeHeight(1) < frame.height() && frame.chromaLocation() == 3) {
            y = 0.25f / frame.planeHeight(1);
        }
        float transfer = frame.transfer() == 16 ? 1 : frame.transfer() == 18 ? 2 : 0;
        material.vec4("_Siting", x, y, transfer, frame.primaries() == 9 ? 1 : 0);
    }

}
