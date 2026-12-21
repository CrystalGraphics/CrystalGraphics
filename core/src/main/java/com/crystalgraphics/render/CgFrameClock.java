package com.crystalgraphics.render;

/**
 * The frame's time and index: one clock, read by every pass that records it — the world, the UI, a shader-graph
 * preview — so their animations agree. Both hold still for the whole of a frame.
 *
 * <pre>{@code
 * constants.time(CgFrameClock.seconds());                 // a pass's cg_Time
 * double age = CgFrameClock.seconds() - startedAt;        // CPU time stays a double: never keep it in a float
 * if (CgFrameClock.frameIndex() - lastUsed > 600) evict(); // frames, for what counts frames rather than seconds
 * }</pre>
 *
 * When the frame reaches the screen, for what starts on screen rather than when it was asked for (a compositor's
 * animation, a measured latency):
 *
 * <pre>{@code
 * double startedAt = CgFrameClock.presentSeconds();      // a play's first visible frame: about one interval on
 * double hz = 1 / CgFrameClock.interval();                // the rate frames are made at
 * }</pre>
 *
 * <p>{@code CgGraphicsLifecycle.tickFrame}, a host's frame end, advances it: the index by one, the seconds to the time
 * since start. A driver with a clock of its own sets the seconds before each frame instead — the harness does, from
 * its fixed delta, so a capture is the same on every run. Once set, the seconds are that driver's alone; the index
 * still advances once a host frame.</p>
 *
 * <ul>
 *   <li>Seconds are a double, as Unreal's {@code UWorld::TimeSeconds}: a float steps 8 ms after a day.</li>
 *   <li>Shader time is a float, narrowed once by {@code CgPassConstants.time}.</li>
 *   <li>The interval is measured from the frames themselves, as no host hands over its vsync: 1/60 s until two frames
 *       have advanced, and one slow frame alone never moves it.</li>
 * </ul>
 *
 * Mirrors Chromium's {@code BeginFrameArgs}: {@link #seconds()} is its {@code frame_time}, {@link #interval()} its
 * {@code interval}, and {@link #presentSeconds()} its {@code frame_time + present_delta} for a frame made on time.
 */
public final class CgFrameClock {

    /** Chromium's {@code BeginFrameArgs::DefaultInterval()}. */
    private static final double DEFAULT_INTERVAL = 1.0 / 60;
    /** How much of each new step the interval takes. */
    private static final double FOLD = 0.125;

    private static final long START = System.nanoTime();
    private static volatile double seconds;
    private static volatile long frameIndex;
    // Two writers disagree mid-frame: a document recording on its own thread reads whichever wrote last.
    private static volatile boolean driven;
    private static volatile double interval = DEFAULT_INTERVAL;
    // The advancing thread's alone
    private static double advancedAt = Double.NaN;
    private static boolean lastStepLong;

    private CgFrameClock() {}

    /** The current frame's time, in seconds. */
    public static double seconds() {
        return seconds;
    }

    /** The current frame's index, from 0: one a host frame, never reset. */
    public static long frameIndex() {
        return frameIndex;
    }

    /** The time between frames, in seconds: the frames' recent steps. */
    public static double interval() {
        return interval;
    }

    /** When the current frame is expected on screen, in seconds on {@link #seconds()}'s clock: one interval after it. */
    public static double presentSeconds() {
        return seconds + interval;
    }

    /** Sets the frame's time: a driver with its own clock, before the frame. From then on only this sets it. */
    public static void set(double seconds) {
        driven = true;
        CgFrameClock.seconds = seconds;
    }

    /** Advances to the next frame: its index, and its time to the time since start unless {@link #set}. */
    public static void advance() {
        frameIndex++;
        if (!driven) seconds = (System.nanoTime() - START) * 1e-9;
        double now = seconds;
        double step = now - advancedAt;
        advancedAt = now;
        if (step > 0) fold(step);
    }

    private static void fold(double step) {
        double current = interval;
        // A lone hitch is not the rate; two long steps running are
        boolean longStep = step > 2 * current;
        if (!longStep || lastStepLong) interval = current + (step - current) * FOLD;
        lastStepLong = longStep;
    }

    /** Back to a clock never advanced or set: for tests. */
    static void reset() {
        driven = false;
        seconds = 0;
        interval = DEFAULT_INTERVAL;
        advancedAt = Double.NaN;
        lastStepLong = false;
    }
}
