package com.crystalgraphics.media.image;

import com.crystalgraphics.media.clock.CgMediaTimeline;
import com.crystalgraphics.media.image.frames.CgImageFrames;
import com.crystalgraphics.media.image.frames.CgImagePlayback;
import com.crystalgraphics.media.image.frames.CgImageStream;
import com.crystalgraphics.media.image.frames.CgImageTimeline;
import com.crystalgraphics.storage.web.CgDataUrl;
import com.crystalgraphics.storage.web.CgWeb;
import com.crystalgraphics.media.image.cache.CgDecodedCache;
import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.media.image.codec.CgImageInfo;
import com.crystalgraphics.platform.gl.CgCapabilities;
import com.crystalgraphics.render.CgFrameClock;
import com.crystalgraphics.settings.CgGraphicsSettings;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntSupplier;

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
 * <p>An animation plays by the frame clock, from the first time a frame is asked for; every size of one file stays in
 * step.</p>
 *
 * <pre>{@code
 * int frame = image.currentFrame();                    // the frame showing now
 * boolean more = image.animating();                    // false for a still, and once a finite one has played
 * }</pre>
 *
 * <ul>
 *   <li>{@link #version()} changes whenever the frames do (loaded, or the file saved over): upload again then.</li>
 *   <li>{@link #sized} picks the handle for a drawn size and allocates nothing once warm.</li>
 * </ul>
 */
public final class CgImage {

    static final int FULL = -1;
    /** The longest {@code data:} URL {@link #loadNow} decodes. */
    private static final int INLINE_NOW = 64 << 10;
    /** Half-octaves up to 16384; a size past them is the full picture. */
    static final int BUCKETS = 29;

    private static final int RESIDENT_FRAMES = 256;

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    /** The most pixels a side the device's textures take; unbounded on a server, which has none. */
    static IntSupplier deviceSide = () -> {
        CgCapabilities caps = CgCapabilities.detected();
        return caps == null ? Integer.MAX_VALUE : caps.getMaxTextureSize();
    };

    /** What is shown: one of the two. */
    private record Content(int width, int height, @Nullable CgImageFrames frames, @Nullable CgImageStream stream) {
    }

    /** What every handle holds decoded now, for the trace. */
    static final AtomicLong FRAMES_RESIDENT = new AtomicLong(), BYTES_RESIDENT = new AtomicLong(),
            STREAMED = new AtomicLong();

    private static void count(@Nullable Content c, int sign) {
        if (c == null) return;
        if (c.stream != null) STREAMED.addAndGet(sign);
        if (c.frames != null) {
            FRAMES_RESIDENT.addAndGet(sign * (long) c.frames.count());
            BYTES_RESIDENT.addAndGet(sign * 4L * c.width * c.height * c.frames.count());
        }
    }

    private final CgImageSource source;
    private final int bucket;
    @Nullable
    private volatile Content content;
    private volatile boolean requested;
    private volatile int version;
    /** Counts loads, so an older one finishing late is not taken. */
    private int generation;
    @Nullable
    private CgImageAttachment attachment;
    /** Under this object's lock: the timeline of {@link #timedFor}'s frames. */
    @Nullable
    private CgImageTimeline timeline;
    @Nullable
    private Content timedFor;
    /** Where a streamed animation is: its frame, when the next is due, plays finished. */
    private int streamFrame, streamPlays;
    private long streamNextMs;
    private int streamRevision;
    private boolean seeking;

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

    /** Whether it has decoded; unlike {@link #ready()}, asking starts nothing. */
    public boolean loaded() {
        return content != null;
    }

    /**
     * Reads a still on the caller if nothing has, so a draw in this frame shows it, as a GUI texture is shown from the
     * first. An animation, a still over {@code maxPixels} or a large {@code data:} URL loads on a worker.
     *
     * <pre>{@code
     * CgImages.of("mymod:textures/gui/panel.png").loadNow(1 << 20);     // there on its first frame
     * }</pre>
     *
     * <ul>
     *   <li>It reads and decodes on the calling thread: keep the cap to what a frame can bear.</li>
     * </ul>
     */
    public CgImage loadNow(long maxPixels) {
        if (content != null || requested || source.error != null) return this;
        // Its whole file is in the string: decoding that here stalls the frame. A draw loads it, at the size drawn
        if (CgDataUrl.is(source.path) && source.path.length() > INLINE_NOW) return this;
        // Nothing of the web's can be read here: it loads when it arrives
        if (source.pending()) {
            load();
            return this;
        }
        int load;
        synchronized (this) {
            if (requested || source.disposed) return this;
            requested = true;
            load = ++generation;
        }
        try {
            byte[] file = source.read();
            CgImageInfo info = CgImageCodecs.info(file, source.request());
            source.header(info, file);
            if (info.frames() > 1 || (long) info.width() * info.height() > maxPixels) {
                load();
            } else {
                publish(load, decode(file));
            }
        } catch (IOException | CancellationException e) {
            source.fail(e);
        } catch (OutOfMemoryError e) {
            source.outOfMemory();
        }
        return this;
    }

    /** Why it cannot be read, or null. */
    @Nullable
    public String error() {
        return source.error;
    }

    /**
     * Whether it is a web picture, whose file may be replaced while it is held: keep a drawing of it as you would an
     * animation's, redrawn when {@link CgMediaTimeline#epoch()} moves.
     */
    public boolean remote() {
        return source.remote();
    }

    /** Whether it is a web picture still on its way: its bytes are not here. {@link #error()} says it never will be. */
    public boolean fetching() {
        return source.pending() && source.error == null;
    }

    /** The file's width; 0 until its header is read, which asking starts. */
    public int width() {
        source.used();                                // every draw asks this
        CgImageInfo info = info();
        if (info != null) return info.width();
        int[] cached = source.cachedSize();
        return cached == null ? 0 : cached[0];
    }

    public int height() {
        CgImageInfo info = info();
        if (info != null) return info.height();
        int[] cached = source.cachedSize();
        return cached == null ? 0 : cached[1];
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

    /** Where a {@code .cur} says it points, from the left in the file's pixels; -1 for every other picture. */
    public int hotspotX() {
        CgImageInfo info = info();
        return info == null ? -1 : info.hotspotX();
    }

    /** The same from the top. */
    public int hotspotY() {
        CgImageInfo info = info();
        return info == null ? -1 : info.hotspotY();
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

    /** Its file's clock, to pause, restart or seek. */
    public CgImagePlayback playback() {
        return source.playback;
    }

    /**
     * The frame showing now: 0 for a still, until {@link #ready()}, and while the player has animation turned off
     * ({@code CgGraphicsSettings.ANIMATE_PICTURES}).
     */
    public int currentFrame() {
        return frameAt(CgFrameClock.seconds());
    }

    /**
     * Whether it will show another frame on its own: false for a still, once a finite animation has played, while
     * paused, and while the player has animation turned off. True while a seek's frame is being decoded, paused too.
     */
    public boolean animating() {
        return animatingAt(CgFrameClock.seconds());
    }

    /**
     * When it next shows another frame on its own, in {@link CgFrameClock#seconds()}: {@code now} where that cannot be
     * said yet, and positive infinity while it is not {@linkplain #animating() animating}. Ask once it has been drawn
     * this frame.
     *
     * <pre>{@code
     * double due = image.nextFrameAt(CgFrameClock.seconds());   // what is on screen stands until then
     * }</pre>
     */
    public synchronized double nextFrameAt(double now) {
        if (!animatingAt(now)) return Double.POSITIVE_INFINITY;
        Content c = content;
        long ms = source.playback.elapsedMs(now);
        long next;
        if (c.frames != null) {
            CgImageTimeline times = framesTimeline();
            long total = Math.max(1, times.totalMs());
            int after = times.frameAt(ms) + 1;
            next = ms - ms % total + (after < times.count() ? times.startMs(after) : total);
        } else {
            // A stream that has not stepped to the frame it owes is looked at again at once
            if (timedFor != c || seeking || ms >= streamNextMs) return now;
            next = streamNextMs;
        }
        return now + (next - ms) / 1000.0 / source.playback.speed();
    }

    /**
     * When each frame shows, whatever size it is drawn at, or null for a still and until its header is read.
     *
     * <pre>{@code
     * CgImageTimeline times = image.timeline();
     * int frame = times.frameAt(image.playback().positionMs());
     * image.playback().pause();
     * image.playback().seek(times.startMs(frame + 1));                 // one frame on
     * }</pre>
     */
    @Nullable
    public synchronized CgImageTimeline timeline() {
        CgImageTimeline whole = source.timeline;
        return whole != null ? played(whole) : framesTimeline();
    }

    /** {@code file}'s times, played as many times as {@link #loop} asks. */
    private CgImageTimeline played(CgImageTimeline file) {
        int plays = source.playback.plays(file.plays());
        if (plays == file.plays()) return file;
        if (loopedFrom != file || looped.plays() != plays) {
            looped = file.played(plays);
            loopedFrom = file;
        }
        return looped;
    }

    @Nullable
    private CgImageTimeline looped, loopedFrom;

    /**
     * Whether it goes round again, whatever its file says; off, the play it is in is its last. Every drawing of the file
     * follows, as with {@link #playback()}.
     *
     * <pre>{@code
     * image.loop(false);          // stops at its last frame
     * image.loops();              // false
     * }</pre>
     *
     * <p>One that had ended stays on its last frame until {@code playback().restart()}. Nothing happens to a still, or
     * before {@link #timeline()} is known.</p>
     */
    public synchronized void loop(boolean on) {
        CgImageTimeline times = timeline();
        if (times == null || loops() == on) return;
        CgImagePlayback playback = source.playback;
        long at = playback.positionMs();
        boolean ended = times.endedAt(at);
        playback.loop(on);
        if (ended) playback.pause();
        playback.seek(ended ? times.startMs(times.count() - 1) : at % Math.max(1, times.totalMs()));
    }

    /** Whether it goes round again once it has played: as {@link #loop} asked, else as its file says. */
    public boolean loops() {
        CgImageTimeline times = timeline();
        return times != null && times.plays() == 0;
    }

    /** The timeline of the frames held, which a file broken part-way has fewer of. */
    @Nullable
    private CgImageTimeline framesTimeline() {
        Content c = content;
        if (c == null || c.frames == null) return null;
        if (timedFor != c) {
            timeline = CgImageTimeline.of(c.frames);
            timedFor = c;
        }
        return played(timeline);
    }

    synchronized int frameAt(double now) {
        Content c = content;
        if (c == null || !CgGraphicsSettings.ANIMATE_PICTURES.get()) return 0;
        if (c.frames != null) {
            if (c.frames.count() == 1) return 0;
            return framesTimeline().frameAt(source.playback.elapsedMs(now));
        }
        return step(c, source.playback.elapsedMs(now));
    }

    synchronized boolean animatingAt(double now) {
        Content c = content;
        if (c == null || !CgGraphicsSettings.ANIMATE_PICTURES.get()) return false;
        // Held or not, the frame a seek asked for is still to be shown
        if (c.stream != null && seeking) return true;
        if (source.playback.paused()) return false;
        if (c.frames != null) {
            return c.frames.count() > 1 && !framesTimeline().endedAt(source.playback.elapsedMs(now));
        }
        int plays = source.playback.plays(loopCount());
        return c.stream.count() > 1 && !(plays > 0 && streamPlays >= plays);
    }

    /** A streamed animation shows each frame in turn, as far as {@code ms} asks and as fast as they decode. */
    private int step(Content c, long ms) {
        CgImageStream stream = c.stream;
        int revision = source.playback.revision();
        // One not drawn before starts where it was put, or is held
        boolean moved = timedFor == c ? streamRevision != revision : revision != 0 || source.playback.paused() && ms > 0;
        if (timedFor != c) {
            // A fresh stream plays from now
            timedFor = c;
            streamFrame = 0;
            streamPlays = 0;
            seeking = false;
            stream.frame(0);
            streamNextMs = ms + stream.durationMs();
        }
        streamRevision = revision;
        CgImageTimeline times = timeline();
        if (moved && times != null) {
            seeking = true;
            stream.seek(times.frameAt(ms));
        }
        if (seeking) {
            boolean there = !stream.seeking();
            stream.frame(times.frameAt(ms));
            // On the way, the newest frame decoded: a drag along a timeline shows where it has got to
            if (stream.shown() >= 0) streamFrame = stream.shown();
            if (!there) return streamFrame;
            seeking = false;
            long total = Math.max(1, times.totalMs());
            streamPlays = (int) (ms / total);
            streamNextMs = ms / total * total + times.startMs(Math.min(streamFrame, times.count() - 1)) + stream.durationMs();
        }
        int plays = source.playback.plays(loopCount());
        while (ms >= streamNextMs) {
            int count = stream.count();
            if (count <= 1) break;
            int next = streamFrame + 1 >= count ? 0 : streamFrame + 1;
            if (next == 0 && plays > 0 && streamPlays + 1 >= plays) {
                streamPlays = plays;
                break;
            }
            stream.frame(next);
            if (stream.shown() != next) break;               // still decoding: hold the one shown
            if (next == 0) streamPlays++;
            streamFrame = next;
            streamNextMs += stream.durationMs();
            // Not drawn for a while: carry on from here rather than race to catch up
            if (ms - streamNextMs > 1000) streamNextMs = ms + stream.durationMs();
        }
        return streamFrame;
    }

    /** The engine's: what it keeps beside this handle, or null. */
    @Nullable
    public synchronized CgImageAttachment attachment() {
        return attachment;
    }

    /** The engine's: keeps {@code made} beside this handle unless something is there already; answers what is kept. */
    @Nullable
    public synchronized CgImageAttachment attach(CgImageAttachment made) {
        if (source.disposed) return null;
        if (attachment == null) attachment = made;
        return attachment;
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

    /**
     * Another size of this picture that is decoded, to draw while this one loads: the next larger, else the next
     * smaller. Null where none is. Asking starts nothing.
     *
     * <pre>{@code
     * CgImage drawn = image.sized(w, h);
     * if (!drawn.ready() && drawn.standIn() != null) drawn = drawn.standIn();   // ready() started its load
     * }</pre>
     */
    @Nullable
    public CgImage standIn() {
        return source.loadedNear(bucket);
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

    void load() {
        int load;
        synchronized (this) {
            if (source.disposed) return;
            requested = true;
            load = ++generation;
        }
        if (source.pending()) {
            // Loaded again as the bytes arrive
            source.fetch(CgWeb.Priority.VISIBLE);
            return;
        }
        CgImages.workers.execute(() -> {
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.IMAGE, "image.decode")) {
                publish(load, decode(source.read()));
            } catch (IOException | CancellationException e) {
                source.fail(e);
            } catch (OutOfMemoryError e) {
                source.outOfMemory();
            }
        });
    }

    private void publish(int load, Content next) {
        CgImageAttachment kept;
        boolean replaced;
        synchronized (this) {
            if (load != generation || source.disposed) {
                close(next);
                return;
            }
            replaced = content != null;
            close(content);
            count(content, -1);
            count(next, 1);
            content = next;
            version++;
            kept = attachment;
        }
        // Newer frames in place of others: what kept a drawing of them draws it again
        if (replaced) CgMediaTimeline.moved();
        // Outside the lock: it reads this handle back, under its own
        if (kept != null) kept.changed();
    }

    /**
     * Lets go of every size of this picture but {@code shown} and the file's own, which is drawn while another loads:
     * for a picture one place draws at many sizes in turn, as a zoom does, where each it passed would stay.
     *
     * <pre>{@code
     * CgImage drawn = image.sized(w * zoom, h * zoom);
     * if (settled && drawn.loaded()) image.keepOnly(drawn);
     * }</pre>
     *
     * <p>For a handle no one else draws, such as one from {@code CgImages.of(name, bytes)}. A size let go loads again
     * when it is next drawn.</p>
     */
    public void keepOnly(CgImage shown) {
        source.keepOnly(shown);
    }

    /** As new: nothing decoded, and nothing asked for. */
    void unload() {
        drop();
        requested = false;
    }

    synchronized void drop() {
        generation++;
        close(content);
        count(content, -1);
        content = null;
        timedFor = null;
        timeline = null;
        if (attachment != null) {
            attachment.close();
            attachment = null;
        }
    }

    private static void close(@Nullable Content c) {
        if (c != null && c.stream != null) c.stream.close();
    }

    private Content decode(byte[] file) throws IOException {
        CgDecodeRequest request = source.request();
        CgImageInfo info = CgImageCodecs.info(file, request);
        source.header(info, file);
        int width = info.width(), height = info.height();
        int longer = Math.max(width, height);
        int limit = bucket == FULL ? longer : side(bucket);
        int device = deviceSide.getAsInt();
        if (Math.min(limit, longer) > device) {
            LOG.warn("{}: shrunk to {} a side, the most this device's textures take", name(), device);
            limit = device;
        }
        if (limit < longer) {
            double scale = limit / (double) longer;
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
