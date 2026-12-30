package com.crystalgraphics.media.video;

/**
 * How many redraws each video frame should get, as a repeating pattern: 24 fps at 60 Hz is 3:2. Ported from
 * Chromium's {@code media/filters/video_cadence_estimator.cc} (BSD-3-Clause). Times are microseconds.
 */
final class CgVideoCadence {

    private static final long HYSTERESIS = 100_000, MINIMUM_TIME_UNTIL_DRIFT = 8_000_000;
    private static final double VARIABLE_FPS = 0.55, CONSTANT_FPS = 0.45;
    private static final int LONGEST = 5;

    private final int[] cadence = new int[LONGEST], pending = new int[LONGEST], found = new int[LONGEST];
    private int length, pendingLength, foundLength;
    private boolean variable;
    private long held, lastInterval;

    void reset() {
        length = pendingLength = 0;
        held = 0;
    }

    boolean has() {
        return length > 0;
    }

    int forFrame(long number) {
        return cadence[(int) (number % length)];
    }

    /** True where the pattern changed. */
    boolean update(long interval, long frameDuration, long deviation, long maxDrift) {
        boolean intervalChanged = lastInterval > 0 && Math.abs(lastInterval - interval) > lastInterval / 10;
        lastInterval = interval;

        if (deviation > VARIABLE_FPS * interval) variable = true;
        else if (deviation < CONSTANT_FPS * interval) variable = false;

        // Low or variable frame rates switch patterns too often to look smooth
        if (variable || frameDuration > 100_000) {
            held = 0;
            if (length == 0) return false;
            length = 0;
            return true;
        }

        calculate(interval, frameDuration, maxDrift);
        boolean same = equal(found, foundLength, cadence, length);
        if (intervalChanged && !same) {
            take();
            return true;
        }
        if (same) {
            held = 0;
            return false;
        }

        // A change must last a while, or it oscillates
        boolean keepPending = true;
        if (equal(found, foundLength, pending, pendingLength) || HYSTERESIS <= interval) {
            if (++held * interval >= HYSTERESIS) {
                take();
                return true;
            }
            keepPending = false;
        }
        if (keepPending) {
            System.arraycopy(found, 0, pending, 0, foundLength);
            pendingLength = foundLength;
            held = 1;
        }
        return false;
    }

    private void take() {
        System.arraycopy(found, 0, cadence, 0, foundLength);
        length = foundLength;
    }

    private static boolean equal(int[] a, int aLength, int[] b, int bLength) {
        if (aLength != bLength) return false;
        for (int i = 0; i < aLength; i++) if (a[i] != b[i]) return false;
        return true;
    }

    private void calculate(long interval, long frameDuration, long maxDrift) {
        double perfect = frameDuration / (double) interval;
        if (maxDrift >= MINIMUM_TIME_UNTIL_DRIFT) {
            simple(perfect);
            return;
        }
        double driftRatio = maxDrift / (double) MINIMUM_TIME_UNTIL_DRIFT;
        double least = perfect / (1 + driftRatio), most = perfect / (1 - driftRatio);
        double bestError = 0;
        int bestN = 0, bestK = 0;
        for (int n = 1; n <= LONGEST; n++) {
            if (Math.floor(least * n) >= Math.floor(most * n)) continue;
            int k = (int) Math.round(perfect * n);
            double error = Math.abs(1 - perfect * n / k);
            // A longer pattern only where it is clearly better
            if (bestN == 0 || error < bestError * 0.99) {
                bestError = error;
                bestK = k;
                bestN = n;
            }
        }
        if (bestN == 0) {
            if (simple(perfect) < MINIMUM_TIME_UNTIL_DRIFT / (double) Math.max(1, maxDrift)) foundLength = 0;
            return;
        }
        construct(bestK, bestN);
    }

    /** One entry; answers how many drifts of the allowed size pass before the drift exceeds it. */
    private double simple(double perfect) {
        int value = Math.max(1, (int) Math.round(perfect));
        construct(value, 1);
        return 1 / Math.abs(1 - perfect / value);
    }

    /** {@code n} entries adding up to {@code k}, as evenly spread as they can be. */
    private void construct(int k, int n) {
        int quotient = k / n;
        long target = 0, actual = 0;
        for (int i = 0; i < n; i++) {
            target += k;
            boolean more = i == 0 && k < n || (target - actual) * 2 >= (long) n * (quotient * 2 + 1);
            found[i] = more ? quotient + 1 : quotient;
            actual += (long) found[i] * n;
        }
        foundLength = n;
    }
}
