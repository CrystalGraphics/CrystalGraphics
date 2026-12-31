package com.crystalgraphics.text.atlas.packing;

import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;

import java.util.Arrays;

/**
 * Packs rectangles into a bin by its skyline: the height reached at each x, and nothing of what is under it. Placing
 * one costs a walk of that line, tens of steps however full the bin is, where {@link MaxRectsPacker} searches a list of
 * free rectangles that grows with every rectangle placed. For many small boxes of like heights, as glyphs are, it
 * fills nearly as well.
 *
 * <pre>{@code
 * CgPackingStrategy packer = new CgSkylinePacker(2048, 2048);
 * MaxRectsPacker.PackedRect at = packer.insert(12, 17, key);   // null when it does not fit
 * }</pre>
 *
 * <p>Insert only: space under the line is never handed out again. Use it where the whole bin is dropped at once.</p>
 *
 * <p>Ported from Skia's {@code GrRectanizerSkyline} (BSD-3-Clause).</p>
 */
public final class CgSkylinePacker implements CgPackingStrategy {

    private final int width, height, spacing;
    /* The line, left to right: segment i starts at xs[i], is widths[i] wide and is filled up to ys[i] */
    private int[] xs = new int[64], ys = new int[64], widths = new int[64];
    private int segments = 1;
    private int packed;
    private long packedArea;

    public CgSkylinePacker(int width, int height) {
        this(width, height, DEFAULT_SPACING_PX);
    }

    public CgSkylinePacker(int width, int height, int spacing) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Bin dimensions must be positive, got: " + width + "x" + height);
        }
        this.width = width;
        this.height = height;
        this.spacing = spacing;
        widths[0] = width;
    }

    @Override
    public MaxRectsPacker.PackedRect insert(int w, int h, Object id) {
        return insert(w, h, spacing, id);
    }

    @Override
    public MaxRectsPacker.PackedRect insert(int w, int h, int space, Object id) {
        if (w <= 0 || h <= 0) throw new IllegalArgumentException("Rectangle dimensions must be positive, got: " + w + "x" + h);
        if (space < 0) throw new IllegalArgumentException("spacing must be >= 0, got: " + space);
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "packer.insert")) {
            int boxWidth = w + space, boxHeight = h + space;
            // The lowest place, then the narrowest segment to start it on
            int best = -1, bestY = Integer.MAX_VALUE, bestWidth = Integer.MAX_VALUE;
            for (int i = 0; i < segments; i++) {
                int y = restingHeight(i, boxWidth, boxHeight);
                if (y < 0) continue;
                if (y < bestY || y == bestY && widths[i] < bestWidth) {
                    best = i;
                    bestY = y;
                    bestWidth = widths[i];
                }
            }
            if (best < 0) return null;
            int x = xs[best];
            raise(best, x, bestY + boxHeight, boxWidth);
            packed++;
            packedArea += (long) boxWidth * boxHeight;
            return new MaxRectsPacker.PackedRect(x, bestY, w, h, id);
        }
    }

    @Override
    public boolean mayFit(int w, int h) {
        if (w > width) return false;
        for (int i = 0; i < segments; i++) {
            if (ys[i] + h <= height) return true;
        }
        return false;
    }

    @Override
    public float utilization() {
        return (float) ((double) packedArea / ((long) width * height));
    }

    @Override
    public int getPackedCount() {
        return packed;
    }

    @Override
    public int getBinWidth() {
        return width;
    }

    @Override
    public int getBinHeight() {
        return height;
    }

    /* The height a box starting at segment i would rest on; -1 where it does not fit */
    private int restingHeight(int i, int boxWidth, int boxHeight) {
        if (xs[i] + boxWidth > width) return -1;
        int y = ys[i];
        for (int left = boxWidth; left > 0; left -= widths[i++]) {
            y = Math.max(y, ys[i]);
            if (y + boxHeight > height) return -1;
        }
        return y;
    }

    /* Puts a segment at top over [x, x + w), starting at segment i */
    private void raise(int i, int x, int top, int w) {
        if (segments == xs.length) {
            xs = Arrays.copyOf(xs, segments * 2);
            ys = Arrays.copyOf(ys, segments * 2);
            widths = Arrays.copyOf(widths, segments * 2);
        }
        shift(i, i + 1);
        segments++;
        xs[i] = x;
        ys[i] = top;
        widths[i] = w;
        // Those it covers lose what is under it
        while (i + 1 < segments && xs[i + 1] < x + w) {
            int covered = x + w - xs[i + 1];
            if (covered < widths[i + 1]) {
                xs[i + 1] += covered;
                widths[i + 1] -= covered;
                break;
            }
            remove(i + 1);
        }
        // Neighbours at one height are one segment
        if (i + 1 < segments && ys[i + 1] == top) {
            widths[i] += widths[i + 1];
            remove(i + 1);
        }
        if (i > 0 && ys[i - 1] == top) {
            widths[i - 1] += widths[i];
            remove(i);
        }
    }

    private void remove(int i) {
        shift(i + 1, i);
        segments--;
    }

    private void shift(int from, int to) {
        int count = segments - from;
        System.arraycopy(xs, from, xs, to, count);
        System.arraycopy(ys, from, ys, to, count);
        System.arraycopy(widths, from, widths, to, count);
    }
}
