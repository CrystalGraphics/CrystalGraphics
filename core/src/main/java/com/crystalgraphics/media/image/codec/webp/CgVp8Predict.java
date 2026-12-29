package com.crystalgraphics.media.image.codec.webp;

/**
 * VP8's intra prediction (RFC 6386 section 12) and inverse transforms (section 14), on a work area holding a block with
 * the pixels above and to its left. Ported from the {@code image-webp} crate 0.2.4's {@code vp8.rs} and
 * {@code transform.rs}.
 */
final class CgVp8Predict {

    private CgVp8Predict() {
    }

    private static int clamp(int value) {
        return value < 0 ? 0 : value > 255 ? 255 : value;
    }

    /** A whole block's mode: DC 0, vertical 1, horizontal 2, TrueMotion 3. The block starts at (1, 1). */
    static void block(int[] area, int stride, int size, int mode, boolean above, boolean left) {
        if (mode == 0) {
            int sum = 0, shift = size == 8 ? 2 : 3;
            if (left) {
                for (int y = 1; y <= size; y++) sum += area[y * stride];
                shift++;
            }
            if (above) {
                for (int x = 1; x <= size; x++) sum += area[x];
                shift++;
            }
            int dc = !left && !above ? 128 : sum + (1 << shift - 1) >> shift;
            for (int y = 1; y <= size; y++) {
                for (int x = 1; x <= size; x++) area[y * stride + x] = dc;
            }
        } else if (mode == 1) {
            for (int y = 1; y <= size; y++) {
                for (int x = 1; x <= size; x++) area[y * stride + x] = area[x];
            }
        } else if (mode == 2) {
            for (int y = 1; y <= size; y++) {
                int value = area[y * stride];
                for (int x = 1; x <= size; x++) area[y * stride + x] = value;
            }
        } else {
            trueMotion(area, stride, size, 1, 1);
        }
    }

    private static void trueMotion(int[] area, int stride, int size, int x0, int y0) {
        int corner = area[(y0 - 1) * stride + x0 - 1];
        for (int y = y0; y < y0 + size; y++) {
            int base = area[y * stride + x0 - 1] - corner;
            for (int x = x0; x < x0 + size; x++) area[y * stride + x] = clamp(base + area[(y0 - 1) * stride + x]);
        }
    }

    private static int avg2(int a, int b) {
        return a + b + 1 >> 1;
    }

    private static int avg3(int a, int b, int c) {
        return a + 2 * b + c + 2 >> 2;
    }

    /** A 4x4 subblock at {@code (x0, y0)} in one of the ten modes of {@link CgVp8Tables#BPRED_TREE}. */
    static void subblock(int[] area, int stride, int mode, int x0, int y0) {
        int top = (y0 - 1) * stride + x0;
        int at = y0 * stride + x0;
        int s = stride;
        // The edge, from the left column's bottom up to the corner, then the row above and four past it
        int l0 = area[at - 1], l1 = area[at + s - 1], l2 = area[at + 2 * s - 1], l3 = area[at + 3 * s - 1];
        int p = area[top - 1];
        int a0 = area[top], a1 = area[top + 1], a2 = area[top + 2], a3 = area[top + 3];
        int a4 = area[top + 4], a5 = area[top + 5], a6 = area[top + 6], a7 = area[top + 7];
        switch (mode) {
            case 0: {   // DC
                int sum = 4 + a0 + a1 + a2 + a3 + l0 + l1 + l2 + l3;
                for (int y = 0; y < 4; y++) {
                    for (int x = 0; x < 4; x++) area[at + y * s + x] = sum >> 3;
                }
                break;
            }
            case 1:
                trueMotion(area, stride, 4, x0, y0);
                break;
            case 2: {   // vertical
                int[] row = {avg3(p, a0, a1), avg3(a0, a1, a2), avg3(a1, a2, a3), avg3(a2, a3, a4)};
                for (int y = 0; y < 4; y++) System.arraycopy(row, 0, area, at + y * s, 4);
                break;
            }
            case 3: {   // horizontal
                int[] column = {avg3(p, l0, l1), avg3(l0, l1, l2), avg3(l1, l2, l3), avg3(l2, l3, l3)};
                for (int y = 0; y < 4; y++) {
                    for (int x = 0; x < 4; x++) area[at + y * s + x] = column[y];
                }
                break;
            }
            case 4: {   // left-down
                int[] d = {avg3(a0, a1, a2), avg3(a1, a2, a3), avg3(a2, a3, a4), avg3(a3, a4, a5),
                        avg3(a4, a5, a6), avg3(a5, a6, a7), avg3(a6, a7, a7)};
                for (int y = 0; y < 4; y++) System.arraycopy(d, y, area, at + y * s, 4);
                break;
            }
            case 5: {   // right-down
                int[] d = {avg3(l3, l2, l1), avg3(l2, l1, l0), avg3(l1, l0, p), avg3(l0, p, a0),
                        avg3(p, a0, a1), avg3(a0, a1, a2), avg3(a1, a2, a3)};
                for (int y = 0; y < 4; y++) System.arraycopy(d, 3 - y, area, at + y * s, 4);
                break;
            }
            case 6:     // vertical-right
                set(area, at, s, 0, 3, avg3(l2, l1, l0));
                set(area, at, s, 0, 2, avg3(l1, l0, p));
                set(area, at, s, 0, 1, 1, 3, avg3(l0, p, a0));
                set(area, at, s, 0, 0, 1, 2, avg2(p, a0));
                set(area, at, s, 1, 1, 2, 3, avg3(p, a0, a1));
                set(area, at, s, 1, 0, 2, 2, avg2(a0, a1));
                set(area, at, s, 2, 1, 3, 3, avg3(a0, a1, a2));
                set(area, at, s, 2, 0, 3, 2, avg2(a1, a2));
                set(area, at, s, 3, 1, avg3(a1, a2, a3));
                set(area, at, s, 3, 0, avg2(a2, a3));
                break;
            case 7:     // vertical-left
                set(area, at, s, 0, 0, avg2(a0, a1));
                set(area, at, s, 0, 1, avg3(a0, a1, a2));
                set(area, at, s, 0, 2, 1, 0, avg2(a1, a2));
                set(area, at, s, 1, 1, 0, 3, avg3(a1, a2, a3));
                set(area, at, s, 1, 2, 2, 0, avg2(a2, a3));
                set(area, at, s, 1, 3, 2, 1, avg3(a2, a3, a4));
                set(area, at, s, 2, 2, 3, 0, avg2(a3, a4));
                set(area, at, s, 2, 3, 3, 1, avg3(a3, a4, a5));
                set(area, at, s, 3, 2, avg3(a4, a5, a6));
                set(area, at, s, 3, 3, avg3(a5, a6, a7));
                break;
            case 8:     // horizontal-down
                set(area, at, s, 0, 3, avg2(l3, l2));
                set(area, at, s, 1, 3, avg3(l3, l2, l1));
                set(area, at, s, 0, 2, 2, 3, avg2(l2, l1));
                set(area, at, s, 1, 2, 3, 3, avg3(l2, l1, l0));
                set(area, at, s, 2, 2, 0, 1, avg2(l1, l0));
                set(area, at, s, 3, 2, 1, 1, avg3(l1, l0, p));
                set(area, at, s, 2, 1, 0, 0, avg2(l0, p));
                set(area, at, s, 3, 1, 1, 0, avg3(l0, p, a0));
                set(area, at, s, 2, 0, avg3(p, a0, a1));
                set(area, at, s, 3, 0, avg3(a0, a1, a2));
                break;
            default:    // horizontal-up
                set(area, at, s, 0, 0, avg2(l0, l1));
                set(area, at, s, 1, 0, avg3(l0, l1, l2));
                set(area, at, s, 2, 0, 0, 1, avg2(l1, l2));
                set(area, at, s, 3, 0, 1, 1, avg3(l1, l2, l3));
                set(area, at, s, 2, 1, 0, 2, avg2(l2, l3));
                set(area, at, s, 3, 1, 1, 2, avg3(l2, l3, l3));
                set(area, at, s, 2, 2, 3, 2, l3);
                for (int x = 0; x < 4; x++) area[at + 3 * s + x] = l3;
        }
    }

    private static void set(int[] area, int at, int stride, int x, int y, int value) {
        area[at + y * stride + x] = value;
    }

    private static void set(int[] area, int at, int stride, int x, int y, int x2, int y2, int value) {
        area[at + y * stride + x] = value;
        area[at + y2 * stride + x2] = value;
    }

    /** Adds the residue at {@code coefficients[from..from + 16]} onto a 4x4 block starting at {@code at}. */
    static void add(int[] area, int at, int stride, int[] coefficients, int from) {
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                int i = at + y * stride + x;
                area[i] = clamp(area[i] + coefficients[from + y * 4 + x]);
            }
        }
    }

    /** The inverse discrete cosine transform of 16 values at {@code from}, in place. */
    static void idct(int[] block, int from) {
        for (int i = from; i < from + 4; i++) {
            long a = (long) block[i] + block[i + 8], b = (long) block[i] - block[i + 8];
            long c = scaleB(block[i + 4]) - scaleA(block[i + 12]);
            long d = scaleA(block[i + 4]) + scaleB(block[i + 12]);
            block[i] = (int) (a + d);
            block[i + 4] = (int) (b + c);
            block[i + 8] = (int) (b - c);
            block[i + 12] = (int) (a - d);
        }
        for (int i = from; i < from + 16; i += 4) {
            long a = (long) block[i] + block[i + 2], b = (long) block[i] - block[i + 2];
            long c = scaleB(block[i + 1]) - scaleA(block[i + 3]);
            long d = scaleA(block[i + 1]) + scaleB(block[i + 3]);
            block[i] = (int) (a + d + 4 >> 3);
            block[i + 1] = (int) (b + c + 4 >> 3);
            block[i + 2] = (int) (b - c + 4 >> 3);
            block[i + 3] = (int) (a - d + 4 >> 3);
        }
    }

    /** Times sqrt(2) cos(pi/8), in 16-bit fixed point. */
    private static long scaleA(long value) {
        return value + (value * 20091 >> 16);
    }

    /** Times sqrt(2) sin(pi/8). */
    private static long scaleB(long value) {
        return value * 35468 >> 16;
    }

    /** The inverse Walsh-Hadamard transform of the sixteen luma DC values. */
    static void iwht(int[] block) {
        for (int i = 0; i < 4; i++) {
            int a = block[i] + block[i + 12], b = block[i + 4] + block[i + 8];
            int c = block[i + 4] - block[i + 8], d = block[i] - block[i + 12];
            block[i] = a + b;
            block[i + 4] = c + d;
            block[i + 8] = a - b;
            block[i + 12] = d - c;
        }
        for (int i = 0; i < 16; i += 4) {
            int a = block[i] + block[i + 3], b = block[i + 1] + block[i + 2];
            int c = block[i + 1] - block[i + 2], d = block[i] - block[i + 3];
            block[i] = a + b + 3 >> 3;
            block[i + 1] = c + d + 3 >> 3;
            block[i + 2] = a - b + 3 >> 3;
            block[i + 3] = d - c + 3 >> 3;
        }
    }
}
