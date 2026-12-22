package com.crystalgraphics.render.ui.path;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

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
        List<List<float[]>> rings = new ArrayList<>(contours.size());
        for (CgPathFlattener.Contour c : contours) rings.add(c.points());
        CgPathTriangulator.Fill fill = CgPathTriangulator.cells(rings, evenOdd, 0f, 0f, null);
        float[] cells = fill.cells();
        int n = fill.slice().length;
        if (records.length < n * FLOATS) records = Arrays.copyOf(records, Math.max(n * FLOATS, records.length * 2));
        Arrays.fill(records, 0, n * FLOATS, 0f);
        for (int i = 0; i < n; i++) {
            int o = i * FLOATS, c = i * 8;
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
        return n;
    }

    /** The records the last {@link #fill} wrote. */
    public float[] records() {
        return records;
    }
}
