package com.crystalgraphics.svg.render;

import com.crystalgraphics.storage.web.CgDataUrl;
import com.crystalgraphics.svg.element.SvgText;
import com.crystalgraphics.svg.element.SvgImage;
import com.crystalgraphics.media.image.CgImages;
import com.crystalgraphics.svg.SvgPicture;
import com.crystalgraphics.media.image.CgImage;
import com.crystalgraphics.svg.SvgGeometry;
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
 * <p>A stroke is hit where it is drawn: its width, caps, joins and dashes. A nested {@code svg} is a viewport (its content is hit only inside it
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
        if (svg.collapsed()) return null;
        SvgHit hit = new SvgHit(svg);
        float[] box = svg.viewBox();
        hit.vw = box == null ? w : box[2];
        hit.vh = box == null ? h : box[3];
        float[] fit = svg.panned(SvgPainter.fit(box == null ? 0f : box[0], box == null ? 0f : box[1], hit.vw, hit.vh, svg.aspect(),
                0f, 0f, w, h), 0f, 0f, w, h);
        // The point in the viewBox's units
        float px = (x - fit[0]) / fit[2], py = (y - fit[1]) / fit[3];
        return hit.children(svg, px, py);
    }

    /** The shape at {@code (x, y)} of the {@code viewBox}, whatever part of it shows, or null. */
    @Nullable
    public static SvgNode shapeAt(SvgDocument svg, float x, float y) {
        if (svg.collapsed()) return null;
        SvgHit hit = new SvgHit(svg);
        float[] box = svg.viewBox();
        hit.vw = box == null ? 0f : box[2];
        hit.vh = box == null ? 0f : box[3];
        return hit.children(svg, x, y);
    }

    /** Whether {@code (x, y)} of the {@code viewBox} is on what {@code node} paints, whatever is in front of it. */
    public static boolean isOn(SvgDocument svg, SvgNode node, float x, float y) {
        SvgHit hit = new SvgHit(svg);
        float[] v = SvgGeometry.viewport(node);
        hit.vw = v[0];
        hit.vh = v[1];
        float[] at = node.parent() == null ? new float[] {x, y} : SvgGeometry.fromDocument(node.parent(), x, y);
        return node == svg ? hit.children(svg, x, y) != null : hit.node(node, at[0], at[1]) != null;
    }

    @Nullable
    private SvgNode children(SvgNode parent, float x, float y) {
        List<SvgNode> kids = parent.children();
        if (parent instanceof SvgGroup group && group.firstOnly()) {
            for (SvgNode kid : kids) if (kid.drawn()) return node(kid, x, y);
            return null;
        }
        for (int i = kids.size() - 1; i >= 0; i--) {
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
        Matrix4f m = SvgGeometry.transform(node, style, geometry, vw, vh);
        // The point in this node's own space: undo its transform
        Vector3f at = new Vector3f(x, y, 0f);
        if (m != null) {
            Matrix4f inverse = new Matrix4f(m).invert();
            inverse.transformPosition(at);
        }
        if (!clipAllows(style, SvgPainter.area(root, node, style, geometry, vw, vh), at.x, at.y)) return null;
        if (node instanceof SvgShape shape) {
            return over(shape, style, geometry, at.x, at.y) ? shape : null;
        }
        if (node instanceof SvgText text) return text.tag().equals(SvgText.TEXT) ? text(text, at.x, at.y) : null;
        if (node instanceof SvgImage image) return over(image, style, at.x, at.y) ? image : null;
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
                if (symbol.collapsed() || styleOf(symbol).hidden()) return null;
                if (Float.isNaN(w)) w = Float.isNaN(symbol.width()) ? vw : symbol.width();
                if (Float.isNaN(h)) h = Float.isNaN(symbol.height()) ? vh : symbol.height();
                if (!symbol.svgStyle().overflowVisible() && (ox < 0f || oy < 0f || ox > w || oy > h)) return null;
                float[] box = symbol.viewBox();
                if (box != null && w > 0f && h > 0f) {
                    float[] f = SvgPainter.fit(box[0], box[1], box[2], box[3], symbol.aspect(), 0f, 0f, w, h);
                    ox = (ox - f[0]) / f[2];
                    oy = (oy - f[1]) / f[3];
                }
                // A percentage inside it is of the viewport it makes
                float outerW = vw, outerH = vh;
                vw = box != null ? box[2] : w;
                vh = box != null ? box[3] : h;
                try {
                    return children(symbol, ox, oy) != null ? use : null;
                } finally {
                    vw = outerW;
                    vh = outerH;
                }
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
        float w = !Float.isNaN(useWidth) ? useWidth : viewport.size("width", style, vw);
        float h = !Float.isNaN(useHeight) ? useHeight : viewport.size("height", style, vh);
        useWidth = useHeight = Float.NaN;
        if (viewport.collapsed()) return null;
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

    /** The run of {@code text} whose character box holds the point: the last drawn where they overlap. */
    @Nullable
    private SvgNode text(SvgText text, float x, float y) {
        SvgNode found = null;
        for (SvgTextLayout.Glyph glyph : SvgTextLayout.runs(text, this::styleOf, vw, vh)) {
            if (!glyph.contains(x, y)) continue;
            SvgStyle style = styleOf(glyph.owner());
            SvgStyle.SvgPointerEvents events = style.pointerEvents();
            if (events == SvgStyle.SvgPointerEvents.NONE) continue;
            if (answers(events, style.visible(), (style.fill().argb() >>> 24) != 0, (style.stroke().argb() >>> 24) != 0)) {
                found = glyph.owner();
            }
        }
        return found;
    }

    private boolean over(SvgImage image, SvgStyle style, float x, float y) {
        SvgStyle.SvgPointerEvents events = style.pointerEvents();
        if (events == SvgStyle.SvgPointerEvents.NONE || !answers(events, style.visible(), true, false)) return false;
        float w = image.width(style, vw), h = image.height(style, vh);
        if ((w <= 0f || h <= 0f) && !image.href().isEmpty() && (CgDataUrl.is(image.href()) || !image.href().contains("://"))) {
            if (SvgPicture.named(image.source())) {
                SvgPicture picture = SvgPicture.of(image.source());
                if (picture != null) {
                    if (w <= 0f) w = picture.width();
                    if (h <= 0f) h = picture.height();
                }
            } else {
                CgImage picture = CgImages.of(image.source());
                if (picture.ready()) {
                    if (w <= 0f) w = picture.width();
                    if (h <= 0f) h = picture.height();
                }
            }
        }
        return x >= image.x() && y >= image.y() && x <= image.x() + w && y <= image.y() + h;
    }

    /** Whether something painted only in part answers: text and images have no separate fill and stroke to hit. */
    private static boolean answers(SvgStyle.SvgPointerEvents events, boolean visible, boolean filled, boolean stroked) {
        return switch (events) {
            case VISIBLEFILL, VISIBLESTROKE, VISIBLE -> visible;
            case PAINTED -> filled || stroked;
            case FILL, STROKE, ALL, BOUNDING_BOX -> true;
            default -> visible && (filled || stroked);
        };
    }

    private boolean over(SvgShape shape, SvgStyle style, CgVectorPath geometry, float x, float y) {
        SvgStyle.SvgPointerEvents events = style.pointerEvents();
        if (events == SvgStyle.SvgPointerEvents.NONE || geometry == null || geometry.isEmpty()) return false;
        if (events == SvgStyle.SvgPointerEvents.BOUNDING_BOX) {
            return x >= geometry.minX() && x <= geometry.maxX() && y >= geometry.minY() && y <= geometry.maxY();
        }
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
        return stroke && width > 0f && SvgPaths.onStroke(geometry, SvgPaths.pen(style, geometry, width, SvgPaths.diagonal(vw, vh)), x, y);
    }
}
