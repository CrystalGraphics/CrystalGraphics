package com.crystalgraphics.image;

import com.crystalgraphics.image.codec.CgDecodeRequest;
import com.crystalgraphics.image.codec.CgFrameReader;
import com.crystalgraphics.image.codec.CgImageCodecs;
import com.crystalgraphics.image.codec.CgImageException;
import com.crystalgraphics.image.codec.CgImageInfo;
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
import java.util.concurrent.CancellationException;

/**
 * A large animation decoded as it plays: a few frames held, the next ones decoded ahead on a worker, from the start
 * again at each loop. From {@link CgImage#stream()}.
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

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    private final CgImageSource source;
    private final CgDecodeRequest request;
    private final byte[] file;
    private final int width;
    private final int height;
    private final ByteBuffer[] slots;
    private final ByteBuffer[] views;
    /** The frame each slot holds, and its duration. */
    private final int[] indices;
    private final int[] durations;
    private final Runnable filler = this::fill;

    private volatile int count;
    private volatile boolean closed;

    // The ring, in decode order: [head, tail) are held. Under this object's lock.
    private long head;
    private long tail;
    private boolean filling = true;
    private boolean broken;
    private int shown = -1;
    private int shownMs;
    /** A frame asked for by {@link #seek} that the job has not started on; -1 for none. */
    private int jump = -1;
    private boolean jumping;
    /** The slot of the frame shown before a jump, left alone until another is: the caller may still be reading it. */
    private boolean keptBack;

    // The decoding job's own, one at a time
    @Nullable
    private CgFrameReader reader;
    private int next;
    @Nullable
    private byte[] canvas;
    @Nullable
    private ByteBuffer wrapped;

    /** Decodes the first frame, then fills the ring in the background. */
    CgImageStream(CgImageSource source, byte[] file, CgImageInfo info, int width, int height) throws IOException {
        this.source = source;
        this.file = file;
        this.width = width;
        this.height = height;
        this.count = info.frames();
        this.request = source.request().cancelled(() -> closed || source.disposed);
        int ring = Math.min(RING.get(), count);
        slots = new ByteBuffer[ring];
        views = new ByteBuffer[ring];
        indices = new int[ring];
        durations = new int[ring];
        for (int i = 0; i < ring; i++) {
            slots[i] = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder());
            views[i] = slots[i].asReadOnlyBuffer().order(ByteOrder.nativeOrder());
        }
        if (!decodeInto(0)) {
            closeReader();
            throw new IOException("no frame could be decoded");
        }
        tail = 1;
        CgImages.workers.execute(filler);
    }

    /** Frames in one play. */
    public int count() {
        return count;
    }

    /**
     * The pixels of frame {@code index}, or of the newest decoded before it, or on the way to a {@link #seek} the last
     * shown; RGBA8, rows top first. Null once closed.
     */
    @Nullable
    public ByteBuffer frame(int index) {
        ByteBuffer view;
        boolean wake = false;
        synchronized (this) {
            if (closed || tail == head) return null;
            // On the way to a seek's, the one showing or the last to arrive: the newest were decoded ahead of it
            long at = jump >= 0 || jumping ? head : tail - 1;
            for (long q = head; q < tail; q++) {
                if (indices[slot(q)] == index) {
                    at = q;
                    break;
                }
            }
            head = at;
            keptBack = false;
            int slot = slot(at);
            shown = indices[slot];
            shownMs = durations[slot];
            view = views[slot];
            if (!filling && !broken && tail - head < slots.length) {
                filling = true;
                wake = true;
            }
        }
        if (wake) CgImages.workers.execute(filler);
        view.clear();
        return view;
    }

    /**
     * Goes on from frame {@code index}: the next one decoded, from the nearest frame that needs none before it. Asked
     * again on the way, as by a drag, the one under way is finished and shown first.
     */
    void seek(int index) {
        synchronized (this) {
            if (closed) return;
            int to = Math.max(0, Math.min(index, count - 1));
            // Decoded already, as the next few are
            if (jump < 0 && !jumping) for (long q = head; q < tail; q++) if (indices[slot(q)] == to) return;
            jump = to;
            broken = false;
            if (filling) return;
            filling = true;
        }
        CgImages.workers.execute(filler);
    }

    /** Whether a {@link #seek} has not arrived. */
    synchronized boolean seeking() {
        return !closed && (jump >= 0 || jumping);
    }

    /** Which frame the last {@link #frame} answered; -1 before one. */
    public synchronized int shown() {
        return shown;
    }

    /** How long that frame shows. */
    public synchronized int durationMs() {
        return shownMs;
    }

    /** The bytes the ring holds. */
    long ringBytes() {
        return 4L * width * height * slots.length;
    }

    private int slot(long sequence) {
        return (int) (sequence % slots.length);
    }

    private void fill() {
        while (true) {
            int slot, to;
            synchronized (this) {
                to = jump;
                jump = -1;
                jumping = to >= 0;
                if (jumping && tail > head) {
                    // Past the one shown, whose slot is the caller's until it asks again
                    head = tail = head + 1;
                    keptBack = true;
                }
                if (closed || !jumping && (broken || tail - head >= slots.length - (keptBack ? 1 : 0))) {
                    filling = false;
                    break;
                }
                slot = slot(tail);
            }
            boolean decoded;
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.IMAGE, "image.decode")) {
                if (to >= 0) moveTo(to);
                decoded = decodeInto(slot);
            } catch (CancellationException cancelled) {
                decoded = false;
            }
            synchronized (this) {
                if (decoded) tail++;
                else broken = true;
                jumping = false;
            }
        }
        // close() leaves the reader to a job still running
        if (closed) closeReader();
    }

    /** Leaves the reader so that the next frame it gives is {@code frame}, or the first where the file breaks before it. */
    private void moveTo(int frame) {
        try {
            int at = reader == null ? -1 : reader.seek(frame);
            if (at < 0 && reader != null && next <= frame) at = next;
            if (at < 0) {
                closeReader();
                reader = CgImageCodecs.open(file, request);
                at = Math.max(0, reader.seek(frame));
            }
            for (next = at; next < frame; next++) {
                if (!reader.next()) break;
            }
            if (next == frame) return;
        } catch (CgImageException | OutOfMemoryError e) {
            LOG.debug("{}: no way to frame {}: {}", source.name, frame, e.getMessage());
        }
        closeReader();
    }

    /** The next frame in play order into {@code slot}, from the first again past the end; false where none decodes. */
    private boolean decodeInto(int slot) {
        if (closed) return false;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                if (reader == null) {
                    reader = CgImageCodecs.open(file, request);
                    next = 0;
                }
                if (next < count && reader.next()) {
                    copy(slots[slot]);
                    indices[slot] = next++;
                    durations[slot] = reader.durationMs();
                    return true;
                }
                if (reader.problem() != null) end(reader.problem());
                else if (next < count) end("it ends after " + next + " of " + count + " frames");
            } catch (CgImageException e) {
                end(e.getMessage());
            } catch (OutOfMemoryError e) {
                end("not enough memory to decode it");
            }
            closeReader();
        }
        return false;
    }

    /** The file is no good past here: the loop is the frames before. */
    private void end(String why) {
        if (next == 0) {
            source.fail(new IOException(why));
        } else if (next < count) {
            count = next;
            LOG.warn("{}: plays {} frames, {}", source.name, next, why);
        }
    }

    private void copy(ByteBuffer slot) {
        byte[] pixels = reader.pixels();
        int sw = reader.info().width(), sh = reader.info().height();
        if (sw == width && sh == height) {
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

    synchronized void close() {
        closed = true;
        if (!filling) closeReader();
    }
}
