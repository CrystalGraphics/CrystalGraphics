package com.crystalgraphics.media.image.frames;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Objects;

/**
 * A picture's frames, decoded and composited: each one whole, as it shows. A still has one.
 *
 * <pre>{@code
 * CgImageFrames frames = CgImageCodecs.decode(bytes, CgDecodeRequest.of("flame.gif")).frames();
 * for (int i = 0; i < frames.count(); i++) {
 *     upload(frames.pixels(i), frames.width(), frames.height());   // RGBA8, rows top first, straight alpha
 *     wait(frames.durationMs(i));
 * }
 * }</pre>
 *
 * <p>{@link #loopCount()} is how many times the whole animation plays, {@code 0} for forever. A still lasts
 * {@code 0} ms. Safe to share between threads: nothing here changes.</p>
 */
public final class CgImageFrames {

    private final int width;
    private final int height;
    private final int loopCount;
    private final ByteBuffer[] pixels;
    private final int[] durations;
    private final long totalMs;

    public CgImageFrames(int width, int height, int loopCount, List<ByteBuffer> pixels, int[] durationsMs) {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException(width + "x" + height);
        if (pixels.isEmpty() || pixels.size() != durationsMs.length) {
            throw new IllegalArgumentException(pixels.size() + " frames, " + durationsMs.length + " durations");
        }
        this.width = width;
        this.height = height;
        this.loopCount = loopCount;
        this.pixels = new ByteBuffer[pixels.size()];
        this.durations = durationsMs.clone();
        long total = 0;
        for (int i = 0; i < this.pixels.length; i++) {
            ByteBuffer frame = Objects.requireNonNull(pixels.get(i), "frame");
            if (frame.remaining() != (long) width * height * 4) {
                throw new IllegalArgumentException("frame " + i + " holds " + frame.remaining() + " bytes");
            }
            this.pixels[i] = frame.slice();
            total += durations[i];
        }
        this.totalMs = total;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int count() {
        return pixels.length;
    }

    /** How many times it plays; {@code 0}: forever. */
    public int loopCount() {
        return loopCount;
    }

    public int durationMs(int frame) {
        return durations[frame];
    }

    /** One play's length. */
    public long totalMs() {
        return totalMs;
    }

    /** {@code frame}'s RGBA8 texels, a read-only view of its own: its position is the caller's. */
    public ByteBuffer pixels(int frame) {
        return pixels[frame].asReadOnlyBuffer().order(ByteOrder.nativeOrder());
    }
}
