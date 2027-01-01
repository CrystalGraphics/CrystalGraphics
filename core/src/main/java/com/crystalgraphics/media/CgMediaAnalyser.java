package com.crystalgraphics.media;

/**
 * A player's sound as it is heard, for a visualiser: its waveform and its spectrum, as Web Audio's
 * {@code AnalyserNode} gives them. Read on the frame thread; the audio thread does nothing for it.
 *
 * <pre>{@code
 * CgMediaAnalyser analyser = new CgMediaAnalyser(player, 2048);
 * float[] bins = new float[analyser.bins()];
 * // each frame
 * analyser.spectrum(bins);                       // 0 to 1 a bin, from 0 Hz up to 24 kHz
 * }</pre>
 *
 * <ul>
 *   <li>The sound before the player's volume: a muted film still shows.</li>
 *   <li>Paused, or with no sound, everything falls to nothing.</li>
 * </ul>
 */
public final class CgMediaAnalyser {

    /* AnalyserNode's defaults */
    private static final float SMOOTHING = 0.8f, MIN_DB = -100, MAX_DB = -30;

    private final CgMediaPlayer player;
    private final int size;
    private final float[] samples, real, imaginary, window, smoothed;

    /** {@code size} samples to a reading, a power of two from 32 to 32768: more tells pitches apart, less moves faster. */
    public CgMediaAnalyser(CgMediaPlayer player, int size) {
        if (size < 32 || size > 32768 || Integer.bitCount(size) != 1) {
            throw new IllegalArgumentException("a power of two from 32 to 32768: " + size);
        }
        this.player = player;
        this.size = size;
        samples = new float[size];
        real = new float[size];
        imaginary = new float[size];
        window = new float[size];
        smoothed = new float[size / 2];
        for (int i = 0; i < size; i++) {
            double x = 2 * Math.PI * i / size;
            window[i] = (float) (0.42 - 0.5 * Math.cos(x) + 0.08 * Math.cos(2 * x));   // Blackman
        }
    }

    /** How many readings {@link #spectrum} writes. */
    public int bins() {
        return size / 2;
    }

    /** The last {@code out.length} samples heard, both channels as one, in -1 to 1; at most the size. */
    public void waveform(float[] out) {
        player.heard(samples);
        int count = Math.min(out.length, size);
        System.arraycopy(samples, size - count, out, 0, count);
    }

    /** How strong each frequency is, 0 at -100 dB to 1 at -30 dB, eased from reading to reading. */
    public void spectrum(float[] out) {
        player.heard(samples);
        for (int i = 0; i < size; i++) {
            real[i] = samples[i] * window[i];
            imaginary[i] = 0;
        }
        transform(real, imaginary);
        for (int i = 0; i < smoothed.length; i++) {
            float strength = (float) Math.hypot(real[i], imaginary[i]) / size;
            smoothed[i] = SMOOTHING * smoothed[i] + (1 - SMOOTHING) * strength;
            if (i >= out.length) continue;
            float db = (float) (20 * Math.log10(Math.max(smoothed[i], 1e-9)));
            out[i] = Math.max(0, Math.min(1, (db - MIN_DB) / (MAX_DB - MIN_DB)));
        }
    }

    /* Radix 2, in place */
    private static void transform(float[] re, float[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j |= bit;
            if (i < j) {
                float t = re[i];
                re[i] = re[j];
                re[j] = t;
                t = im[i];
                im[i] = im[j];
                im[j] = t;
            }
        }
        for (int length = 2; length <= n; length <<= 1) {
            double angle = -2 * Math.PI / length;
            float turnRe = (float) Math.cos(angle), turnIm = (float) Math.sin(angle);
            for (int from = 0; from < n; from += length) {
                float wr = 1, wi = 0;
                for (int k = 0; k < length / 2; k++) {
                    int a = from + k, b = a + length / 2;
                    float br = re[b] * wr - im[b] * wi, bi = re[b] * wi + im[b] * wr;
                    re[b] = re[a] - br;
                    im[b] = im[a] - bi;
                    re[a] += br;
                    im[a] += bi;
                    float next = wr * turnRe - wi * turnIm;
                    wi = wr * turnIm + wi * turnRe;
                    wr = next;
                }
            }
        }
    }
}
