package com.crystalgraphics.media.image.codec.webp;

import java.util.Arrays;

/**
 * A lossless VP8L stream from ARGB pixels. Two ways are tried and the smaller kept: a colour table where the picture
 * has 256 colours at most, and subtract-green with a predictor chosen per 16x16 tile; both with LZ77 back references and a colour cache where it pays.
 *
 * <p>The bit writer, header and prefix codes follow the {@code image-webp} crate 0.2.4's {@code encoder.rs} (MIT or
 * Apache-2.0); the colour table, tile predictors, back references, colour cache and code-length runs are the format's,
 * as libwebp uses them.</p>
 *
 * <p>One instance writes one stream.</p>
 */
final class CgVp8lEncoder {

    private static final int TILE_BITS = 4;
    private static final int MAX_LENGTH = 4096;
    private static final int MAX_DISTANCE = (1 << 20) - 120;
    private static final int MAX_HASH_BITS = 18;
    /** A match this long is taken without looking for a longer one, as zlib's "nice length". */
    private static final int NICE = 256;
    /** Candidates a match search follows before it settles. */
    private static final int CHAIN = 24;

    private byte[] out = new byte[1024];
    private int size;
    private long held;
    private int count;

    private CgVp8lEncoder() {
    }

    /**
     * The stream for {@code argb}, {@code width x height}, its 5-byte header first. Pixels with alpha 0 are written as
     * transparent black.
     */
    static byte[] encode(int[] argb, int width, int height) {
        int[] pixels = new int[width * height];
        boolean alpha = false;
        for (int i = 0; i < pixels.length; i++) {
            int p = argb[i];
            if (p >>> 24 == 0) p = 0;
            if (p >>> 24 != 255) alpha = true;
            pixels[i] = p;
        }
        byte[] predicted = new CgVp8lEncoder().predicted(pixels.clone(), width, height, alpha);
        int[] colours = colours(pixels);
        if (colours == null) return predicted;
        byte[] indexed = new CgVp8lEncoder().indexed(pixels, width, height, colours, alpha);
        return indexed.length < predicted.length ? indexed : predicted;
    }

    private void header(int width, int height, boolean alpha) {
        write(0x2F, 8);
        write(width - 1, 14);
        write(height - 1, 14);
        write(alpha ? 1 : 0, 1);
        write(0, 3);
    }

    private byte[] indexed(int[] pixels, int width, int height, int[] colours, boolean alpha) {
        header(width, height, alpha);
        write(1, 1);
        write(3, 2);  // colour indexing
        write(colours.length - 1, 8);
        int[] deltas = new int[colours.length];
        for (int i = 0; i < colours.length; i++) deltas[i] = subtract(colours[i], i == 0 ? 0 : colours[i - 1]);
        image(deltas, colours.length, 1, false);
        write(0, 1);

        int packing = colours.length <= 2 ? 3 : colours.length <= 4 ? 2 : colours.length <= 16 ? 1 : 0;
        int packedWidth = CgVp8lDecoder.subsample(width, packing);
        int perPixel = 1 << packing, indexBits = 8 >> packing;
        int[] packed = new int[packedWidth * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int index = Arrays.binarySearch(colours, pixels[y * width + x]);
                packed[y * packedWidth + (x >> packing)] |= index << (x & perPixel - 1) * indexBits + 8;
            }
        }
        image(packed, packedWidth, height, true);
        return finish();
    }

    /** The distinct colours in ascending order, or null where there are more than a colour table holds. */
    private static int[] colours(int[] pixels) {
        int[] found = new int[256];
        int n = 0;
        for (int p : pixels) {
            int at = Arrays.binarySearch(found, 0, n, p);
            if (at >= 0) continue;
            if (n == 256) return null;
            at = -at - 1;
            System.arraycopy(found, at, found, at + 1, n - at);
            found[at] = p;
            n++;
        }
        return Arrays.copyOf(found, n);
    }

    private byte[] predicted(int[] pixels, int width, int height, boolean alpha) {
        header(width, height, alpha);
        write(1, 1);
        write(2, 2);  // subtract green
        for (int i = 0; i < pixels.length; i++) {
            int p = pixels[i], green = p >> 8 & 0xFF;
            pixels[i] = subtract(p, green << 16 | green);
        }
        write(1, 1);
        write(0, 2);  // predictor
        write(TILE_BITS - 2, 3);
        int across = CgVp8lDecoder.subsample(width, TILE_BITS), down = CgVp8lDecoder.subsample(height, TILE_BITS);
        int[] modes = new int[across * down];
        Seen seen = new Seen();
        for (int ty = 0; ty < down; ty++) {
            for (int tx = 0; tx < across; tx++) {
                modes[ty * across + tx] = 0xFF000000 | bestMode(pixels, width, height, tx, ty, seen) << 8;
            }
        }
        image(modes, across, down, false);
        write(0, 1);

        // Backwards, so every prediction reads pixels not yet turned into differences
        for (int y = height - 1; y >= 0; y--) {
            for (int x = width - 1; x >= 0; x--) {
                int p = y * width + x;
                int guess;
                if (y == 0) guess = x == 0 ? 0xFF000000 : pixels[p - 1];
                else if (x == 0) guess = pixels[p - width];
                else guess = CgVp8lDecoder.predicted(modes[(y >> TILE_BITS) * across + (x >> TILE_BITS)] >> 8 & 0xF,
                            pixels, p, width);
                pixels[p] = subtract(pixels[p], guess);
            }
        }
        image(pixels, width, height, true);
        return finish();
    }

    /** What the tiles so far chose, a histogram per channel. */
    private static final class Seen {
        final int[][] counts = new int[4][256];
        int total;
        /** One tile's differences under one mode. */
        final int[][] tile = new int[4][256];
        final int[][] touched = new int[4][1 << 2 * TILE_BITS];
        final int[] distinct = new int[4];
    }

    /**
     * The mode whose differences add the fewest bits to what the tiles before already hold (libwebp's choice), so a
     * constant difference counts as cheap as none.
     */
    private static int bestMode(int[] pixels, int width, int height, int tx, int ty, Seen seen) {
        int x0 = Math.max(1, tx << TILE_BITS), x1 = Math.min(width, tx + 1 << TILE_BITS);
        int y0 = Math.max(1, ty << TILE_BITS), y1 = Math.min(height, ty + 1 << TILE_BITS);
        int n = Math.max(0, x1 - x0) * Math.max(0, y1 - y0);
        if (n == 0) return 0;
        int[] differences = new int[n];
        int[] chosen = new int[n];
        int best = 0;
        double bestCost = Double.MAX_VALUE;
        for (int mode = 0; mode < 14; mode++) {
            for (int y = y0, i = 0; y < y1; y++) {
                for (int x = x0; x < x1; x++, i++) {
                    int p = y * width + x;
                    differences[i] = subtract(pixels[p], CgVp8lDecoder.predicted(mode, pixels, p, width));
                }
            }
            double cost = cost(differences, seen);
            if (cost < bestCost) {
                bestCost = cost;
                best = mode;
                System.arraycopy(differences, 0, chosen, 0, n);
            }
        }
        for (int difference : chosen) {
            for (int c = 0; c < 4; c++) seen.counts[c][difference >>> 8 * c & 0xFF]++;
        }
        seen.total += n;
        return best;
    }

    /** How much the entropy of everything chosen grows with these differences, summed over the channels. */
    private static double cost(int[] differences, Seen seen) {
        for (int difference : differences) {
            for (int c = 0; c < 4; c++) {
                int value = difference >>> 8 * c & 0xFF;
                if (seen.tile[c][value]++ == 0) seen.touched[c][seen.distinct[c]++] = value;
            }
        }
        double cost = 4 * (weigh(seen.total + differences.length) - weigh(seen.total));
        for (int c = 0; c < 4; c++) {
            for (int k = 0; k < seen.distinct[c]; k++) {
                int value = seen.touched[c][k];
                int before = seen.counts[c][value];
                cost -= weigh(before + seen.tile[c][value]) - weigh(before);
                seen.tile[c][value] = 0;
            }
            seen.distinct[c] = 0;
        }
        return cost;
    }

    private static double weigh(int count) {
        return count < 2 ? 0 : count * Math.log(count);
    }

    /** Per channel subtraction, each wrapping. */
    private static int subtract(int a, int b) {
        int ag = 0x00FF00FF + (a & 0xFF00FF00) - (b & 0xFF00FF00);
        int rb = 0xFF00FF00 + (a & 0x00FF00FF) - (b & 0x00FF00FF);
        return ag & 0xFF00FF00 | rb & 0x00FF00FF;
    }

    // ── One entropy coded picture ────────────────────────────────────────────

    /** Tokens: a literal pixel in {@code values}, or a back reference of {@code lengths} at distance {@code values}. */
    private static final class Tokens {
        int[] lengths = new int[256];
        int[] values = new int[256];
        int size;

        void add(int length, int value) {
            if (size == lengths.length) {
                lengths = Arrays.copyOf(lengths, size * 2);
                values = Arrays.copyOf(values, size * 2);
            }
            lengths[size] = length;
            values[size++] = value;
        }
    }

    /** How often each symbol of the five codes occurs in {@code tokens}, under a colour cache of {@code bits}. */
    private static final class Counts {
        final int[] green, red = new int[256], blue = new int[256], alpha = new int[256], distance = new int[40];
        /** The tokens as written: literals the cache holds are cache hits, marked with a length of -1. */
        final int[] lengths, values;

        Counts(Tokens tokens, int[] pixels, int[] near, int bits) {
            green = new int[280 + (bits == 0 ? 0 : 1 << bits)];
            lengths = Arrays.copyOf(tokens.lengths, tokens.size);
            values = Arrays.copyOf(tokens.values, tokens.size);
            int[] cache = bits == 0 ? null : new int[1 << bits];
            for (int t = 0, i = 0; t < lengths.length; t++) {
                int length = lengths[t], value = values[t];
                if (length != 0) {
                    green[256 + symbol(length)]++;
                    distance[symbol(code(near, value))]++;
                    if (cache != null) {
                        for (int k = i; k < i + length; k++) cache[0x1E35A7BD * pixels[k] >>> 32 - bits] = pixels[k];
                    }
                    i += length;
                    continue;
                }
                i++;
                if (cache != null) {
                    int slot = 0x1E35A7BD * value >>> 32 - bits;
                    if (cache[slot] == value) {
                        lengths[t] = -1;
                        values[t] = slot;
                        green[280 + slot]++;
                        continue;
                    }
                    cache[slot] = value;
                }
                green[value >> 8 & 0xFF]++;
                red[value >> 16 & 0xFF]++;
                blue[value & 0xFF]++;
                alpha[value >>> 24]++;
            }
        }

        /** The bits the symbols would take at their entropy, and roughly what the codes cost to write. */
        double bits() {
            return entropy(green) + entropy(red) + entropy(blue) + entropy(alpha) + entropy(distance);
        }

        private static double entropy(int[] counts) {
            long total = 0;
            double sum = 0;
            int used = 0;
            for (int count : counts) {
                if (count == 0) continue;
                total += count;
                sum += weigh(count);
                used++;
            }
            return (weigh((int) total) - sum) / Math.log(2) + 5 * used;
        }
    }

    private void image(int[] pixels, int width, int height, boolean main) {
        Tokens tokens = references(pixels, width * height, width);
        int[] near = near(width);
        Counts counts = new Counts(tokens, pixels, near, 0);
        int cacheBits = 0;
        double best = counts.bits();
        for (int bits = 4; bits <= 10; bits += 3) {
            Counts cached = new Counts(tokens, pixels, near, bits);
            double cost = cached.bits();
            if (cost < best) {
                best = cost;
                counts = cached;
                cacheBits = bits;
            }
        }
        write(cacheBits == 0 ? 0 : 1, 1);
        if (cacheBits != 0) write(cacheBits, 4);
        if (main) write(0, 1);  // one group of codes

        CgVp8lHuffman g = table(counts.green), r = table(counts.red), b = table(counts.blue), a = table(counts.alpha);
        CgVp8lHuffman d = table(counts.distance);
        for (int t = 0; t < counts.lengths.length; t++) {
            int length = counts.lengths[t], value = counts.values[t];
            if (length == 0) {
                put(g, value >> 8 & 0xFF);
                put(r, value >> 16 & 0xFF);
                put(b, value & 0xFF);
                put(a, value >>> 24);
            } else if (length < 0) {
                put(g, 280 + value);
            } else {
                put(g, 256 + symbol(length));
                extra(length);
                int coded = code(near, value);
                put(d, symbol(coded));
                extra(coded);
            }
        }
    }

    /** Greedy LZ77 with one step of lazy matching, trying the pixel before and the one above first. */
    private static Tokens references(int[] pixels, int total, int width) {
        Tokens tokens = new Tokens();
        int bits = Math.max(8, Math.min(MAX_HASH_BITS, 32 - Integer.numberOfLeadingZeros(total)));
        int[] head = new int[1 << bits];
        int shift = 32 - bits;
        int[] chain = new int[total];
        Arrays.fill(head, -1);
        int[] match = new int[2], next = new int[2];
        boolean have = false;
        for (int i = 0; i < total; ) {
            if (!have) find(pixels, total, width, i, head, shift, chain, match);
            have = false;
            insert(pixels, total, i, head, shift, chain);
            if (match[0] >= 3 && match[0] < NICE && i + 1 < total) {
                find(pixels, total, width, i + 1, head, shift, chain, next);
                if (next[0] > match[0]) {
                    tokens.add(0, pixels[i++]);
                    match[0] = next[0];
                    match[1] = next[1];
                    have = true;
                    continue;
                }
            }
            if (match[0] >= 3) {
                tokens.add(match[0], match[1]);
                for (int k = i + 1; k < i + match[0]; k++) insert(pixels, total, k, head, shift, chain);
                i += match[0];
            } else {
                tokens.add(0, pixels[i++]);
            }
        }
        return tokens;
    }

    private static int hash(int[] pixels, int i, int shift) {
        return (pixels[i] * 0x1E35A7BD ^ pixels[i + 1] * 0x7B2D3F29) >>> shift;
    }

    private static void insert(int[] pixels, int total, int i, int[] head, int shift, int[] chain) {
        if (i + 1 >= total) return;
        int h = hash(pixels, i, shift);
        chain[i] = head[h];
        head[h] = i;
    }

    /** The longest run before {@code i} that repeats from it, as {@code {length, distance}}. */
    private static void find(int[] pixels, int total, int width, int i, int[] head, int shift, int[] chain,
                             int[] best) {
        best[0] = best[1] = 0;
        int most = Math.min(MAX_LENGTH, total - i);
        if (i > 0) attempt(pixels, i, i - 1, most, best);
        if (i >= width) attempt(pixels, i, i - width, most, best);
        if (i + 1 >= total) return;
        int candidate = head[hash(pixels, i, shift)];
        for (int tries = 0; candidate >= 0 && tries < CHAIN && best[0] < Math.min(NICE, most); tries++, candidate = chain[candidate]) {
            if (i - candidate > MAX_DISTANCE) break;
            if (candidate < i) attempt(pixels, i, candidate, most, best);
        }
    }

    private static void attempt(int[] pixels, int i, int from, int most, int[] best) {
        if (best[0] > 0 && (best[0] >= most || pixels[from + best[0]] != pixels[i + best[0]])) return;
        int length = 0;
        while (length < most && pixels[from + length] == pixels[i + length]) length++;
        if (length > best[0]) {
            best[0] = length;
            best[1] = i - from;
        }
    }

    /** For distances that have a short code, that code. */
    private static int[] near(int width) {
        int[] near = new int[8 * width + 9];
        for (int i = CgVp8lDecoder.NEAR.length / 2 - 1; i >= 0; i--) {
            int distance = Math.max(1, CgVp8lDecoder.NEAR[i * 2] + CgVp8lDecoder.NEAR[i * 2 + 1] * width);
            if (distance < near.length) near[distance] = i + 1;
        }
        return near;
    }

    private static int code(int[] near, int distance) {
        return distance < near.length && near[distance] != 0 ? near[distance] : distance + 120;
    }

    /** A length's or distance code's prefix symbol. */
    private static int symbol(int value) {
        if (value <= 4) return value - 1;
        int x = value - 1;
        int high = 31 - Integer.numberOfLeadingZeros(x);
        return 2 * high + (x >> high - 1 & 1);
    }

    /** The bits its prefix symbol leaves out. */
    private void extra(int value) {
        if (value <= 4) return;
        int x = value - 1;
        int bits = 30 - Integer.numberOfLeadingZeros(x);
        write(x & (1 << bits) - 1, bits);
    }

    // ── Prefix codes ─────────────────────────────────────────────────────────

    /** Builds a code from its symbols' counts and writes it. */
    private CgVp8lHuffman table(int[] frequencies) {
        CgVp8lHuffman code = new CgVp8lHuffman(frequencies, 15);
        if (code.used <= 1 && code.single < 256) {
            // The short form: one symbol, which then takes no bits
            write(1, 1);
            write(0, 1);
            boolean wide = code.single > 1;
            write(wide ? 1 : 0, 1);
            write(code.single, wide ? 8 : 1);
            return code;
        }
        int[] lengths = code.lengths;
        if (code.used == 2) {
            // Two symbols under 256 have a short form too; each takes one bit, the lower one 0
            int first = -1, second = -1;
            for (int i = 0; i < lengths.length; i++) {
                if (lengths[i] == 0) continue;
                if (first < 0) first = i;
                else second = i;
            }
            if (second < 256) {
                write(1, 1);
                write(1, 1);
                boolean wide = first > 1;
                write(wide ? 1 : 0, 1);
                write(first, wide ? 8 : 1);
                write(second, 8);
                return code;
            }
        }
        if (code.used == 1) {
            lengths = lengths.clone();
            lengths[code.single] = 1;
        }
        write(0, 1);
        lengths(lengths);
        return code;
    }

    /** The code lengths, themselves prefix coded, with runs as symbols 16 to 18. */
    private void lengths(int[] lengths) {
        Tokens runs = new Tokens();  // add(symbol, extra bits' value)
        for (int i = 0; i < lengths.length; ) {
            int value = lengths[i], run = 1;
            while (i + run < lengths.length && lengths[i + run] == value) run++;
            i += run;
            if (value != 0) {
                runs.add(value, 0);
                run--;
                while (run >= 3) {
                    int n = Math.min(run, 6);
                    runs.add(16, n - 3);
                    run -= n;
                }
            } else {
                while (run >= 11) {
                    int n = Math.min(run, 138);
                    runs.add(18, n - 11);
                    run -= n;
                }
                if (run >= 3) {
                    runs.add(17, run - 3);
                    run = 0;
                }
            }
            while (run-- > 0) runs.add(value, 0);
        }
        int[] frequencies = new int[19];
        for (int t = 0; t < runs.size; t++) frequencies[runs.lengths[t]]++;
        CgVp8lHuffman code = new CgVp8lHuffman(frequencies, 7);
        int[] written = code.lengths;
        if (code.used == 1) {
            written = new int[19];
            written[code.single] = 1;
        }
        int[] order = CgVp8lDecoder.CODE_LENGTH_ORDER;
        int n = 19;
        while (n > 4 && written[order[n - 1]] == 0) n--;
        write(n - 4, 4);
        for (int i = 0; i < n; i++) write(written[order[i]], 3);
        write(0, 1);  // a length for every symbol
        for (int t = 0; t < runs.size; t++) {
            int symbol = runs.lengths[t];
            put(code, symbol);
            if (symbol >= 16) write(runs.values[t], symbol == 16 ? 2 : symbol == 17 ? 3 : 7);
        }
    }

    private void put(CgVp8lHuffman code, int symbol) {
        write(code.codes[symbol], code.lengths[symbol]);
    }

    // ── Bits ─────────────────────────────────────────────────────────────────

    /** The low {@code bits} bits of {@code value}, 24 at most, least significant first. */
    private void write(int value, int bits) {
        held |= (long) value << count;
        count += bits;
        while (count >= 8) {
            if (size == out.length) out = Arrays.copyOf(out, size * 2);
            out[size++] = (byte) held;
            held >>>= 8;
            count -= 8;
        }
    }

    private byte[] finish() {
        if (count > 0) write(0, 8 - count);
        return Arrays.copyOf(out, size);
    }
}
