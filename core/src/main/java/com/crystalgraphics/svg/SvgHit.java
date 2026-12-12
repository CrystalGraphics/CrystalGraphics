package com.crystalgraphics.svg;

import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import com.crystalgraphics.api.vector.CgFillRule;
import com.crystalgraphics.api.vector.CgVectorPath;


/**
 * Which shape of an {@link SvgDocument} a point is over: the topmost in paint order whose fill or stroke the point
 * falls in, as {@code pointer-events} says, under the transforms the painter applies.
 *
 * <p>A stroke is hit within half its width of the path; its caps and joins are not measured.</p>
 */
public final class SvgHit {

    private final SvgDocument root;
    private float vw, vh;

    private SvgHit(SvgDocument root) {
        this.root = root;
    }

    /** The shape at {@code (x, y)} in the content box {@code w} by {@code h}, or null. */
    @Nullable
    public static SvgNode shapeAt(SvgDocument svg, float x, float y, float w, float h) {
        SvgHit hit = new SvgHit(svg);
        float[] box = svg.viewBox();
        hit.vw = box == null ? w : box[2];
        hit.vh = box == null ? h : box[3];
        float[] fit = SvgPainter.fit(box == null ? 0f : box[0], box == null ? 0f : box[1], hit.vw, hit.vh, svg.aspect(),
                0f, 0f, w, h);
        // The point in the viewBox's units
        float px = (x - fit[0]) / fit[2], py = (y - fit[1]) / fit[3];
        return hit.children(svg, px, py, new Matrix4f());
    }

    @Nullable
    private SvgNode children(SvgNode parent, float x, float y, Matrix4f to) {
        List<SvgNode> kids = parent.children();
        boolean first = parent instanceof SvgGroup group && group.firstOnly();
        for (int i = first ? 0 : kids.size() - 1; first ? i < Math.min(1, kids.size()) : i >= 0; i += first ? 1 : -1) {
            if (!(kids.get(i) instanceof SvgNode node) || !node.drawn()) continue;
            SvgNode found = node(node, x, y, to);
            if (found != null) return found;
        }
        return null;
    }

    @Nullable
    private SvgNode node(SvgNode node, float x, float y, Matrix4f to) {
        SvgStyle style = node.svgStyle();
        if (style.hidden()) return null;
        CgVectorPath geometry = node instanceof SvgShape shape ? shape.geometry(style, vw, vh) : null;
        Matrix4f m = style.transform(geometry, vw, vh);
        // The point in this node's own space: undo its transform
        Vector3f at = new Vector3f(x, y, 0f);
        if (m != null) {
            Matrix4f inverse = new Matrix4f(m).invert();
            inverse.transformPosition(at);
        }
        if (node instanceof SvgShape shape) {
            return over(shape, style, geometry, at.x, at.y) ? shape : null;
        }
        if (node instanceof SvgUse) return null;
        return children(node, at.x, at.y, to);
    }

    private boolean over(SvgShape shape, SvgStyle style, CgVectorPath geometry, float x, float y) {
        SvgStyle.SvgPointerEvents events = style.pointerEvents();
        if (events == SvgStyle.SvgPointerEvents.NONE || geometry == null || geometry.isEmpty()) return false;
        boolean visible = style.visible();
        boolean painted = (style.fill().argb() >>> 24) != 0;
        float width = style.strokeWidth(diagonal());
        boolean stroked = width > 0f && (style.stroke().argb() >>> 24) != 0;
        boolean fill, stroke;
        switch (events) {
            case VISIBLEFILL -> { fill = visible; stroke = false; }
            case VISIBLESTROKE -> { fill = false; stroke = visible; }
            case VISIBLE -> { fill = visible; stroke = visible; }
            case PAINTED -> { fill = painted; stroke = stroked; }
            case FILL -> { fill = true; stroke = false; }
            case STROKE -> { fill = false; stroke = true; }
            case ALL -> { fill = true; stroke = true; }
            default -> { fill = visible && painted; stroke = visible && stroked; }
        }
        List<float[][]> contours = flatten(geometry);
        CgFillRule rule = style.evenOdd() ? CgFillRule.EVEN_ODD
                : CgFillRule.NON_ZERO;
        if (fill && inside(contours, x, y, rule)) return true;
        return stroke && near(contours, x, y, width / 2f);
    }

    private float diagonal() {
        return (float) (Math.sqrt(vw * vw + vh * vh) / Math.sqrt(2.0));
    }

    /** The path as polylines, sixteen pieces to a curve. */
    static List<float[][]> flatten(CgVectorPath path) {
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
    private static boolean inside(List<float[][]> contours, float x, float y, CgFillRule rule) {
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

    private static boolean near(List<float[][]> contours, float x, float y, float half) {
        float limit = half * half;
        for (float[][] contour : contours) {
            for (int i = 0; i + 1 < contour.length; i++) {
                float[] a = contour[i], b = contour[i + 1];
                float dx = b[0] - a[0], dy = b[1] - a[1], length = dx * dx + dy * dy;
                float t = length == 0f ? 0f : Math.max(0f, Math.min(1f, ((x - a[0]) * dx + (y - a[1]) * dy) / length));
                float ex = a[0] + t * dx - x, ey = a[1] + t * dy - y;
                if (ex * ex + ey * ey <= limit) return true;
            }
        }
        return false;
    }
}
