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
        return hit.children(svg, px, py);
    }

    @Nullable
    private SvgNode children(SvgNode parent, float x, float y) {
        List<SvgNode> kids = parent.children();
        boolean first = parent instanceof SvgGroup group && group.firstOnly();
        for (int i = first ? 0 : kids.size() - 1; first ? i < Math.min(1, kids.size()) : i >= 0; i += first ? 1 : -1) {
            SvgNode node = kids.get(i);
            if (!node.drawn()) continue;
            SvgNode found = node(node, x, y);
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
    private SvgNode node(SvgNode node, float x, float y) {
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
        if (node instanceof SvgUse use) return use(use, style, at.x, at.y);
        if (node instanceof SvgViewport viewport) return viewport(viewport, style, at.x, at.y);
        return children(node, at.x, at.y);
    }

    private int depth;

    /** What a {@code use} names, moved by the use's x and y and a symbol fitted into its size; the use is the hit. */
    @Nullable
    private SvgNode use(SvgUse use, SvgStyle style, float x, float y) {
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
                float w = use.sizedWidth(style, vw), h = use.sizedHeight(style, vh);
                if (Float.isNaN(w)) w = vw;
                if (Float.isNaN(h)) h = vh;
                if (!symbol.svgStyle().overflowVisible() && (ox < 0f || oy < 0f || ox > w || oy > h)) return null;
                float[] box = symbol.viewBox();
                if (box != null && w > 0f && h > 0f) {
                    float[] f = SvgPainter.fit(box[0], box[1], box[2], box[3], symbol.aspect(), 0f, 0f, w, h);
                    ox = (ox - f[0]) / f[2];
                    oy = (oy - f[1]) / f[3];
                }
                return children(symbol, ox, oy) != null ? use : null;
            }
            if (target instanceof SvgViewport) {
                useWidth = use.sizedWidth(style, vw);
                useHeight = use.sizedHeight(style, vh);
            }
            return node(target, ox, oy) != null ? use : null;
        } finally {
            depth--;
            usedRoot = outerRoot;
            usedFrom = outerFrom;
            root = outerDocument;
        }
    }

    /** The size a {@code use} gives the viewport it names, NaN where it gives none. */
    private float useWidth = Float.NaN, useHeight = Float.NaN;

    @Nullable
    private SvgNode viewport(SvgViewport viewport, SvgStyle style, float x, float y) {
        float w = !Float.isNaN(useWidth) ? useWidth : style.width().or(vw, vw);
        float h = !Float.isNaN(useHeight) ? useHeight : style.height().or(vh, vh);
        useWidth = useHeight = Float.NaN;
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
            return children(viewport, ox, oy);
        } finally {
            vw = outerW;
            vh = outerH;
        }
    }

    /** Whether the node's {@code clip-path} lets the point (in the node's own space) through. */
    private boolean clipAllows(SvgStyle style, @Nullable CgVectorPath geometry, float x, float y) {
        String id = style.clipPathId();
        if (id == null || !(root.find(id) instanceof SvgClipPath clip)) return true;
        List<SvgClipPath.Part> parts = clip.parts(root, geometry, vw, vh);
        if (parts == null) return true;
        for (SvgClipPath.Part part : parts) {
            Matrix4f back = new Matrix4f(part.toClipped());
            if (back.determinant() == 0f) continue;
            Vector3f at = back.invert().transformPosition(new Vector3f(x, y, 0f));
            CgFillRule rule = part.evenOdd() ? CgFillRule.EVEN_ODD : CgFillRule.NON_ZERO;
            if (SvgPaths.contains(SvgPaths.flatten(part.path()), at.x, at.y, rule)) return true;
        }
        return false;
    }

    private boolean over(SvgShape shape, SvgStyle style, CgVectorPath geometry, float x, float y) {
        SvgStyle.SvgPointerEvents events = style.pointerEvents();
        if (events == SvgStyle.SvgPointerEvents.NONE || geometry == null || geometry.isEmpty()) return false;
        boolean visible = style.visible();
        boolean painted = (style.fill().argb() >>> 24) != 0;
        float width = style.strokeWidth(SvgPaths.diagonal(vw, vh));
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
        List<float[][]> contours = SvgPaths.flatten(geometry);
        CgFillRule rule = style.evenOdd() ? CgFillRule.EVEN_ODD
                : CgFillRule.NON_ZERO;
        if (fill && SvgPaths.contains(contours, x, y, rule)) return true;
        return stroke && SvgPaths.near(contours, x, y, width / 2f, style.lineCap());
    }
}
