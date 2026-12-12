package com.crystalgraphics.svg.render;

import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.element.SvgGroup;
import com.crystalgraphics.svg.element.SvgShape;
import com.crystalgraphics.svg.element.SvgSymbol;
import com.crystalgraphics.svg.element.SvgUse;
import com.crystalgraphics.svg.element.SvgViewport;
import com.crystalgraphics.svg.paint.SvgClipPath;
import com.crystalgraphics.svg.style.SvgStyle;
import com.crystalgraphics.svg.style.SvgUsedStyle;
import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import com.crystalgraphics.api.vector.CgFillRule;
import com.crystalgraphics.api.vector.CgStrokeCap;
import com.crystalgraphics.api.vector.CgVectorPath;


/**
 * Which shape of an {@link SvgDocument} a point is over: the topmost in paint order whose fill or stroke the point
 * falls in, as {@code pointer-events} says, under the transforms the painter applies.
 *
 * <p>A stroke is hit within half its width of the path, a butt or square cap where the path ends as the cap draws it. Joins
 * are taken as round: a miter's corner is not hit. A nested {@code svg} is a viewport (its content is hit only inside it
 * unless {@code overflow} shows), a {@code use} is hit where what it names is, and a {@code clip-path} limits where its
 * node can be hit.</p>
 */
public final class SvgHit {

    private SvgDocument root;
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

    /** The element the {@code use} being tested names, and the style it hands down: null outside one. */
    private SvgNode usedRoot;
    private SvgStyle usedFrom;

    private SvgStyle styleOf(SvgNode node) {
        for (SvgNode n = node; usedRoot != null && n != null; n = n.parent()) {
            if (n == usedRoot) return new SvgUsedStyle(node, usedRoot, usedFrom);
        }
        return node.svgStyle();
    }

    @Nullable
    private SvgNode node(SvgNode node, float x, float y, Matrix4f to) {
        SvgStyle style = styleOf(node);
        if (style.hidden()) return null;
        CgVectorPath geometry = node instanceof SvgShape shape ? shape.geometry(style, vw, vh) : null;
        Matrix4f m = style.transform(geometry, vw, vh);
        // The point in this node's own space: undo its transform
        Vector3f at = new Vector3f(x, y, 0f);
        if (m != null) {
            Matrix4f inverse = new Matrix4f(m).invert();
            inverse.transformPosition(at);
        }
        if (!clipAllows(style, geometry, at.x, at.y)) return null;
        if (node instanceof SvgShape shape) {
            return over(shape, style, geometry, at.x, at.y) ? shape : null;
        }
        if (node instanceof SvgUse use) return use(use, style, at.x, at.y, to);
        if (node instanceof SvgViewport viewport) return viewport(viewport, style, at.x, at.y, to);
        return children(node, at.x, at.y, to);
    }

    private int depth;

    /** What a {@code use} names, moved by the use's x and y and a symbol fitted into its size; the use is the hit. */
    @Nullable
    private SvgNode use(SvgUse use, SvgStyle style, float x, float y, Matrix4f to) {
        SvgNode target = root.find(use.href());
        if (target == null || target == use || depth >= 8) return null;
        float ox = x - style.x(vw), oy = y - style.y(vh);
        depth++;
        SvgDocument outerDocument = root;
        if (target.document() != null) root = target.document();
        SvgNode outerRoot = usedRoot;
        SvgStyle outerFrom = usedFrom;
        usedRoot = target;
        usedFrom = style;
        try {
            if (target instanceof SvgSymbol symbol) {
                float w = !Float.isNaN(use.width()) ? use.width() : style.width().isAuto() ? vw : style.width().resolve(vw);
                float h = !Float.isNaN(use.height()) ? use.height() : style.height().isAuto() ? vh : style.height().resolve(vh);
                if (!symbol.svgStyle().overflowVisible() && (ox < 0f || oy < 0f || ox > w || oy > h)) return null;
                float[] box = symbol.viewBox();
                if (box != null && w > 0f && h > 0f) {
                    float[] f = SvgPainter.fit(box[0], box[1], box[2], box[3], symbol.aspect(), 0f, 0f, w, h);
                    ox = (ox - f[0]) / f[2];
                    oy = (oy - f[1]) / f[3];
                }
                return children(symbol, ox, oy, to) != null ? use : null;
            }
            return node(target, ox, oy, to) != null ? use : null;
        } finally {
            depth--;
            usedRoot = outerRoot;
            usedFrom = outerFrom;
            root = outerDocument;
        }
    }

    @Nullable
    private SvgNode viewport(SvgViewport viewport, SvgStyle style, float x, float y, Matrix4f to) {
        float w = style.width().isAuto() ? vw : style.width().resolve(vw);
        float h = style.height().isAuto() ? vh : style.height().resolve(vh);
        float ox = x - style.x(vw), oy = y - style.y(vh);
        if (!style.overflowVisible() && (ox < 0f || oy < 0f || ox > w || oy > h)) return null;
        float outerW = vw, outerH = vh;
        float[] box = viewport.viewBox();
        if (box != null) {
            float[] f = SvgPainter.fit(box[0], box[1], box[2], box[3], viewport.aspect(), 0f, 0f, w, h);
            ox = (ox - f[0]) / f[2];
            oy = (oy - f[1]) / f[3];
            vw = box[2];
            vh = box[3];
        } else {
            vw = w;
            vh = h;
        }
        try {
            return children(viewport, ox, oy, to);
        } finally {
            vw = outerW;
            vh = outerH;
        }
    }

    /** Whether the node's {@code clip-path} lets the point (in the node's own space) through. */
    private boolean clipAllows(SvgStyle style, @Nullable CgVectorPath geometry, float x, float y) {
        String id = style.clipPathId();
        if (id == null || !(root.find(id) instanceof SvgClipPath clip)) return true;
        float px = x, py = y;
        if (clip.boundingBox()) {
            if (geometry == null || geometry.isEmpty()) return true;
            float w = geometry.maxX() - geometry.minX(), h = geometry.maxY() - geometry.minY();
            if (!(w > 0f) || !(h > 0f)) return true;
            px = (x - geometry.minX()) / w;
            py = (y - geometry.minY()) / h;
        }
        for (SvgNode child : clip.children()) {
            SvgShape shape;
            float qx = px, qy = py;
            if (child instanceof SvgShape own) {
                shape = own;
            } else if (child instanceof SvgUse use && root.find(use.href()) instanceof SvgShape named) {
                shape = named;
                qx -= use.svgStyle().x(vw);
                qy -= use.svgStyle().y(vh);
            } else {
                continue;
            }
            SvgStyle shapeStyle = shape.svgStyle();
            if (shapeStyle.hidden()) continue;
            CgVectorPath path = shape.geometry(shapeStyle, vw, vh);
            Matrix4f m = shapeStyle.transform(path, vw, vh);
            if (m != null) {
                Vector3f at = new Vector3f(qx, qy, 0f);
                new Matrix4f(m).invert().transformPosition(at);
                qx = at.x;
                qy = at.y;
            }
            CgFillRule rule = shapeStyle.clipEvenOdd() ? CgFillRule.EVEN_ODD : CgFillRule.NON_ZERO;
            if (!path.isEmpty() && inside(flatten(path), qx, qy, rule)) return true;
        }
        return false;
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
        return stroke && near(contours, x, y, width / 2f, style.lineCap());
    }

    private float diagonal() {
        return (float) (Math.sqrt(vw * vw + vh * vh) / Math.sqrt(2.0));
    }

    /** The path as polylines, sixteen pieces to a curve. */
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
        return inside(contours, x, y, rule);
    }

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

    /** Whether the point is within {@code half} of the path, where a butt or square cap ends it as it is drawn. */
    public static boolean near(List<float[][]> contours, float x, float y, float half, CgStrokeCap cap) {
        float limit = half * half;
        for (float[][] contour : contours) {
            int segments = contour.length - 1;
            boolean closed = contour.length > 2 && contour[0][0] == contour[segments][0] && contour[0][1] == contour[segments][1];
            for (int i = 0; i < segments; i++) {
                float[] a = contour[i], b = contour[i + 1];
                float dx = b[0] - a[0], dy = b[1] - a[1], length = dx * dx + dy * dy;
                float t = length == 0f ? 0f : ((x - a[0]) * dx + (y - a[1]) * dy) / length;
                boolean first = !closed && i == 0, last = !closed && i == segments - 1;
                float reach = cap == CgStrokeCap.SQUARE && length > 0f ? half / (float) Math.sqrt(length) : 0f;
                // Round caps and every join are discs: the clamp. Butt stops flat at the end, square runs on by half a pen
                if (cap == CgStrokeCap.ROUND || length == 0f) {
                    t = Math.max(0f, Math.min(1f, t));
                } else {
                    if (first && t < -reach || last && t > 1f + reach) continue;
                    if (!first) t = Math.max(0f, t);
                    if (!last) t = Math.min(1f, t);
                    if (cap == CgStrokeCap.BUTT) t = Math.max(0f, Math.min(1f, t));
                }
                float ex = a[0] + t * dx - x, ey = a[1] + t * dy - y;
                if (ex * ex + ey * ey <= limit) return true;
            }
        }
        return false;
    }
}
