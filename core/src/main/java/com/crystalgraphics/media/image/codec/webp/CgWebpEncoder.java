package com.crystalgraphics.media.image.codec.webp;

/**
 * Writes a still WebP, lossless: every pixel decodes as given, except that a fully transparent one's colour is dropped.
 *
 * <pre>{@code
 * byte[] file = CgWebpEncoder.encode(rgba, width, height);   // RGBA8, straight alpha, rows top first
 * Files.write(path, file);
 * }</pre>
 *
 * <p>An animation is {@link CgWebpMux}'s. Either side may be at most 16384. Encoding a large picture takes a while:
 * not on the game's thread.</p>
 */
public final class CgWebpEncoder {

    /** The longest side a lossless WebP holds. */
    public static final int MAX_SIDE = 16384;

    private CgWebpEncoder() {
    }

    public static byte[] encode(byte[] rgba, int width, int height) {
        check(rgba, width, height);
        return CgWebpMux.riff(CgWebpMux.chunk("VP8L", CgVp8lEncoder.encode(argb(rgba, width, 0, 0, width, height),
                width, height)));
    }

    static void check(byte[] rgba, int width, int height) {
        if (width < 1 || height < 1 || width > MAX_SIDE || height > MAX_SIDE) {
            throw new IllegalArgumentException("a WebP of " + width + "x" + height);
        }
        if (rgba.length < (long) width * height * 4) {
            throw new IllegalArgumentException(rgba.length + " bytes are not " + width + "x" + height + " RGBA8");
        }
    }

    /** The {@code w x h} rectangle at ({@code x}, {@code y}) of an RGBA8 picture {@code stride} pixels wide, as ARGB. */
    static int[] argb(byte[] rgba, int stride, int x, int y, int w, int h) {
        int[] out = new int[w * h];
        for (int row = 0, i = 0; row < h; row++) {
            int at = ((y + row) * stride + x) * 4;
            for (int column = 0; column < w; column++, at += 4, i++) {
                out[i] = (rgba[at + 3] & 0xFF) << 24 | (rgba[at] & 0xFF) << 16 | (rgba[at + 1] & 0xFF) << 8
                        | rgba[at + 2] & 0xFF;
            }
        }
        return out;
    }
}
