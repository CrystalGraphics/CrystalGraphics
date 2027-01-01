package com.crystalgraphics.media;

import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.font.CgGenericFamily;
import com.crystalgraphics.api.font.CgSystemFontFace;
import com.crystalgraphics.api.font.CgSystemFonts;
import com.crystalgraphics.media.ass.AssRenderer;
import com.crystalgraphics.media.demux.CgDemuxer;
import com.crystalgraphics.media.video.CgVideoOverlay;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * The shown ASS track, drawn by libass over each frame. Events come from any thread. {@link #start} makes the renderer
 * and reads its fonts, off the thread that draws; until then nothing is drawn. Its own lock only: taken under the
 * player's and the video's.
 */
final class CgMediaAss implements AutoCloseable {

    /** One event of a container's track, times in microseconds. */
    record Event(long start, long duration, byte[] data) {
    }

    private static final Logger LOG = LogManager.getLogger(CgMediaAss.class);
    private static final AtomicLong CONTENTS = new AtomicLong();

    private final byte[] script;
    /** A whole file, rather than a container's header. */
    private final boolean whole;
    private final Supplier<List<CgDemuxer.Font>> fonts;
    private final ConcurrentLinkedQueue<Event> pending = new ConcurrentLinkedQueue<>();
    private final AtomicLong revision = new AtomicLong();
    private final int[] boxes = new int[AssRenderer.BOXES];
    @Nullable
    private AssRenderer renderer;
    private ByteBuffer current = ByteBuffer.allocateDirect(0);
    private long content;
    private boolean done;
    private volatile boolean ready;

    CgMediaAss(byte[] script, boolean whole, Supplier<List<CgDemuxer.Font>> fonts) {
        this.script = script;
        this.whole = whole;
        this.fonts = fonts;
    }

    void add(Event event) {
        pending.add(event);
        revision.incrementAndGet();
    }

    /** Rises with every event, for a paused picture to be drawn again. */
    long revision() {
        return revision.get();
    }

    /** Whether {@link #start} has finished, so that {@link #draw} draws without waiting on it. */
    boolean ready() {
        return ready;
    }

    /**
     * The track at {@code micros}, drawn {@code width} by {@code height} for a video of {@code videoWidth} by
     * {@code videoHeight}, into {@code into}, its bottom lines {@code lift} of the height up.
     */
    synchronized void draw(long micros, int width, int height, int videoWidth, int videoHeight, float lift,
                           CgVideoOverlay into) {
        long at = revision.get();
        if (renderer == null) {
            into.clear();
            return;
        }
        for (Event event; (event = pending.poll()) != null; ) {
            renderer.event(event.data(), event.start() / 1000, event.duration() / 1000);
        }
        renderer.videoSize(videoWidth, videoHeight);
        renderer.linePosition(lift * 100);
        long wrote = renderer.render(micros / 1000, width, height, boxes, current);
        if (wrote < 0) {
            current = ByteBuffer.allocateDirect((int) Math.min(-wrote * 2, width * (long) height * 4));
            wrote = renderer.render(micros / 1000, width, height, boxes, current);
        }
        if (wrote > 0) content = boxes[0] > 0 ? CONTENTS.incrementAndGet() : 0;
        if (content != 0 && into.content() != content) {
            int bytes = 0;
            for (int i = 0; i < boxes[0]; i++) bytes += boxes[3 + 4 * i] * boxes[4 + 4 * i] * 4;
            current.limit(bytes).position(0);
            into.pixels(bytes).put(current).flip();
            current.clear();
        }
        into.set(this, at, width, height, lift, boxes, content);
    }

    /** Makes the renderer and reads its fonts, which takes as long as the system's fonts do. Once. */
    synchronized void start() {
        if (done || renderer != null) return;
        try {
            // The installed sans-serif, as the engine's text falls back: all there is where libass finds no fonts
            CgSystemFontFace face = CgSystemFonts.get().generic(CgGenericFamily.SANS_SERIF, CgFontStyle.REGULAR);
            renderer = new AssRenderer(face == null ? "sans-serif" : face.getFamily());
            if (face != null) {
                try {
                    renderer.addFont(face.getPath().getFileName().toString(), Files.readAllBytes(face.getPath()));
                } catch (IOException e) {
                    LOG.warn("No fallback subtitle font: {}", e.toString());
                }
            }
            for (CgDemuxer.Font font : fonts.get()) renderer.addFont(font.name(), font.data());
            if (!whole) renderer.header(script);
            else if (!renderer.script(script)) LOG.warn("Not an ASS script");
            // libass reads the fonts at its first render: one of a single pixel, so it is not the drawing thread's
            renderer.render(0, 1, 1, boxes, current);
            ready = true;
        } catch (RuntimeException | UnsatisfiedLinkError e) {
            done = true;
            LOG.warn("ASS subtitles will not show: {}", e.toString());
        }
    }

    @Override
    public synchronized void close() {
        done = true;
        if (renderer != null) renderer.close();
        renderer = null;
    }
}
