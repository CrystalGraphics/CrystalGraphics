package com.crystalgraphics.render.ui.path;

import java.util.Arrays;

/**
 * A path's anti-aliased coverage of a pixel grid, on the CPU: each line adds the signed area it sweeps, and a
 * row's running sum is its coverage. Pixel coordinates, y down; anything outside the grid is clipped.
 *
 * <pre>{@code
 * CgPathCoverage path = new CgPathCoverage(w, h);
 * path.moveTo(1, 1);  path.lineTo(9, 1);  path.quadTo(9, 9, 1, 9);  path.close();
 * path.resolve(coverage, bounds, false);     // w*h values in [0, 1]; the path is empty again
 * }</pre>
 *
 * <p>The accumulation is ported from font-rs's {@code raster.rs} (Raph Levien, Apache-2.0).</p>
 */
public final class CgPathCoverage {

    /** How far a flattened curve may stray from the curve, in pixels. */
    private static final float TOLERANCE = 0.1f;

    private final int width, height, stride;
    private final float[] area;
    private float startX, startY, x, y;
    private boolean open;
    private float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
    private float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;

    public CgPathCoverage(int width, int height) {
        this.width = width;
        this.height = height;
        this.stride = width + 2;
        this.area = new float[stride * height];
    }

    public void moveTo(float toX, float toY) {
        close();
        startX = x = toX;
        startY = y = toY;
        open = true;
        reach(toX, toY);
    }

    public void lineTo(float toX, float toY) {
        reach(toX, toY);
        line(x, y, toX, toY);
        x = toX;
        y = toY;
    }

    public void quadTo(float cx, float cy, float toX, float toY) {
        float dx = x - 2f * cx + toX, dy = y - 2f * cy + toY;
        int n = Math.max(1, (int) Math.ceil(Math.sqrt(Math.sqrt(dx * dx + dy * dy) / (4f * TOLERANCE))));
        float fromX = x, fromY = y;
        for (int i = 1; i <= n; i++) {
            float t = i / (float) n, u = 1f - t;
            lineTo(u * u * fromX + 2f * u * t * cx + t * t * toX, u * u * fromY + 2f * u * t * cy + t * t * toY);
        }
    }

    public void cubicTo(float ax, float ay, float bx, float by, float toX, float toY) {
        float d1x = x - 2f * ax + bx, d1y = y - 2f * ay + by;
        float d2x = ax - 2f * bx + toX, d2y = ay - 2f * by + toY;
        double most = Math.max(Math.hypot(d1x, d1y), Math.hypot(d2x, d2y));
        int n = Math.max(1, (int) Math.ceil(Math.sqrt(3.0 * most / (4.0 * TOLERANCE))));
        float fromX = x, fromY = y;
        for (int i = 1; i <= n; i++) {
            float t = i / (float) n, u = 1f - t;
            float a = u * u * u, b = 3f * u * u * t, c = 3f * u * t * t, d = t * t * t;
            lineTo(a * fromX + b * ax + c * bx + d * toX, a * fromY + b * ay + c * by + d * toY);
        }
    }

    public void close() {
        if (open && (x != startX || y != startY)) lineTo(startX, startY);
    }

    /**
     * Writes the coverage, row by row from the top, and empties the path. {@code bounds} takes the pixels that may be
     * covered, {x0, y0, x1, y1}; everything outside them is written 0. {@code evenOdd} for SVG's other fill rule.
     */
    public void resolve(float[] out, int[] bounds, boolean evenOdd) {
        close();
        open = false;
        int x0 = clamp((float) Math.floor(minX), width), y0 = clamp((float) Math.floor(minY), height);
        int x1 = clamp((float) Math.ceil(maxX), width), y1 = clamp((float) Math.ceil(maxY), height);
        Arrays.fill(out, 0f);
        for (int row = y0; row < y1; row++) {
            float sum = 0f;
            for (int col = x0; col < x1; col++) {
                sum += area[row * stride + col];
                float winding = Math.abs(sum);
                if (evenOdd) {
                    winding %= 2f;
                    if (winding > 1f) winding = 2f - winding;
                }
                out[row * width + col] = Math.min(1f, winding);
            }
        }
        Arrays.fill(area, y0 * stride, Math.max(y0, y1) * stride, 0f);
        minX = minY = Float.POSITIVE_INFINITY;
        maxX = maxY = Float.NEGATIVE_INFINITY;
        bounds[0] = x0;
        bounds[1] = y0;
        bounds[2] = x1;
        bounds[3] = y1;
    }

    private void reach(float toX, float toY) {
        minX = Math.min(minX, toX);
        minY = Math.min(minY, toY);
        maxX = Math.max(maxX, toX);
        maxY = Math.max(maxY, toY);
    }

    private static int clamp(float at, int most) {
        return (int) Math.max(0f, Math.min(most, at));
    }

    /** Clipped to the grid: x is clamped piece by piece, so what is left of it still winds its row. */
    private void line(float x0, float y0, float x1, float y1) {
        if (!(Math.abs(y0 - y1) > 1e-6f)) return;
        float dir = 1f;
        if (y0 > y1) {
            float t = x0;
            x0 = x1;
            x1 = t;
            t = y0;
            y0 = y1;
            y1 = t;
            dir = -1f;
        }
        float dxdy = (x1 - x0) / (y1 - y0);
        if (y0 < 0f) {
            x0 -= y0 * dxdy;
            y0 = 0f;
        }
        if (y1 > height) {
            x1 -= (y1 - height) * dxdy;
            y1 = height;
        }
        if (y0 >= y1) return;
        // Split where it crosses a side, so clamping keeps each piece's slope inside the grid
        float cutA = y1, cutB = y1;
        if (x0 != x1) {
            float atLeft = y0 + (0f - x0) / dxdy, atRight = y0 + (width - x0) / dxdy;
            cutA = Math.min(atLeft, atRight);
            cutB = Math.max(atLeft, atRight);
        }
        float from = y0;
        if (cutA > from && cutA < y1) {
            piece(from, cutA, x0 + (from - y0) * dxdy, x0 + (cutA - y0) * dxdy, dir);
            from = cutA;
        }
        if (cutB > from && cutB < y1) {
            piece(from, cutB, x0 + (from - y0) * dxdy, x0 + (cutB - y0) * dxdy, dir);
            from = cutB;
        }
        piece(from, y1, x0 + (from - y0) * dxdy, x1, dir);
    }

    private void piece(float y0, float y1, float x0, float x1, float dir) {
        x0 = Math.max(0f, Math.min(width, x0));
        x1 = Math.max(0f, Math.min(width, x1));
        float dxdy = (x1 - x0) / (y1 - y0);
        float at = x0;
        int end = Math.min(height, (int) Math.ceil(y1));
        for (int row = (int) y0; row < end; row++) {
            int base = row * stride;
            float dy = Math.min(row + 1, y1) - Math.max(row, y0);
            float next = Math.max(0f, Math.min(width, at + dxdy * dy));
            float d = dy * dir;
            float lo = Math.min(at, next), hi = Math.max(at, next);
            float loFloor = (float) Math.floor(lo);
            int loI = (int) loFloor;
            float hiCeil = (float) Math.ceil(hi);
            int hiI = (int) hiCeil;
            if (hiI <= loI + 1) {
                float mid = 0.5f * (at + next) - loFloor;
                area[base + loI] += d - d * mid;
                area[base + loI + 1] += d * mid;
            } else {
                float s = 1f / (hi - lo);
                float loF = lo - loFloor;
                float a0 = 0.5f * s * (1f - loF) * (1f - loF);
                float hiF = hi - hiCeil + 1f;
                float last = 0.5f * s * hiF * hiF;
                area[base + loI] += d * a0;
                if (hiI == loI + 2) {
                    area[base + loI + 1] += d * (1f - a0 - last);
                } else {
                    float a1 = s * (1.5f - loF);
                    area[base + loI + 1] += d * (a1 - a0);
                    for (int col = loI + 2; col < hiI - 1; col++) area[base + col] += d * s;
                    float a2 = a1 + (hiI - loI - 3) * s;
                    area[base + hiI - 1] += d * (1f - a2 - last);
                }
                area[base + hiI] += d * last;
            }
            at = next;
        }
    }
}
