package com.crystalgraphics.image.codec;

/**
 * How large a picture may be before it is refused: the guard against a file built to exhaust memory or time.
 *
 * <pre>{@code
 * CgImageCaps caps = CgImageCaps.local();                         // a jar's or a folder's
 * CgImageCaps web = CgImageCaps.web();                            // fewer encoded bytes
 * CgImageCaps gpu = caps.withMaxSide(device.maxTextureSize());    // a picture that must become a texture
 * }</pre>
 *
 * <p>{@code maxDecodedBytes} counts what is held at once: every frame of a whole decode, one frame of a streamed one.
 * Defaults come from the {@code crystalgraphics.image.maxSide}, {@code .maxDecodedBytes}, {@code .maxFrames},
 * {@code .maxEncodedBytes}, {@code .maxWebBytes} and {@code .maxFrameMillis} system properties.</p>
 *
 * @param maxFrameMillis how long one frame may take to decode
 */
public record CgImageCaps(int maxSide, long maxDecodedBytes, int maxFrames, int maxEncodedBytes, int maxFrameMillis) {

    private static final String PREFIX = "crystalgraphics.image.";

    /** A file from a jar, a pack or a folder. */
    public static CgImageCaps local() {
        return new CgImageCaps(Integer.getInteger(PREFIX + "maxSide", 16384),
                Long.getLong(PREFIX + "maxDecodedBytes", 256L << 20),
                Integer.getInteger(PREFIX + "maxFrames", 10_000),
                Integer.getInteger(PREFIX + "maxEncodedBytes", 64 << 20),
                Integer.getInteger(PREFIX + "maxFrameMillis", 5000));
    }

    /** A file from the web. */
    public static CgImageCaps web() {
        return local().withMaxEncodedBytes(Integer.getInteger(PREFIX + "maxWebBytes", 16 << 20));
    }

    public CgImageCaps withMaxSide(int side) {
        return new CgImageCaps(side, maxDecodedBytes, maxFrames, maxEncodedBytes, maxFrameMillis);
    }

    public CgImageCaps withMaxDecodedBytes(long bytes) {
        return new CgImageCaps(maxSide, bytes, maxFrames, maxEncodedBytes, maxFrameMillis);
    }

    public CgImageCaps withMaxFrames(int frames) {
        return new CgImageCaps(maxSide, maxDecodedBytes, frames, maxEncodedBytes, maxFrameMillis);
    }

    public CgImageCaps withMaxEncodedBytes(int bytes) {
        return new CgImageCaps(maxSide, maxDecodedBytes, maxFrames, bytes, maxFrameMillis);
    }

    public CgImageCaps withMaxFrameMillis(int millis) {
        return new CgImageCaps(maxSide, maxDecodedBytes, maxFrames, maxEncodedBytes, millis);
    }

    /** Refuses what {@code info} describes when one frame of it, or its frame count, is over. */
    void check(String name, CgImageInfo info) throws CgImageException {
        if (info.width() > maxSide || info.height() > maxSide) {
            throw new CgImageException(name, info.format(),
                    info.width() + "x" + info.height() + " is over " + maxSide + " a side");
        }
        long frame = 4L * info.width() * info.height();
        if (frame > maxDecodedBytes) {
            throw new CgImageException(name, info.format(),
                    "a " + info.width() + "x" + info.height() + " frame is over " + maxDecodedBytes + " decoded bytes");
        }
        if (info.frames() > maxFrames) {
            throw new CgImageException(name, info.format(), info.frames() + " frames, over " + maxFrames);
        }
    }
}
