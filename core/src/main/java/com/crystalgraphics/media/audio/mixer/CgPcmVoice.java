package com.crystalgraphics.media.audio.mixer;

/**
 * Plays a {@link CgPcmRing}, resampled linearly to the output's rate. A streamed sound is one ({@link CgSoundStream}).
 *
 * <pre>{@code
 * CgPcmVoice voice = new CgPcmVoice(ring, 44100, CgAudioEngine.FORMAT.sampleRate(), 1f);
 * engine.play(voice, 0.8f);
 * double at = voice.played();          // seconds of the ring's sound heard so far: a player's clock
 * }</pre>
 *
 * <ul>
 *   <li>A ring that runs dry plays silence, holds its place and counts it ({@link #starved()}).</li>
 *   <li>It ends once its ring has {@link CgPcmRing#end() ended} and played out, or when stopped.</li>
 * </ul>
 */
public class CgPcmVoice implements CgAudioSource {

    private final CgPcmRing ring;
    private final int sourceRate;
    private final double baseStep;
    private double step;
    private volatile boolean done, held;
    private double pos;
    private int starved;

    public CgPcmVoice(CgPcmRing ring, int sourceRate, int outputRate, float pitch) {
        this.ring = ring;
        this.sourceRate = sourceRate;
        this.step = this.baseStep = sourceRate / (double) outputRate * pitch;
    }

    public CgPcmRing ring() {
        return ring;
    }

    /** Whether its voice has been freed. */
    public boolean done() {
        return done;
    }

    @Override
    public boolean render(float[] out, int offset, int count, int outChannels, int sampleRate, float gain) {
        if (held) return true;
        // Read before the frames: a writer ends only after its last frames are in.
        boolean ended = ring.ended();
        long have = ring.written();
        float[] data = ring.data();
        int capacity = ring.capacity(), channels = ring.channels();
        boolean dry = false;
        for (int f = offset; f < offset + count; f++) {
            long i = (long) pos;
            if (i + 1 >= have && !(ended && i < have)) {
                if (ended) {
                    ring.read((long) pos);
                    endedAt = f;
                    return false;
                }
                dry = true;
                break;
            }
            float t = (float) (pos - i);
            // The last frame has none after it to lean towards
            int a = (int) (i % capacity) * channels, b = (int) (Math.min(i + 1, have - 1) % capacity) * channels;
            // Into a surround buffer, mono and stereo stay at the front
            int filled = channels >= outChannels ? outChannels : Math.min(2, outChannels);
            for (int c = 0; c < filled; c++) {
                int sc = c % channels;
                out[f * outChannels + c] += (data[a + sc] + (data[b + sc] - data[a + sc]) * t) * gain;
            }
            pos += step;
        }
        ring.read((long) pos);
        if (dry) starved++;
        return true;
    }

    private int endedAt = -1;

    @Override
    public int endedAt() {
        return endedAt;
    }

    /** Holds where it is, silent, until let go: a player's pause. From any thread. */
    public void hold(boolean on) {
        held = on;
    }

    @Override
    public void ended() {
        done = true;
    }

    /** Buffers in which its ring ran dry. */
    public int starved() {
        return starved;
    }

    /** Seconds of the ring's sound played. */
    public double played() {
        return ring.read() / (double) sourceRate;
    }

    @Override
    public void pitch(float scale) {
        step = baseStep * scale;
    }
}
