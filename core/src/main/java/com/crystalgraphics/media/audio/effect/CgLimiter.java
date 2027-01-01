package com.crystalgraphics.media.audio.effect;

/**
 * Keeps peaks under a ceiling: down at once when one would pass it, back up gently. Both channels together, so the
 * picture of the sound does not lean.
 *
 * <pre>{@code
 * device.submix("media").effect(new CgLimiter(0.98f, 0.1f));
 * }</pre>
 */
public final class CgLimiter implements CgSubmixEffect {

    private final float ceiling;
    private final float release;
    private float gain = 1;

    /** {@code ceiling} in (0, 1]; {@code release} the seconds it takes to come most of the way back. */
    public CgLimiter(float ceiling, float release) {
        this.ceiling = ceiling;
        this.release = release;
    }

    @Override
    public void process(float[] buffer, int frames, int channels, int sampleRate) {
        process(buffer, 0, frames, channels, sampleRate);
    }

    /** As {@link #process(float[], int, int, int)}, from frame {@code from}. */
    public void process(float[] buffer, int from, int frames, int channels, int sampleRate) {
        float back = (float) Math.exp(-1.0 / (release * sampleRate));
        for (int f = from; f < from + frames; f++) {
            float peak = 0;
            for (int c = 0; c < channels; c++) peak = Math.max(peak, Math.abs(buffer[f * channels + c]));
            float most = peak > ceiling ? ceiling / peak : 1;
            gain = Math.min(most, 1 + (gain - 1) * back);
            for (int c = 0; c < channels; c++) buffer[f * channels + c] *= gain;
        }
    }
}
