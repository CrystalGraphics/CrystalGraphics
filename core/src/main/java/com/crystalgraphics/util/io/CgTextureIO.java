package com.crystalgraphics.util.io;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.media.image.codec.CgImageFormat;
import com.github.bsideup.jabel.Desugar;


import javax.imageio.ImageIO;

import java.util.Arrays;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.Raster;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Static helper for loading image files into direct {@link ByteBuffer}s,
 * preserving the source image's native channel count.
 *
 * <p>Path resolution is delegated entirely to {@link CgIO#openStream(String)}.
 * Supported channel counts: 1 (grayscale), 3 (RGB), 4 (RGBA). The returned
 * {@link CgImageData} carries the actual {@code channels} value so callers can
 * derive the correct {@code GL_RED / GL_RGB / GL_RGBA} upload format without
 * hard-coding assumptions. Rows top first ({@link #FOLLOW_MC_CONVENTION}, Minecraft's), else bottom first.</p>
 *
 * <p>GIF and WebP are read by {@link CgImageCodecs} as 4 channels, an animation's first frame; the rest by
 * {@code ImageIO}.</p>
 *
 * <p>Returns {@code null} on any failure (logged at WARNING).</p>
 */
public final class CgTextureIO {

    private static final Logger LOGGER = Logger.getLogger(CgTextureIO.class.getName());
    public static boolean FOLLOW_MC_CONVENTION = true;
    /** Bytes enough to tell a format by. */
    private static final int HEAD = 64;

    private CgTextureIO() {
        // no instances
    }

    /**
     * Loads an image, decodes it, and returns a direct RGBA {@link ByteBuffer}
     * along with width/height. Returns {@code null} on failure.
     *
     * @param path asset path
     * @return decoded image + dimensions, or {@code null} on failure
     */
    public static CgImageData load(String path) {
        InputStream in = CgIO.openStream(path);
        if (in == null) {
            LOGGER.log(Level.WARNING, "CgTextureIO: failed to open stream for path " + path);
            return null;
        }

        try (BufferedInputStream stream = new BufferedInputStream(in)) {
            stream.mark(HEAD);
            byte[] head = new byte[HEAD];
            int read = 0;
            for (int n; read < HEAD && (n = stream.read(head, read, HEAD - read)) >= 0; ) read += n;
            stream.reset();
            CgImageFormat format = CgImageFormat.sniff(ByteBuffer.wrap(head, 0, read));
            if (format == CgImageFormat.GIF || format == CgImageFormat.WEBP || format == CgImageFormat.AVIF
                    || format == CgImageFormat.ICO || format == CgImageFormat.JXL) {
                return firstFrame(stream, path);
            }
            BufferedImage src = ImageIO.read(stream);
            if (src == null) {
                LOGGER.log(Level.WARNING, "CgTextureIO: ImageIO returned null for path " + path);
                return null;
            }
            return convertNative(src);
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "CgTextureIO: error decoding " + path, t);
            return null;
        }
    }

    private static CgImageData firstFrame(InputStream in, String path) throws IOException {
        CgDecodeRequest request = CgDecodeRequest.of(path);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) >= 0; ) {
            bytes.write(buffer, 0, n);
            if (bytes.size() > request.caps().maxEncodedBytes()) throw new IOException("over the encoded byte cap");
        }
        try (CgFrameReader frames = CgImageCodecs.open(bytes.toByteArray(), request)) {
            if (!frames.next()) throw new IOException("no frame: " + frames.problem());
            int width = frames.info().width(), height = frames.info().height(), row = width * 4;
            ByteBuffer pixels = ByteBuffer.allocateDirect(row * height).order(ByteOrder.nativeOrder());
            for (int i = 0; i < height; i++) {
                pixels.put(frames.pixels(), (FOLLOW_MC_CONVENTION ? i : height - 1 - i) * row, row);
            }
            pixels.flip();
            return new CgImageData(pixels, width, height, 4);
        }
    }

    /**
     * {@code src} as 4 channels with straight alpha, rows top first whatever the convention, a gray picture's samples
     * as stored.
     *
     * <pre>{@code
     * CgImageData picture = CgTextureIO.rgba(ImageIO.read(stream));
     * }</pre>
     */
    public static CgImageData rgba(BufferedImage src) {
        int w = src.getWidth(), h = src.getHeight();
        boolean gray = src.getColorModel().getColorSpace().getType() == ColorSpace.TYPE_GRAY;
        ByteBuffer buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            if (gray) grayRow(src, y, row);
            else src.getRGB(0, y, w, 1, row, 0, w);
            writeRowToBuffer(buf, row, w, 4);
        }
        buf.flip();
        return new CgImageData(buf, w, h, 4);
    }

    /**
     * Converts a {@link BufferedImage} into a direct {@link ByteBuffer} preserving
     * the source's native channel count (1 = grayscale, 3 = RGB, 4 = RGBA).
     * Rows top first unless {@link #FOLLOW_MC_CONVENTION} is off. Always 8-bit per channel (GL_UNSIGNED_BYTE).
     */
    static CgImageData convertNative(BufferedImage src) {
        int w = src.getWidth();
        int h = src.getHeight();
        int channels = determineChannelCount(src.getColorModel());
        // getRGB converts a gray image from linear gray to sRGB (a stored 85 reads as 156): its samples are read as stored
        boolean gray = src.getColorModel().getColorSpace().getType() == ColorSpace.TYPE_GRAY;

        ByteBuffer buf = ByteBuffer.allocateDirect(w * h * channels).order(ByteOrder.nativeOrder());
        int[] rowPixels = new int[w];

        for (int i = 0; i < h; i++) {
            // Determine which row to read based on the Y-axis convention
            int y = FOLLOW_MC_CONVENTION ? i : (h - 1 - i);

            // Extract directly into our reusable row array
            if (gray) grayRow(src, y, rowPixels);
            else src.getRGB(0, y, w, 1, rowPixels, 0, w);

            // Write the converted bytes to the buffer
            writeRowToBuffer(buf, rowPixels, w, channels);
        }

        buf.flip();
        return new CgImageData(buf, w, h, channels);
    }

    /**
     * One row of a gray image as ARGB, each sample as stored, as stb_image (Minecraft's decoder) reads it: the second
     * band, where there is one (an alpha channel or a {@code tRNS} colour), is alpha.
     */
    private static void grayRow(BufferedImage src, int y, int[] out) {
        Raster raster = src.getRaster();
        ColorModel cm = src.getColorModel();
        int bands = raster.getNumBands();
        int grayBits = cm.getComponentSize(0), alphaBits = bands > 1 ? cm.getComponentSize(1) : 8;
        for (int x = 0; x < out.length; x++) {
            int g = to8(raster.getSample(x, y, 0), grayBits);
            int a = bands > 1 ? to8(raster.getSample(x, y, 1), alphaBits) : 255;
            out[x] = a << 24 | g << 16 | g << 8 | g;
        }
    }

    // A sample of `bits` bits as 8: a 16-bit one's high byte, a 1-, 2- or 4-bit one spread over 0-255
    private static int to8(int sample, int bits) {
        if (bits == 8) return sample;
        if (bits > 8) return sample >>> (bits - 8);
        return sample * 255 / ((1 << bits) - 1);
    }

    /**
     * Determines the target channel count based on the source image's ColorModel.
     */
    private static int determineChannelCount(ColorModel cm) {
        if (cm.getNumColorComponents() == 1 && !cm.hasAlpha()) {
            return 1;
        } else if (!cm.hasAlpha()) {
            return 3;
        }
        return 4;
    }

    /**
     * Parses ARGB integers and writes the requested channels directly into the ByteBuffer.
     */
    private static void writeRowToBuffer(ByteBuffer buf, int[] rowPixels, int width, int channels) {
        if (channels == 4) {
            for (int x = 0; x < width; x++) {
                int p = rowPixels[x];
                buf.put((byte) ((p >> 16) & 0xFF)); // R
                buf.put((byte) ((p >> 8) & 0xFF));  // G
                buf.put((byte) (p & 0xFF));         // B
                buf.put((byte) ((p >> 24) & 0xFF)); // A
            }
        } else if (channels == 3) {
            for (int x = 0; x < width; x++) {
                int p = rowPixels[x];
                buf.put((byte) ((p >> 16) & 0xFF)); // R
                buf.put((byte) ((p >> 8) & 0xFF));  // G
                buf.put((byte) (p & 0xFF));         // B
            }
        } else {
            // Grayscale: In ARGB space, R=G=B, so we just grab the Red channel
            for (int x = 0; x < width; x++) {
                buf.put((byte) ((rowPixels[x] >> 16) & 0xFF));
            }
        }
    }
    /**
     * An RGBA picture at {@code width} x {@code height}, each pixel the average of the area it covers, colour weighted by
     * alpha so a transparent pixel's colour does not bleed into an edge.
     *
     * <pre>{@code
     * CgImageData half = CgTextureIO.resize(picture, picture.width() / 2, picture.height() / 2, false);
     * CgImageData texels = CgTextureIO.resize(picture, 32, 32, true);    // colour times alpha, for a texture
     * }</pre>
     *
     * <ul>
     *   <li>{@code source} is 4 channels with straight alpha; anything else throws.</li>
     *   <li>Meant for shrinking: enlarging gives hard pixel edges.</li>
     * </ul>
     */
    public static CgImageData resize(CgImageData source, int width, int height, boolean premultiplied) {
        if (source.channels() != 4) throw new IllegalArgumentException("not RGBA: " + source.channels() + " channels");
        ByteBuffer out = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder());
        resize(source.pixels(), source.width(), source.height(), out, width, height, premultiplied);
        return new CgImageData(out, width, height, 4);
    }

    /**
     * The same, from {@code in}'s {@code sw x sh} RGBA8 pixels into {@code out}'s first {@code width * height * 4}
     * bytes, both read by index; allocates nothing.
     */
    public static void resize(ByteBuffer in, int sw, int sh, ByteBuffer out, int width, int height,
                              boolean premultiplied) {
        // A box filter in whole numbers, spans in 16ths of a source pixel: whole rows are summed first, which the
        // compiler vectorises, then each result pixel takes its span of the sum. Large animations run it every frame
        byte[] row = new byte[sw * 4];
        int[] weighted = new int[sw * 4];       // colour times alpha, and alpha
        int[] sum = new int[sw * 4];
        byte[] line = new byte[width * 4];
        int[] from = new int[width + 1];
        for (int x = 0; x <= width; x++) from[x] = (int) (((long) x * sw << 4) / width);
        ByteBuffer read = in.duplicate();
        ByteBuffer write = out.duplicate();
        write.clear();
        int held = -1;
        for (int y = 0; y < height; y++) {
            int top = (int) (((long) y * sh << 4) / height), bottom = (int) (((long) (y + 1) * sh << 4) / height);
            Arrays.fill(sum, 0);
            for (int sy = top >> 4; sy << 4 < bottom; sy++) {
                // A row that straddles two lines of the result is read once
                if (sy != held) {
                    read.clear();
                    read.position(sy * sw * 4);
                    read.get(row);
                    weigh(row, weighted);
                    held = sy;
                }
                int part = Math.min(bottom, (sy + 1) << 4) - Math.max(top, sy << 4);
                for (int k = 0; k < sum.length; k++) sum[k] += weighted[k] * part;
            }
            for (int x = 0, o = 0; x < width; x++, o += 4) {
                int left = from[x], right = from[x + 1];
                long r = 0, g = 0, b = 0, a = 0;
                for (int sx = left >> 4; sx << 4 < right; sx++) {
                    int p = sx * 4;
                    long part = Math.min(right, (sx + 1) << 4) - Math.max(left, sx << 4);
                    r += sum[p] * part;
                    g += sum[p + 1] * part;
                    b += sum[p + 2] * part;
                    a += sum[p + 3] * part;
                }
                long total = (long) (right - left) * (bottom - top);
                long colour = premultiplied ? total * 255 : a;
                // One reciprocal, where three integer divisions a pixel dominate
                double per = colour == 0 ? 0 : 1.0 / colour;
                line[o] = (byte) (r * per + 0.5);
                line[o + 1] = (byte) (g * per + 0.5);
                line[o + 2] = (byte) (b * per + 0.5);
                line[o + 3] = (byte) ((double) a / total + 0.5);
            }
            write.put(line);
        }
    }

    private static void weigh(byte[] row, int[] into) {
        for (int p = 0; p < row.length; p += 4) {
            int a = row[p + 3] & 0xFF;
            into[p] = (row[p] & 0xFF) * a;
            into[p + 1] = (row[p + 1] & 0xFF) * a;
            into[p + 2] = (row[p + 2] & 0xFF) * a;
            into[p + 3] = a;
        }
    }

    /**
     * Decoded image: direct {@link ByteBuffer} + dimensions + channel count (1, 3, or 4).
     * Pixels are 8-bit, tightly packed, rows top first ({@link #FOLLOW_MC_CONVENTION}).
     */
    @Desugar
    public record CgImageData(ByteBuffer pixels, int width, int height, int channels) {
    }
}
