package com.crystalgraphics.media.audio.mixer;

/**
 * Decoded sound on its way to a voice: interleaved float frames, written by one thread ahead of the
 * {@link CgPcmVoice} the audio thread plays them with. No lock on either side.
 *
 * <pre>{@code
 * CgPcmRing ring = new CgPcmRing(2, 48000);              // a second of stereo
 * engine.play(new CgPcmVoice(ring, 48000, 48000, 1f), 1f);
 * ring.write(samples, frames);                            // the decoder's thread, as far as there is space
 * ring.end();                                             // the voice plays out what is left, then ends
 * }</pre>
 *
 * A decoder that writes into an array of its own choosing skips the copy:
 *
 * <pre>{@code
 * int n = decoder.read(ring.data(), ring.writeAt(), ring.writable());
 * ring.wrote(n);
 * }</pre>
 *
 * <ul>
 *   <li>One writer. The reader is the one voice on it.</li>
 *   <li>Offsets and counts are frames, not floats.</li>
 * </ul>
 */
public final class CgPcmRing {

    private final int channels;
    private final int capacity;
    private final float[] data;
    private volatile long written;
    /** The voice's frame, published each buffer. */
    private volatile long read;
    private volatile boolean ended;

    public CgPcmRing(int channels, int capacityFrames) {
        this.channels = channels;
        this.capacity = capacityFrames;
        this.data = new float[capacityFrames * channels];
    }

    public int channels() {
        return channels;
    }

    public int capacity() {
        return capacity;
    }

    /** The backing array: frame {@code f} starts at {@code (f % capacity) * channels}. */
    public float[] data() {
        return data;
    }

    /** Frames written and not yet played. */
    public int queued() {
        return (int) (written - read);
    }

    /** Frames free. Two are kept back: the voice interpolates between a frame and the next. */
    public int space() {
        return (int) Math.max(0, capacity - (written - read) - 2);
    }

    /** Where the next frame goes, as a frame of {@link #data}. */
    public int writeAt() {
        return (int) (written % capacity);
    }

    /** Frames that can be written at {@link #writeAt} in one run. */
    public int writable() {
        return Math.min(space(), capacity - writeAt());
    }

    /** {@code frames} more are in {@link #data}. */
    public void wrote(int frames) {
        written += frames;
    }

    /** Copies from {@code source}, at most {@code frames} of it; the frames taken. */
    public int write(float[] source, int frames) {
        int done = 0;
        while (done < frames) {
            int n = Math.min(frames - done, writable());
            if (n == 0) break;
            System.arraycopy(source, done * channels, data, writeAt() * channels, n * channels);
            wrote(n);
            done += n;
        }
        return done;
    }

    /** No more is coming. */
    public void end() {
        ended = true;
    }

    public boolean ended() {
        return ended;
    }

    long written() {
        return written;
    }

    void read(long frame) {
        read = frame;
    }

    long read() {
        return read;
    }
}
