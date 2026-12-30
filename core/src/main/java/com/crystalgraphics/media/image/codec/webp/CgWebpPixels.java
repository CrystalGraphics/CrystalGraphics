package com.crystalgraphics.media.image.codec.webp;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgImageException;

/**
 * One WebP picture, still or an animation's frame, as RGBA8: lossless, or lossy with an optional alpha plane.
 *
 * <p>The colour conversion and its chroma upsampling are libwebp's, through the {@code image-webp} crate 0.2.4's
 * {@code yuv.rs}; the alpha plane's filters are its {@code extended.rs}.</p>
 */
final class CgWebpPixels {

    private CgWebpPixels() {
    }

    static byte[] decode(byte[] file, CgWebpContainer.Part part, CgDecodeRequest request, long deadline)
            throws CgImageException, CgVp8lBits.Broken {
        int width = part.width, height = part.height;
        if (part.lossless >= 0) {
            int[] argb = new CgVp8lDecoder(file, part.lossless, part.losslessEnd, request, deadline)
                    .decode(width, height, false);
            byte[] rgba = new byte[width * height * 4];
            for (int i = 0, o = 0; i < width * height; i++, o += 4) {
                int p = argb[i];
                rgba[o] = (byte) (p >> 16);
                rgba[o + 1] = (byte) (p >> 8);
                rgba[o + 2] = (byte) p;
                rgba[o + 3] = (byte) (part.opaque ? 0xFF : p >>> 24);
            }
            return rgba;
        }
        if (part.lossy < 0) throw new CgVp8lBits.Broken("no picture data");
        CgVp8Decoder vp8 = new CgVp8Decoder(file, request, deadline);
        vp8.decode(part.lossy, part.lossyEnd, width, height);
        byte[] rgba = toRgba(vp8);
        if (part.alpha >= 0) alpha(file, part, rgba, request, deadline);
        return rgba;
    }

    private static byte[] toRgba(CgVp8Decoder f) {
        int width = f.width, height = f.height, chroma = f.stride / 2;
        int chromaWidth = width + 1 >> 1, chromaHeight = height + 1 >> 1;
        byte[] rgba = new byte[width * height * 4];
        for (int row = 0, o = 0; row < height; row++) {
            // Each chroma sample is nearest two rows of luma; the other of the pair weighs a quarter
            int near, far;
            if (row == 0 || row == height - 1 && (height & 1) == 0) {
                near = far = row == 0 ? 0 : chromaHeight - 1;
            } else if ((row & 1) != 0) {
                near = row >> 1;
                far = near + 1;
            } else {
                near = row >> 1;
                far = near - 1;
            }
            int n = near * chroma, a = far * chroma, line = row * f.stride;
            for (int x = 0; x < width; x++, o += 4) {
                int i = x >> 1;
                int j = Math.max(0, Math.min(chromaWidth - 1, (x & 1) != 0 ? i + 1 : i - 1));
                int u = upsample(f.u, n + i, n + j, a + i, a + j);
                int v = upsample(f.v, n + i, n + j, a + i, a + j);
                int y = (f.y[line + x] & 0xFF) * 19077 >> 8;
                rgba[o] = clip(y + (v * 26149 >> 8) - 14234);
                rgba[o + 1] = clip(y - (u * 6419 >> 8) - (v * 13320 >> 8) + 8708);
                rgba[o + 2] = clip(y + (u * 33050 >> 8) - 17685);
                rgba[o + 3] = (byte) 0xFF;
            }
        }
        return rgba;
    }

    private static int upsample(byte[] plane, int near, int side, int far, int corner) {
        return 9 * (plane[near] & 0xFF) + 3 * (plane[side] & 0xFF) + 3 * (plane[far] & 0xFF)
                + (plane[corner] & 0xFF) + 8 >> 4;
    }

    private static byte clip(int value) {
        value >>= 6;
        return (byte) (value < 0 ? 0 : value > 255 ? 255 : value);
    }

    /** The ALPH chunk: raw or lossless bytes, each a difference from a neighbour by the chunk's filter. */
    private static void alpha(byte[] file, CgWebpContainer.Part part, byte[] rgba, CgDecodeRequest request,
                              long deadline) throws CgImageException, CgVp8lBits.Broken {
        int width = part.width, height = part.height, from = part.alpha;
        if (from >= part.alphaEnd) throw new CgVp8lBits.Broken("an empty alpha chunk");
        int info = file[from] & 0xFF;
        int filter = info >> 2 & 3, compression = info & 3;
        if ((info >> 4 & 3) > 1 || compression > 1) throw new CgVp8lBits.Broken("an alpha chunk this does not read");
        byte[] plane = new byte[width * height];
        if (compression == 0) {
            if (part.alphaEnd - from - 1 < plane.length) throw new CgVp8lBits.Broken("the alpha ends early");
            System.arraycopy(file, from + 1, plane, 0, plane.length);
        } else {
            int[] argb = new CgVp8lDecoder(file, from + 1, part.alphaEnd, request, deadline)
                    .decode(width, height, true);
            for (int i = 0; i < plane.length; i++) plane[i] = (byte) (argb[i] >> 8);
        }
        for (int y = 0, i = 0; y < height; y++) {
            for (int x = 0; x < width; x++, i++) {
                int predicted = 0;
                if (filter != 0 && i != 0) {
                    // On the first row and column every filter takes the one neighbour there is
                    if (y == 0) {
                        predicted = rgba[(i - 1) * 4 + 3] & 0xFF;
                    } else if (x == 0) {
                        predicted = rgba[(i - width) * 4 + 3] & 0xFF;
                    } else {
                        int left = rgba[(i - 1) * 4 + 3] & 0xFF, top = rgba[(i - width) * 4 + 3] & 0xFF;
                        predicted = filter == 1 ? left : filter == 2 ? top
                                : Math.max(0, Math.min(255, left + top - (rgba[(i - width - 1) * 4 + 3] & 0xFF)));
                    }
                }
                rgba[i * 4 + 3] = (byte) (predicted + plane[i]);
            }
        }
    }
}
