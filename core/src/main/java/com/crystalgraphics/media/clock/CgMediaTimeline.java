package com.crystalgraphics.media.clock;

import javax.annotation.Nullable;

/**
 * Where something that plays is: its position, rate, pause, seek and loop, over a {@link CgTimeSource}. An animated
 * picture's clock is one ({@code CgImagePlayback}).
 *
 * <pre>{@code
 * CgMediaTimeline timeline = new CgMediaTimeline(CgTimeSource.FRAME);
 * long ms = timeline.elapsedMs(CgFrameClock.seconds());   // starts it; what to show now
 * timeline.pause();                                       // holds there
 * timeline.seek(1500);                                    // 1.5 s in, still paused
 * timeline.speed(0.5);
 * timeline.play();
 * }</pre>
 *
 * <ul>
 *   <li>It starts the first time {@link #elapsedMs} is asked; until then it stands at 0.</li>
 *   <li>It has no length: {@link #loop} is what was asked, and whoever knows the length wraps the position.</li>
 *   <li>The methods taking {@code now} take it in the source's seconds.</li>
 *   <li>Safe from any thread.</li>
 * </ul>
 */
public class CgMediaTimeline {

    private static volatile int epoch;

    private final CgTimeSource time;
    private double startedAt = Double.NaN;
    private boolean paused;
    private long pausedMs;
    private double speed = 1.0;
    /** Whether it goes round again whatever its file says, or null for as its file says. */
    @Nullable
    private Boolean loop;
    /** Moves with each control that changes where it is: a streamed picture decodes its way there again. */
    private int revision;

    public CgMediaTimeline(CgTimeSource time) {
        this.time = time;
    }

    /**
     * Engine side: moves with every pause, play, restart and seek of any timeline, and whatever else changes a picture
     * that had stopped. What was kept with a picture in it is drawn again when this moves, since nothing else redraws it.
     */
    public static int epoch() {
        return epoch;
    }

    public static synchronized void moved() {
        epoch++;
    }

    /** Holds where it is. */
    public void pause() {
        pause(time.seconds());
    }

    /** Plays on from where it is held. */
    public void play() {
        play(time.seconds());
    }

    /** From the beginning, playing. */
    public void restart() {
        seek(0, time.seconds(), false);
    }

    /** To {@code ms} milliseconds in; playing or paused as it was. */
    public void seek(long ms) {
        seek(ms, time.seconds(), paused());
    }

    /**
     * How fast it plays, from where it is now: 1 as made, 0.5 half as fast. {@link #seek} and {@link #positionMs} stay in
     * the content's own milliseconds.
     *
     * @throws IllegalArgumentException for one that is not above 0; {@link #pause} holds
     */
    public void speed(double times) {
        speed(times, time.seconds());
    }

    public synchronized double speed() {
        return speed;
    }

    public synchronized void speed(double times, double now) {
        if (!(times > 0.0) || Double.isInfinite(times)) throw new IllegalArgumentException("not a speed: " + times);
        long at = paused || Double.isNaN(startedAt) ? 0 : since(now);
        speed = times;
        if (!paused && !Double.isNaN(startedAt)) startAt(at, now);
    }

    public synchronized void loop(boolean on) {
        loop = on;
    }

    /** How many times it plays, 0 forever, where its file says {@code file}. */
    public synchronized int plays(int file) {
        return loop == null ? file : loop ? 0 : 1;
    }

    public synchronized boolean paused() {
        return paused;
    }

    /** Milliseconds in, growing across loops; 0 before it has started. */
    public synchronized long positionMs() {
        if (paused) return pausedMs;
        return Double.isNaN(startedAt) ? 0 : since(time.seconds());
    }

    public synchronized void pause(double now) {
        if (paused) return;
        pausedMs = Double.isNaN(startedAt) ? 0 : since(now);
        paused = true;
        moved();
    }

    public synchronized void play(double now) {
        if (!paused) return;
        paused = false;
        startAt(pausedMs, now);
        moved();
    }

    public synchronized void seek(long ms, double now, boolean hold) {
        paused = hold;
        pausedMs = Math.max(0, ms);
        startAt(pausedMs, now);
        revision++;
        moved();
    }

    public synchronized int revision() {
        return revision;
    }

    /** Milliseconds in at {@code now}; starts it if it has not. What a drawer asks for the frame to show. */
    public synchronized long elapsedMs(double now) {
        if (paused) return pausedMs;
        if (Double.isNaN(startedAt)) startedAt = now;
        return since(now);
    }

    // The nudge keeps a time on a frame boundary from rounding down into the frame before
    private long since(double now) {
        return (long) ((now - startedAt) * 1000.0 * speed + 1e-3);
    }

    private void startAt(long ms, double now) {
        startedAt = now - ms / 1000.0 / speed;
    }
}
