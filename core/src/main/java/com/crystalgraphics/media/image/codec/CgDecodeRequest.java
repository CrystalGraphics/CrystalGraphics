package com.crystalgraphics.media.image.codec;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * What to decode a picture as: its name for messages, the caps, the size wanted, and when to give up.
 *
 * <pre>{@code
 * CgDecodeRequest request = CgDecodeRequest.of("mymod:emoji/blob.gif");
 * CgDecodeRequest small = request.size(32, 32);                  // every frame averaged down to 32x32
 * CgDecodeRequest web = request.caps(CgImageCaps.web()).cancelled(job::isCancelled);
 * }</pre>
 *
 * <p>The size applies to {@code decode}; a {@link CgFrameReader} always answers the file's own size. A cancelled decode
 * throws {@link CancellationException}.</p>
 *
 * @param width  the width wanted, or 0 for the file's
 * @param height the height wanted, or 0 for the file's
 */
public record CgDecodeRequest(String name, CgImageCaps caps, int width, int height, BooleanSupplier cancelled) {

    private static final BooleanSupplier NEVER = () -> false;

    public CgDecodeRequest {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(caps, "caps");
        Objects.requireNonNull(cancelled, "cancelled");
        if (width < 0 || height < 0 || (width == 0) != (height == 0)) {
            throw new IllegalArgumentException("size " + width + "x" + height);
        }
    }

    /** At the file's size, with {@link CgImageCaps#strict()}: give an app's own file {@link CgImageCaps#local()}. */
    public static CgDecodeRequest of(String name) {
        return new CgDecodeRequest(name, CgImageCaps.strict(), 0, 0, NEVER);
    }

    public CgDecodeRequest caps(CgImageCaps caps) {
        return new CgDecodeRequest(name, caps, width, height, cancelled);
    }

    public CgDecodeRequest size(int width, int height) {
        return new CgDecodeRequest(name, caps, width, height, cancelled);
    }

    public CgDecodeRequest cancelled(BooleanSupplier cancelled) {
        return new CgDecodeRequest(name, caps, width, height, cancelled);
    }

    /** When a frame begun now has taken too long, for {@link #checkpoint}. */
    public long deadline() {
        return System.nanoTime() + caps.maxFrameMillis() * 1_000_000L;
    }

    /** A codec calls this between rows: it throws once the decode is cancelled or the frame past its deadline. */
    public void checkpoint(CgImageFormat format, long deadline) throws CgImageException {
        if (cancelled.getAsBoolean()) throw new CancellationException(name);
        if (System.nanoTime() - deadline > 0) {
            throw new CgImageException(name, format, "a frame took over " + caps.maxFrameMillis() + " ms");
        }
    }
}
