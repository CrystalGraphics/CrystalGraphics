package com.crystalgraphics.render.ui.property;

/**
 * Rounded rectangles as {@link CgClipTree} keeps them: twelve floats, the edges left, top, right and bottom, then each
 * corner's horizontal radius and each one's vertical, top left first and clockwise.
 *
 * <pre>{@code
 * if (CgRoundedRects.intersect(card, 0, panel, 0, both)) clip(both);   // one clip for the two
 * else nest(card, panel);
 * }</pre>
 *
 * <p>{@link #intersect} is Skia's {@code SkRRectPriv::ConservativeIntersect} ({@code src/core/SkRRect.cpp}, BSD-3-Clause,
 * © 2012 Google Inc.): what its clip stack joins clips by, so that only two whose intersection is
 * no rounded rectangle need drawing apart.</p>
 */
final class CgRoundedRects {

    static final int FLOATS = 12;

    private CgRoundedRects() {
    }

    /**
     * {@code a} and {@code b}'s intersection into {@code out}, which is neither; false where it is no rounded rectangle, or
     * may not be. Two that share nothing intersect in an empty one.
     */
    static boolean intersect(float[] a, int ao, float[] b, int bo, float[] out) {
        for (int i = 4; i < FLOATS; i++) {
            // A corner cut inwards, which no rule below speaks of
            if (a[ao + i] < 0f || b[bo + i] < 0f) return false;
            out[i] = 0f;
        }
        out[0] = Math.max(a[ao], b[bo]);
        out[1] = Math.max(a[ao + 1], b[bo + 1]);
        out[2] = Math.min(a[ao + 2], b[bo + 2]);
        out[3] = Math.min(a[ao + 3], b[bo + 3]);
        if (out[2] <= out[0] || out[3] <= out[1]) {
            out[2] = out[0];
            out[3] = out[1];
            return true;
        }
        for (int corner = 0; corner < 4; corner++) if (!corner(a, ao, b, bo, corner, out)) return false;
        float width = out[2] - out[0], height = out[3] - out[1];
        return out[4] + out[5] <= width && out[7] + out[6] <= width && out[8] + out[11] <= height && out[9] + out[10] <= height;
    }

    /** The edge a corner is on, across and down: indices into the first four floats. */
    private static int across(int corner) {
        return corner == 0 || corner == 3 ? 0 : 2;
    }

    private static int down(int corner) {
        return corner < 2 ? 1 : 3;
    }

    private static boolean corner(float[] a, int ao, float[] b, int bo, int corner, float[] out) {
        float x = out[across(corner)], y = out[down(corner)];
        float ax = a[ao + across(corner)], ay = a[ao + down(corner)], bx = b[bo + across(corner)], by = b[bo + down(corner)];
        float arx = a[ao + 4 + corner], ary = a[ao + 8 + corner], brx = b[bo + 4 + corner], bry = b[bo + 8 + corner];
        boolean onA = x == ax && y == ay, onB = x == bx && y == by;
        if (onA && onB) {
            if (arx >= brx && ary >= bry) return round(out, corner, arx, ary);
            return brx >= arx && bry >= ary && round(out, corner, brx, bry);
        }
        if (onA || onB) {
            round(out, corner, onA ? arx : brx, onA ? ary : bry);
            // The same curve further in is inside the other's; for two that differ, the corner's own point must be
            if (arx == brx && ary == bry) return true;
            return onA ? holds(b, bo, x, y) : holds(a, ao, x, y);
        }
        return holds(a, ao, x, y) && holds(b, bo, x, y);
    }

    private static boolean round(float[] out, int corner, float rx, float ry) {
        out[4 + corner] = rx;
        out[8 + corner] = ry;
        return true;
    }

    /** Whether {@code (x, y)}, within {@code r}'s edges, is within its corners too. */
    private static boolean holds(float[] r, int o, float x, float y) {
        for (int corner = 0; corner < 4; corner++) {
            float rx = r[o + 4 + corner], ry = r[o + 8 + corner];
            if (rx <= 0f || ry <= 0f) continue;
            float inX = across(corner) == 0 ? r[o] + rx - x : x - (r[o + 2] - rx);
            float inY = down(corner) == 1 ? r[o + 1] + ry - y : y - (r[o + 3] - ry);
            if (inX > 0f && inY > 0f && inX * inX * ry * ry + inY * inY * rx * rx > rx * rx * ry * ry) return false;
        }
        return true;
    }
}
