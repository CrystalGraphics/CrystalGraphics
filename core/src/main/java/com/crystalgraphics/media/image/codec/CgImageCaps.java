package com.crystalgraphics.media.image.codec;

import com.crystalgraphics.net.CgServerMounts;
import com.crystalgraphics.storage.web.CgDataUrl;
import com.crystalgraphics.storage.web.CgWeb;
import com.crystalgraphics.storage.web.CgWebUrl;
import com.crystalgraphics.variable.CgVar;

/**
 * How large a picture may be before it is refused. Who the file is from decides it.
 *
 * <pre>{@code
 * CgImageCaps caps = CgImageCaps.forPath(path);      // the caps for where the path points, as CgImages applies them
 * CgImageCaps own = CgImageCaps.local();             // this app's and this computer's files: as large as Chrome draws
 * CgImageCaps strict = CgImageCaps.strict();         // bytes from anyone else
 * CgImageCaps web = CgImageCaps.web();               // strict, with fewer encoded bytes
 * CgImageCaps emoji = CgImageCaps.emoji();           // Discord's: 128 a side, 256 KiB
 * CgImageCaps gpu = caps.withMaxSide(device.maxTextureSize());    // a picture that must become a texture
 * }</pre>
 *
 * <ul>
 *   <li>{@link #local()} refuses only what Chrome does: a frame of 2 GiB of pixels or more. No side limit and no time
 *       limit; a picture larger than the device's textures is shrunk as it loads. The file itself is still at most
 *       {@code maxEncodedBytes}.</li>
 *   <li>{@link #strict()} is for a server's files, the web, and {@code data:} pictures either of those wrote.</li>
 *   <li>A {@link CgDecodeRequest} is strict until told otherwise.</li>
 * </ul>
 *
 * <p>{@code maxDecodedBytes} counts what is held at once: every frame of a whole decode, one frame of a streamed one.
 * The strict limits come from the {@code crystalgraphics.image.maxSide}, {@code .maxDecodedBytes},
 * {@code .maxFrameMillis} variables; {@code .maxFrames} and {@code .maxEncodedBytes} hold for every file,
 * {@code .maxWebBytes}, {@code .emojiSide} and {@code .emojiBytes} for what they name.</p>
 *
 * @param maxFrameMillis how long one frame may take to decode
 */
public record CgImageCaps(int maxSide, long maxDecodedBytes, int maxFrames, int maxEncodedBytes, int maxFrameMillis) {

    private static final CgVar.Int MAX_SIDE = var("maxSide", 16384,
            "The most pixels a side of a picture from a server or the web may have.");
    private static final CgVar.Int MAX_DECODED = var("maxDecodedBytes", 256 << 20,
            "The most bytes of decoded pixels a picture from a server or the web may hold at once.");
    private static final CgVar.Int MAX_FRAMES = var("maxFrames", 10_000, "The most frames a picture may have.");
    private static final CgVar.Int MAX_ENCODED = var("maxEncodedBytes", 64 << 20, "The largest picture file read.");
    private static final CgVar.Int MAX_WEB = var("maxWebBytes", 32 << 20, "The largest picture file read from the web.");
    private static final CgVar.Int MAX_FRAME_MILLIS = var("maxFrameMillis", 5000,
            "The longest one frame from a server or the web may take to decode, in milliseconds.");
    private static final CgVar.Int EMOJI_SIDE = var("emojiSide", 128, "The most pixels a side of an emoji may have.");
    private static final CgVar.Int EMOJI_BYTES = var("emojiBytes", 256 << 10, "The largest emoji picture kept.");

    private static CgVar.Int var(String name, int fallback, String description) {
        return CgVar.integer("crystalgraphics.image." + name, fallback, 1, Integer.MAX_VALUE, description);
    }

    /** This app's and this computer's files: Chrome's limits, which are the pixels one buffer can hold. */
    public static CgImageCaps local() {
        return new CgImageCaps(Integer.MAX_VALUE, Integer.MAX_VALUE, MAX_FRAMES.get(), MAX_ENCODED.get(),
                Integer.MAX_VALUE);
    }

    /** A file from anyone else: what a hostile one can cost is bounded. */
    public static CgImageCaps strict() {
        return new CgImageCaps(MAX_SIDE.get(), MAX_DECODED.get(), MAX_FRAMES.get(), MAX_ENCODED.get(),
                MAX_FRAME_MILLIS.get());
    }

    /** A pack's emoji, Discord's limits: its side and its size as kept (a GIF's is its WebP's). */
    public static CgImageCaps emoji() {
        return strict().withMaxSide(EMOJI_SIDE.get()).withMaxEncodedBytes(EMOJI_BYTES.get());
    }

    /** A file from the web. */
    public static CgImageCaps web() {
        return strict().withMaxEncodedBytes(MAX_WEB.get());
    }

    /**
     * The caps for the file at {@code path}: {@link #web()} for a web address, {@link #strict()} for what else is from
     * outside ({@link #fromOutside}), {@link #local()} for the rest.
     */
    public static CgImageCaps forPath(String path) {
        if (CgWebUrl.is(path)) return web();
        return fromOutside(path) ? strict() : local();
    }

    /**
     * Whether {@code path} is someone else's: a web address, one a server's files named ({@link CgWeb#ofServer}, a
     * {@code data:} picture among them), or a file of a namespace a server mounted.
     */
    public static boolean fromOutside(String path) {
        if (CgWebUrl.is(path) || CgWeb.isOfServer(path)) return true;
        if (CgDataUrl.is(path)) return false;
        int colon = path.indexOf(':');
        return colon > 1 && CgServerMounts.isMounted(path.substring(0, colon));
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
