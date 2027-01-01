package com.crystalgraphics.media.audio.effect;

import java.util.Arrays;

/**
 * Ten bands an octave apart, 31 Hz to 16 kHz, each raised or lowered: peaking filters of the Audio EQ Cookbook
 * (Robert Bristow-Johnson). A flat band costs nothing.
 *
 * <pre>{@code
 * CgEqualiser eq = new CgEqualiser();
 * eq.gain(0, 6f).gain(9, -3f);                   // more bass, less hiss
 * device.submix("media").effect(eq);
 * }</pre>
 *
 * <ul>
 *   <li>{@link #gain} from any thread; it is heard from the next buffer.</li>
 *   <li>Boost can pass full scale: put a {@link CgLimiter} after it.</li>
 * </ul>
 */
public final class CgEqualiser implements CgSubmixEffect {

    /** Each band's centre in Hz. */
    public static final float[] BANDS = {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
    private static final double Q = 1.41;
    private static final int MOST_CHANNELS = 8;

    private final float[] gains = new float[BANDS.length];
    private volatile float[] wanted = new float[BANDS.length];
    /* b0, b1, b2, a1, a2 a band, and two samples of memory a band a channel */
    private final double[] coefficients = new double[BANDS.length * 5];
    private final double[] state = new double[BANDS.length * MOST_CHANNELS * 2];
    private int rate;

    /** Band {@code band} of {@link #BANDS} by {@code db}, from -24 to 24. */
    public synchronized CgEqualiser gain(int band, float db) {
        float[] next = wanted.clone();
        next[band] = Math.max(-24, Math.min(24, db));
        wanted = next;
        return this;
    }

    public float gain(int band) {
        return wanted[band];
    }

    @Override
    public void process(float[] buffer, int frames, int channels, int sampleRate) {
        float[] now = wanted;
        for (int band = 0; band < BANDS.length; band++) {
            if (now[band] != gains[band] || sampleRate != rate) design(band, gains[band] = now[band], sampleRate);
        }
        rate = sampleRate;
        for (int band = 0; band < BANDS.length; band++) {
            if (gains[band] == 0) continue;
            int k = band * 5;
            double b0 = coefficients[k], b1 = coefficients[k + 1], b2 = coefficients[k + 2];
            double a1 = coefficients[k + 3], a2 = coefficients[k + 4];
            for (int c = 0; c < Math.min(channels, MOST_CHANNELS); c++) {
                int at = (band * MOST_CHANNELS + c) * 2;
                double z1 = state[at], z2 = state[at + 1];
                for (int f = 0; f < frames; f++) {
                    double x = buffer[f * channels + c];
                    double y = b0 * x + z1;
                    z1 = b1 * x - a1 * y + z2;
                    z2 = b2 * x - a2 * y;
                    buffer[f * channels + c] = (float) y;
                }
                state[at] = z1;
                state[at + 1] = z2;
            }
        }
    }

    private void design(int band, float db, int sampleRate) {
        if (db == 0) {
            Arrays.fill(state, band * MOST_CHANNELS * 2, (band + 1) * MOST_CHANNELS * 2, 0);
            return;
        }
        double a = Math.pow(10, db / 40), w = 2 * Math.PI * Math.min(BANDS[band], sampleRate * 0.45) / sampleRate;
        double alpha = Math.sin(w) / (2 * Q), a0 = 1 + alpha / a;
        int k = band * 5;
        coefficients[k] = (1 + alpha * a) / a0;
        coefficients[k + 1] = -2 * Math.cos(w) / a0;
        coefficients[k + 2] = (1 - alpha * a) / a0;
        coefficients[k + 3] = -2 * Math.cos(w) / a0;
        coefficients[k + 4] = (1 - alpha / a) / a0;
    }
}
