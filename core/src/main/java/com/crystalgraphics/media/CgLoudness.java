package com.crystalgraphics.media;

/**
 * How loud a programme is, in LUFS, by ITU-R BS.1770 and EBU R 128: each channel K-weighted, gated blocks of 400 ms
 * averaged. Coefficients and gates as libebur128 (MIT, Jan Kokemüller) computes them at 48 kHz.
 *
 * <pre>{@code
 * CgLoudness meter = new CgLoudness();
 * meter.add(stereo, 0, frames);
 * double lufs = meter.integrated();      // NaN until one block has passed the gate
 * }</pre>
 */
final class CgLoudness {


    /* 400 ms blocks every 100 ms, at 48 kHz */
    private static final int STEP = 4_800, STEPS = 4;
    /* The histogram libebur128 keeps for a programme of any length: a tenth of a LU a bin, from -70 up */
    private static final double ABSOLUTE_GATE = -70, RELATIVE_GATE = -10;
    private static final int BINS = 1000;

    private final int channels;
    private final double[] state;
    private final double[] steps = new double[STEPS];
    private double sum;
    private int filled, step, done;
    private final long[] histogram = new long[BINS];

    CgLoudness() {
        this(2);
    }

    /* In FFmpeg's order: 6 and 8 are front left and right, centre, LFE, then the surrounds */
    CgLoudness(int channels) {
        this.channels = channels;
        state = new double[channels * 4];
    }

    void add(float[] interleaved, int from, int frames) {
        for (int f = from; f < from + frames; f++) {
            for (int c = 0; c < channels; c++) {
                // BS.1770: the LFE does not count, and what is behind counts for more
                if (channels > 2 && c == 3) continue;
                double x = interleaved[f * channels + c];
                int at = c * 4;
                // A high shelf for the head, then a high pass (RLB), both as direct form II transposed
                double head = 1.53512485958697 * x + state[at];
                state[at] = -2.69169618940638 * x + 1.69065929318241 * head + state[at + 1];
                state[at + 1] = 1.19839281085285 * x - 0.73248077421585 * head;
                double y = head + state[at + 2];
                state[at + 2] = -2 * head + 1.99004745483398 * y + state[at + 3];
                state[at + 3] = head - 0.99007225036621 * y;
                sum += c > 3 ? 1.41 * y * y : y * y;
            }
            if (++filled < STEP) continue;
            steps[step] = sum / STEP;
            step = (step + 1) % STEPS;
            sum = 0;
            filled = 0;
            if (done < STEPS) done++;
            if (done < STEPS) continue;
            double energy = (steps[0] + steps[1] + steps[2] + steps[3]) / STEPS;
            double loudness = lufs(energy);
            if (loudness >= ABSOLUTE_GATE) {
                histogram[(int) Math.min(BINS - 1, (loudness - ABSOLUTE_GATE) * 10)]++;
            }
        }
    }

    /** Of everything added, quiet passages gated out; NaN before anything is loud enough to count. */
    double integrated() {
        double gate = mean(0);
        if (Double.isNaN(gate)) return gate;
        int from = (int) Math.max(0, (lufs(gate) + RELATIVE_GATE - ABSOLUTE_GATE) * 10);
        double gated = mean(Math.min(BINS - 1, from));
        return Double.isNaN(gated) ? gated : lufs(gated);
    }

    private double mean(int from) {
        double energy = 0;
        long blocks = 0;
        for (int i = from; i < BINS; i++) {
            if (histogram[i] == 0) continue;
            energy += histogram[i] * Math.pow(10, (ABSOLUTE_GATE + (i + 0.5) / 10 + 0.691) / 10);
            blocks += histogram[i];
        }
        return blocks == 0 ? Double.NaN : energy / blocks;
    }

    private static double lufs(double energy) {
        return energy <= 0 ? Double.NEGATIVE_INFINITY : -0.691 + 10 * Math.log10(energy);
    }
}
