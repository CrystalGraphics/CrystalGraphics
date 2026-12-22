package com.crystalgraphics.api.canvas;

import org.joml.Matrix3f;
import org.joml.Matrix3fc;

/**
 * What can show of a rect seen in perspective: the rect cut by the edges of what is visible and by the eye, in the
 * rect's own units. A {@link CgCanvas#projectedLayer} draws that much of itself and no more.
 *
 * <pre>{@code
 * if (clip.cut(toDevice, x, y, w, h, 0f, 0f, 1920f, 1080f)) {
 *     // draw clip.x0, clip.y0 to clip.x1, clip.y1, at clip.magnification() texels a unit
 * }
 * }</pre>
 */
final class CgPlaneClip {

    /** Nearer the eye than this is behind it. */
    private static final float NEAR = 1e-3f;
    /** A bound past this is none: a canvas with no clip holds the largest float. */
    private static final float UNBOUNDED = 1e9f;
    /** Four corners, and one more for each of the five cuts. */
    private static final int MOST = 9;

    /** The bounds of what can show, in the rect's units. */
    float x0, y0, x1, y1;
    /** Whether anything was cut away. */
    boolean cropped;

    private final Matrix3f to = new Matrix3f();
    private float[] px = new float[MOST], py = new float[MOST], nx = new float[MOST], ny = new float[MOST];
    private int count;

    /**
     * Cuts the rect by a device rect. {@code toDevice} takes {@code (x, y, 1)} to {@code (X, Y, W)}, shown at
     * {@code (X / W, Y / W)}. False where nothing of it can show.
     */
    boolean cut(Matrix3fc toDevice, float x, float y, float w, float h, float left, float top, float right, float bottom) {
        to.set(toDevice);
        cropped = false;
        count = 4;
        px[0] = px[3] = x;
        px[1] = px[2] = x + w;
        py[0] = py[1] = y;
        py[2] = py[3] = y + h;
        // Each a line in the rect's plane: X - left W >= 0 and so on, once W is known to be positive
        keep(to.m02, to.m12, to.m22 - NEAR);
        if (left > -UNBOUNDED) keep(to.m00 - left * to.m02, to.m10 - left * to.m12, to.m20 - left * to.m22);
        if (top > -UNBOUNDED) keep(to.m01 - top * to.m02, to.m11 - top * to.m12, to.m21 - top * to.m22);
        if (right < UNBOUNDED) keep(right * to.m02 - to.m00, right * to.m12 - to.m10, right * to.m22 - to.m20);
        if (bottom < UNBOUNDED) keep(bottom * to.m02 - to.m01, bottom * to.m12 - to.m11, bottom * to.m22 - to.m21);
        if (count < 3) return false;
        x0 = y0 = Float.MAX_VALUE;
        x1 = y1 = -Float.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            x0 = Math.min(x0, px[i]);
            y0 = Math.min(y0, py[i]);
            x1 = Math.max(x1, px[i]);
            y1 = Math.max(y1, py[i]);
        }
        return true;
    }

    /** Sutherland and Hodgman's cut: keeps the side of the line where {@code a x + b y + c} is not negative. */
    private void keep(float a, float b, float c) {
        int kept = 0;
        for (int i = 0; i < count; i++) {
            int next = (i + 1) % count;
            float d = a * px[i] + b * py[i] + c, e = a * px[next] + b * py[next] + c;
            if (d >= 0f) {
                nx[kept] = px[i];
                ny[kept++] = py[i];
            } else {
                cropped = true;
            }
            if (d >= 0f != e >= 0f) {
                float t = d / (d - e);
                nx[kept] = px[i] + (px[next] - px[i]) * t;
                ny[kept++] = py[i] + (py[next] - py[i]) * t;
            }
        }
        float[] x = px, y = py;
        px = nx;
        py = ny;
        nx = x;
        ny = y;
        count = kept;
    }

    /** How many device pixels a unit of what shows covers, along the edge of it that grows most. */
    float magnification() {
        float most = 0f;
        for (int i = 0; i < count; i++) {
            int next = (i + 1) % count;
            float length = (float) Math.hypot(px[next] - px[i], py[next] - py[i]);
            if (length < 1e-3f) continue;
            float w = to.m02 * px[i] + to.m12 * py[i] + to.m22, v = to.m02 * px[next] + to.m12 * py[next] + to.m22;
            float dx = (to.m00 * px[next] + to.m10 * py[next] + to.m20) / v - (to.m00 * px[i] + to.m10 * py[i] + to.m20) / w;
            float dy = (to.m01 * px[next] + to.m11 * py[next] + to.m21) / v - (to.m01 * px[i] + to.m11 * py[i] + to.m21) / w;
            most = Math.max(most, (float) Math.hypot(dx, dy) / length);
        }
        return most;
    }
}
