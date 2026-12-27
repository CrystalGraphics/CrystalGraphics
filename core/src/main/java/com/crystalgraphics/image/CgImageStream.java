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
    private static final CgVar.Int BACK_BYTES = CgVar.integer("crystalgraphics.image.backBytes", 32 << 20, 0, Integer.MAX_VALUE,
            "The most a streamed animation holds while it is stepped back through, 16 frames at most.");

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    private final CgImageSource source;
    private final CgDecodeRequest request;
    private final byte[] file;
    private final int width;
    private final int height;
    private final int ring;
    /** Replaced by the decoding job, under the lock, as it turns to go back and forward again. */
    private ByteBuffer[] slots;
    private ByteBuffer[] views;
    /** The frame each slot holds, and its duration. */
    private int[] indices;
    private int[] durations;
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
    /**
     * The ring fills with the frames before, each before the last: somebody is stepping back. A frame is often what
     * changed since the one before, so a run of them is decoded in play order and kept whole.
     */
    private boolean back;
    /** Whether the ring is the size for going back. */
    private boolean wide;
    /** The free slots worth waking the job for: a whole run's, going back. */
    private int room = 1;
    /** The run being decoded, and the frame of it a seek waits for; -1 for none. */
    private int runFrom = -1, runTo = -1, awaited = -1;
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
        ring = Math.min(RING.get(), count);
        slots = new ByteBuffer[ring];
        views = new ByteBuffer[ring];
        indices = new int[ring];
        durations = new int[ring];
        for (int i = 0; i < ring; i++) {
            slots[i] = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder());
            views[i] = view(slots[i]);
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
            long at = jump >= 0 || jumping || back ? head : tail - 1, found = held(index);
            if (found >= 0) {
                at = found;
                awaited = -1;
            } else if (back && jump < 0 && !jumping && awaited < 0) {
                // It plays on from here
                back = false;
                broken = false;
                jump = Math.max(0, Math.min(index, count - 1));
            }
            head = at;
            keptBack = false;
            int slot = slot(at);
            shown = indices[slot];
            shownMs = durations[slot];
            view = views[slot];
            if (!filling && !broken && (jump >= 0 || tail - head + room <= slots.length)) {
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
     * again on the way, as by a drag, the one under way is finished and shown first. A step back has the frames before it
     * decoded next, so that the step after finds its own waiting.
     */
    void seek(int index) {
        synchronized (this) {
            if (closed) return;
            int to = Math.max(0, Math.min(index, count - 1));
            // Decoded already, as the next few are
            awaited = -1;
            if (jump < 0) {
                if (held(to) >= 0) return;
                // In the run being decoded, or the one after
                if (runTo >= 0 && to <= runTo && to >= runFrom - ring) {
                    awaited = to;
                    return;
                }
            }
            int by = shown == 0 && to == count - 1 ? 1 : shown - to;
            back = by > 0 && by <= ring;
            jump = to;
            broken = false;
            if (filling) return;
            filling = true;
        }
        CgImages.workers.execute(filler);
    }

    /** Whether a {@link #seek} has not arrived. */
    synchronized boolean seeking() {
        return !closed && (jump >= 0 || jumping || awaited >= 0 && filling);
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
        return 4L * width * height * ring;
    }

    /** Where in the ring frame {@code index} is, or -1. */
    private long held(int index) {
        for (long q = head; q < tail; q++) if (indices[slot(q)] == index) return q;
        return -1;
    }

    private int slot(long sequence) {
        return (int) (sequence % slots.length);
    }

    private static ByteBuffer view(ByteBuffer slot) {
        return slot.asReadOnlyBuffer().order(ByteOrder.nativeOrder());
    }

    private void fill() {
        while (true) {
            int slot, to;
            boolean jumped, run;
            synchronized (this) {
                if (jump < 0 && awaited >= 0 && held(awaited) < 0 && (broken || tail - head + room > slots.length - (keptBack ? 1 : 0))) {
                    // It stops short of the one waited for
                    jump = awaited;
                    awaited = -1;
                    broken = false;
                }
                to = jump;
                jump = -1;
                jumped = jumping = to >= 0;
                if (jumped) {
                    room = 1;
                    if (back != wide) {
                        resize();
                    } else if (tail > head) {
                        // Past the one shown, whose slot is the caller's until it asks again
                        if (!keptBack) head++;
                        tail = head;
                        keptBack = true;
                    }
                }
                if (closed || !jumped && (broken || tail - head + room > slots.length - (keptBack ? 1 : 0))) {
                    filling = false;
                    break;
                }
                run = back;
                if (!jumped && run) {
                    int before = indices[slot(tail - 1)] - 1;
                    to = before < 0 ? count - 1 : before;
                }
                slot = slot(tail);
            }
            int decoded;
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.IMAGE, "image.decode")) {
                if (run) {
                    decoded = decodeRun(to, jumped);
                } else {
                    if (jumped) moveTo(to);
                    decoded = decodeInto(slot) ? 1 : 0;
                }
            } catch (CancellationException cancelled) {
                decoded = 0;
            }
            synchronized (this) {
                if (decoded > 0) tail += decoded;
                else if (decoded == 0) broken = true;
                jumping = false;
                runFrom = runTo = -1;
            }
        }
        // close() leaves the reader to a job still running
        if (closed) closeReader();
    }

    /** The ring for going back, or the one for playing: empty, but for the frame shown, which stays the caller's. */
    private void resize() {
        ByteBuffer lent = keptBack ? slots[slot(head - 1)] : tail > head ? slots[slot(head)] : null;
        long most = Math.min(16, BACK_BYTES.get() / (4L * width * height));
        int size = back ? (int) Math.min(count, Math.max(ring, most)) : ring;
        ByteBuffer[] next = new ByteBuffer[size], seen = new ByteBuffer[size];
        int had = 0;
        for (ByteBuffer slot : slots) if (slot != lent && had < size) next[had++] = slot;
        for (int i = 0; i < size; i++) {
            if (next[i] == null) next[i] = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder());
            seen[i] = view(next[i]);
        }
        slots = next;
        views = seen;
        indices = new int[size];
        durations = new int[size];
        head = tail = 0;
        keptBack = false;
        wide = back;
    }

    /**
     * Frame {@code to} and the ones before it that it needs, the last first in the ring. How many; 0 where none decodes,
     * -1 where there is no room for them yet or a seek came.
     */
    private int decodeRun(int to, boolean jumped) {
        try {
            int from = reach(to), free, keep;
            long first;
            synchronized (this) {
                free = (int) (slots.length - (keptBack ? 1 : 0) - (tail - head));
                int wanted = Math.min(to - from + 1, Math.max(1, slots.length / 2));
                if (!jumped && free < wanted) {
                    room = wanted;
                    return -1;
                }
                keep = Math.min(to - from + 1, free);
                first = tail;
                runFrom = to - keep + 1;
                runTo = to;
            }
            while (next <= to) {
                if (!jumped) {
                    synchronized (this) {
                        if (jump >= 0) return -1;
                    }
                }
                if (!reader.next()) return 0;
                int behind = to - next;
                if (behind < keep) store(slot(first + behind));
                else next++;
            }
            return keep;
        } catch (CgImageException | OutOfMemoryError e) {
            LOG.debug("{}: no way back to frame {}: {}", source.name, to, e.getMessage());
            closeReader();
            return 0;
        }
    }

    /** Leaves the reader so that the next frame it gives is the one answered: the nearest {@code frame} can be decoded from. */
    private int reach(int frame) throws CgImageException {
        int at = reader == null ? -1 : reader.seek(frame);
        if (at < 0 && reader != null && next <= frame) at = next;
        if (at < 0) {
            closeReader();
            reader = CgImageCodecs.open(file, request);
            at = Math.max(0, reader.seek(frame));
        }
        return next = at;
    }

    /** Leaves the reader so that the next frame it gives is {@code frame}, or the first where the file breaks before it. */
    private void moveTo(int frame) {
        try {
            for (reach(frame); next < frame; next++) {
                if (!reader.next()) break;
            }
            if (next == frame) return;
        } catch (CgImageException | OutOfMemoryError e) {
            LOG.debug("{}: no way to frame {}: {}", source.name, frame, e.getMessage());
        }
        closeReader();
    }

    /** The reader's frame, into {@code slot}. */
    private void store(int slot) {
        copy(slots[slot]);
        indices[slot] = next++;
        durations[slot] = reader.durationMs();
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
                    store(slot);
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
