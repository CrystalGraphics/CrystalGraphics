package com.crystalgraphics.image;

/** One file's clock, which every size of it plays by: it starts the first time a frame is asked for. */
final class CgImagePlayback {

    private double startedAt = Double.NaN;

    /** Milliseconds since it started, at {@code now} seconds; starts it if it has not. */
    synchronized long elapsedMs(double now) {
        // The nudge keeps a time on a frame boundary from rounding down into the frame before
        return (long) ((now - start(now)) * 1000.0 + 1e-3);
    }

    /** When it started, starting it at {@code now} if it has not. */
    private double start(double now) {
        if (Double.isNaN(startedAt)) startedAt = now;
        return startedAt;
    }
}
