package com.crystalgraphics.media;

import com.crystalgraphics.media.demux.CgDemuxer;
import com.crystalgraphics.media.gpu.CgVideoTexture;
import com.crystalgraphics.media.video.CgVideoFrame;
import com.crystalgraphics.media.video.CgVideoFrameChooser;
import com.crystalgraphics.media.video.CgVideoOverlay;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * A player's pictures: a few pooled frames, filled ahead on the video pool and chosen on the thread that draws.
 * One decode job at a time; the chooser and the free frames are guarded by this.
 */
final class CgMediaVideo {

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    /** One shown and four ahead; one more each time the decode falls behind, up to the most. */
    private static final int FRAMES = 5, MOST_FRAMES = 12;
    /** The bytes every player's added frames may hold between them, so that many behind at once do not all deepen. */
    private static final long GROWTH_BUDGET = 96L << 20;
    private static final AtomicLong GROWN = new AtomicLong();
    private static final double LATE = 0.1;
    /** While stepping: the frames decoded past the one shown, and the most kept behind it and their bytes. */
    private static final int AHEAD = 4, LEAST_BACK = 6, MOST_BACK = 60;
    private static final long BACK_BYTES = 192L << 20;

    private final CgMediaPlayer player;
    /** Null while {@link #suspended}; the job's. */
    @Nullable
    private volatile CgDemuxer.VideoDecoder decoder;
    /** Of the last picture decoded: who decoded it, and its colours as FFmpeg numbers them. */
    volatile boolean onGpu;
    volatile int primaries, transfer;
    private final Reopen reopen;
    /** Nothing has drawn it for long: the job gives the decoder back, and makes another once this clears. */
    volatile boolean suspended;
    private final Executor executor;
    private final ArrayDeque<CgVideoFrame> free = new ArrayDeque<>();
    private final CgVideoFrameChooser chooser = new CgVideoFrameChooser(MOST_FRAMES, free::add);
    private final Runnable job = this::decode;
    private volatile boolean running, drained, blocked;
    private volatile int generation = -1;
    private volatile long decodedUpTo;

    // The job's
    @Nullable
    private CgDemuxer.Packet held;
    private boolean sentEnd;

    /* Decoded before where a seek asked for: the last alone, or while stepping as many as a step back can show */
    private final ArrayDeque<CgVideoFrame> lead = new ArrayDeque<>();
    /* While stepping, the frames round the one shown, oldest first, in the chooser's place */
    private final List<CgVideoFrame> reel = new ArrayList<>();
    private volatile boolean stepping;
    /** The frame of {@link #reel} stepped to; null until a seek's decode reaches it. */
    @Nullable
    private CgVideoFrame cursor;
    private int back = LEAST_BACK;
    private long shownAt = -1;
    /** Counts the pictures chosen, a subtitle drawn over one being another. */
    private volatile long serial;
    /** Whether {@link #last} is still the picture to show: not once a restart has given the frames back. */
    private boolean redrawable;
    /** The frame last shown: as the chooser's front, untouched until another choice or a clear. */
    @Nullable
    private CgVideoFrame last;
    private final List<CgVideoFrame> frames = new ArrayList<>(MOST_FRAMES);
    private int underflows;
    private long grown;
    /** A GPU draws this: frames are staged for upload as they are decoded. */
    volatile boolean staging;
    /** A decoder broke: what opens from here is the software one, and the next to break ends the player. */
    private volatile boolean recovered;

    /** A decoder for the same track, for after a suspension or a failure. */
    interface Reopen {
        CgDemuxer.VideoDecoder open(boolean software) throws IOException;
    }

    CgMediaVideo(CgMediaPlayer player, CgDemuxer.VideoDecoder decoder, Reopen reopen, Executor executor) {
        this.player = player;
        this.decoder = decoder;
        this.reopen = reopen;
        this.executor = executor;
        for (int i = 0; i < FRAMES; i++) addFrame();
    }

    private void addFrame() {
        CgVideoFrame frame = new CgVideoFrame();
        frames.add(frame);
        free.add(frame);
    }

    /** Starts a decode where there is room and something to decode. The media thread's. */
    boolean pump() {
        if (running || !wants()) return false;
        running = true;
        executor.execute(job);
        return true;
    }

    private boolean wants() {
        if (suspended) return decoder != null;
        if (generation != player.videoGeneration()) return true;
        if (drained || blocked && !player.hasVideoPacket()) return false;
        synchronized (this) {
            return !free.isEmpty() && !farEnough();
        }
    }

    /** Whether a picture of where the player now is can be shown. */
    synchronized boolean ready() {
        return generation == player.videoGeneration() && (stepping ? cursor != null : chooser.size() > 0 || drained);
    }

    boolean idle() {
        return !running;
    }

    /** Media time decoded so far, in microseconds; the end where drained. */
    long decodedUpTo() {
        return drained ? Long.MAX_VALUE : decodedUpTo;
    }

    /** The media time of the picture last shown, in microseconds; -1 before one is, since a seek. */
    synchronized long shownAt() {
        return shownAt;
    }

    /** Nothing draws it: the planes go, and the frames waiting to be filled drop their pixels. */
    synchronized void trim(CgVideoTexture screen) {
        screen.releasePlanes();
        for (CgVideoFrame frame : free) frame.discard();
    }

    /** The picture on screen, copied; null before one has shown. */
    @Nullable
    synchronized CgVideoFrame copyShown() {
        return last == null ? null : last.copy();
    }

    synchronized long dropped() {
        return chooser.dropped();
    }

    /**
     * Steps {@code frames} pictures on from the one shown, or back where negative, among those held: the next redraw
     * shows it. Its media time in microseconds, or -1 where it is not held and only a seek reaches it. The one shown
     * where the decode has not got that far yet.
     */
    synchronized long stepBy(int frames) {
        if (generation != player.videoGeneration() || suspended || last == null) return -1;
        if (!stepping) {
            startStepping(last.bytes());
            chooser.drainTo(reel);
            cursor = last;
        }
        int at = reel.indexOf(cursor);
        if (at < 0 || at + frames < 0) return -1;
        cursor = reel.get(Math.min(at + frames, reel.size() - 1));
        // Never the one on screen: it is only a step behind, and LEAST_BACK are kept
        while (reel.indexOf(cursor) > back) free.add(reel.remove(0));
        return cursor.time();
    }

    private void startStepping(long bytes) {
        stepping = true;
        back = (int) Math.max(LEAST_BACK, Math.min(MOST_BACK, BACK_BYTES / Math.max(1, bytes)));
        while (frames.size() < FRAMES + back) addFrame();
    }

    /* The frames stepping added go again; every frame is free when this is called */
    private void stopStepping() {
        stepping = false;
        while (frames.size() > FRAMES) {
            CgVideoFrame frame = free.poll();
            if (frame == null) break;
            frames.remove(frame);
            frame.discard();
        }
        GROWN.addAndGet(-grown);
        grown = 0;
    }

    private boolean farEnough() {
        return stepping && cursor != null && reel.size() - 1 - reel.indexOf(cursor) >= AHEAD;
    }

    /** Shows the frame for this redraw to {@code show}, which must have copied it by the time it returns. */
    synchronized boolean choose(long now, long interval, long media, double rate, boolean moving, Consumer<CgVideoFrame> show) {
        if (generation != player.videoGeneration()) return false;
        CgVideoFrame frame = stepping ? cursor : chooser.choose(now, now + interval, media, rate, moving);
        if (!stepping && chooser.underflows() != underflows) {
            underflows = chooser.underflows();
            long bytes = last == null ? 0 : last.bytes();
            if (!drained && frames.size() < MOST_FRAMES && GROWN.get() + bytes <= GROWTH_BUDGET) {
                GROWN.addAndGet(bytes);
                grown += bytes;
                addFrame();
            }
        }
        if (frame == null) return false;
        boolean another = !redrawable || frame != last || frame.time() != shownAt;
        shownAt = frame.time();
        last = frame;
        redrawable = true;
        CgMediaAss ass = player.ass();
        if (stale(frame, ass, moving)) {
            subtitle(frame);
            another = true;
        }
        if (another) serial++;
        show.accept(frame);
        return true;
    }

    /** The picture last chosen, shown again; false where there is none to. */
    synchronized boolean redraw(Consumer<CgVideoFrame> show) {
        if (!redrawable || generation != player.videoGeneration()) return false;
        show.accept(last);
        return true;
    }

    long serial() {
        return serial;
    }

    private void decode() {
        try {
            if (suspended) {
                giveBack();
                return;
            }
            // Beside the demux thread's reads: opening only reads what the file said of the stream
            if (decoder == null) decoder = reopen.open(recovered);
            int now = player.videoGeneration();
            if (generation != now) restart(now);
            while (!player.videoStopped() && generation == player.videoGeneration() && step()) {
                // until there is no room or nothing to decode
            }
        } catch (IOException | RuntimeException e) {
            if (recovered) {
                player.fail(CgMediaError.Code.DECODE, e.getMessage());
            } else {
                // Damaged packets are skipped below this; what gets here broke the decoder, so another starts
                recovered = true;
                LOG.warn("The video decoder failed and is opened again in software: {}", e.getMessage());
                giveBack();
                player.recover();
            }
        } finally {
            running = false;
            player.wake();
        }
    }

    private void giveBack() {
        if (decoder == null) return;
        if (held != null) player.recycle(held);
        held = null;
        sentEnd = blocked = false;
        decoder.close();
        decoder = null;
    }

    private void restart(int to) {
        boolean forStep = player.seekingForStep();
        decoder.flush();
        decoder.hurry(false);
        if (held != null) player.recycle(held);
        held = null;
        sentEnd = drained = blocked = false;
        decodedUpTo = player.videoFrom();
        synchronized (this) {
            chooser.clear();
            redrawable = false;
            free.addAll(lead);
            lead.clear();
            free.addAll(reel);
            reel.clear();
            cursor = null;
            if (forStep) startStepping(last == null ? Long.MAX_VALUE : last.bytes());
            else if (stepping) stopStepping();
            shownAt = -1;
            last = null;
            generation = to;
        }
    }

    private boolean step() throws IOException {
        CgVideoFrame frame;
        synchronized (this) {
            frame = farEnough() ? null : free.poll();
        }
        if (frame == null) return false;
        decoder.keepOnGpu(staging && CgVideoTexture.takesSurfaces());
        int result = decoder.decode(frame);
        if (result > 0) {
            onGpu = decoder.hardware();
            primaries = frame.primaries();
            transfer = frame.transfer();
            keep(frame);
            return true;
        }
        synchronized (this) {
            free.add(frame);
        }
        if (result < 0) {
            synchronized (this) {
                // A seek past the last picture still shows it
                if (stepping && cursor == null && !lead.isEmpty()) {
                    reel.addAll(lead);
                    lead.clear();
                    cursor = reel.get(reel.size() - 1);
                } else if (!stepping && chooser.size() == 0 && !lead.isEmpty()) {
                    chooser.add(lead.pollLast());
                }
                drained = true;
            }
            return false;
        }
        return feed();
    }

    /** A frame before where a seek asked for is only kept as the one to show if nothing follows. */
    private void keep(CgVideoFrame frame) {
        long end = frame.time() + frame.duration();
        decodedUpTo = Math.max(decodedUpTo, end);
        decoder.hurry(end < player.lateBefore(LATE));
        if (staging && end > player.videoFrom()) {
            frame.stage();
            subtitle(frame);
        } else {
            frame.overlay().clear();
        }
        long from = player.videoFrom(); // never the player's lock under this one: the media thread holds them in that order
        synchronized (this) {
            if (end <= from) {
                lead.addLast(frame);
                if (lead.size() > (stepping ? back : 1)) free.add(lead.removeFirst());
            } else if (stepping) {
                reel.addAll(lead);
                lead.clear();
                reel.add(frame);
                if (cursor == null) cursor = frame;
            } else {
                free.addAll(lead);
                lead.clear();
                chooser.add(frame);
            }
        }
    }

    /** Whether its subtitles are to be drawn again: another track or size, or events that came while it stands still. */
    private boolean stale(CgVideoFrame frame, @Nullable CgMediaAss ass, boolean moving) {
        CgVideoOverlay overlay = frame.overlay();
        if (ass == null || !ass.ready()) return overlay.source() != null;
        return overlay.source() != ass || overlay.canvasWidth() != canvasWidth(frame)
                || overlay.canvasHeight() != canvasHeight(frame) || overlay.lift() != player.subtitleLift()
                || !moving && overlay.revision() != ass.revision();
    }

    private void subtitle(CgVideoFrame frame) {
        CgMediaAss ass = player.ass();
        if (ass == null || !ass.ready()) frame.overlay().clear();
        else ass.draw(frame.time() - (long) (player.subtitleDelay() * 1e6), canvasWidth(frame), canvasHeight(frame), frame.displayWidth(), frame.displayHeight(),
                player.subtitleLift(), frame.overlay());
    }

    /** Subtitles are drawn at the size the picture is shown where that is larger, else the frame's. */
    private int canvasWidth(CgVideoFrame frame) {
        int width = player.shownWidth(), height = player.shownHeight();
        return enlarged(frame, width, height) ? Math.round(width * fit(width, height)) : frame.displayWidth();
    }

    private int canvasHeight(CgVideoFrame frame) {
        int width = player.shownWidth(), height = player.shownHeight();
        return enlarged(frame, width, height) ? Math.round(height * fit(width, height)) : frame.displayHeight();
    }

    private static boolean enlarged(CgVideoFrame frame, int width, int height) {
        return width > 0 && height > 0 && (width > frame.displayWidth() || height > frame.displayHeight());
    }

    /** No larger than 4K, keeping its shape. */
    private static float fit(int width, int height) {
        return Math.min(1, Math.min(3840f / width, 2160f / height));
    }

    private boolean feed() throws IOException {
        CgDemuxer.Packet packet = held;
        if (packet == null) packet = player.takeVideoPacket();
        if (packet == null) {
            if (sentEnd || !player.atEndOfFile()) {
                blocked = true;
                return false;
            }
            sentEnd = decoder.send(null);
            return true;
        }
        blocked = false;
        if (decoder.send(packet)) {
            player.recycle(packet);
            held = null;
        } else {
            held = packet;
        }
        return true;
    }

    /** Once no job runs. */
    void close() {
        if (held != null) held.close();
        held = null;
        synchronized (this) {
            last = null;   // a released player is still asked for its picture
            for (CgVideoFrame frame : frames) frame.discard();
        }
        GROWN.addAndGet(-grown);
        grown = 0;
        if (decoder != null) decoder.close();
        decoder = null;
    }
}
