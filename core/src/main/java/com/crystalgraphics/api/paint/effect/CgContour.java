package com.crystalgraphics.api.paint.effect;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.LinkedHashMap;

import javax.annotation.Nullable;

/**
 * A curve from 0 to 1 that reshapes how a shadow or glow fades: Photoshop's Contour. What the falloff would paint at
 * strength {@code v} is painted at {@link #at at(v)} instead, so a ring becomes a halo standing off the shape.
 *
 * <pre>{@code
 * CgEffect.outerGlow("halo").blur(6f).contour(CgContour.RING).paint(0xFF40E0FF);
 * CgContour steps = CgContour.of(0, 0,  0.5f, 0.3f,  0.5f, 0.7f,  1, 1).corners(1, 2);   // two corners, a jump
 * }</pre>
 *
 * <ul>
 *   <li>Points are (in, out) pairs, each 0 to 1. Between them a natural cubic spline, which may overshoot and is then
 *       held to 0..1; at a corner the curve breaks instead of passing smoothly through.</li>
 *   <li>0 is where the falloff ends, 1 where it is strongest. An outer one still ends where the falloff ends, whatever
 *       the curve says at 0.</li>
 * </ul>
 *
 * <p>The spline and its corners are Photocraft's ({@code contour_curve_lut}, MIT/Apache-2.0). The presets keep
 * Photoshop's names; their points are this engine's.</p>
 */
public final class CgContour {

    /** The falloff as it is. */
    public static final CgContour LINEAR = of(0, 0, 1, 1);
    /** Strongest halfway, fading both ways, with a sharp peak. */
    public static final CgContour CONE = of(0, 0, 0.5f, 1, 1, 0).corners(1);
    /** Clear halfway, strongest at both ends. */
    public static final CgContour CONE_INVERTED = of(0, 1, 0.5f, 0, 1, 1).corners(1);
    /** A soft S: holds the ends, hurries the middle. */
    public static final CgContour GAUSSIAN = of(0, 0, 0.25f, 0.1f, 0.5f, 0.5f, 0.75f, 0.9f, 1, 1);
    /** A quarter circle: full early. */
    public static final CgContour HALF_ROUND = of(0, 0, 0.1f, 0.44f, 0.3f, 0.72f, 0.6f, 0.92f, 1, 1);
    /** One smooth band halfway: a halo. */
    public static final CgContour RING = of(0, 0, 0.25f, 0.15f, 0.5f, 1, 0.75f, 0.15f, 1, 0);
    /** Two bands: a neon tube's double line. */
    public static final CgContour RING_DOUBLE = of(0, 0, 0.15f, 0.1f, 0.3f, 1, 0.45f, 0.05f, 0.55f, 0.05f, 0.75f, 1,
            0.9f, 0.1f, 1, 0).corners(3, 4);
    /** Waves that settle: chrome. */
    public static final CgContour ROLLING_SLOPE = of(0, 0, 0.25f, 0.9f, 0.45f, 0.35f, 0.7f, 1, 1, 0.4f);
    /** Four flat steps with soft risers. */
    public static final CgContour ROUNDED_STEPS = of(0, 0, 0.2f, 0.25f, 0.25f, 0.25f, 0.45f, 0.5f, 0.5f, 0.5f,
            0.7f, 0.75f, 0.75f, 0.75f, 0.95f, 1, 1, 1).corners(2, 4, 6);
    /** Four teeth: ripples. */
    public static final CgContour SAWTOOTH = of(0, 0, 0.24f, 1, 0.25f, 0, 0.49f, 1, 0.5f, 0, 0.74f, 1, 0.75f, 0,
            1, 1).corners(1, 2, 3, 4, 5, 6);
    /** Stays low, then rises late and steeply. */
    public static final CgContour COVE_DEEP = of(0, 0, 0.5f, 0.06f, 0.75f, 0.2f, 0.9f, 0.52f, 1, 1);
    /** Under the straight line, gently. */
    public static final CgContour COVE_SHALLOW = of(0, 0, 0.5f, 0.28f, 0.8f, 0.62f, 1, 1);

    private static final Map<String, CgContour> NAMED = new LinkedHashMap<>();

    static {
        NAMED.put("linear", LINEAR);
        NAMED.put("cone", CONE);
        NAMED.put("cone-inverted", CONE_INVERTED);
        NAMED.put("gaussian", GAUSSIAN);
        NAMED.put("half-round", HALF_ROUND);
        NAMED.put("ring", RING);
        NAMED.put("ring-double", RING_DOUBLE);
        NAMED.put("rolling-slope", ROLLING_SLOPE);
        NAMED.put("rounded-steps", ROUNDED_STEPS);
        NAMED.put("sawtooth", SAWTOOTH);
        NAMED.put("cove-deep", COVE_DEEP);
        NAMED.put("cove-shallow", COVE_SHALLOW);
    }

    /** Entries in {@link #table()}. */
    public static final int SAMPLES = 256;

    private final float[] points;   // in, out, in, out ... by in
    private final boolean[] corner;
    private final float[] table;

    private CgContour(float[] points, boolean[] corner) {
        this.points = points;
        this.corner = corner;
        this.table = build(points, corner);
    }

    /**
     * Through {@code points}, (in, out) pairs with {@code in} rising, each 0 to 1, at least two. Two points at one
     * {@code in} make a jump: mark both {@linkplain #corners corners}.
     */
    public static CgContour of(float... points) {
        if (points.length < 4 || points.length % 2 != 0) {
            throw new IllegalArgumentException("a contour is (in, out) pairs, at least two: " + points.length + " numbers");
        }
        for (int i = 0; i < points.length; i++) {
            if (!(points[i] >= 0f && points[i] <= 1f)) {
                throw new IllegalArgumentException("a contour's numbers are 0 to 1: " + points[i]);
            }
            if (i >= 2 && i % 2 == 0 && points[i] < points[i - 2]) {
                throw new IllegalArgumentException("a contour's inputs rise: " + points[i] + " after " + points[i - 2]);
            }
        }
        return new CgContour(points.clone(), new boolean[points.length / 2]);
    }

    /** This contour with the points at {@code indices}, from 0, breaking the curve. */
    public CgContour corners(int... indices) {
        boolean[] out = corner.clone();
        for (int i : indices) out[i] = true;
        return new CgContour(points, out);
    }

    /** The preset called {@code name}, as {@code ring-double}; null for none. */
    @Nullable
    public static CgContour named(String name) {
        return NAMED.get(name.toLowerCase(Locale.ROOT));
    }

    /** This preset's name, or null for a curve of its own. */
    @Nullable
    public String name() {
        for (Map.Entry<String, CgContour> e : NAMED.entrySet()) if (e.getValue().equals(this)) return e.getKey();
        return null;
    }

    /**
     * {@link #text()}'s form: a preset's name, or points {@code <in> <out>} apart by commas, {@code corner} after one
     * that breaks the curve, numbers 0 to 1 or percentages. Null for anything else.
     *
     * <pre>{@code
     * CgContour.parse("ring-double");
     * CgContour.parse("0 0, 50% 100% corner, 100% 0");
     * }</pre>
     */
    @Nullable
    public static CgContour parse(String text) {
        String trimmed = text.trim();
        CgContour named = named(trimmed);
        if (named != null) return named;
        String[] items = trimmed.split(",");
        float[] points = new float[items.length * 2];
        boolean[] corner = new boolean[items.length];
        for (int i = 0; i < items.length; i++) {
            String[] parts = items[i].trim().split("\\s+");
            if (parts.length < 2 || parts.length > 3) return null;
            if (parts.length == 3) {
                if (!parts[2].equalsIgnoreCase("corner")) return null;
                corner[i] = true;
            }
            for (int k = 0; k < 2; k++) {
                String part = parts[k];
                float scale = 1f;
                if (part.endsWith("%")) {
                    part = part.substring(0, part.length() - 1);
                    scale = 0.01f;
                }
                try {
                    points[2 * i + k] = Float.parseFloat(part) * scale;
                } catch (NumberFormatException e) {
                    return null;
                }
            }
        }
        try {
            CgContour out = of(points);
            return new CgContour(out.points, corner);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Its preset's name, or its points as {@link #parse} reads them. */
    public String text() {
        String name = name();
        if (name != null) return name;
        ArrayList<String> out = new ArrayList<>(size());
        for (int i = 0; i < size(); i++) out.add(in(i) + " " + out(i) + (corner[i] ? " corner" : ""));
        return String.join(", ", out);
    }

    public int size() {
        return corner.length;
    }

    public float in(int i) {
        return points[2 * i];
    }

    public float out(int i) {
        return points[2 * i + 1];
    }

    public boolean isCorner(int i) {
        return corner[i];
    }

    /** What strength {@code v}, held to 0..1, is painted at. */
    public float at(float v) {
        float x = Math.max(0f, Math.min(1f, v)) * (SAMPLES - 1);
        int i = (int) x, j = Math.min(i + 1, SAMPLES - 1);
        return table[i] + (table[j] - table[i]) * (x - i);
    }

    /** {@link #at} at {@link #SAMPLES} even steps from 0 to 1: a copy. */
    public float[] table() {
        return table.clone();
    }

    private static float[] build(float[] points, boolean[] corner) {
        float[] out = new float[SAMPLES];
        int n = corner.length, start = 0;
        for (int i = 1; i < n; i++) {
            if (!corner[i] && i != n - 1) continue;
            spline(points, start, i, out, start == 0, i == n - 1);
            start = i;
        }
        return out;
    }

    // The natural cubic spline through points from..to, written over the samples it covers
    private static void spline(float[] points, int from, int to, float[] out, boolean first, boolean last) {
        int n = to - from + 1;
        double[] x = new double[n], y = new double[n];
        int m = 0;
        for (int i = from; i <= to; i++) {
            // Two points at one input: the later one is the segment's
            if (m > 0 && points[2 * i] - x[m - 1] < 1e-6) m--;
            x[m] = points[2 * i];
            y[m++] = points[2 * i + 1];
        }
        double[] second = new double[m], u = new double[m];
        for (int i = 1; i < m - 1; i++) {
            double sig = (x[i] - x[i - 1]) / (x[i + 1] - x[i - 1]), p = sig * second[i - 1] + 2.0;
            second[i] = (sig - 1.0) / p;
            double slope = (y[i + 1] - y[i]) / (x[i + 1] - x[i]) - (y[i] - y[i - 1]) / (x[i] - x[i - 1]);
            u[i] = (6.0 * slope / (x[i + 1] - x[i - 1]) - sig * u[i - 1]) / p;
        }
        for (int i = m - 2; i >= 0; i--) second[i] = second[i] * second[i + 1] + u[i];
        for (int s = 0; s < SAMPLES; s++) {
            double v = s / (double) (SAMPLES - 1);
            // Constant before the first point and after the last; a later segment starts where this one ends
            if (v < x[0] - 1e-9 && !first || v > x[m - 1] + 1e-9 && !last) continue;
            double value;
            if (v <= x[0] || m == 1) value = y[0];
            else if (v >= x[m - 1]) value = y[m - 1];
            else {
                int k = 0;
                while (k < m - 2 && x[k + 1] < v) k++;
                double h = x[k + 1] - x[k], a = (x[k + 1] - v) / h, b = 1.0 - a;
                value = a * y[k] + b * y[k + 1] + ((a * a * a - a) * second[k] + (b * b * b - b) * second[k + 1]) * h * h / 6.0;
            }
            out[s] = (float) Math.max(0.0, Math.min(1.0, value));
        }
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CgContour c && Arrays.equals(points, c.points) && Arrays.equals(corner, c.corner);
    }

    @Override
    public int hashCode() {
        return 31 * Arrays.hashCode(points) + Arrays.hashCode(corner);
    }

    @Override
    public String toString() {
        return "contour " + text();
    }
}
