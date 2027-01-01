package com.crystalgraphics.media.video;

import java.util.List;
import java.util.function.Consumer;

/**
 * Which queued frame to show at each redraw: by cadence where the rates allow, else by how much of the redraw each
 * frame covers, else the nearest. Ported from Chromium's {@code media/filters/video_renderer_algorithm.cc}
 * (BSD-3-Clause). Times are microseconds.
 *
 * <pre>{@code
 * CgVideoFrameChooser chooser = new CgVideoFrameChooser(4, pool::add);   // frames it is done with go back
 * chooser.add(decoded);
 * // each redraw: the picture will be on screen from now to the next one
 * CgVideoFrame show = chooser.choose(now, now + interval, mediaTime, 1.0, true);
 * }</pre>
 *
 * <ul>
 *   <li>Not thread safe.</li>
 *   <li>The frame it chooses stays its own until a later choice or {@link #clear}.</li>
 * </ul>
 */
public final class CgVideoFrameChooser {

    private static final long MIN_DRIFT = 1_000_000 / 60, MAX_DRIFT = 1_000_000 / 8, START_DRIFT = 15_000;

    private static final class Ready {
        CgVideoFrame frame;
        long start, end;
        boolean estimatedEnd;
        long ideal, renders, drops;
    }

    private final Ready[] queue;
    private final long[] coverage;
    private final Consumer<CgVideoFrame> release;
    private final CgVideoCadence cadence = new CgVideoCadence();
    private final Average renderIntervals = new Average(), frameDurations = new Average();
    private int size;

    private long averageDuration, maxDrift = START_DRIFT, interval, declaredInterval, cadenceCounter;
    private long lastMin = Long.MIN_VALUE, lastMax = Long.MIN_VALUE;
    private long mediaTime, wallNow;
    private double rate = 1;
    private boolean moving, wasMoving, chosen, first = true, averaged;
    private long dropped;
    private int underflows;
    private boolean fed;

    public CgVideoFrameChooser(int capacity, Consumer<CgVideoFrame> release) {
        queue = new Ready[capacity];
        for (int i = 0; i < capacity; i++) queue[i] = new Ready();
        coverage = new long[capacity];
        this.release = release;
    }

    public int size() {
        return size;
    }

    /** How often playing has run down to one passed frame after having three or more: the decode did not keep up. */
    public int underflows() {
        return underflows;
    }

    /** Frames never shown since it was made, not counting those the cadence skips. */
    public long dropped() {
        return dropped;
    }

    /** False where it is full; a frame too early or too close to another goes straight back. */
    public boolean add(CgVideoFrame frame) {
        if (size == queue.length) return false;
        long time = frame.time();
        int at = size;
        while (at > 0 && queue[at - 1].frame.time() >= time) at--;
        if (at == 0 && chosen && size > 0
                || at < size && queue[at].frame.time() - time < 1000
                || at > 0 && time - queue[at - 1].frame.time() < 1000) {
            dropped++;
            release.accept(frame);
            return true;
        }
        Ready ready = queue[size];
        System.arraycopy(queue, at, queue, at + 1, size - at);
        queue[at] = ready;
        size++;
        ready.frame = frame;
        ready.estimatedEnd = true;
        ready.ideal = ready.renders = ready.drops = 0;
        ready.start = wall(time);
        long duration = frameDurations.count > 0 ? averageDuration : (long) (frame.duration() / rate);
        ready.end = duration > 0 ? ready.start + duration : Long.MIN_VALUE;
        if (cadence.has()) assignCadence();
        return true;
    }

    /** Gives every frame back and starts again. */
    public void clear() {
        for (int i = 0; i < size; i++) {
            release.accept(queue[i].frame);
            queue[i].frame = null;
        }
        size = 0;
        cadence.reset();
        averageDuration = interval = declaredInterval = cadenceCounter = 0;
        lastMin = lastMax = Long.MIN_VALUE;
        renderIntervals.reset();
        frameDurations.reset();
        maxDrift = START_DRIFT;
        chosen = averaged = wasMoving = fed = false;
        first = true;
    }

    /** Moves the queued frames to {@code into}, oldest first, and starts again: they are the caller's, not given back. */
    public void drainTo(List<CgVideoFrame> into) {
        for (int i = 0; i < size; i++) {
            into.add(queue[i].frame);
            queue[i].frame = null;
        }
        size = 0;
        clear();
    }

    /**
     * The frame to show from {@code deadlineMin} to {@code deadlineMax}, or null where none is queued.
     *
     * @param mediaTime where the media is at {@code deadlineMin}
     * @param rate      media time over wall time
     * @param moving    false while paused or waiting
     */
    public CgVideoFrame choose(long deadlineMin, long deadlineMax, long mediaTime, double rate, boolean moving) {
        this.wallNow = deadlineMin;
        this.mediaTime = mediaTime;
        this.rate = rate;
        this.moving = moving;
        if (size >= 3) fed = true;
        else if (fed && moving && size == 1 && queue[0].frame.time() + queue[0].frame.duration() < mediaTime) {
            fed = false;
            underflows++;
        }
        if (size == 0) return null;
        chosen = true;
        interval = deadlineMax - deadlineMin;
        accountForMissed(deadlineMin);
        deadlineMax = deadlineMin + interval;
        updateStatistics();

        // Standing still, a passed frame goes back: a full queue of them would stop a decode that is behind the clock
        if (!moving) {
            int passed = 0;
            while (passed + 1 < size && queue[passed + 1].frame.time() <= mediaTime) passed++;
            if (passed > 0) remove(passed);
        }

        if (!wasMoving || averageDuration <= 0 || interval == 0) {
            queue[0].renders++;
            if (!wasMoving) {
                first = true;
                lastMin = Long.MIN_VALUE;
                declaredInterval = 0;
                renderIntervals.reset();
                averaged = false;
            }
            return queue[0].frame;
        }
        lastMin = deadlineMin;
        lastMax = deadlineMax;

        int byCadence = byCadence();
        int pick = byCadence;
        long drift = pick >= 0 ? drift(deadlineMin, pick) : Long.MAX_VALUE;
        if (pick < 0 || drift > maxDrift) {
            int best = -1, second = -1;
            long bestCover = 0;
            for (int i = 0; i < size; i++) {
                coverage[i] = 0;
                Ready frame = queue[i];
                if (frame.start > deadlineMax) continue;
                long end = Math.min(deadlineMax, frame.end);
                if (end < deadlineMin) continue;
                coverage[i] = end - Math.max(deadlineMin, frame.start);
                if (coverage[i] > bestCover) {
                    best = i;
                    bestCover = coverage[i];
                }
            }
            long secondCover = 0;
            for (int i = 0; i < size; i++) {
                if (i != best && coverage[i] > secondCover) {
                    second = i;
                    secondCover = coverage[i];
                }
            }
            // Within half a millisecond the earlier frame wins, or 24 in 60 jitters
            if (second >= 0 && best > second && bestCover - secondCover <= 500) {
                int swap = best;
                best = second;
                second = swap;
            }
            // Here for drift: the second best where it drifts less
            pick = pick == best && second >= 0 && drift(deadlineMin, second) <= drift ? second : best;
            if (pick >= 0) drift = drift(deadlineMin, pick);
        }
        if (pick < 0 || drift > maxDrift) {
            long nearest = Long.MAX_VALUE;
            for (int i = 0; i < size; i++) {
                long d = drift(deadlineMin, i);
                if (d <= nearest) {
                    nearest = d;
                    pick = i;
                }
            }
        }

        boolean ignoredCadence = byCadence >= 0 && pick != byCadence;
        if (pick > 0) {
            for (int i = 0; i < pick; i++) {
                Ready frame = queue[i];
                if (frame.renders != frame.drops || cadence.has() && frame.ideal == 0) continue;
                dropped++;
            }
            remove(pick);
            first = false;
        }
        queue[0].renders++;
        if (ignoredCadence) {
            cadenceCounter = 0;
            assignCadence();
        }
        return queue[0].frame;
    }

    private void remove(int count) {
        cadenceCounter += count;
        for (int n = 0; n < count; n++) {
            Ready gone = queue[0];
            release.accept(gone.frame);
            gone.frame = null;
            System.arraycopy(queue, 1, queue, 0, size - 1);
            queue[--size] = gone;
        }
    }

    private long wall(long media) {
        return wallNow + (long) ((media - mediaTime) / rate);
    }

    private void accountForMissed(long deadlineMin) {
        if (lastMax == Long.MIN_VALUE || !wasMoving || interval == 0) {
            if (interval != 0) declaredInterval = interval;
            return;
        }
        boolean declaredChanged = Math.abs(interval - declaredInterval) > 100;
        if (declaredChanged) {
            declaredInterval = interval;
            renderIntervals.reset();
            averaged = false;
        }
        long current = averaged ? renderIntervals.mean() : interval;
        long missed = deadlineMin > lastMax && current > 0 ? (deadlineMin - lastMax) / current : 0;
        if (!declaredChanged && missed == 0 && lastMin != Long.MIN_VALUE && deadlineMin > lastMin) {
            renderIntervals.add(deadlineMin - lastMin);
        }
        // Redraws that keep a different pace from the one declared are believed
        if (renderIntervals.count >= 4) {
            long mean = renderIntervals.mean();
            long threshold = Math.max((long) (renderIntervals.deviation() * 0.6), 100);
            long difference = Math.abs(mean - interval);
            if (difference > threshold) averaged = true;
            else if (difference < threshold / 2) averaged = false;
            if (averaged) interval = mean;
        }
        if (missed == 0 || queue[0].renders == 0) return;
        if (queue[0].renders == queue[0].drops) queue[0].drops += missed;
        queue[0].renders += missed;
    }

    private void updateStatistics() {
        wasMoving = moving;
        for (int i = 0; i < size - 1; i++) {
            Ready frame = queue[i];
            boolean sample = frame.estimatedEnd;
            frame.start = wall(frame.frame.time());
            frame.end = wall(queue[i + 1].frame.time());
            frame.estimatedEnd = false;
            if (sample) frameDurations.add(frame.end - frame.start);
        }
        long deviation = 0;
        if (frameDurations.count > 0) {
            averageDuration = frameDurations.mean();
            deviation = frameDurations.deviation();
        }
        Ready last = queue[size - 1];
        last.start = wall(last.frame.time());
        if (last.frame.duration() > 0) {
            last.end = wall(last.frame.time() + last.frame.duration());
            if (frameDurations.count == 0) {
                averageDuration = last.end - last.start;
                if (averageDuration == 0) return;
            }
        } else {
            if (frameDurations.count == 0) return;
            last.end = last.start + averageDuration;
        }
        maxDrift = Math.max(MIN_DRIFT, Math.min(MAX_DRIFT, averageDuration / 2));
        if (interval == 0) return;
        if (cadence.update(interval, averageDuration, deviation, maxDrift)) {
            cadenceCounter = 0;
            assignCadence();
        }
    }

    private void assignCadence() {
        for (int i = 0; i < size; i++) queue[i].ideal = cadence.has() ? cadence.forFrame(cadenceCounter + i) : 0;
    }

    private int byCadence() {
        if (!cadence.has()) return -1;
        if (queue[0].renders < queue[0].ideal) return 0;
        for (int i = 1; i < size; i++) if (queue[i].ideal > 0) return i;
        return -1;
    }

    private long drift(long deadlineMin, int index) {
        Ready frame = queue[index];
        if (frame.end < deadlineMin) return deadlineMin - frame.end;
        return frame.start > deadlineMin ? frame.start - deadlineMin : 0;
    }

    /** A moving average of the last 32. */
    private static final class Average {
        private final long[] samples = new long[32];
        private long total;
        private int count, at;

        void add(long sample) {
            if (count == samples.length) total -= samples[at];
            else count++;
            samples[at] = sample;
            total += sample;
            at = (at + 1) % samples.length;
        }

        long mean() {
            return count == 0 ? 0 : total / count;
        }

        long deviation() {
            if (count == 0) return 0;
            double mean = total / (double) count, sum = 0;
            for (int i = 0; i < count; i++) sum += (samples[i] - mean) * (samples[i] - mean);
            return (long) Math.sqrt(sum / count);
        }

        void reset() {
            total = 0;
            count = at = 0;
        }
    }
}
