package com.crystalgraphics.api.canvas;

/**
 * A frame an animated picture is held on while it draws: the way CSS's {@code image-animation: paused} and
 * {@code stopped} pin one element's pictures without touching the file's clock, which every other drawing of the
 * file plays by.
 *
 * <pre>{@code
 * CgFrameHold stopped = CgFrameHold.first();     // the first frame, always
 * CgFrameHold paused = CgFrameHold.current();    // the frame showing when it first draws, kept after
 *
 * canvas.hold(paused);
 * canvas.image(brush, x, y, w, h);                   // an animation draws its held frame, and counts as still
 * canvas.hold(null);                                 // the rest of the frame plays as before
 * }</pre>
 *
 * <ul>
 *   <li>A held picture is not live and is not redrawn when playback changes: what is kept with it stays kept.</li>
 *   <li>One hold carries one frame number, applied to each animated picture drawn under it, clamped to that picture's
 *       last frame: right for the one picture an element usually has.</li>
 *   <li>A picture too large to keep whole streams, with one layer always the frame now: it plays on under a hold.</li>
 *   <li>A still picture is not affected.</li>
 * </ul>
 */
public final class CgFrameHold {

    private int frame;

    private CgFrameHold(int frame) {
        this.frame = frame;
    }

    /** Holds on the first frame. */
    public static CgFrameHold first() {
        return new CgFrameHold(0);
    }

    /** Holds on the frame showing when it first draws one. */
    public static CgFrameHold current() {
        return new CgFrameHold(-1);
    }

    /** The frame held, or -1 until a {@link #current} hold has drawn. */
    public int frame() {
        return frame;
    }

    /** The layer to draw: the held frame, taken from {@code showing} the first time a {@link #current} hold is asked. */
    int layerFor(int showing, int last) {
        if (frame < 0) frame = showing;
        return Math.min(frame, last);
    }
}
