package com.crystalgraphics.api.font;

import com.crystalgraphics.ots.OTSSanitizer;

/**
 * Web fonts: {@code WOFF} and {@code WOFF2}, and the check a font from outside the game's own files must pass before
 * anything parses it.
 *
 * <pre>{@code
 * // A mod's own WOFF2: CgFont decodes it, from bytes or a file
 * CgFont title = CgFont.load(bytes, "mymod:fonts/title.woff2", CgFontStyle.REGULAR, 24);
 *
 * // A font a server sent or a download: sanitise first, every time
 * byte[] safe = CgWebFonts.sanitize(received);                      // throws, naming why, for a font it refuses
 * CgFont font = CgFont.load(safe, "server:fonts/event", CgFontStyle.REGULAR, 16);
 * }</pre>
 *
 * <ul>
 *   <li>{@link CgFont}'s loaders decode {@code WOFF} but do not sanitise a plain TTF or OTF: for untrusted bytes call
 *       {@link #sanitize} yourself.</li>
 *   <li>Sanitising drops the tables it cannot check, Graphite and AAT shaping ({@code morx}) among them, as Chrome
 *       does: a font that shapes emoji sequences with {@code morx} loses them.</li>
 *   <li>Any thread. A large {@code WOFF2} takes tens of milliseconds: not the frame's.</li>
 * </ul>
 */
public final class CgWebFonts {

    /** Chromium's cap on a decoded web font. */
    public static final int MAX_BYTES = 128 << 20;

    private CgWebFonts() {
    }

    /** Whether {@code data} is {@code WOFF} or {@code WOFF2}. */
    public static boolean isWoff(byte[] data) {
        return data != null && data.length >= 4 && data[0] == 'w' && data[1] == 'O' && data[2] == 'F'
                && (data[3] == 'F' || data[3] == '2');
    }

    /**
     * A {@code WOFF} or {@code WOFF2} font as TTF, OTF or TTC, sanitised on the way; anything else as it is.
     *
     * @throws IllegalArgumentException for a web font that is corrupt or over {@link #MAX_BYTES}
     */
    public static byte[] decode(byte[] data) {
        return isWoff(data) ? sanitize(data) : data;
    }

    /**
     * {@code data}, of any of the formats, checked and rewritten by the OpenType Sanitiser, decoded.
     *
     * @throws IllegalArgumentException for a font it refuses, or one over {@link #MAX_BYTES}, with its reason
     */
    public static byte[] sanitize(byte[] data) {
        return OTSSanitizer.sanitize(data, MAX_BYTES);
    }
}
