package com.crystalgraphics.svg.render;

import org.joml.Matrix4f;

import com.crystalgraphics.api.vector.CgVectorPath;

/** Paths moved by a matrix and joined. */
final class SvgPaths {

    private SvgPaths() {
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
     * subpath and one at each segment's end. A curve leaves and arrives along its control points.
     */
    static java.util.List<Vertex> vertices(CgVectorPath path) {
        java.util.List<float[]> v = new java.util.ArrayList<>();   // x, y, in, out (NaN until known)
        float[] cur = new float[2], start = new float[2];
        path.forEach(new CgVectorPath.Visitor() {
            private void segment(float sx, float sy, float ex, float ey, float x, float y) {
                if (!v.isEmpty()) v.get(v.size() - 1)[3] = (float) Math.atan2(sy, sx);
                v.add(new float[] {x, y, (float) Math.atan2(ey, ex), Float.NaN});
                cur[0] = x;
                cur[1] = y;
            }

            @Override
            public void moveTo(float x, float y) {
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
                segment(cx - cur[0], cy - cur[1], x - cx, y - cy, x, y);
            }

            @Override
            public void cubicTo(float c1x, float c1y, float c2x, float c2y, float x, float y) {
                segment(c1x - cur[0], c1y - cur[1], x - c2x, y - c2y, x, y);
            }

            @Override
            public void close() {
                lineTo(start[0], start[1]);
            }
        });
        java.util.List<Vertex> out = new java.util.ArrayList<>(v.size());
        for (float[] e : v) {
            float in = Float.isNaN(e[2]) ? (Float.isNaN(e[3]) ? 0f : e[3]) : e[2];
            float leave = Float.isNaN(e[3]) ? in : e[3];
            out.add(new Vertex(e[0], e[1], in, leave));
        }
        return out;
    }
}
