package com.crystalgraphics.media.image.codec.webp;

/**
 * VP8's loop filters (RFC 6386 section 15) across one pixel of an edge: {@code at} is the first pixel past the edge and
 * {@code step} crosses it. Ported from the {@code image-webp} crate 0.2.4's {@code loop_filter.rs}.
 */
final class CgVp8LoopFilter {

    private CgVp8LoopFilter() {
    }

    private static int clamp(int value) {
        return value < -128 ? -128 : value > 127 ? 127 : value;
    }

    private static int signed(byte[] plane, int at) {
        return (plane[at] & 0xFF) - 128;
    }

    private static void put(byte[] plane, int at, int value) {
        plane[at] = (byte) (clamp(value) + 128);
    }

    private static int difference(byte[] plane, int a, int b) {
        return Math.abs((plane[a] & 0xFF) - (plane[b] & 0xFF));
    }

    /** Moves the two pixels at the edge towards each other; returns what it took from the far one. */
    private static int adjust(boolean outer, byte[] plane, int at, int step) {
        int p1 = signed(plane, at - 2 * step), p0 = signed(plane, at - step);
        int q0 = signed(plane, at), q1 = signed(plane, at + step);
        int a = clamp((outer ? clamp(p1 - q1) : 0) + 3 * (q0 - p0));
        int b = clamp(a + 3) >> 3;
        a = clamp(a + 4) >> 3;
        put(plane, at, q0 - a);
        put(plane, at - step, p0 + b);
        return a;
    }

    private static boolean threshold(int limit, byte[] plane, int at, int step) {
        return difference(plane, at - step, at) * 2 + difference(plane, at - 2 * step, at + step) / 2 <= limit;
    }

    private static boolean wanted(int interior, int edge, byte[] plane, int at, int step) {
        if (!threshold(edge, plane, at, step)) return false;
        for (int i = -4; i < -1; i++) {
            if (difference(plane, at + i * step, at + (i + 1) * step) > interior) return false;
        }
        for (int i = 0; i < 3; i++) {
            if (difference(plane, at + i * step, at + (i + 1) * step) > interior) return false;
        }
        return true;
    }

    private static boolean highVariance(int threshold, byte[] plane, int at, int step) {
        return difference(plane, at - 2 * step, at - step) > threshold
                || difference(plane, at + step, at) > threshold;
    }

    static void simple(int edge, byte[] plane, int at, int step) {
        if (threshold(edge, plane, at, step)) adjust(true, plane, at, step);
    }

    /** An edge between two subblocks. */
    static void inner(int hev, int interior, int edge, byte[] plane, int at, int step) {
        if (!wanted(interior, edge, plane, at, step)) return;
        boolean high = highVariance(hev, plane, at, step);
        int a = adjust(high, plane, at, step) + 1 >> 1;
        if (!high) {
            put(plane, at + step, signed(plane, at + step) - a);
            put(plane, at - 2 * step, signed(plane, at - 2 * step) + a);
        }
    }

    /** An edge between two macroblocks: three pixels each side. */
    static void outer(int hev, int interior, int edge, byte[] plane, int at, int step) {
        if (!wanted(interior, edge, plane, at, step)) return;
        if (highVariance(hev, plane, at, step)) {
            adjust(true, plane, at, step);
            return;
        }
        int p2 = signed(plane, at - 3 * step), p1 = signed(plane, at - 2 * step), p0 = signed(plane, at - step);
        int q0 = signed(plane, at), q1 = signed(plane, at + step), q2 = signed(plane, at + 2 * step);
        int w = clamp(clamp(p1 - q1) + 3 * (q0 - p0));
        int a = clamp(27 * w + 63 >> 7);
        put(plane, at, q0 - a);
        put(plane, at - step, p0 + a);
        a = clamp(18 * w + 63 >> 7);
        put(plane, at + step, q1 - a);
        put(plane, at - 2 * step, p1 + a);
        a = clamp(9 * w + 63 >> 7);
        put(plane, at + 2 * step, q2 - a);
        put(plane, at - 3 * step, p2 + a);
    }
}
