package com.crystalgraphics.render.ui.path;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.crystalgraphics.api.buffer.CgBufferLayout;
import com.crystalgraphics.render.draw.CgInstanceKind;

/**
 * A fill's cells as the cell primitive's records ({@link CgInstanceKind#CURVE}): white, each
 * covering the exact area of a pixel inside it, summed by the coverage material. What a path's coverage raster draws.
 *
 * <pre>{@code
 * CgPathCells cells = new CgPathCells();
 * int n = cells.fill(deviceContours, evenOdd, -originX, -originY);   // records written, placed in the raster
 * recorder.draw(CgInstanceKind.CURVE, CgCanvasPrimitives.coverage(), null, null, null, 0, cells.records(), 0, n, ...);
 * }</pre>
 *
 * <p>Holds its record array, grown as needed: one per thread that rasterises.</p>
 */
public final class CgPathCells {

    private static final CgBufferLayout FORMAT = CgInstanceKind.CURVE.format();
    private static final int FLOATS = FORMAT.getFloatCount();
    private static final int P0 = FORMAT.getField("p0").getFloatOffset(), P1 = FORMAT.getField("p1").getFloatOffset();
    private static final int P2 = FORMAT.getField("p2").getFloatOffset(), COLOR0 = FORMAT.getField("color0").getFloatOffset();
    private static final int COLOR1 = FORMAT.getField("color1").getFloatOffset();
    private static final int WIDTHS = FORMAT.getField("widths").getFloatOffset();
    private static final int FLAGS = FORMAT.getField("flags").getFloatOffset();

    /**
     * Every edge soft, seams included: neighbours' areas sum to the whole. A hard seam makes the shader estimate a pixel
     * from each wall on its own, which loses it where two shallow walls meet, flattening the top and bottom of a curve.
     */
    private static final int EXACT_CELL = CgCurveRecords.FLAG_CELL | (CgCurveRecords.CELL_TOP | CgCurveRecords.CELL_RIGHT
            | CgCurveRecords.CELL_BOTTOM | CgCurveRecords.CELL_LEFT) << CgCurveRecords.CELL_EDGE_SHIFT;

    private float[] records = new float[FLOATS * 64];

    /**
     * Writes the cells filling {@code contours} under the fill rule, moved by ({@code dx}, {@code dy}).
     *
     * @return how many records {@link #records()} now holds
     */
    public int fill(List<CgPathFlattener.Contour> contours, boolean evenOdd, float dx, float dy) {
        int written = 0;
        for (List<List<float[]>> rings : apart(contours)) written = fill(rings, evenOdd, dx, dy, written);
        return written;
    }

    /**
     * The contours in groups whose boxes touch no other group's: each filled by itself is the same picture, and every
     * vertex of a contour cuts all that it is filled with, so a map of a thousand islands is a thousand small fills.
     */
    static List<List<List<float[]>>> apart(List<CgPathFlattener.Contour> contours) {
        int n = contours.size();
        List<List<List<float[]>>> groups = new ArrayList<>();
        if (n < 2) {
            for (CgPathFlattener.Contour c : contours) groups.add(Collections.singletonList(c.points()));
            return groups;
        }
        float[][] boxes = new float[n][];
        Integer[] byTop = new Integer[n];
        int[] group = new int[n];
        for (int i = 0; i < n; i++) {
            float[] b = {Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
            for (float[] p : contours.get(i).points()) {
                b[0] = Math.min(b[0], p[0]);
                b[1] = Math.min(b[1], p[1]);
                b[2] = Math.max(b[2], p[0]);
                b[3] = Math.max(b[3], p[1]);
            }
            boxes[i] = b;
            byTop[i] = i;
            group[i] = i;
        }
        Arrays.sort(byTop, (a, b) -> Float.compare(boxes[a][1], boxes[b][1]));
        int[] open = new int[n];
        int count = 0;
        for (int i : byTop) {
            float[] b = boxes[i];
            int keep = 0;
            for (int k = 0; k < count; k++) {
                float[] o = boxes[open[k]];
                if (o[3] < b[1]) continue;
                if (o[0] <= b[2] && b[0] <= o[2]) group[root(group, open[k])] = root(group, i);
                open[keep++] = open[k];
            }
            open[keep] = i;
            count = keep + 1;
        }
        Map<Integer, List<List<float[]>>> byRoot = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            byRoot.computeIfAbsent(root(group, i), k -> new ArrayList<>(1)).add(contours.get(i).points());
        }
        groups.addAll(byRoot.values());
        return groups;
    }

    private static int root(int[] group, int i) {
        while (group[i] != i) i = group[i] = group[group[i]];
        return i;
    }

    /** Writes after the {@code from} records there are; answers how many there are now. */
    private int fill(List<List<float[]>> rings, boolean evenOdd, float dx, float dy, int from) {
        CgPathTriangulator.Fill fill = CgPathTriangulator.cells(rings, evenOdd, 0f, 0f, null);
        float[] cells = fill.cells();
        int n = fill.slice().length, all = from + n;
        if (records.length < all * FLOATS) records = Arrays.copyOf(records, Math.max(all * FLOATS, records.length * 2));
        Arrays.fill(records, from * FLOATS, all * FLOATS, 0f);
        for (int i = 0; i < n; i++) {
            int o = (from + i) * FLOATS, c = i * 8;
            records[o + P0] = cells[c] + dx;
            records[o + P0 + 1] = cells[c + 1] + dy;
            records[o + P1] = cells[c + 2] + dx;
            records[o + P1 + 1] = cells[c + 3] + dy;
            records[o + P2] = cells[c + 4] + dx;
            records[o + P2 + 1] = cells[c + 5] + dy;
            records[o + WIDTHS] = cells[c + 6] + dx;
            records[o + WIDTHS + 1] = cells[c + 7] + dy;
            for (int k = 0; k < 4; k++) {
                records[o + COLOR0 + k] = 1f;
                records[o + COLOR1 + k] = 1f;
            }
            records[o + FLAGS] = EXACT_CELL;
        }
        return all;
    }

    /** The records the last {@link #fill} wrote. */
    public float[] records() {
        return records;
    }
}
