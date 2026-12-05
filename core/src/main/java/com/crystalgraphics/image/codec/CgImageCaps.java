package com.crystalgraphics.image.codec;

import com.crystalgraphics.variable.CgVar;

/**
 * How large a picture may be before it is refused: the guard against a file built to exhaust memory or time.
 *
 * <pre>{@code
 * CgImageCaps caps = CgImageCaps.local();                         // a jar's or a folder's
 * CgImageCaps web = CgImageCaps.web();                            // fewer encoded bytes
 * CgImageCaps emoji = CgImageCaps.emoji();                        // Discord's: 128 a side, 256 KiB
 * CgImageCaps gpu = caps.withMaxSide(device.maxTextureSize());    // a picture that must become a texture
 * }</pre>
 *
 * <p>{@code maxDecodedBytes} counts what is held at once: every frame of a whole decode, one frame of a streamed one.
 * Defaults come from the {@code crystalgraphics.image.maxSide}, {@code .maxDecodedBytes}, {@code .maxFrames},
 * {@code .maxEncodedBytes}, {@code .maxWebBytes}, {@code .maxFrameMillis}, {@code .emojiSide} and
 * {@code .emojiBytes} variables.</p>
 *
 * @param maxFrameMillis how long one frame may take to decode
 */
public record CgImageCaps(int maxSide, long maxDecodedBytes, int maxFrames, int maxEncodedBytes, int maxFrameMillis) {

    private static final CgVar.Int MAX_SIDE = var("maxSide", 16384, "The most pixels a side of a picture may have.");
    private static final CgVar.Int MAX_DECODED = var("maxDecodedBytes", 256 << 20,
            "The most bytes of decoded pixels a picture may hold at once.");
    private static final CgVar.Int MAX_FRAMES = var("maxFrames", 10_000, "The most frames a picture may have.");
    private static final CgVar.Int MAX_ENCODED = var("maxEncodedBytes", 64 << 20, "The largest picture file read.");
    private static final CgVar.Int MAX_WEB = var("maxWebBytes", 32 << 20, "The largest picture file read from the web.");
    private static final CgVar.Int MAX_FRAME_MILLIS = var("maxFrameMillis", 5000,
            "The longest one frame may take to decode, in milliseconds.");
    private static final CgVar.Int EMOJI_SIDE = var("emojiSide", 128, "The most pixels a side of an emoji may have.");
    private static final CgVar.Int EMOJI_BYTES = var("emojiBytes", 256 << 10, "The largest emoji picture kept.");

    private static CgVar.Int var(String name, int fallback, String description) {
        return CgVar.integer("crystalgraphics.image." + name, fallback, 1, Integer.MAX_VALUE, description);
    }

    /** A file from a jar, a pack or a folder. */
    public static CgImageCaps local() {
        return new CgImageCaps(MAX_SIDE.get(), MAX_DECODED.get(), MAX_FRAMES.get(), MAX_ENCODED.get(),
                MAX_FRAME_MILLIS.get());
    }

    /** A pack's emoji, Discord's limits: its side and its size as kept (a GIF's is its WebP's). */
    public static CgImageCaps emoji() {
        return local().withMaxSide(EMOJI_SIDE.get()).withMaxEncodedBytes(EMOJI_BYTES.get());
    }

    /** A file from the web. */
    public static CgImageCaps web() {
        return local().withMaxEncodedBytes(MAX_WEB.get());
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
