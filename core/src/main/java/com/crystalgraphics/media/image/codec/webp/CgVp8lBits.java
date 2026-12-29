package com.crystalgraphics.media.image.codec.webp;

import java.io.IOException;

/**
 * VP8L's bits, least significant first, and its canonical prefix codes.
 *
 * <p>Follows the {@code image-webp} crate 0.2.4 ({@code lossless.rs BitReader}, {@code huffman.rs}); the codes longer
 * than {@link #ROOT_BITS} use a second table, as libwebp's do.</p>
 */
final class CgVp8lBits {

    static final int ROOT_BITS = 10;

    /** The stream said something it cannot: past its end, or a code that is no code. */
    static final class Broken extends IOException {
        Broken(String reason) {
            super(reason);
        }
    }

    private final byte[] data;
    private final int end;
    private int at;
    private long held;
    private int count;

    CgVp8lBits(byte[] data, int from, int to) {
        this.data = data;
        this.at = from;
        this.end = to;
    }

    /** Holds at least 56 bits, or all that are left. */
    void fill() {
        while (count <= 56 && at < end) {
            held |= (long) (data[at++] & 0xFF) << count;
            count += 8;
        }
    }

    private void consume(int bits) throws Broken {
        if (bits > count) throw new Broken("the data ends early");
        held >>>= bits;
        count -= bits;
    }

    /** The next {@code bits} bits, 24 at most. */
    int read(int bits) throws Broken {
        if (count < bits) fill();
        int value = (int) held & ((1 << bits) - 1);
        consume(bits);
        return value;
    }

    /** The next symbol of a table {@link #table} built; call {@link #fill} before four of these at most. */
    int symbol(int[] table) throws Broken {
        int mask = Math.min(table.length, 1 << ROOT_BITS) - 1;
        int entry = table[(int) held & mask];
        if (entry < 0) {
            // The second table: its width and where it starts
            int width = entry >>> 24 & 0x7F;
            entry = table[(entry & 0xFFFFFF) + ((int) (held >>> ROOT_BITS) & ((1 << width) - 1))];
        }
        consume(entry >>> 16);
        return entry & 0xFFFF;
    }

    /**
     * The lookup table of a code given by each symbol's length, 0 for unused. One used symbol takes no bits; otherwise
     * the lengths must fill the code space exactly.
     */
    static int[] table(int[] lengths) throws Broken {
        int[] histogram = new int[16];
        int used = 0, single = 0, longest = 0;
        for (int symbol = 0; symbol < lengths.length; symbol++) {
            int length = lengths[symbol];
            if (length == 0) continue;
            histogram[length]++;
            used++;
            single = symbol;
            if (length > longest) longest = length;
        }
        if (used == 0) throw new Broken("a code with no symbols");
        if (used == 1) return new int[]{single};
        int[] next = new int[16];
        int code = 0;
        for (int length = 1; length <= longest; length++) {
            next[length] = code;
            code = code + histogram[length] << 1;
        }
        if (code != 2 << longest) throw new Broken("code lengths that make no code");

        int rootBits = Math.min(longest, ROOT_BITS), rootSize = 1 << rootBits;
        int width = longest - rootBits;
        // How many root slots lead on, so the table is made once
        int leading = 0;
        if (width > 0) {
            int[] walk = next.clone();
            boolean[] seen = new boolean[rootSize];
            for (int length : lengths) {
                if (length == 0) continue;
                int reversed = reverse(walk[length]++, length);
                if (length > rootBits && !seen[reversed & (rootSize - 1)]) {
                    seen[reversed & (rootSize - 1)] = true;
                    leading++;
                }
            }
        }
        int[] table = new int[rootSize + (leading << width)];
        int free = rootSize;
        for (int symbol = 0; symbol < lengths.length; symbol++) {
            int length = lengths[symbol];
            if (length == 0) continue;
            int reversed = reverse(next[length]++, length);
            int entry = length << 16 | symbol;
            if (length <= rootBits) {
                for (int i = reversed; i < rootSize; i += 1 << length) table[i] = entry;
            } else {
                int slot = reversed & (rootSize - 1);
                if (table[slot] >= 0) {
                    table[slot] = Integer.MIN_VALUE | width << 24 | free;
                    free += 1 << width;
                }
                int base = table[slot] & 0xFFFFFF;
                for (int i = reversed >>> rootBits; i < 1 << width; i += 1 << length - rootBits) {
                    table[base + i] = entry;
                }
            }
        }
        return table;
    }

    private static int reverse(int code, int length) {
        return Integer.reverse(code) >>> 32 - length;
    }
}
