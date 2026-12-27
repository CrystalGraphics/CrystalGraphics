package com.crystalgraphics.image;

import com.crystalgraphics.render.CgFrameClock;
import com.crystalgraphics.settings.CgGraphicsSettings;

/**
 * One file's clock, which every handle and size of it plays by. It starts the first time a frame is asked for; take it
 * from {@link CgImage#playback()} to control it.
 *
 * <pre>{@code
 * CgImagePlayback playback = image.playback();
 * playback.pause();                 // holds the frame showing
 * playback.seek(1500);              // 1.5 s in, still paused
 * playback.play();                  // on from there
 * playback.restart();               // from the first frame, playing
 * }</pre>
 *
 * <ul>
 *   <li>The clock is the file's: pausing a shared picture pauses every drawing of it. For one of your own, make it from
 *       its bytes under its own name ({@code CgImages.of(name, bytes)}).</li>
 *   <li>A material's {@code CG_IMAGE_FRAME_AT} has its own time and ignores this.</li>
 *   <li>A seek in a streamed animation decodes from the nearest frame that needs none before it: a few in a WebP, from the
 *       start in a GIF or an APNG. What was showing stays until it arrives.</li>
 *   <li>Safe from any thread.</li>
 * </ul>
 */
public final class CgImagePlayback {

    private static volatile int epoch;

    static {
        // A still frame is never redrawn on its own, so turning the setting on or off says so
        CgGraphicsSettings.ANIMATE_PICTURES.var().onChange(on -> moved());
    }

    private double startedAt = Double.NaN;
    private boolean paused;
    private long pausedMs;
    /** Moves with each control that changes where it is: a streamed picture decodes its way there again. */
    private int revision;

    /** A clock of its own, for a picture that is not a {@link CgImage}: an emoji, say. */
    public CgImagePlayback() {
    }

    /**
     * Engine side: moves with every pause, play, restart, seek and the player's animation setting. What was kept with a
     * picture in it is drawn again when this moves, since a picture that stopped changing is otherwise never redrawn.
     */
    public static int epoch() {
        return epoch;
    }

    static synchronized void moved() {
        epoch++;
    }

    /** Holds the frame showing. */
    public void pause() {
        pause(CgFrameClock.seconds());
    }

    /** Plays on from where it is held. */
    public void play() {
        play(CgFrameClock.seconds());
    }

    /** From the first frame, playing. */
    public void restart() {
        seek(0, CgFrameClock.seconds(), false);
    }

    /** To {@code ms} milliseconds after the first frame; playing or paused as it was. */
    public void seek(long ms) {
        seek(ms, CgFrameClock.seconds(), paused());
    }

    public synchronized boolean paused() {
        return paused;
    }

    /** Milliseconds since its first frame, growing across loops; 0 before it is first drawn. */
    public synchronized long positionMs() {
        if (paused) return pausedMs;
        return Double.isNaN(startedAt) ? 0 : since(CgFrameClock.seconds());
    }

    synchronized void pause(double now) {
        if (paused) return;
        pausedMs = Double.isNaN(startedAt) ? 0 : since(now);
        paused = true;
        moved();
    }

    synchronized void play(double now) {
        if (!paused) return;
        paused = false;
        startedAt = now - pausedMs / 1000.0;
        moved();
    }

    synchronized void seek(long ms, double now, boolean hold) {
        paused = hold;
        pausedMs = Math.max(0, ms);
        startedAt = now - pausedMs / 1000.0;
        revision++;
        moved();
    }

    synchronized int revision() {
        return revision;
    }

    /**
     * Milliseconds since it started, at {@code now} seconds of {@link CgFrameClock}; starts it if it has not. What a
     * drawer asks for the frame to show.
     */
    public synchronized long elapsedMs(double now) {
        if (paused) return pausedMs;
        if (Double.isNaN(startedAt)) startedAt = now;
        return since(now);
    }

    // The nudge keeps a time on a frame boundary from rounding down into the frame before
    private long since(double now) {
        return (long) ((now - startedAt) * 1000.0 + 1e-3);
    }
}
