package com.crystalgraphics.media;

import java.util.Arrays;

/** Media time of each second of a voice's output, across changes of rate. Guarded by its player. */
final class CgRateMap {

    private static final int KEPT = 64;

    private final double[] output = new double[KEPT], media = new double[KEPT], rates = new double[KEPT];
    private int last;

    /** From the start of a voice at {@code mediaAt}. */
    void reset(double mediaAt, double rate) {
        Arrays.fill(output, Double.POSITIVE_INFINITY);
        last = 0;
        output[0] = 0;
        media[0] = mediaAt;
        rates[0] = rate;
    }

    double rate() {
        return rates[last];
    }

    /** {@code rate} holds for the output from {@code second} on. */
    void change(double second, double rate) {
        double at = media(second);
        if (second > output[last]) last = (last + 1) % KEPT;
        output[last] = second;
        media[last] = at;
        rates[last] = rate;
    }

    double media(double second) {
        int i = last;
        for (int back = 1; back < KEPT && output[i] > second; back++) {
            int before = (i + KEPT - 1) % KEPT;
            if (output[before] == Double.POSITIVE_INFINITY) break;
            i = before;
        }
        return media[i] + (second - output[i]) * rates[i];
    }
}
