package com.crystalgraphics.media;

import java.util.Arrays;

/**
 * Sound played faster or slower at the same pitch: WSOLA (Verhelst and Roelands, 1993), with the 20 ms window and 30 ms
 * search Chromium plays with. Output comes a {@link #HOP} at a time, overlapped from the input block, near where the
 * rate says to be, that best continues the last one. At rate 1 that block is the next one, so the output is the input.
 *
 * <p>Interleaved stereo at {@link CgMediaSink#RATE}. One thread; nothing allocated after construction.</p>
 */
final class CgTimeStretch {

    static final int HOP = CgMediaSink.RATE / 100;
    private static final int SEARCH = CgMediaSink.RATE * 15 / 1000;
    private static final int CAPACITY = HOP * 64, COARSE = 4;

    private final int channels;
    private final float[] in;
    /** The input mixed to mono, which is what is compared. */
    private final float[] mono = new float[CAPACITY];
    private final float[] fade = new float[HOP], tail;
    private int held;
    /** Where the rate has got to, and where the last block would go on, both as indexes of {@link #in}. */
    private double at;
    private int next;
    private boolean started, finishing;
    private int end;

    CgTimeStretch(int channels) {
        this.channels = channels;
        in = new float[CAPACITY * channels];
        tail = new float[HOP * channels];
        for (int i = 0; i < HOP; i++) fade[i] = (float) (0.5 - 0.5 * Math.cos(Math.PI * (i + 0.5) / HOP));
    }

    void reset() {
        held = next = end = 0;
        at = 0;
        started = finishing = false;
    }

    /** How many frames {@link #write} takes now. */
    int writable() {
        compact();
        return CAPACITY - HOP * 8 - held;
    }

    void write(float[] source, int from, int frames) {
        System.arraycopy(source, from * channels, in, held * channels, frames * channels);
        for (int i = held; i < held + frames; i++) mono[i] = (in[i * channels] + in[i * channels + 1]) * 0.5f;
        held += frames;
    }

    /** No more input: what is held comes out, then {@link #hop} is false. */
    void finish() {
        if (finishing) return;
        finishing = true;
        end = held;
        int silence = Math.min(CAPACITY - held, HOP * 8);
        Arrays.fill(in, held * channels, (held + silence) * channels, 0);
        Arrays.fill(mono, held, held + silence, 0);
        held += silence;
    }

    /** The next {@link #HOP} frames into {@code out}; false where more input is needed. */
    boolean hop(float[] out, double rate) {
        boolean same = rate == 1 && started;
        int nominal = same ? next : (int) Math.round(at);
        if (finishing && nominal >= end) return false;
        int reach = same ? next : Math.max(nominal + SEARCH, next);
        if (reach + HOP * 2 > held) return false;
        int block = !started ? 0 : same ? next : best(nominal);
        for (int i = 0; i < HOP; i++) {
            for (int c = 0; c < channels; c++) {
                int n = i * channels + c;
                float head = in[(block + i) * channels + c];
                out[n] = started ? tail[n] + fade[i] * head : head;
                tail[n] = (1 - fade[i]) * in[(block + HOP + i) * channels + c];
            }
        }
        started = true;
        next = block + HOP;
        at = (same ? block : at) + HOP * rate;
        return true;
    }

    /** The block near {@code nominal} whose start looks most like what would follow the last one. */
    private int best(int nominal) {
        int from = Math.max(0, nominal - SEARCH), to = nominal + SEARCH, found = from;
        double score = Double.NEGATIVE_INFINITY;
        for (int c = from; c <= to; c += COARSE) {
            double s = likeness(c, 2);
            if (s > score) {
                score = s;
                found = c;
            }
        }
        int near = found;
        score = Double.NEGATIVE_INFINITY;
        for (int c = Math.max(from, near - COARSE + 1); c <= Math.min(to, near + COARSE - 1); c++) {
            double s = likeness(c, 1);
            if (s > score) {
                score = s;
                found = c;
            }
        }
        return found;
    }

    private double likeness(int candidate, int step) {
        double dot = 0, energy = 1e-9;
        for (int i = 0; i < HOP; i += step) {
            float a = mono[candidate + i];
            dot += a * mono[next + i];
            energy += a * a;
        }
        return dot / Math.sqrt(energy);
    }

    /** Drops what no later block can reach. */
    private void compact() {
        int from = Math.min(next, (int) at - SEARCH);
        if (from < HOP * 4) return;
        System.arraycopy(in, from * channels, in, 0, (held - from) * channels);
        System.arraycopy(mono, from, mono, 0, held - from);
        held -= from;
        next -= from;
        at -= from;
        end -= from;
    }
}
