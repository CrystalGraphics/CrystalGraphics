package com.crystalgraphics.media.image.gpu;

import com.crystalgraphics.api.texture.CgSampler;
import com.crystalgraphics.api.texture.CgTextures;
import com.crystalgraphics.gpu.resource.CgTexture2D;
import com.crystalgraphics.gpu.resource.CgTexture2DArray;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.media.image.CgImage;
import com.crystalgraphics.media.image.CgImageAttachment;
import com.crystalgraphics.media.image.frames.CgImageFrames;
import com.crystalgraphics.media.image.frames.CgImageStream;
import com.crystalgraphics.media.image.frames.CgImageTimeline;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.settings.CgGraphicsSettings;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A {@link CgImage} on the GPU, one per handle and freed with it: a 2D array of its frames (one layer for a still or a
 * streamed animation), and the timeline a material's shader picks a frame from.
 *
 * <pre>{@code
 * CgImageTexture kept = CgImageTexture.of(image);
 * CgTexture2DArray array = kept.texture();        // null until the image has decoded
 * int layer = kept.layer();                       // the layer showing now
 * canvas.box(x, y, w, h).fill(image).draw();      // or let the canvas do both
 * }</pre>
 *
 * <ul>
 *   <li>A null {@link #texture()} also means the handle was released.</li>
 *   <li>A streamed animation uploads its frame inside {@link #layer()}: draw what it answers in the same frame.</li>
 *   <li>Safe from any thread.</li>
 * </ul>
 */
public final class CgImageTexture implements CgImageAttachment {

    /** Texels of the timeline before the frames' starts. */
    private static final int HEADER = 2;
    private static final int GL_RGBA = 0x1908, GL_UNSIGNED_BYTE = 0x1401, GL_FLOAT = 0x1406;

    @Nullable
    private static CgTexture2DArray clear;

    /** Every one holding GPU storage, for {@link #releaseAll}. */
    private static final Set<CgImageTexture> HELD = Collections.newSetFromMap(new ConcurrentHashMap<>());

    private final CgImage image;
    @Nullable
    private CgTexture2DArray pixels;
    @Nullable
    private CgTexture2D timeline;
    @Nullable
    private CgTexture2D flat;
    private int uploaded = -1;
    private int timelineVersion = -1, timelineFrame = -1;
    private boolean timelinePlays;
    /** Texel 1 as it is rewritten, reused. */
    private final ByteBuffer now = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
    /** The streamed frame in the layer; -1 before one. */
    private int streamed = -1;
    private boolean closed;

    private CgImageTexture(CgImage image) {
        this.image = image;
    }

    /** The texture kept beside {@code image}, made at the first ask; one already closed for a released handle. */
    public static CgImageTexture of(CgImage image) {
        CgImageAttachment kept = image.attachment();
        if (kept == null) kept = image.attach(new CgImageTexture(image));
        if (kept != null) return (CgImageTexture) kept;
        CgImageTexture gone = new CgImageTexture(image);
        gone.closed = true;
        return gone;
    }

    /** The context's teardown: every texture released; each is made again at its next draw. */
    public static void releaseAll() {
        for (CgImageTexture each : HELD) each.forget();
        synchronized (CgImageTexture.class) {
            if (clear != null) clear.release();
            clear = null;
        }
    }

    /** A 1x1 clear array, what a picture that has not decoded binds. */
    public static synchronized CgTexture2DArray clear() {
        if (clear == null) {
            clear = CgTexture2DArray.create("crystalgraphics.image.clear",
                    CgTextureDesc.array(1, 1, 1, CgFormat.RGBA8_UNORM));
            clear.uploadLayerRegion(0, 0, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, ByteBuffer.allocateDirect(4));
        }
        return clear;
    }

    public CgImage image() {
        return image;
    }

    /** The frames as a 2D array, or null until the image is ready; asking starts the decode. */
    @Nullable
    public synchronized CgTexture2DArray texture() {
        if (!image.ready()) return pixels;
        sync();
        return pixels;
    }

    /** The layer showing the frame for now. */
    public synchronized int layer() {
        if (texture() == null) return 0;
        CgImageStream stream = image.stream();
        if (stream == null) return Math.min(image.currentFrame(), pixels.getDepth() - 1);
        int frame = image.currentFrame();
        if (frame != streamed) {
            ByteBuffer next = stream.frame(frame);
            if (next != null) {
                try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.IMAGE, "image.upload")) {
                    upload(0, next);
                }
                streamed = stream.shown();
            }
        }
        return 0;
    }

    /**
     * What a material's shader picks a frame from ({@code env/handed/image.glsl}), or null until the image is ready:
     * texel 0 the frames, plays, each frame's milliseconds where all are equal, and one play's; texel 1 the frame showing
     * now; then each frame's start. Asking brings texel 1 up to date, so ask in the frame that draws it.
     */
    @Nullable
    public synchronized CgTexture2D timeline() {
        if (texture() == null) return null;
        // A streamed animation's one layer is always the frame now
        int frame = image.stream() != null ? 0 : image.currentFrame();
        boolean plays = CgGraphicsSettings.ANIMATE_PICTURES.get();
        if (timelineVersion == uploaded && timelinePlays == plays) {
            if (frame != timelineFrame) {
                now.putFloat(0, frame);
                timeline.uploadRegion(0, 1, 0, 1, 1, now, GL_RGBA, GL_FLOAT);
                timelineFrame = frame;
            }
            return timeline;
        }
        CgImageTimeline times = image.stream() != null ? null : image.timeline();
        int count = times == null ? 1 : times.count();
        int width = HEADER + count;
        if (timeline == null || timeline.getWidth() != width) {
            if (timeline != null) timeline.release();
            timeline = CgTextures.of("crystalgraphics.image.timeline",
                    CgTextureDesc.of(width, 1, CgFormat.RGBA32_FLOAT)).sampler(CgSampler.NEAREST_CLAMP);
        }
        ByteBuffer texels = ByteBuffer.allocateDirect(width * 16).order(ByteOrder.nativeOrder());
        FloatBuffer data = texels.asFloatBuffer();
        // One frame where animation is off, so CG_IMAGE_FRAME_AT answers the first
        data.put(0, plays ? count : 1).put(1, times == null ? 0 : times.plays());
        data.put(2, times == null ? 0 : times.eachMs()).put(3, times == null ? 0 : times.totalMs());
        data.put(4, frame);
        if (times != null) {
            for (int i = 0; i < count; i++) data.put((HEADER + i) * 4, times.startMs(i));
        }
        timeline.uploadRegion(0, 0, 0, width, 1, texels, GL_RGBA, GL_FLOAT);
        timelineVersion = uploaded;
        timelineFrame = frame;
        timelinePlays = plays;
        return timeline;
    }

    @Override
    public synchronized void changed() {
        if (!closed) sync();
    }

    /**
     * Frame 0 as a 2D texture, for a material's {@code sampler2D}; null until the picture has decoded. Made once, and
     * released with the handle.
     *
     * <pre>{@code
     * CgImage image = CgImages.of("data:image/png;base64,...");
     * if (image.ready()) material.set("_Mask", 1, CgImageTexture.of(image).flat());
     * }</pre>
     *
     * <ul>
     *   <li>Straight alpha, bilinear and clamped; an animation shows its first frame.</li>
     * </ul>
     */
    @Nullable
    public synchronized CgTexture2D flat() {
        if (closed || flat != null) return flat;
        CgImageFrames frames = image.frames();
        CgImageStream stream = image.stream();
        ByteBuffer first = frames != null ? frames.pixels(0) : stream != null ? stream.frame(0) : null;
        if (first == null) return null;
        int width = image.decodedWidth(), height = image.decodedHeight();
        flat = CgTexture2D.create("crystalgraphics.image.flat", CgTextureDesc.of(width, height, CgFormat.RGBA8_UNORM));
        flat.write(0, 0, 0, width, height, CgFormat.RGBA8_UNORM, first);
        HELD.add(this);
        return flat;
    }

    @Override
    public synchronized void close() {
        closed = true;
        forget();
    }

    private synchronized void forget() {
        HELD.remove(this);
        if (pixels != null) pixels.release();
        if (timeline != null) timeline.release();
        if (flat != null) flat.release();
        flat = null;
        pixels = null;
        timeline = null;
        uploaded = timelineVersion = streamed = timelineFrame = -1;
    }

    private void sync() {
        int version = image.version();
        if (closed || version == uploaded) return;
        CgImageFrames frames = image.frames();
        CgImageStream stream = image.stream();
        if (frames == null && stream == null) return;
        int width = image.decodedWidth(), height = image.decodedHeight();
        int layers = frames == null ? 1 : frames.count();
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.IMAGE, "image.upload")) {
            if (pixels == null || pixels.getWidth() != width || pixels.getHeight() != height
                    || pixels.getDepth() != layers) {
                if (pixels != null) pixels.release();
                pixels = CgTexture2DArray.create("crystalgraphics.image",
                        CgTextureDesc.array(width, height, layers, CgFormat.RGBA8_UNORM));
                HELD.add(this);
            }
            uploaded = version;
            streamed = -1;
            if (frames != null) {
                for (int i = 0; i < layers; i++) upload(i, frames.pixels(i));
            } else {
                ByteBuffer first = stream.frame(0);
                if (first != null) {
                    upload(0, first);
                    streamed = stream.shown();
                }
            }
        }
    }

    private void upload(int layer, ByteBuffer rgba) {
        pixels.uploadLayerRegion(layer, 0, 0, pixels.getWidth(), pixels.getHeight(), GL_RGBA, GL_UNSIGNED_BYTE, rgba);
    }
}
