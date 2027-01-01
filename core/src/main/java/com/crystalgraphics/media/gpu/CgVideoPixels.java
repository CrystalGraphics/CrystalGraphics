package com.crystalgraphics.media.gpu;

import com.crystalgraphics.media.video.CgVideoFrame;

import java.nio.ByteBuffer;

/**
 * A decoded frame as RGBA bytes on the CPU, at any size: what {@code yuv.shader} draws, for a picture that leaves the
 * GPU's side (a copied frame, a thumbnail). Playing video never comes through here.
 *
 * <pre>{@code
 * byte[] whole = CgVideoPixels.rgba(frame, frame.width(), frame.height());
 * byte[] small = CgVideoPixels.rgba(frame, 160, 90);    // each pixel four taps over what it covers
 * }</pre>
 */
public final class CgVideoPixels {

    private CgVideoPixels() {
    }

    /** {@code width x height} RGBA rows, the top one first. The frame is only read. */
    public static byte[] rgba(CgVideoFrame frame, int width, int height) {
        float[] rows = new float[12];
        CgVideoColour.rows(frame, rows);
        ByteBuffer pixels = frame.pixels();
        boolean wide = frame.bitDepth() > 8, pair = frame.semiPlanar(), alpha = frame.planes() > 3;
        float top = (1 << frame.bitDepth()) - 1;
        int sourceWidth = frame.width(), sourceHeight = frame.height();
        int chromaWidth = frame.planeWidth(1), chromaHeight = frame.planeHeight(1);
        // As the shader sites it: left-sited chroma is a quarter texel right of the middle, top-left a quarter down too
        float siteX = chromaWidth < sourceWidth && frame.chromaLocation() != 2 ? 0.25f : 0;
        float siteY = chromaHeight < sourceHeight && frame.chromaLocation() == 3 ? 0.25f : 0;
        int transfer = frame.transfer() == 16 ? 1 : frame.transfer() == 18 ? 2 : 0;
        boolean wideGamut = frame.primaries() == 9;
        // One tap a pixel at the frame's own size or above, four where it shrinks
        int turn = frame.rotation() / 90;
        int taps = width < frame.displayWidth() || height < frame.displayHeight() ? 2 : 1;
        byte[] out = new byte[width * height * 4];
        float[] rgb = new float[3];
        for (int y = 0, at = 0; y < height; y++) {
            for (int x = 0; x < width; x++, at += 4) {
                float l = 0, u = 0, v = 0, a = 0;
                for (int j = 0; j < taps; j++) {
                    for (int i = 0; i < taps; i++) {
                        float across = (x + (i + 0.5f) / taps) / width, down = (y + (j + 0.5f) / taps) / height;
                        // The stored texel a shown one is, as yuv.shader turns it
                        float s = turn == 1 ? down : turn == 2 ? 1 - across : turn == 3 ? 1 - down : across;
                        float t = turn == 1 ? 1 - across : turn == 2 ? 1 - down : turn == 3 ? across : down;
                        float lx = s * sourceWidth, ly = t * sourceHeight;
                        float line = sample(pixels, frame, 0, 1, 0, lx, ly, wide);
                        if (frame.interlaced()) line = weave(line, sample(pixels, frame, 0, 1, 0, lx, ly - 1, wide),
                                sample(pixels, frame, 0, 1, 0, lx, ly + 1, wide), top);
                        l += line;
                        float cx = s * chromaWidth + siteX, cy = t * chromaHeight + siteY;
                        u += sample(pixels, frame, 1, pair ? 2 : 1, 0, cx, cy, wide);
                        v += pair ? sample(pixels, frame, 1, 2, 1, cx, cy, wide) : sample(pixels, frame, 2, 1, 0, cx, cy, wide);
                        a += alpha ? sample(pixels, frame, 3, 1, 0, s * sourceWidth, t * sourceHeight, wide) : top;
                    }
                }
                // The rows take samples as stored, as the shader reads them; only alpha is a fraction
                l /= taps * taps;
                u /= taps * taps;
                v /= taps * taps;
                for (int c = 0; c < 3; c++) {
                    rgb[c] = rows[c * 4] * l + rows[c * 4 + 1] * u + rows[c * 4 + 2] * v + rows[c * 4 + 3];
                }
                if (transfer != 0) toneMap(rgb, transfer, wideGamut);
                out[at] = unorm(rgb[0]);
                out[at + 1] = unorm(rgb[1]);
                out[at + 2] = unorm(rgb[2]);
                out[at + 3] = unorm(a / (top * taps * taps));
            }
        }
        return out;
    }

    /** A luma sample of woven fields, blended with the lines around it where it combs: {@code yuv.shader}'s. */
    private static float weave(float line, float above, float below, float top) {
        boolean combed = (line - above) * (line - below) / (top * top) > 0.0016f;
        return combed ? 0.5f * line + 0.25f * (above + below) : line;
    }

    /** Bilinear at {@code (x, y)} in the plane's texels, clamped to its edge; a sample as stored. */
    private static float sample(ByteBuffer pixels, CgVideoFrame frame, int plane, int channels, int channel,
                                float x, float y, boolean wide) {
        int width = frame.planeWidth(plane), height = frame.planeHeight(plane);
        x -= 0.5f;
        y -= 0.5f;
        int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y);
        float fx = x - x0, fy = y - y0;
        int x1 = Math.max(0, Math.min(width - 1, x0 + 1)), y1 = Math.max(0, Math.min(height - 1, y0 + 1));
        x0 = Math.max(0, Math.min(width - 1, x0));
        y0 = Math.max(0, Math.min(height - 1, y0));
        float above = texel(pixels, frame, plane, channels, channel, x0, y0, wide) * (1 - fx)
                + texel(pixels, frame, plane, channels, channel, x1, y0, wide) * fx;
        float below = texel(pixels, frame, plane, channels, channel, x0, y1, wide) * (1 - fx)
                + texel(pixels, frame, plane, channels, channel, x1, y1, wide) * fx;
        return above * (1 - fy) + below * fy;
    }

    private static int texel(ByteBuffer pixels, CgVideoFrame frame, int plane, int channels, int channel, int x, int y,
                             boolean wide) {
        int bytes = wide ? 2 : 1;
        int at = frame.planeOffset(plane) + ((y * frame.planeWidth(plane) + x) * channels + channel) * bytes;
        int low = pixels.get(at) & 0xFF;
        return wide ? low | (pixels.get(at + 1) & 0xFF) << 8 : low;
    }

    private static void toneMap(float[] rgb, int transfer, boolean wideGamut) {
        double r = Math.max(0, Math.min(1, rgb[0])), g = Math.max(0, Math.min(1, rgb[1]));
        double b = Math.max(0, Math.min(1, rgb[2]));
        if (transfer == 1) {
            r = pq(r);
            g = pq(g);
            b = pq(b);
        } else {
            r = hlg(r);
            g = hlg(g);
            b = hlg(b);
            double gain = 1000 * Math.pow(Math.max(0.2627 * r + 0.6780 * g + 0.0593 * b, 1e-6), 0.2);
            r *= gain;
            g *= gain;
            b *= gain;
        }
        r /= 203;
        g /= 203;
        b /= 203;
        if (wideGamut) {
            double wr = 1.6605 * r - 0.5876 * g - 0.0728 * b;
            double wg = -0.1246 * r + 1.1329 * g - 0.0083 * b;
            b = -0.0182 * r - 0.1006 * g + 1.1187 * b;
            r = wr;
            g = wg;
        }
        double peak = Math.max(Math.max(r, g), Math.max(b, 1e-6)), knee = 0.75;
        if (peak > knee) {
            double scale = (knee + (1 - knee) * (1 - Math.exp((knee - peak) / (1 - knee)))) / peak;
            r *= scale;
            g *= scale;
            b *= scale;
        }
        rgb[0] = srgb(r);
        rgb[1] = srgb(g);
        rgb[2] = srgb(b);
    }

    private static double pq(double v) {
        double p = Math.pow(v, 1 / 78.84375);
        return 10000 * Math.pow(Math.max(p - 0.8359375, 0) / (18.8515625 - 18.6875 * p), 1 / 0.1593017578125);
    }

    private static double hlg(double v) {
        return v < 0.5 ? v * v / 3 : (Math.exp((v - 0.55991073) / 0.17883277) + 0.28466892) / 12;
    }

    private static float srgb(double c) {
        c = Math.max(0, Math.min(1, c));
        return (float) (c < 0.0031308 ? c * 12.92 : 1.055 * Math.pow(c, 1 / 2.4) - 0.055);
    }

    private static byte unorm(float v) {
        return (byte) (Math.max(0, Math.min(1, v)) * 255 + 0.5f);
    }
}
