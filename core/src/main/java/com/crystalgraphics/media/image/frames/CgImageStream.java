package com.crystalgraphics.media.image.frames;

import com.crystalgraphics.media.image.CgImage;
import com.crystalgraphics.media.image.CgImageSource;
import com.crystalgraphics.media.image.CgImages;
import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageInfo;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.io.CgTextureIO;
import com.crystalgraphics.util.trace.CgChannels;
import com.crystalgraphics.variable.CgVar;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

/**
 * A large animation decoded as it plays: a few frames held, the next ones decoded ahead on a worker, from the start
 * again at each loop. While it is sought back and forth, as many as {@code backBytes} holds are kept around where it is,
 * the ones in the direction it goes decoded first: all of a small one. From {@link CgImage#stream()}.
 *
 * <pre>{@code
 * CgImageStream stream = image.stream();
 * ByteBuffer pixels = stream.frame(wanted);      // asking for a frame drops the ones before it
 * if (pixels != null && stream.shown() != uploaded) {
 *     upload(pixels, image.decodedWidth(), image.decodedHeight());
 *     uploaded = stream.shown();
 * }
 * long hold = stream.durationMs();               // how long the shown frame lasts: advance after it
 * }</pre>
 *
 * <ul>
 *   <li>One caller: the pixels are its own until its next {@code frame}.</li>
 *   <li>A frame not decoded yet answers the newest one before it; ask again. A frame already passed is a loop away.</li>
 *   <li>{@link #count()} shrinks where a broken file ends early.</li>
 * </ul>
 */
public final class CgImageStream {

    private static final CgVar.Int RING = CgVar.integer("crystalgraphics.image.ringFrames", 4, 2, 64,
            "The frames of a streamed animation held at once.");
    private static final CgVar.Int BACK_BYTES = CgVar.integer("crystalgraphics.image.backBytes", 32 << 20, 0, Integer.MAX_VALUE,
            "The most a streamed animation holds while it is sought back and forth.");

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    private final CgImageSource source;
    private final CgDecodeRequest request;
    private final byte[] file;
    private final int width;
    private final int height;
    private final int ring;
    private final Runnable filler = this::fill;

    private volatile int count;
    private volatile boolean closed;

    // Under this object's lock, down to the job's own
    private final List<Held> slots = new ArrayList<>();
    /** Each frame held, or null. */
    private final Held[] held;
    /** The most of them now: more while it is sought. */
    private int size;
    /** What the last {@link #frame} answered, whose pixels are the caller's until it asks again. */
    @Nullable
    private Held lent;
    /** The frame wanted now, and which way it goes from there: 1 or -1. */
    private int asked, way = 1;
    private boolean sought;
    /** Whether seeks come before the last has arrived: shown where it has got to, or a drag shows nothing until it slows. */
    private boolean dragged;
    /** The last frame decoded for a seek, or -1. */
    private int reached = -1;
    private boolean filling = true;
    private boolean broken;

    private static final class Held {
        final ByteBuffer pixels, view;
        int frame = -1, ms;

        Held(int bytes) {
            pixels = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
            view = pixels.asReadOnlyBuffer().order(ByteOrder.nativeOrder());
        }
    }

    // The decoding job's own, one at a time
    @Nullable
    private CgFrameReader reader;
    /** Whether {@link #reader} answers at this stream's size. */
    private boolean scaled;
    private int next;
    @Nullable
    private byte[] canvas;
    @Nullable
    private ByteBuffer wrapped;

    /** Decodes the first frame, then fills the ring in the background. */
    public CgImageStream(CgImageSource source, byte[] file, CgImageInfo info, int width, int height) throws IOException {
        this.source = source;
        this.file = file;
        this.width = width;
        this.height = height;
        this.count = info.frames();
        this.request = source.request().cancelled(() -> closed || source.disposed);
        ring = size = Math.min(RING.get(), count);
        held = new Held[count];
        if (!step(0)) {
            closeReader();
            throw new IOException("no frame could be decoded");
        }
        CgImages.workers.execute(filler);
    }

    /** Frames in one play. */
    public int count() {
        return count;
    }

    /**
     * The pixels of frame {@code index}, or until it is decoded those of the newest before it, or during a {@link #seek} of
     * the last shown or one on the way; RGBA8, rows top first. Null once closed.
     */
    @Nullable
    public ByteBuffer frame(int index) {
        boolean wake;
        ByteBuffer view;
        synchronized (this) {
            if (closed) return null;
            int to = clamp(index);
            if (to != asked) {
                // It plays on
                asked = to;
                way = 1;
                sought = dragged = false;
                broken = false;
                size = ring;
                trim();
            }
            Held now = held[to];
            if (now != null) {
                dragged = false;
            } else if (dragged && reached >= 0 && held[reached] != null && lent != null && between(reached, lent.frame, to)) {
                now = held[reached];
            } else if (!sought && lent != null) {
                // Behind: the newest before it
                for (int i = to - 1; i > lent.frame && now == null; i--) now = held[i];
            }
            if (now != null) lent = now;
            if (lent == null) lent = slots.get(0);
            view = lent.view;
            wake = wake();
        }
        if (wake) CgImages.workers.execute(filler);
        view.clear();
        return view;
    }

    private static boolean between(int frame, int from, int to) {
        return from < to ? from < frame && frame < to : to < frame && frame < from;
    }

    private int clamp(int index) {
        return Math.max(0, Math.min(index, count - 1));
    }

    /**
     * Goes on from frame {@code index}: the next one decoded, from the nearest frame that needs none before it. Asked
     * again on the way, as by a drag, it shows where it has got to.
     */
    public void seek(int index) {
        synchronized (this) {
            if (closed) return;
            int to = clamp(index);
            int by = to - asked;
            if (count > 2 && Math.abs(by) == count - 1) by = -by;
            if (by != 0) way = by < 0 ? -1 : 1;
            dragged |= by != 0 && sought && held[asked] == null;
            asked = to;
            sought = true;
            broken = false;
            if (!dragged) reached = -1;
            size = (int) Math.min(count, Math.max(ring, BACK_BYTES.get() / (4L * width * height)));
            if (!wake()) return;
        }
        CgImages.workers.execute(filler);
    }

    /** Whether a {@link #seek} has not arrived. */
    public synchronized boolean seeking() {
        return !closed && !broken && sought && held[asked] == null;
    }

    /** Which frame the last {@link #frame} answered; -1 before one. */
    public synchronized int shown() {
        return lent == null ? -1 : lent.frame;
    }

    /** How long that frame shows. */
    public synchronized int durationMs() {
        return lent == null ? 0 : lent.ms;
    }

    /** The bytes it holds as it plays. */
    public long ringBytes() {
        return 4L * width * height * ring;
    }

    /** Whether the job has to be started: there is a frame to decode and none is running. */
    private boolean wake() {
        if (filling || wanted() < 0) return false;
        filling = true;
        return true;
    }

    /** How soon {@code frame} is needed, 0 for now; at least {@link #size} for one that is not worth keeping. */
    private int rank(int frame) {
        int on = Math.floorMod((frame - asked) * way, count), back = count - on;
        // A quarter of them behind, for a turn; none as it plays
        int behind = sought ? size / 4 : 0;
        if (on < size - behind) return on;
        return back <= behind ? size - behind - 1 + back : count + on;
    }

    /** The next frame to decode, or -1 where it holds all there is room for. */
    private int wanted() {
        if (closed || broken) return -1;
        if (held[asked] == null) return asked;
        // The one shown may be outside of what is worth keeping, and takes a place
        int room = size - (lent != null && rank(lent.frame) >= size ? 1 : 0);
        int behind = sought ? size / 4 : 0;
        for (int i = 1; i < room; i++) {
            int frame = Math.floorMod(asked + way * (i < size - behind ? i : size - behind - 1 - i), count);
            if (held[frame] == null) return frame;
        }
        return -1;
    }

    private void fill() {
        while (true) {
            int to;
            synchronized (this) {
                to = wanted();
                if (to < 0) {
                    filling = false;
                    break;
                }
            }
            boolean decoded;
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.IMAGE, "image.decode")) {
                decoded = step(to);
            } catch (CancellationException cancelled) {
                decoded = false;
            }
            if (!decoded) {
                synchronized (this) {
                    broken = true;
                }
            }
        }
        // close() leaves the reader to a job still running
        if (closed) closeReader();
    }

    /**
     * One frame nearer to {@code to}, from the nearest it can be decoded from: most are only what changed since the one
     * before. False where nothing decodes.
     */
    private boolean step(int to) {
        if (closed) return false;
        int before = count;
        try {
            int at = reader == null ? -1 : reader.seek(to);
            if (at < 0 && reader != null && next <= to) at = next;
            if (at < 0) {
                closeReader();
                reader = CgImageCodecs.open(file, request);
                scaled = reader.scale(width, height);
                at = Math.max(0, reader.seek(to));
            }
            next = at;
            if (reader.next()) {
                keep(next++);
                return true;
            }
            end(reader.problem() != null ? reader.problem() : "it ends after " + next + " of " + count + " frames");
        } catch (CgImageException e) {
            end(e.getMessage());
        } catch (OutOfMemoryError e) {
            end("not enough memory to decode it");
        }
        closeReader();
        // Fewer of them now, and there is something to decode yet
        return count < before;
    }

    /** The reader's frame, where it is worth a place. */
    private void keep(int frame) {
        Held slot;
        synchronized (this) {
            if (held[frame] != null) return;
            boolean onTheWay = dragged && lent != null && between(frame, lent.frame, asked);
            if (rank(frame) >= size && !onTheWay) return;
            slot = slots.size() < size ? null : take();
        }
        if (slot == null) slot = new Held(width * height * 4);
        copy(slot.pixels);
        synchronized (this) {
            slot.frame = frame;
            slot.ms = reader.durationMs();
            held[frame] = slot;
            slots.add(slot);
            if (sought) reached = frame;
            trim();
        }
    }

    /** The place of the frame needed last. */
    private Held take() {
        Held last = null;
        for (Held each : slots) {
            if (each != lent && (last == null || rank(each.frame) > rank(last.frame))) last = each;
        }
        slots.remove(last);
        held[last.frame] = null;
        return last;
    }

    private void trim() {
        while (slots.size() > size) take();
    }

    /** The file is no good past here: the loop is the frames before. */
    private void end(String why) {
        if (next == 0) {
            source.fail(new IOException(why));
        } else if (next < count) {
            synchronized (this) {
                count = next;
                asked = clamp(asked);
                size = Math.min(size, count);
                slots.removeIf(each -> each != lent && each.frame >= count);
                for (int i = count; i < held.length; i++) held[i] = null;
            }
            LOG.warn("{}: plays {} frames, {}", source.name, next, why);
        }
    }

    private void copy(ByteBuffer slot) {
        byte[] pixels = reader.pixels();
        int sw = reader.info().width(), sh = reader.info().height();
        if (scaled || sw == width && sh == height) {
            slot.clear();
            slot.put(pixels, 0, width * height * 4);
            return;
        }
        if (pixels != canvas) {
            canvas = pixels;
            wrapped = ByteBuffer.wrap(pixels);
        }
        CgTextureIO.resize(wrapped, sw, sh, slot, width, height, false);
    }

    private void closeReader() {
        if (reader != null) reader.close();
        reader = null;
    }

    public synchronized void close() {
        closed = true;
        if (!filling) closeReader();
    }
}
