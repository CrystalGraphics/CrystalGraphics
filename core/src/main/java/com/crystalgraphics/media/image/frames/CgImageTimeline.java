package com.crystalgraphics.media.image.frames;

/**
 * When each frame of an animation shows: frame starts in milliseconds, looping as the file says. A finite animation
 * holds its last frame once played out. {@code CG_IMAGE_FRAME_AT} in a shader reads the same table.
 *
 * <pre>{@code
 * CgImageTimeline timeline = CgImageTimeline.of(image.frames());
 * int frame = timeline.frameAt(elapsedMs);
 * boolean over = timeline.endedAt(elapsedMs);   // never true for one that loops forever
 * }</pre>
 */
public final class CgImageTimeline {

    private final int[] starts;
    private final long totalMs;
    private final int plays;
    /** Every frame's duration where they are all equal, else 0. */
    private final int eachMs;

    private CgImageTimeline(int[] durationsMs, int plays) {
        this.starts = new int[durationsMs.length];
        long at = 0;
        int each = durationsMs[0];
        for (int i = 0; i < durationsMs.length; i++) {
            starts[i] = (int) Math.min(at, Integer.MAX_VALUE);
            at += Math.max(1, durationsMs[i]);
            if (durationsMs[i] != each) each = 0;
        }
        this.totalMs = Math.min(at, Integer.MAX_VALUE);
        this.plays = Math.max(0, plays);
        this.eachMs = Math.max(0, each);
    }

    private CgImageTimeline(CgImageTimeline of, int plays) {
        this.starts = of.starts;
        this.totalMs = of.totalMs;
        this.eachMs = of.eachMs;
        this.plays = plays;
    }

    public static CgImageTimeline of(CgImageFrames frames) {
        int[] durations = new int[frames.count()];
        for (int i = 0; i < durations.length; i++) durations[i] = frames.durationMs(i);
        return new CgImageTimeline(durations, frames.loopCount());
    }

    /** A timeline of frames lasting {@code durationsMs}, played {@code plays} times (0 forever). */
    public static CgImageTimeline of(int[] durationsMs, int plays) {
        if (durationsMs.length == 0) throw new IllegalArgumentException("no frames");
        return new CgImageTimeline(durationsMs, plays);
    }

    /** The same frames, played {@code plays} times (0 forever). */
    public CgImageTimeline played(int plays) {
        return plays == this.plays ? this : new CgImageTimeline(this, plays);
    }

    public int count() {
        return starts.length;
    }

    /** One play, in milliseconds. */
    public long totalMs() {
        return totalMs;
    }

    /** How many times it plays; 0 forever. */
    public int plays() {
        return plays;
    }

    /** Every frame's duration where all are equal, else 0. */
    public int eachMs() {
        return eachMs;
    }

    /** When frame {@code i} starts within one play. */
    public int startMs(int i) {
        return starts[i];
    }

    /** The frame showing {@code ms} after it started; negative times show the first. */
    public int frameAt(long ms) {
        if (starts.length == 1 || ms <= 0) return 0;
        if (endedAt(ms)) return starts.length - 1;
        int t = (int) (ms % totalMs);
        if (eachMs > 0) return Math.min(t / eachMs, starts.length - 1);
        int lo = 0, hi = starts.length - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (starts[mid] <= t) lo = mid;
            else hi = mid - 1;
        }
        return lo;
    }

    /** Whether it has played out and only its last frame shows from {@code ms} on. */
    public boolean endedAt(long ms) {
        return plays > 0 && ms >= totalMs * plays - (totalMs - starts[starts.length - 1]);
    }
}
