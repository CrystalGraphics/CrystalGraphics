package com.crystalgraphics.media.gpu;

import com.crystalgraphics.compute.ops.CgGpuOps;
import com.crystalgraphics.render.graph.CgComputePass;
import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.api.mesh.CgMesh;
import com.crystalgraphics.api.mesh.CgMeshTopology;
import com.crystalgraphics.api.texture.CgSampler;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.gpu.CgUploadLease;
import com.crystalgraphics.gpu.resource.CgTexture2D;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.media.video.CgVideoFrame;
import com.crystalgraphics.media.video.CgVideoOverlay;
import com.crystalgraphics.media.video.CgVideoSurface;
import com.crystalgraphics.gpu.CgDeferral;
import com.crystalgraphics.platform.rhi.CgRHI;
import com.crystalgraphics.variable.CgVar;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRasterPass;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.render.precache.CgPipelinePrecache;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * A video frame as an ordinary RGBA texture: its planes are uploaded as they are and one full-screen pass converts
 * them, with the stream's matrix, range and transfer (HDR is tone mapped). The planes go straight to their textures
 * and the pass is recorded, so this works on any thread that records; client only.
 *
 * <pre>{@code
 * CgVideoTexture picture = new CgVideoTexture();
 * picture.show(frame, recording);                       // only a new frame records anything
 * canvas.image(picture.texture(), 0, 0, w, h);          // drawn after that recording's passes
 * picture.release();
 * }</pre>
 *
 * <ul>
 *   <li>The texture holds the frame once the recording it was shown into executes.</li>
 *   <li>{@link #texture()} is another object after the picture changes size: the video's, or its subtitles' canvas.</li>
 *   <li>One thread at a time, but for {@link #release}. What it released is freed by the next video's recording.</li>
 * </ul>
 */
public final class CgVideoTexture {

    private static final Logger LOGGER = LogManager.getLogger("CgVideoTexture");
    private static final String SHADER = "crystalgraphics:shaders/media/yuv.shader";
    private static final String SUBTITLES = "crystalgraphics:shaders/media/subtitle.shader";
    private static final CgMesh QUAD = CgMesh.vertices(6, CgMeshTopology.TRIANGLES);
    private static final CgMesh FULLSCREEN = CgMesh.vertices(3, CgMeshTopology.TRIANGLES);
    private static final String[] SAMPLERS = {"_Luma", "_Cb", "_Cr", "_Alpha"};
    /** A graph texture is released by a recording: what waits for one. */
    private static final ConcurrentLinkedQueue<CgGraphTexture> DOOMED = new ConcurrentLinkedQueue<>();

    static {
        CgPipelinePrecache.register("crystalgraphics:media", pipelines -> {
            pipelines.addPass(SHADER);
            pipelines.addPass(SUBTITLES);
        });
    }

    private static final CgVar.Bool ZERO_COPY = CgVar.bool("crystalgraphics.media.zeroCopy", true,
            "Video the GPU decodes stays on it: no copy through memory. Windows.");
    /** The driver would not share once, or the device names no textures: frames come through memory from then on. */
    private static volatile boolean refused;
    private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");

    /** Copies of surfaces into the planes wait with them for the device thread. */
    private final CgDeferral device = new CgDeferral();
    private final CgTexture2D[] planes = new CgTexture2D[CgVideoFrame.PLANES];
    private final CgFormat[] formats = new CgFormat[CgVideoFrame.PLANES];
    private final float[] rows = new float[12];
    @Nullable
    private CgMaterialInstance material;
    @Nullable
    private CgGraphTexture colour;
    private long shown = -1, drawnOverlay, uploadedOverlay;
    private long version;
    @Nullable
    private CgTexture2D subtitles;
    /** One a rectangle: each draw keeps its own. */
    private final CgMaterialInstance[] overlayMaterials = new CgMaterialInstance[CgVideoOverlay.MOST];

    private boolean mipmapped;

    /** With a mip chain, for a picture seen small or at an angle: a screen in the world. Before the next {@link #show}. */
    public synchronized void mipmapped(boolean on) {
        if (mipmapped != on) shown = -1;
        mipmapped = on;
    }

    /** Records {@code frame}'s upload and conversion into {@code into}, unless it already holds it and its overlay. */
    public synchronized void show(CgVideoFrame frame, CgRecording into) {
        for (CgGraphTexture dead; (dead = DOOMED.poll()) != null; ) into.release(dead);
        CgVideoOverlay overlay = frame.overlay();
        boolean same = frame.serial() == shown && planes[0] != null;
        // Its subtitles' canvas, which may be larger than the frame
        int across = overlay.canvasWidth() > 0 ? overlay.canvasWidth() : frame.displayWidth();
        int down = overlay.canvasHeight() > 0 ? overlay.canvasHeight() : frame.displayHeight();
        if (frame.planes() == 0 || frame.serial() == shown && overlay.content() == drawnOverlay && colour != null
                && colour.getWidth() == across && colour.getHeight() == down
                && colour.getLevels() > 1 == mipmapped) return;
        if (material == null) material = CgMaterial.load(SHADER).instance();
        boolean wide = frame.bitDepth() > 8;
        ByteBuffer pixels = frame.pixels();
        CgVideoSurface surface = frame.surface();
        for (int i = 0; !same && i < frame.planes(); i++) {
            boolean pair = frame.semiPlanar() && i == 1;
            CgFormat format = wide ? pair ? CgFormat.RGBA8_UNORM : CgFormat.RG8_UNORM
                    : pair ? CgFormat.RG8_UNORM : CgFormat.R8_UNORM;
            int width = frame.planeWidth(i), height = frame.planeHeight(i);
            CgTexture2D plane = planes[i];
            if (plane == null || plane.getWidth() != width || plane.getHeight() != height || formats[i] != format) {
                if (plane != null) plane.release();
                plane = planes[i] = CgTexture2D.create("crystalgraphics.video.plane", CgTextureDesc.of(width, height, format));
                formats[i] = format;
                material.sampler(SAMPLERS[i], i, plane, CgSampler.BILINEAR_CLAMP);
            }
            if (surface != null) continue;
            CgUploadLease staged = frame.takeStaged(i);
            if (staged != null) {
                plane.write(0, 0, 0, width, height, format, staged);
            } else {
                int from = frame.planeOffset(i);
                pixels.limit(from + frame.planeBytes(i)).position(from);
                plane.write(0, 0, 0, width, height, format, pixels);
            }
        }
        pixels.clear();
        if (!same && surface != null) {
            surface.hold();
            device.run(() -> fromSurface(frame, surface));
        }
        colour = sized(colour, "media.picture", across, down, CgFormat.RGBA8_UNORM,
                mipmapped && (across > 1 || down > 1));
        uniforms(frame, wide);

        CgRasterPass pass = into.raster("media.yuv").color(colour, CgLoad.CLEAR);
        pass.draw(FULLSCREEN, material);
        if (overlay.content() != 0) subtitles(overlay, pass);
        pass.end();
        if (colour.getLevels() > 1) {
            CgComputePass mips = into.compute("media.mips");
            CgGpuOps.downsample(mips, colour, CgGpuOps.Filter.AVERAGE);
            mips.end();
        }
        drawnOverlay = overlay.content();
        shown = frame.serial();
        version++;
    }

    /** Whether the device can copy pictures a decoder keeps on the card: what a decoder is asked before it keeps one. */
    public static boolean takesSurfaces() {
        if (!WINDOWS || refused || !ZERO_COPY.get() || !CgRHI.installed()) return false;
        CgRHI rhi = CgRHI.get();
        return rhi.namesTextures() || rhi.d3d11Adapter() != 0;
    }

    /** Device thread. */
    private synchronized void fromSurface(CgVideoFrame frame, CgVideoSurface surface) {
        if (planes[0] == null || planes[1] == null) {
            surface.letGo();
            return;
        }
        CgRHI rhi = CgRHI.get();
        boolean copied = surface.copy(planes[0].rhiTexture(), planes[1].rhiTexture());
        // OpenGL has its own copy by now; a recorded one runs when the frame does
        if (rhi.namesTextures()) surface.letGo();
        else rhi.whenRetired(rhi.frameIndex(), surface::letGo);
        if (copied) return;
        refused = true;
        LOGGER.warn("The video's pictures cannot be shared with the GPU: they come through memory from now on");
        ByteBuffer pixels = frame.pixels(frame.bytes());
        if (!surface.read(pixels)) return;
        for (int i = 0; i < 2; i++) {
            int from = frame.planeOffset(i);
            pixels.limit(from + frame.planeBytes(i)).position(from);
            planes[i].write(0, 0, 0, planes[i].getWidth(), planes[i].getHeight(), formats[i], pixels);
        }
        pixels.clear();
    }

    private void subtitles(CgVideoOverlay overlay, CgRasterPass pass) {
        int across = overlay.canvasWidth(), down = overlay.canvasHeight();
        // The canvas's size, so a line that grows does not make another texture
        if (subtitles == null || subtitles.getWidth() != across || subtitles.getHeight() != down) {
            if (subtitles != null) subtitles.release();
            subtitles = CgTexture2D.create("crystalgraphics.video.subtitles",
                    CgTextureDesc.of(across, down, CgFormat.RGBA8_UNORM));
            for (CgMaterialInstance drawn : overlayMaterials) {
                if (drawn != null) drawn.sampler("_Subtitles", 0, subtitles, CgSampler.BILINEAR_CLAMP);
            }
            uploadedOverlay = 0;
        }
        ByteBuffer pixels = overlay.pixels();
        int from = 0;
        for (int i = 0; i < overlay.count(); i++) {
            int x = overlay.x(i), y = overlay.y(i), width = overlay.width(i), height = overlay.height(i);
            int bytes = width * height * 4;
            if (uploadedOverlay != overlay.content()) {
                pixels.limit(from + bytes).position(from);
                subtitles.write(0, x, y, width, height, CgFormat.RGBA8_UNORM, pixels);
            }
            from += bytes;
            if (overlayMaterials[i] == null) {
                overlayMaterials[i] = CgMaterial.load(SUBTITLES).instance();
                overlayMaterials[i].sampler("_Subtitles", 0, subtitles, CgSampler.BILINEAR_CLAMP);
            }
            overlayMaterials[i].vec4("_Rect", x / (float) across, y / (float) down,
                    width / (float) across, height / (float) down);
            pass.draw(QUAD, overlayMaterials[i]);
        }
        pixels.clear();
        uploadedOverlay = overlay.content();
    }

    private static CgGraphTexture sized(@Nullable CgGraphTexture old, String name, int width, int height, CgFormat format,
                                        boolean mips) {
        if (old != null && old.getWidth() == width && old.getHeight() == height && old.format() == format
                && old.getLevels() > 1 == mips) return old;
        if (old != null) DOOMED.add(old);
        CgTextureDesc desc = CgTextureDesc.of(width, height, format);
        return CgGraphTexture.requested(name, mips ? desc.withMips() : desc);
    }

    /** How many times the picture has been drawn again: what a copy of it compares to know it is stale. */
    public synchronized long version() {
        return version;
    }

    /** The picture last shown, or null before the first. */
    @Nullable
    public synchronized CgTexture texture() {
        return colour;
    }

    /** Any thread. */
    public synchronized void release() {
        releasePlanes();
        if (colour != null) DOOMED.add(colour);
        colour = null;
        material = null;
        Arrays.fill(overlayMaterials, null);
        shown = -1;
    }

    /** Gives back the planes, keeping the picture; the next {@link #show} makes them again. Any thread. */
    public synchronized void releasePlanes() {
        for (int i = 0; i < planes.length; i++) {
            if (planes[i] != null) planes[i].release();
            planes[i] = null;
        }
        if (subtitles != null) subtitles.release();
        subtitles = null;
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
        material.vec4("_Shape", frame.rotation() / 90, frame.interlaced() ? 1 : 0, 1f / frame.height(), 0);
    }
}
