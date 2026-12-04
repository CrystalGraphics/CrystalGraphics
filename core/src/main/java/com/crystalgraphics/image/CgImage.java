package com.crystalgraphics.image;

import com.crystalgraphics.image.cache.CgDecodedCache;
import com.crystalgraphics.image.codec.CgDecodeRequest;
import com.crystalgraphics.image.codec.CgImageCodecs;
import com.crystalgraphics.image.codec.CgImageInfo;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;

import javax.annotation.Nullable;
import java.io.IOException;
import java.util.concurrent.CancellationException;

/**
 * A picture at one size, from {@link CgImages}: its frames decoded whole ({@link #frames()}), or, for a large
 * animation, streamed ({@link #stream()}). Everything answers at once and fills in on a worker.
 *
 * <pre>{@code
 * CgImage image = CgImages.of("mymod:textures/flame.gif");
 * int w = image.width(), h = image.height();          // the file's size; 0 until its header is read
 *
 * if (image.ready()) {                                 // asking starts the decode
 *     if (image.stream() == null) {
 *         CgImageFrames frames = image.frames();       // every frame, at decodedWidth() x decodedHeight()
 *     } else {
 *         ByteBuffer now = image.stream().frame(wanted);     // that frame, or the newest decoded before it
 *     }
 * } else if (image.error() != null) {
 *     drawMissing();
 * }
 * }</pre>
 *
 * <ul>
 *   <li>{@link #version()} changes whenever the frames do (loaded, or the file saved over): upload again then.</li>
 *   <li>{@link #sized} picks the handle for a drawn size and allocates nothing once warm.</li>
 * </ul>
 */
public final class CgImage {

    static final int FULL = -1;
    /** Half-octaves up to 16384, the largest side read. */
    static final int BUCKETS = 29;

    private static final int RESIDENT_FRAMES = 256;

    /** What is shown: one of the two. */
    private record Content(int width, int height, @Nullable CgImageFrames frames, @Nullable CgImageStream stream) {
    }

    private final CgImageSource source;
    private final int bucket;
    @Nullable
    private volatile Content content;
    private volatile boolean requested;
    private volatile int version;
    /** Counts loads, so an older one finishing late is not taken. */
    private int generation;

    CgImage(CgImageSource source, int bucket) {
        this.source = source;
        this.bucket = bucket;
    }

    public String name() {
        return source.name;
    }

    /** Whether it can be drawn; asking starts the decode. */
    public boolean ready() {
        if (content != null) return true;
        if (!requested) load();
        return content != null;
    }

    /** Why it cannot be read, or null. */
    @Nullable
    public String error() {
        return source.error;
    }

    /** The file's width; 0 until its header is read, which asking starts. */
    public int width() {
        CgImageInfo info = info();
        return info == null ? 0 : info.width();
    }

    public int height() {
        CgImageInfo info = info();
        return info == null ? 0 : info.height();
    }

    /** Frames; 1 for a still, 0 until known. */
    public int count() {
        Content c = content;
        if (c != null) return c.frames != null ? c.frames.count() : c.stream.count();
        CgImageInfo info = info();
        return info == null ? 0 : info.frames();
    }

    /** How many times it plays; 0 forever, and until known. */
    public int loopCount() {
        CgImageInfo info = info();
        return info == null ? 0 : info.loopCount();
    }

    /** The width its frames are, 0 until {@link #ready()}. */
    public int decodedWidth() {
        Content c = content;
        return c == null ? 0 : c.width;
    }

    public int decodedHeight() {
        Content c = content;
        return c == null ? 0 : c.height;
    }

    /** Every frame, or null while loading and for a streamed picture. */
    @Nullable
    public CgImageFrames frames() {
        Content c = content;
        return c == null ? null : c.frames;
    }

    /** A large animation's frames as they are decoded, or null. */
    @Nullable
    public CgImageStream stream() {
        Content c = content;
        return c == null ? null : c.stream;
    }

    /** Changes each time {@link #frames()} or {@link #stream()} does. */
    public int version() {
        return version;
    }

    /**
     * This picture decoded for drawing at {@code width x height} pixels: the longer side rounded up to a half-octave,
     * never past the file's. The handle for the file's own size where that is no smaller.
     */
    public CgImage sized(float width, float height) {
        float side = Math.max(width, height);
        int wanted = side <= 1 ? 0 : (int) Math.ceil(2 * Math.log(side) / Math.log(2) - 1e-4);
        if (wanted >= BUCKETS) return source.full();
        CgImageInfo info = source.info;
        if (info != null && side(wanted) >= Math.max(info.width(), info.height())) return source.full();
        return source.bucket(wanted);
    }

    /** Gives back one {@code CgImages.of}. The last frees every size. */
    public void release() {
        CgImages.release(source);
    }

    static int side(int bucket) {
        return (int) Math.ceil(Math.pow(2, bucket / 2.0) - 1e-4);
    }

    @Nullable
    private CgImageInfo info() {
        CgImageInfo info = source.info;
        if (info == null && source.error == null) source.askHeader();
        return info;
    }

    boolean requested() {
        return requested;
    }

    synchronized void load() {
        if (source.disposed) return;
        requested = true;
        int load = ++generation;
        CgImages.workers.execute(() -> {
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.IMAGE, "image.decode")) {
                publish(load, decode());
            } catch (IOException | CancellationException e) {
                source.fail(e);
            }
        });
    }

    private synchronized void publish(int load, Content next) {
        if (load != generation || source.disposed) {
            close(next);
            return;
        }
        close(content);
        content = next;
        version++;
    }

    synchronized void drop() {
        generation++;
        close(content);
        content = null;
    }

    private static void close(@Nullable Content c) {
        if (c != null && c.stream != null) c.stream.close();
    }

    private Content decode() throws IOException {
        byte[] file = source.read();
        CgDecodeRequest request = source.request();
        CgImageInfo info = CgImageCodecs.info(file, request);
        source.info = info;
        int width = info.width(), height = info.height();
        int longer = Math.max(width, height);
        if (bucket != FULL && side(bucket) < longer) {
            double scale = side(bucket) / (double) longer;
            width = Math.max(1, (int) Math.round(width * scale));
            height = Math.max(1, (int) Math.round(height * scale));
        }
        long bytes = 4L * width * height * info.frames();
        // A still is one texture whatever its size
        if (info.frames() > 1 && (bytes > CgImages.RESIDENT_BYTES.get() || info.frames() > RESIDENT_FRAMES)) {
            return new Content(width, height, null, new CgImageStream(source, file, info, width, height));
        }
        CgDecodedCache cache = info.frames() > 1 ? CgDecodedCache.shared() : null;
        String key = null;
        if (cache != null) {
            key = cache.key(file, width, height);
            CgImageFrames kept = cache.load(key);
            if (kept != null) {
                CgTrace.add(CgChannels.IMAGE, "image-decoded-cache-hits", 1);
                return new Content(width, height, kept, null);
            }
        }
        long start = System.nanoTime();
        CgImageFrames frames = CgImageCodecs.decode(file, request.size(width, height)).frames();
        if (cache != null) {
            long took = System.nanoTime() - start;
            String kept = key;
            // Written after these frames show
            CgImages.workers.execute(() -> cache.offer(kept, frames, took));
        }
        return new Content(width, height, frames, null);
    }
}
