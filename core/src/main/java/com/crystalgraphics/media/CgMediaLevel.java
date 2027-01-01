package com.crystalgraphics.media;

import com.crystalgraphics.media.audio.effect.CgLimiter;

import java.util.Map;

import javax.annotation.Nullable;

/**
 * What a player does to its own samples before they reach the output: evening loudness, and volume past the top. Costs
 * nothing while neither is on. The media thread's; the settings any thread's.
 */
final class CgMediaLevel {

    /* ReplayGain 2's reference; R 128 tags are relative to -23 */
    private static final double TARGET_LUFS = -18, R128_LUFS = -23;
    private static final double MOST_DB = 18;

    volatile boolean normalise;
    volatile float boost = 1;
    @Nullable
    private CgLoudness meter;
    private final CgLimiter limiter = new CgLimiter(0.98f, 0.1f);
    /* The file's own measure of itself, in dB to apply; NaN to measure it as it plays */
    private double tagged = Double.NaN;
    private double gain = 1;
    private long measured;

    /** A new file: what its tags say of its loudness, and nothing measured yet. */
    void file(Map<String, String> tags) {
        tagged = taggedGain(tags);
        meter = null;
        gain = 1;
        measured = 0;
    }

    void process(float[] samples, int from, int frames, int channels, int sampleRate) {
        boolean even = normalise;
        float up = boost;
        if (!even && up == 1) return;
        double to = 1;
        if (even) {
            if (!Double.isNaN(tagged)) {
                gain = to = decibels(tagged);
            } else {
                if (meter == null) meter = new CgLoudness(channels);
                meter.add(samples, from, frames);
                double lufs = meter.integrated();
                to = Double.isNaN(lufs) ? gain : decibels(Math.max(-MOST_DB, Math.min(MOST_DB, TARGET_LUFS - lufs)));
            }
        }
        measured += frames;
        // Quickly while the first seconds say what it is, slowly after, so that it is never heard to pump
        double tau = measured < 3L * sampleRate ? 0.4 : 3;
        double keep = Math.exp(-1.0 / (tau * sampleRate));
        double level = even ? gain : 1;
        for (int f = from; f < from + frames; f++) {
            if (even) level = to + (level - to) * keep;
            float by = (float) level * up;
            for (int c = 0; c < channels; c++) samples[f * channels + c] *= by;
        }
        if (even) gain = level;
        limiter.process(samples, from, frames, channels, sampleRate);
    }

    private static double decibels(double db) {
        return Math.pow(10, db / 20);
    }

    /* ReplayGain's "-6.50 dB", or Opus's R128 gain in 256ths of a dB */
    private static double taggedGain(Map<String, String> tags) {
        try {
            String replay = tags.get("replaygain_track_gain");
            if (replay != null) return Double.parseDouble(replay.toLowerCase().replace("db", "").trim());
            String r128 = tags.get("r128_track_gain");
            if (r128 != null) return Integer.parseInt(r128.trim()) / 256.0 + TARGET_LUFS - R128_LUFS;
        } catch (NumberFormatException unreadable) {
            return Double.NaN;
        }
        return Double.NaN;
    }
}
