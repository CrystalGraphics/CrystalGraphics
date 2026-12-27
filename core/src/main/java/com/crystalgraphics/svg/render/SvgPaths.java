package com.crystalgraphics.svg.render;

import com.crystalgraphics.svg.style.SvgStyle;
import com.crystalgraphics.render.ui.path.CgPathStroker;
import com.crystalgraphics.render.ui.path.CgPathFlattener;
import com.crystalgraphics.api.vector.CgStroke;
import com.crystalgraphics.api.vector.CgFillRule;
import java.util.List;
import java.util.ArrayList;
import org.joml.Matrix4f;

import com.crystalgraphics.api.vector.CgVectorPath;

/** The geometry of a path as SVG asks about it: flattened, measured, walked, hit, moved and joined. */
public final class SvgPaths {

    private SvgPaths() {
    }

    /** The diagonal a percentage of neither width nor height is of: {@code sqrt((w² + h²) / 2)}. */
    public static float diagonal(float width, float height) {
        return (float) Math.sqrt((width * width + height * height) / 2d);
    }

    /** The length of every contour together. */
    public static float length(List<float[][]> contours) {
        float total = 0f;
        for (float[][] c : contours) {
            for (int i = 0; i + 1 < c.length; i++) total += (float) Math.hypot(c[i + 1][0] - c[i][0], c[i + 1][1] - c[i][1]);
        }
        return total;
    }

    /** The point {@code t} (0 to 1) of the way along the contours' length, and the direction there in radians. */
    public static float[] along(List<float[][]> contours, float t) {
        float want = Math.max(0f, Math.min(1f, t)) * length(contours), walked = 0f;
        float[] last = {0f, 0f, 0f};
        for (float[][] c : contours) {
            for (int i = 0; i + 1 < c.length; i++) {
                float dx = c[i + 1][0] - c[i][0], dy = c[i + 1][1] - c[i][1], len = (float) Math.hypot(dx, dy);
                last = new float[] {c[i + 1][0], c[i + 1][1], (float) Math.atan2(dy, dx)};
                if (len > 0f && walked + len >= want) {
                    float f = (want - walked) / len;
                    return new float[] {c[i][0] + dx * f, c[i][1] + dy * f, last[2]};
                }
                walked += len;
            }
        }
        return last;
    }

    /** {@code path}, every point through {@code m}'s 2D part, added to {@code into}. */
    static void append(CgVectorPath.Builder into, CgVectorPath path, Matrix4f m) {
        path.forEach(new CgVectorPath.Visitor() {
            private float x(float px, float py) {
                return m.m00() * px + m.m10() * py + m.m30();
            }

            private float y(float px, float py) {
                return m.m01() * px + m.m11() * py + m.m31();
            }

            @Override
            public void moveTo(float px, float py) {
                into.moveTo(x(px, py), y(px, py));
            }

            @Override
            public void lineTo(float px, float py) {
                into.lineTo(x(px, py), y(px, py));
            }

            @Override
            public void quadTo(float cx, float cy, float px, float py) {
                into.quadTo(x(cx, cy), y(cx, cy), x(px, py), y(px, py));
            }

            @Override
            public void cubicTo(float c1x, float c1y, float c2x, float c2y, float px, float py) {
                into.cubicTo(x(c1x, c1y), y(c1x, c1y), x(c2x, c2y), y(c2x, c2y), x(px, py), y(px, py));
            }

            @Override
            public void close() {
                into.close();
            }
        });
    }

    /** A vertex of a path: where it is, and the direction (radians) the path arrives and leaves in. */
    record Vertex(float x, float y, float in, float out) {
    }

    /**
     * The vertices of {@code path} in order with their directions, as markers are placed: one at the start of each
     * subpath and one at each segment's end, an arc being one segment ({@link CgVectorPath#endsSegment}). A curve leaves
     * and arrives along its control points. As in Chrome, the two
     * vertices where a closed subpath starts and ends both bend from the closing segment into the first one.
     */
    static List<Vertex> vertices(CgVectorPath path) {
        List<float[]> v = new ArrayList<>();   // x, y, in, out (NaN until known)
        float[] cur = new float[2], start = new float[2];
        int[] first = new int[1];   // the subpath's first vertex
        path.forEach(new CgVectorPath.Visitor() {
            private int step;                  // every verb ends in one moveTo or segment
            private boolean carrying;          // inside an arc, which leaves in the direction of its first cubic
            private float carryX, carryY;

            private void segment(float sx, float sy, float ex, float ey, float x, float y) {
                if (!path.endsSegment(step++)) {
                    if (!carrying) {
                        carrying = true;
                        carryX = sx;
                        carryY = sy;
                    }
                    cur[0] = x;
                    cur[1] = y;
                    return;
                }
                if (carrying) {
                    carrying = false;
                    sx = carryX;
                    sy = carryY;
                }
                if (!v.isEmpty()) v.get(v.size() - 1)[3] = (float) Math.atan2(sy, sx);
                v.add(new float[] {x, y, (float) Math.atan2(ey, ex), Float.NaN});
                cur[0] = x;
                cur[1] = y;
            }

            @Override
            public void moveTo(float x, float y) {
                step++;
                first[0] = v.size();
                v.add(new float[] {x, y, Float.NaN, Float.NaN});
                cur[0] = start[0] = x;
                cur[1] = start[1] = y;
            }

            @Override
            public void lineTo(float x, float y) {
                segment(x - cur[0], y - cur[1], x - cur[0], y - cur[1], x, y);
            }

            @Override
            public void quadTo(float cx, float cy, float x, float y) {
                float sx = cx - cur[0], sy = cy - cur[1], ex = x - cx, ey = y - cy;
                if (sx == 0f && sy == 0f) segment(ex, ey, ex, ey, x, y);
                else if (ex == 0f && ey == 0f) segment(sx, sy, sx, sy, x, y);
                else segment(sx, sy, ex, ey, x, y);
            }

            @Override
            public void cubicTo(float c1x, float c1y, float c2x, float c2y, float x, float y) {
                float sx = c1x - cur[0], sy = c1y - cur[1], ex = x - c2x, ey = y - c2y;
                // A control point on its end leaves the direction to the other one
                if (sx == 0f && sy == 0f) quadTo(c2x, c2y, x, y);
                else if (ex == 0f && ey == 0f) {
                    boolean straight = c2x == c1x && c2y == c1y;
                    segment(sx, sy, straight ? sx : c2x - c1x, straight ? sy : c2y - c1y, x, y);
                } else segment(sx, sy, ex, ey, x, y);
            }

            @Override
            public void close() {
                float dx = start[0] - cur[0], dy = start[1] - cur[1];
                float[] from = v.get(first[0]);
                // Already back at the start: arrive as the subpath left it
                if (dx == 0f && dy == 0f && v.size() > first[0] + 1) {
                    dx = (float) Math.cos(from[3]);
                    dy = (float) Math.sin(from[3]);
                }
                segment(dx, dy, dx, dy, start[0], start[1]);
                float[] to = v.get(v.size() - 1);
                from[2] = to[2];
                to[3] = from[3];
            }
        });
        List<Vertex> out = new ArrayList<>(v.size());
        for (float[] e : v) {
            float in = Float.isNaN(e[2]) ? (Float.isNaN(e[3]) ? 0f : e[3]) : e[2];
            float leave = Float.isNaN(e[3]) ? in : e[3];
            out.add(new Vertex(e[0], e[1], in, leave));
        }
        return out;
    }

    /**
     * The path as polylines, sixteen pieces to a curve: a contour per subpath, a point {@code {x, y}} each.
     *
     * <pre>{@code
     * List<float[][]> line = SvgPaths.flatten(path);
     * float[] mid = SvgPaths.along(line, 0.5f);                    // x, y, direction in radians
     * boolean over = SvgPaths.contains(line, x, y, CgFillRule.NON_ZERO);
     * }</pre>
     */
    public static List<float[][]> flatten(CgVectorPath path) {
        List<List<float[]>> out = new ArrayList<>();
        float[] last = new float[2];
        path.forEach(new CgVectorPath.Visitor() {
            private List<float[]> current;

            @Override
            public void moveTo(float x, float y) {
                current = new ArrayList<>();
                out.add(current);
                add(x, y);
            }

            private void add(float x, float y) {
                if (current == null) {
                    current = new ArrayList<>();
                    out.add(current);
                }
                current.add(new float[] {x, y});
                last[0] = x;
                last[1] = y;
            }

            @Override
            public void lineTo(float x, float y) {
                add(x, y);
            }

            @Override
            public void quadTo(float cx, float cy, float x, float y) {
                float x0 = last[0], y0 = last[1];
                for (int i = 1; i <= 16; i++) {
                    float t = i / 16f, u = 1f - t;
                    add(u * u * x0 + 2 * u * t * cx + t * t * x, u * u * y0 + 2 * u * t * cy + t * t * y);
                }
            }

            @Override
            public void cubicTo(float c1x, float c1y, float c2x, float c2y, float x, float y) {
                float x0 = last[0], y0 = last[1];
                for (int i = 1; i <= 16; i++) {
                    float t = i / 16f, u = 1f - t;
                    add(u * u * u * x0 + 3 * u * u * t * c1x + 3 * u * t * t * c2x + t * t * t * x,
                            u * u * u * y0 + 3 * u * u * t * c1y + 3 * u * t * t * c2y + t * t * t * y);
                }
            }

            @Override
            public void close() {
                if (current != null && !current.isEmpty()) add(current.get(0)[0], current.get(0)[1]);
            }
        });
        List<float[][]> result = new ArrayList<>(out.size());
        for (List<float[]> contour : out) result.add(contour.toArray(new float[0][]));
        return result;
    }

    /** Whether {@code (x, y)} is inside the contours, each closed implicitly, by {@code rule}. */
    public static boolean contains(List<float[][]> contours, float x, float y, CgFillRule rule) {
        int winding = 0, crossings = 0;
        for (float[][] contour : contours) {
            int n = contour.length;
            for (int i = 0; i < n; i++) {
                float[] a = contour[i], b = contour[(i + 1) % n];
                if ((a[1] <= y) != (b[1] <= y)) {
                    float at = a[0] + (y - a[1]) / (b[1] - a[1]) * (b[0] - a[0]);
                    if (at > x) {
                        crossings++;
                        winding += b[1] > a[1] ? 1 : -1;
                    }
                }
            }
        }
        return rule == CgFillRule.EVEN_ODD ? (crossings & 1) == 1 : winding != 0;
    }

    /** The style's pen {@code width} wide on {@code geometry}: its caps, joins, miter limit and dashes. */
    public static CgStroke pen(SvgStyle style, CgVectorPath geometry, float width, float diagonal) {
        CgStroke out = CgStroke.of(width).cap(style.lineCap()).join(style.lineJoin()).miterLimit(Math.max(1f, style.miterLimit()));
        float[] dashes = style.dashes(diagonal);
        if (dashes.length == 0) return out;
        // `path-length` rescales the pattern, so a dash of 10 is a tenth of a path-length of 100
        float declared = style.pathLength();
        // A length of 0 stretches the pattern without end, and a browser draws the line solid
        if (declared == 0f) return out;
        float scale = Float.isNaN(declared) || declared < 0f ? 1f : geometry.length() / declared;
        float[] scaled = new float[dashes.length];
        for (int i = 0; i < dashes.length; i++) scaled[i] = dashes[i] * scale;
        return out.dash(scaled).dashOffset(style.dashOffset(diagonal) * scale);
    }

    /**
     * The box the curves themselves reach, {@code minX, minY, maxX, maxY}: what {@code objectBoundingBox} units are
     * fractions of. A path's own bounds are its control points', which can be larger.
     */
    public static float[] bounds(CgVectorPath path) {
        float[] box = {Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (float[][] contour : flatten(path)) {
            for (float[] p : contour) {
                box[0] = Math.min(box[0], p[0]);
                box[1] = Math.min(box[1], p[1]);
                box[2] = Math.max(box[2], p[0]);
                box[3] = Math.max(box[3], p[1]);
            }
        }
        return box[0] > box[2] ? new float[4] : box;
    }

    /** {@code path} through {@code m}'s 2D part, its fill rule kept. */
    public static CgVectorPath transformed(CgVectorPath path, Matrix4f m) {
        CgVectorPath.Builder out = CgVectorPath.builder();
        append(out, path, m);
        return out.build().fillRule(path.fillRule());
    }

    /** What {@code pen} draws of {@code geometry}, as a path to fill. */
    public static CgVectorPath outline(CgVectorPath geometry, CgStroke pen) {
        CgVectorPath.Builder out = CgVectorPath.builder();
        for (CgPathFlattener.Contour contour : CgPathStroker.outline(CgPathFlattener.flatten(geometry, 1f, 0f, 0f, 1f, 0f, 0f), pen,
                CgPathFlattener.TOLERANCE)) {
            List<float[]> points = contour.points();
            if (points.size() < 3) continue;
            out.moveTo(points.get(0)[0], points.get(0)[1]);
            for (int i = 1; i < points.size(); i++) out.lineTo(points.get(i)[0], points.get(i)[1]);
            out.close();
        }
        return out.build();
    }

    /** Whether {@code (x, y)} is on what {@code pen} draws of {@code geometry}: inside the outline that is filled for it. */
    public static boolean onStroke(CgVectorPath geometry, CgStroke pen, float x, float y) {
        List<float[][]> outline = new ArrayList<>();
        for (CgPathFlattener.Contour contour : CgPathStroker.outline(CgPathFlattener.flatten(geometry, 1f, 0f, 0f, 1f, 0f, 0f), pen,
                CgPathFlattener.TOLERANCE)) {
            outline.add(contour.points().toArray(new float[0][]));
        }
        return contains(outline, x, y, CgFillRule.NON_ZERO);
    }
}
