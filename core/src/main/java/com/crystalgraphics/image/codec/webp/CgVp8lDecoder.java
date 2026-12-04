package com.crystalgraphics.image.codec.webp;

import com.crystalgraphics.image.codec.CgDecodeRequest;
import com.crystalgraphics.image.codec.CgImageException;
import com.crystalgraphics.image.codec.CgImageFormat;

/**
 * Lossless WebP (VP8L): a picture of ARGB pixels, from prefix codes, back references, a colour cache and four
 * reversible transforms.
 *
 * <p>Ported from the {@code image-webp} crate 0.2.4 ({@code lossless.rs}, {@code lossless_transform.rs}), MIT or
 * Apache-2.0. Where it differs from libwebp, as libwebp does: a predictor is its low four bits, and 14 and 15 are
 * opaque black.</p>
 *
 * <p>One instance decodes one stream.</p>
 */
final class CgVp8lDecoder {

    private static final int[] CODE_LENGTH_ORDER =
            {17, 18, 0, 1, 2, 3, 4, 5, 16, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15};

    /** Short distances name a pixel near by: its x and y offset. */
    private static final byte[] NEAR = {
            0, 1, 1, 0, 1, 1, -1, 1, 0, 2, 2, 0, 1, 2, -1, 2, 2, 1, -2, 1, 2, 2, -2, 2, 0, 3, 3, 0, 1, 3, -1, 3,
            3, 1, -3, 1, 2, 3, -2, 3, 3, 2, -3, 2, 0, 4, 4, 0, 1, 4, -1, 4, 4, 1, -4, 1, 3, 3, -3, 3, 2, 4, -2, 4,
            4, 2, -4, 2, 0, 5, 3, 4, -3, 4, 4, 3, -4, 3, 5, 0, 1, 5, -1, 5, 5, 1, -5, 1, 2, 5, -2, 5, 5, 2, -5, 2,
            4, 4, -4, 4, 3, 5, -3, 5, 5, 3, -5, 3, 0, 6, 6, 0, 1, 6, -1, 6, 6, 1, -6, 1, 2, 6, -2, 6, 6, 2, -6, 2,
            4, 5, -4, 5, 5, 4, -5, 4, 3, 6, -3, 6, 6, 3, -6, 3, 0, 7, 7, 0, 1, 7, -1, 7, 5, 5, -5, 5, 7, 1, -7, 1,
            4, 6, -4, 6, 6, 4, -6, 4, 2, 7, -2, 7, 7, 2, -7, 2, 3, 7, -3, 7, 7, 3, -7, 3, 5, 6, -5, 6, 6, 5, -6, 5,
            8, 0, 4, 7, -4, 7, 7, 4, -7, 4, 8, 1, 8, 2, 6, 6, -6, 6, 8, 3, 5, 7, -5, 7, 7, 5, -7, 5, 8, 4, 6, 7,
            -6, 7, 7, 6, -7, 6, 8, 5, 7, 7, -7, 7, 8, 6, 8, 7};

    private static final int PREDICTOR = 0, COLOUR = 1, SUBTRACT_GREEN = 2, INDEXING = 3;

    private final CgVp8lBits bits;
    private final CgDecodeRequest request;
    private final long deadline;
    /** Table entries left to build: a stream's meta codes must not cost more memory than the caps allow. */
    private long tableBudget;

    private final int[] order = new int[4];
    private final int[] sizeBits = new int[4];
    private final int[][] transformData = new int[4][];
    private int transforms;
    private int seen;

    CgVp8lDecoder(byte[] file, int from, int to, CgDecodeRequest request, long deadline) {
        this.bits = new CgVp8lBits(file, from, to);
        this.request = request;
        this.deadline = deadline;
        this.tableBudget = Math.max(1L << 20, request.caps().maxDecodedBytes() / 4);
    }

    /** The stream's 5-byte header: {@code {width, height}}. */
    static int[] header(byte[] file, int from, int to) throws CgVp8lBits.Broken {
        CgVp8lBits bits = new CgVp8lBits(file, from, to);
        if (bits.read(8) != 0x2F) throw new CgVp8lBits.Broken("not a lossless stream");
        int width = bits.read(14) + 1, height = bits.read(14) + 1;
        bits.read(1);
        if (bits.read(3) != 0) throw new CgVp8lBits.Broken("a lossless version this does not read");
        return new int[]{width, height};
    }

    /**
     * The picture as ARGB, row by row. With {@code headerless} (a compressed alpha plane) the stream starts at its
     * transforms; otherwise its header must say {@code width} by {@code height}.
     */
    int[] decode(int width, int height, boolean headerless) throws CgImageException, CgVp8lBits.Broken {
        if (!headerless) {
            bits.read(8);
            int w = bits.read(14) + 1, h = bits.read(14) + 1;
            bits.read(4);
            if (w != width || h != height) throw new CgVp8lBits.Broken("a stream of " + w + "x" + h);
        }
        int packed = readTransforms(width, height);
        int[] pixels = stream(packed, height, true);
        int current = packed;
        for (int t = transforms - 1; t >= 0; t--) {
            int type = order[t];
            request.checkpoint(CgImageFormat.WEBP, deadline);
            switch (type) {
                case PREDICTOR:
                    predict(pixels, current, height, sizeBits[type], transformData[type]);
                    break;
                case COLOUR:
                    recolour(pixels, current, height, sizeBits[type], transformData[type]);
                    break;
                case SUBTRACT_GREEN:
                    for (int i = 0; i < pixels.length; i++) {
                        int p = pixels[i], green = p >> 8 & 0xFF;
                        pixels[i] = p & 0xFF00FF00 | (p & 0x00FF00FF) + (green << 16 | green) & 0x00FF00FF;
                    }
                    break;
                default:
                    pixels = unindex(pixels, width, height, sizeBits[type], transformData[type]);
                    current = width;
            }
        }
        return pixels;
    }

    private static int subsample(int size, int bits) {
        return size + (1 << bits) - 1 >> bits;
    }

    /** Reads the transforms and returns the width the pixels are coded at. */
    private int readTransforms(int width, int height) throws CgImageException, CgVp8lBits.Broken {
        int coded = width;
        while (bits.read(1) == 1) {
            int type = bits.read(2);
            if ((seen & 1 << type) != 0) throw new CgVp8lBits.Broken("a transform twice");
            seen |= 1 << type;
            order[transforms++] = type;
            if (type == PREDICTOR || type == COLOUR) {
                int size = bits.read(3) + 2;
                sizeBits[type] = size;
                transformData[type] = stream(subsample(coded, size), subsample(height, size), false);
            } else if (type == INDEXING) {
                int colours = bits.read(8) + 1;
                int[] table = stream(colours, 1, false);
                // Coded as differences from the colour before
                for (int i = 1; i < colours; i++) table[i] = add(table[i], table[i - 1]);
                int packing = colours <= 2 ? 3 : colours <= 4 ? 2 : colours <= 16 ? 1 : 0;
                sizeBits[type] = packing;
                transformData[type] = table;
                coded = subsample(coded, packing);
            }
        }
        return coded;
    }

    /** One entropy coded picture: the main one, or a transform's or the meta codes' own. */
    private int[] stream(int width, int height, boolean main) throws CgImageException, CgVp8lBits.Broken {
        int cacheBits = 0;
        if (bits.read(1) == 1) {
            cacheBits = bits.read(4);
            if (cacheBits < 1 || cacheBits > 11) throw new CgVp8lBits.Broken("a colour cache of " + cacheBits + " bits");
        }
        int metaBits = 0, metaWidth = 1, groups = 1;
        int[] meta = null;
        if (main && bits.read(1) == 1) {
            metaBits = bits.read(3) + 2;
            metaWidth = subsample(width, metaBits);
            meta = stream(metaWidth, subsample(height, metaBits), false);
            for (int i = 0; i < meta.length; i++) {
                meta[i] = meta[i] >>> 8 & 0xFFFF;
                if (meta[i] >= groups) groups = meta[i] + 1;
            }
        }
        int[][][] codes = new int[groups][5][];
        int green = 256 + 24 + (cacheBits == 0 ? 0 : 1 << cacheBits);
        for (int g = 0; g < groups; g++) {
            if ((g & 63) == 0) request.checkpoint(CgImageFormat.WEBP, deadline);
            for (int channel = 0; channel < 5; channel++) {
                codes[g][channel] = code(channel == 0 ? green : channel == 4 ? 40 : 256);
                tableBudget -= codes[g][channel].length + 8;
                if (tableBudget < 0) throw new CgVp8lBits.Broken("more prefix codes than its caps allow");
            }
        }
        return pixels(width, height, cacheBits, meta, metaBits, metaWidth, codes);
    }

    /** One prefix code's table, from either of the two ways it is written. */
    private int[] code(int alphabet) throws CgVp8lBits.Broken {
        int[] lengths = new int[alphabet];
        if (bits.read(1) == 1) {
            int symbols = bits.read(1) + 1;
            int first = bits.read(bits.read(1) == 1 ? 8 : 1);
            if (first >= alphabet) throw new CgVp8lBits.Broken("a symbol outside its alphabet");
            lengths[first] = 1;
            if (symbols == 2) {
                int second = bits.read(8);
                if (second >= alphabet) throw new CgVp8lBits.Broken("a symbol outside its alphabet");
                lengths[second] = 1;
            }
            return CgVp8lBits.table(lengths);
        }
        int[] meta = new int[19];
        int count = 4 + bits.read(4);
        for (int i = 0; i < count; i++) meta[CODE_LENGTH_ORDER[i]] = bits.read(3);
        int[] table = CgVp8lBits.table(meta);
        int limit = alphabet;
        if (bits.read(1) == 1) {
            limit = 2 + bits.read(2 + 2 * bits.read(3));
            if (limit > alphabet) throw new CgVp8lBits.Broken("more code lengths than symbols");
        }
        int previous = 8;
        for (int symbol = 0; symbol < alphabet && limit-- > 0; ) {
            bits.fill();
            int value = bits.symbol(table);
            if (value < 16) {
                lengths[symbol++] = value;
                if (value != 0) previous = value;
            } else {
                int repeat = value == 16 ? 3 + bits.read(2) : value == 17 ? 3 + bits.read(3) : 11 + bits.read(7);
                if (symbol + repeat > alphabet) throw new CgVp8lBits.Broken("code lengths past the alphabet");
                int length = value == 16 ? previous : 0;
                while (repeat-- > 0) lengths[symbol++] = length;
            }
        }
        return CgVp8lBits.table(lengths);
    }

    private int[] pixels(int width, int height, int cacheBits, int[] meta, int metaBits, int metaWidth,
                         int[][][] codes) throws CgImageException, CgVp8lBits.Broken {
        int total = width * height;
        int[] out = new int[total];
        int[] cache = cacheBits == 0 ? null : new int[1 << cacheBits];
        int shift = 32 - cacheBits;
        int mask = (1 << metaBits) - 1;
        int[][] group = codes[0];
        int index = 0, blockEnd = 0, checkAt = 0;
        while (index < total) {
            bits.fill();
            if (index >= blockEnd) {
                if (index >= checkAt) {
                    request.checkpoint(CgImageFormat.WEBP, deadline);
                    checkAt = index + 16384;
                }
                // One group of codes holds to the end of its meta block, or of the row without them
                int x = index % width, y = index / width;
                blockEnd = y * width + (meta == null ? width : Math.min(x | mask, width - 1) + 1);
                if (meta != null) group = codes[meta[(y >> metaBits) * metaWidth + (x >> metaBits)]];
            }
            int code = bits.symbol(group[0]);
            if (code < 256) {
                int red = bits.symbol(group[1]);
                int blue = bits.symbol(group[2]);
                bits.fill();
                int pixel = bits.symbol(group[3]) << 24 | red << 16 | code << 8 | blue;
                out[index++] = pixel;
                if (cache != null) cache[0x1E35A7BD * pixel >>> shift] = pixel;
            } else if (code < 256 + 24) {
                int length = prefixed(code - 256);
                bits.fill();
                int symbol = bits.symbol(group[4]);
                bits.fill();
                int distance = distance(width, prefixed(symbol));
                if (index < distance || total - index < length) {
                    throw new CgVp8lBits.Broken("a back reference outside the picture");
                }
                if (distance >= length) {
                    System.arraycopy(out, index - distance, out, index, length);
                } else {
                    for (int i = 0; i < length; i++) out[index + i] = out[index + i - distance];
                }
                if (cache != null) {
                    for (int i = index; i < index + length; i++) cache[0x1E35A7BD * out[i] >>> shift] = out[i];
                }
                index += length;
            } else {
                // The alphabet is only this long when there is a cache
                out[index++] = cache[code - 280];
            }
        }
        return out;
    }

    /** A length or distance: a prefix symbol and its extra bits. */
    private int prefixed(int symbol) throws CgVp8lBits.Broken {
        if (symbol < 4) return symbol + 1;
        int extra = symbol - 2 >> 1;
        int offset = 2 + (symbol & 1) << extra;
        return offset + bits.read(extra) + 1;
    }

    private static int distance(int width, int code) {
        if (code > 120) return code - 120;
        return Math.max(1, NEAR[(code - 1) * 2] + NEAR[(code - 1) * 2 + 1] * width);
    }

    /** Per channel addition, each wrapping. */
    private static int add(int a, int b) {
        return (a & 0xFF00FF00) + (b & 0xFF00FF00) & 0xFF00FF00 | (a & 0x00FF00FF) + (b & 0x00FF00FF) & 0x00FF00FF;
    }

    /** Per channel mean, rounded down. */
    private static int average(int a, int b) {
        return (((a ^ b) & 0xFEFEFEFE) >>> 1) + (a & b);
    }

    private static int clamp(int value) {
        return value < 0 ? 0 : value > 255 ? 255 : value;
    }

    private static void predict(int[] out, int width, int height, int size, int[] modes) {
        // The first row follows its left neighbour, the first column the one above
        out[0] = add(out[0], 0xFF000000);
        for (int x = 1; x < width; x++) out[x] = add(out[x], out[x - 1]);
        int blocks = subsample(width, size);
        for (int y = 1; y < height; y++) {
            int row = y * width;
            out[row] = add(out[row], out[row - width]);
            for (int block = 0; block < blocks; block++) {
                int mode = modes[(y >> size) * blocks + block] >> 8 & 0xF;
                int to = row + Math.min((block + 1) << size, width);
                for (int p = row + Math.max(block << size, 1); p < to; p++) {
                    // Past the row's end, "above right" is this row's first pixel
                    int left = out[p - 1], top = out[p - width], topLeft = out[p - width - 1];
                    int topRight = out[p - width + 1];
                    int predicted;
                    switch (mode) {
                        case 1:
                            predicted = left;
                            break;
                        case 2:
                            predicted = top;
                            break;
                        case 3:
                            predicted = topRight;
                            break;
                        case 4:
                            predicted = topLeft;
                            break;
                        case 5:
                            predicted = average(average(left, topRight), top);
                            break;
                        case 6:
                            predicted = average(left, topLeft);
                            break;
                        case 7:
                            predicted = average(left, top);
                            break;
                        case 8:
                            predicted = average(topLeft, top);
                            break;
                        case 9:
                            predicted = average(top, topRight);
                            break;
                        case 10:
                            predicted = average(average(left, topLeft), average(top, topRight));
                            break;
                        case 11:
                            predicted = select(left, top, topLeft);
                            break;
                        case 12:
                            predicted = gradient(left, top, topLeft);
                            break;
                        case 13:
                            predicted = halfGradient(average(left, top), topLeft);
                            break;
                        default:
                            predicted = 0xFF000000;
                    }
                    out[p] = add(out[p], predicted);
                }
            }
        }
    }

    /** Whichever of left and top is nearer to {@code left + top - topLeft}. */
    private static int select(int left, int top, int topLeft) {
        int fromLeft = 0, fromTop = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            int corner = topLeft >>> shift & 0xFF;
            fromLeft += Math.abs((top >>> shift & 0xFF) - corner);
            fromTop += Math.abs((left >>> shift & 0xFF) - corner);
        }
        return fromLeft < fromTop ? left : top;
    }

    private static int gradient(int left, int top, int topLeft) {
        int out = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            out |= clamp((left >>> shift & 0xFF) + (top >>> shift & 0xFF) - (topLeft >>> shift & 0xFF)) << shift;
        }
        return out;
    }

    private static int halfGradient(int mean, int topLeft) {
        int out = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            int a = mean >>> shift & 0xFF;
            out |= clamp(a + (a - (topLeft >>> shift & 0xFF)) / 2) << shift;
        }
        return out;
    }

    /** Adds back what red and blue shared with green, by the block's three multipliers. */
    private static void recolour(int[] out, int width, int height, int size, int[] multipliers) {
        int blocks = subsample(width, size);
        for (int y = 0, p = 0; y < height; y++) {
            int row = (y >> size) * blocks;
            for (int x = 0; x < width; x++, p++) {
                int m = multipliers[row + (x >> size)];
                int pixel = out[p];
                byte green = (byte) (pixel >> 8);
                int red = (pixel >> 16 & 0xFF) + ((byte) m * green >> 5) & 0xFF;
                int blue = (pixel & 0xFF) + ((byte) (m >> 8) * green >> 5)
                        + ((byte) (m >> 16) * (byte) red >> 5) & 0xFF;
                out[p] = pixel & 0xFF00FF00 | red << 16 | blue;
            }
        }
    }

    /** Looks each green value up in the colour table, several to a pixel when the table is small. */
    private static int[] unindex(int[] packed, int width, int height, int packing, int[] table) {
        int[] out = new int[width * height];
        int codedWidth = subsample(width, packing);
        int perPixel = 1 << packing, indexBits = 8 >> packing, indexMask = (1 << indexBits) - 1;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int green = packed[y * codedWidth + (x >> packing)] >> 8 & 0xFF;
                int index = green >> (x & (perPixel - 1)) * indexBits & indexMask;
                out[y * width + x] = index < table.length ? table[index] : 0;
            }
        }
        return out;
    }
}
