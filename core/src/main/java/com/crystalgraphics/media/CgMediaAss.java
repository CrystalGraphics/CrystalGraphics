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

/**
 * The shown ASS track, drawn by libass over each frame. Events come from any thread; the renderer is made by the first
 * {@link #draw}, on the decode job as a rule. Its own lock only: taken under the player's and the video's.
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
    private final List<CgDemuxer.Font> fonts;
    private final ConcurrentLinkedQueue<Event> pending = new ConcurrentLinkedQueue<>();
    private final AtomicLong revision = new AtomicLong();
    private final int[] box = new int[4];
    @Nullable
    private AssRenderer renderer;
    private ByteBuffer current = ByteBuffer.allocateDirect(0);
    private long content;
    private boolean done;

    CgMediaAss(byte[] script, boolean whole, List<CgDemuxer.Font> fonts) {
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

    /** The track at {@code micros}, into {@code into}. */
    synchronized void draw(long micros, int width, int height, CgVideoOverlay into) {
        long at = revision.get();
        if (!done && renderer == null) start();
        if (renderer == null) {
            into.clear();
            return;
        }
        for (Event event; (event = pending.poll()) != null; ) {
            renderer.event(event.data(), event.start() / 1000, event.duration() / 1000);
        }
        long wrote = renderer.render(micros / 1000, width, height, box, current);
        if (wrote < 0) {
            current = ByteBuffer.allocateDirect((int) Math.min(-wrote * 2, width * (long) height * 4));
            wrote = renderer.render(micros / 1000, width, height, box, current);
        }
        if (wrote > 0) content = box[2] > 0 ? CONTENTS.incrementAndGet() : 0;
        if (content != 0 && into.content() != content) {
            int bytes = box[2] * box[3] * 4;
            current.limit(bytes).position(0);
            into.pixels(bytes).put(current).flip();
            current.clear();
        }
        into.set(this, at, box[0], box[1], box[2], box[3], content);
    }

    private void start() {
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
            for (CgDemuxer.Font font : fonts) renderer.addFont(font.name(), font.data());
            if (!whole) renderer.header(script);
            else if (!renderer.script(script)) LOG.warn("Not an ASS script");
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
