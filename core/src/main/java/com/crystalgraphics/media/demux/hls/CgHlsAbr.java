package com.crystalgraphics.media.demux.hls;

import java.util.List;

/**
 * Which variant of a stream to fetch next, from how fast segments have arrived. The variants are ordered by bandwidth,
 * the lowest first.
 *
 * <pre>{@code
 * CgHlsAbr abr = new CgHlsAbr(ladder, true);
 * abr.sample(segmentBytes, fetchNanos);   // after each segment
 * int level = abr.choose();               // before the next
 * }</pre>
 *
 * <p>The estimator and factors are hls.js's ({@code utils/ewma.ts}, {@code utils/ewma-bandwidth-estimator.ts},
 * {@code controller/abr-controller.ts}; Apache 2.0, (c) 2017 Dailymotion): the lower of two moving averages, a step up
 * only into 0.7 of it, a step down past 0.95, and a fetch given up where it will not arrive in time.</p>
 */
final class CgHlsAbr {

    private static final double DEFAULT_ESTIMATE = 500_000, DOWN = 0.95, UP = 0.7;

    /** A weighted average in which half the weight is in the last {@code halfLife} seconds of samples. */
    private static final class Average {
        private final double alpha;
        private double estimate, weight;

        private Average(double halfLife) {
            alpha = Math.exp(Math.log(0.5) / halfLife);
        }

        private void sample(double seconds, double value) {
            double kept = Math.pow(alpha, seconds);
            estimate = value * (1 - kept) + kept * estimate;
            weight += seconds;
        }

        private double get() {
            return estimate / (1 - Math.pow(alpha, weight));
        }
    }

    private final List<CgHlsPlaylist.Variant> ladder;
    private final boolean adaptive;
    private Average fast = new Average(3), slow = new Average(9);
    private double assumed;
    private volatile int level, fixed = -1;

    /** @param adaptive whether to move with the connection; else the highest is kept until {@link #fix} */
    CgHlsAbr(List<CgHlsPlaylist.Variant> ladder, boolean adaptive) {
        this(ladder, adaptive, DEFAULT_ESTIMATE);
    }

    /** @param start the bits a second to open at, before anything is measured */
    CgHlsAbr(List<CgHlsPlaylist.Variant> ladder, boolean adaptive, double start) {
        this.ladder = ladder;
        this.adaptive = adaptive;
        assumed = start;
        level = adaptive ? fitting(start * DOWN) : ladder.size() - 1;
    }

    List<CgHlsPlaylist.Variant> ladder() {
        return ladder;
    }

    /** The variant wanted now. */
    int level() {
        return level;
    }

    /** The variant a person asked for, or -1 to follow the connection. */
    int fixed() {
        return fixed;
    }

    void fix(int to) {
        fixed = to < 0 ? -1 : Math.min(to, ladder.size() - 1);
        if (fixed >= 0) level = fixed;
        else if (!adaptive) level = ladder.size() - 1;
    }

    /** Whether {@link #estimate} rests on anything that has arrived. */
    boolean measured() {
        return fast.weight >= 0.001;
    }

    /** Bits a second. */
    synchronized double estimate() {
        return fast.weight < 0.001 ? assumed : Math.min(fast.get(), slow.get());
    }

    synchronized void sample(long bytes, long nanos) {
        if (bytes <= 0) return;
        double seconds = Math.max(nanos / 1e9, Math.min(0.05, bytes / 1e8));
        double bits = 8 * bytes / seconds;
        fast.sample(seconds, bits);
        slow.sample(seconds, bits);
    }

    /**
     * Goes down to the best variant whose segment arrives in about a second, as after a seek, with nothing left to play.
     * A variant somebody asked for is kept.
     *
     * @param seconds a segment's length
     */
    void hurry(double seconds) {
        if (fixed >= 0 || !adaptive || seconds <= 0) return;
        level = Math.min(level, fitting(estimate() / seconds));
    }

    /** Takes up the estimate: the highest variant that fits, with less to spare to stay than to climb. */
    int choose() {
        if (fixed >= 0) return level = fixed;
        if (!adaptive) return level;
        double estimate = estimate();
        int best = fitting(estimate * UP);
        if (best <= level) {
            int kept = fitting(estimate * DOWN);
            best = Math.min(level, kept);
        }
        return level = best;
    }

    /**
     * Whether the segment arriving should be given up for a lower variant's: asked as it arrives.
     *
     * @param total    the segment's bytes, or -1 where nobody says
     * @param seconds  the segment's length
     * @param buffered seconds of playing left before this segment is needed
     */
    boolean abandon(long got, long total, long nanos, double seconds, double buffered) {
        double taken = nanos / 1e9;
        if (fixed >= 0 || !adaptive || level == 0 || got <= 0 || total <= got || taken < seconds / 2) return false;
        double bytesPerSecond = got / taken;
        double left = buffered - taken;
        if ((total - got) / bytesPerSecond <= Math.max(0, left)) return false;
        int lower = level - 1;
        while (lower > 0 && ladder.get(lower).bandwidth() * seconds / 8 / bytesPerSecond > left) lower--;
        // Only where the lower one is sooner than finishing this
        if (ladder.get(lower).bandwidth() * seconds / 8 >= total - got) return false;
        // Start over at what the lower one needs: the fast samples from before would send it straight back up
        fast = new Average(3);
        slow = new Average(9);
        assumed = ladder.get(lower).bandwidth();
        level = lower;
        return true;
    }

    private int fitting(double bits) {
        int best = 0;
        for (int i = 1; i < ladder.size(); i++) {
            if (ladder.get(i).bandwidth() <= bits) best = i;
        }
        return best;
    }
}
