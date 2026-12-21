package com.crystalgraphics.easing;

/**
 * How fast a pointer, or anything sampled as it moves, was going: from its last positions, the speed a drag lets go
 * with, which a fling or a spring then carries on.
 *
 * <pre>{@code
 * CgVelocityTracker tracker = new CgVelocityTracker();      // one per drag; reused with reset()
 * tracker.add(nowMillis, x, y);                            // at the press and every move
 * // released:
 * tracker.estimate(nowMillis);
 * double vy = tracker.velocityY();                          // px/s; 0 if the pointer had stopped
 * drawer.flingTo(open, vy);
 * }</pre>
 *
 * <ul>
 *   <li>Times are milliseconds on any one clock, the same for {@link #add} and {@link #estimate}.</li>
 *   <li>A pointer still for more than 40 ms before {@link #estimate} has stopped: its velocity is 0.</li>
 *   <li>Fewer than three samples in the last 100 ms give 0, not a guess.</li>
 *   <li>One thread at a time; nothing here allocates once made.</li>
 * </ul>
 *
 * Flutter's {@code VelocityTracker} and {@code LeastSquaresSolver} (BSD-3-Clause, {@code THIRD-PARTY.md}): the last
 * 20 samples within 100 ms, with no gap over 40 ms, fitted by a quadratic in time whose linear term is the velocity.
 */
public final class CgVelocityTracker {

    private static final int HISTORY = 20, MIN_SAMPLES = 3, DEGREE = 2;
    private static final double HORIZON_MS = 100, STOPPED_MS = 40;
    /** Flutter's {@code precisionErrorTolerance}. */
    private static final double TOLERANCE = 1e-10;

    private final double[] sampleTimes = new double[HISTORY], sampleX = new double[HISTORY], sampleY = new double[HISTORY];
    private int newest = -1, held;

    // The fit's inputs and workspace, kept so estimating allocates nothing
    private final double[] ages = new double[HISTORY], fitX = new double[HISTORY], fitY = new double[HISTORY];
    private final double[][] a = new double[DEGREE + 1][HISTORY], q = new double[DEGREE + 1][HISTORY];
    private final double[][] r = new double[DEGREE + 1][DEGREE + 1];
    private final double[] coefficients = new double[DEGREE + 1];

    private double velocityX, velocityY, confidence;

    /** Records where it was at {@code timeMillis}. */
    public void add(double timeMillis, double x, double y) {
        newest = (newest + 1) % HISTORY;
        sampleTimes[newest] = timeMillis;
        sampleX[newest] = x;
        sampleY[newest] = y;
        if (held < HISTORY) held++;
    }

    /** Forgets every sample, for the next drag. */
    public void reset() {
        newest = -1;
        held = 0;
        velocityX = velocityY = 0;
        confidence = 0;
    }

    /**
     * Works out the velocity as of {@code nowMillis}, read after with {@link #velocityX()}, {@link #velocityY()} and
     * {@link #confidence()}. Whether there was any sample to work from.
     */
    public boolean estimate(double nowMillis) {
        velocityX = velocityY = 0;
        confidence = 1;
        if (held == 0) return false;
        double newestTime = sampleTimes[newest];
        if (nowMillis - newestTime > STOPPED_MS) return true;

        int count = 0, index = newest;
        double previousTime = newestTime;
        while (count < held) {
            double time = sampleTimes[index];
            double age = newestTime - time, gap = Math.abs(time - previousTime);
            previousTime = time;
            if (age > HORIZON_MS || gap > STOPPED_MS) break;
            ages[count] = -age;
            fitX[count] = sampleX[index];
            fitY[count] = sampleY[index];
            count++;
            index = (index == 0 ? HISTORY : index) - 1;
        }
        if (count < MIN_SAMPLES) return true;
        double fitConfidence = fit(fitX, count);
        if (Double.isNaN(fitConfidence)) return true;
        double vx = coefficients[1];
        double yConfidence = fit(fitY, count);
        if (Double.isNaN(yConfidence)) return true;
        velocityX = vx * 1000;           // px/ms to px/s
        velocityY = coefficients[1] * 1000;
        confidence = fitConfidence * yConfidence;
        return true;
    }

    /** Pixels a second across, from the last {@link #estimate}. */
    public double velocityX() {
        return velocityX;
    }

    /** Pixels a second down, from the last {@link #estimate}. */
    public double velocityY() {
        return velocityY;
    }

    /** How well the fit matched the samples, 0 to 1 (r²): low for a jittery path. */
    public double confidence() {
        return confidence;
    }

    /**
     * Fits {@code values} against {@link #ages} by least squares, unit weights, into {@link #coefficients}: the
     * confidence, or NaN where the samples are too alike to fit. Gram-Schmidt QR, then back substitution.
     */
    private double fit(double[] values, int m) {
        final int n = DEGREE + 1;
        if (DEGREE > m) return Double.NaN;
        for (int h = 0; h < m; h++) {
            a[0][h] = 1;
            for (int i = 1; i < n; i++) a[i][h] = a[i - 1][h] * ages[h];
        }
        for (int j = 0; j < n; j++) {
            for (int h = 0; h < m; h++) q[j][h] = a[j][h];
            for (int i = 0; i < j; i++) {
                double dot = dot(q[j], q[i], m);
                for (int h = 0; h < m; h++) q[j][h] -= dot * q[i][h];
            }
            double norm = Math.sqrt(dot(q[j], q[j], m));
            if (norm < TOLERANCE) return Double.NaN;
            double inverse = 1 / norm;
            for (int h = 0; h < m; h++) q[j][h] *= inverse;
            for (int i = 0; i < n; i++) r[j][i] = i < j ? 0 : dot(q[j], a[i], m);
        }
        for (int i = n - 1; i >= 0; i--) {
            double c = dot(q[i], values, m);
            for (int j = n - 1; j > i; j--) c -= r[i][j] * coefficients[j];
            coefficients[i] = c / r[i][i];
        }
        double mean = 0;
        for (int h = 0; h < m; h++) mean += values[h];
        mean /= m;
        double squaredError = 0, squaredTotal = 0;
        for (int h = 0; h < m; h++) {
            double term = 1, err = values[h] - coefficients[0];
            for (int i = 1; i < n; i++) {
                term *= ages[h];
                err -= term * coefficients[i];
            }
            squaredError += err * err;
            double v = values[h] - mean;
            squaredTotal += v * v;
        }
        return squaredTotal <= TOLERANCE ? 1 : 1 - squaredError / squaredTotal;
    }

    private static double dot(double[] u, double[] v, int m) {
        double sum = 0;
        for (int h = 0; h < m; h++) sum += u[h] * v[h];
        return sum;
    }
}
