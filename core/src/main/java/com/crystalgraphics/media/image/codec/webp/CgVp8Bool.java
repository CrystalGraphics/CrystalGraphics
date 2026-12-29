package com.crystalgraphics.media.image.codec.webp;

/**
 * VP8's boolean decoder (RFC 6386 section 7) over one partition, as the {@code image-webp} crate's
 * {@code vp8_arithmetic_decoder.rs} reads it: one byte past the end reads as zero, as libwebp allows; past that,
 * {@link #overran()} says so and every bit is false.
 */
final class CgVp8Bool {

    private final byte[] data;
    private final int end;
    private int at;
    private long value;
    private int range = 255;
    private int count = -8;
    private boolean padded;
    private boolean overran;

    CgVp8Bool(byte[] data, int from, int to) {
        this.data = data;
        this.at = from;
        this.end = to;
    }

    boolean overran() {
        return overran;
    }

    /** One bit that is false with probability {@code probability} in 256. */
    boolean bool(int probability) {
        if (count < 0) {
            if (at < end) {
                // As many whole bytes as there is room for, 4 at most
                int bytes = Math.min(4, end - at);
                for (int i = 0; i < bytes; i++) value = value << 8 | data[at++] & 0xFF;
                count += 8 * bytes;
            } else if (!padded) {
                padded = true;
                value <<= 8;
                count += 8;
            } else {
                overran = true;
                return false;
            }
        }
        int split = 1 + ((range - 1) * probability >>> 8);
        long big = (long) split << count;
        boolean bit = value >= big;
        if (bit) {
            range -= split;
            value -= big;
        } else {
            range = split;
        }
        int shift = Integer.numberOfLeadingZeros(range) - 24;
        range <<= shift;
        count -= shift;
        return bit;
    }

    boolean flag() {
        return bool(128);
    }

    /** An unsigned number of {@code bits} bits, highest first. */
    int literal(int bits) {
        int out = 0;
        while (bits-- > 0) out = out << 1 | (flag() ? 1 : 0);
        return out;
    }

    /** A flag, then a magnitude and a sign; 0 without the flag. */
    int signed(int bits) {
        if (!flag()) return 0;
        int magnitude = literal(bits);
        return flag() ? -magnitude : magnitude;
    }

    /** A leaf of a {@link CgVp8Tables} tree whose probabilities start at {@code probs[from]}, from pair {@code at}. */
    int tree(int[] tree, int[] probs, int from, int at) {
        int i = at;
        do {
            i = tree[i + (bool(probs[from + (i >> 1)]) ? 1 : 0)];
        } while (i > 0);
        return -i;
    }
}
