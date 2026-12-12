package com.crystalgraphics.svg;

import java.util.ArrayDeque;
import java.util.Locale;

import org.joml.Matrix4f;

import com.crystalgraphics.api.canvas.CgCanvas;
import com.crystalgraphics.api.canvas.CgCanvasLayer;
import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.paint.effect.CgFilter;
import com.crystalgraphics.api.paint.CgPaint;
import com.crystalgraphics.api.vector.CgFillRule;
import com.crystalgraphics.api.vector.CgStroke;
import com.crystalgraphics.api.vector.CgVectorPath;

/**
 * Draws an {@link SvgDocument}'s shapes: each node's transform, opacity and visibility from its style, each shape's fill
 * and stroke through CrystalGraphics' path drawing.
 *
 * <p>One painter per draw. It keeps the transform it has applied, which only {@code vector-effect:
 * non-scaling-stroke} reads.</p>
 */
public final class SvgPainter {

    private final CgCanvas canvas;
    private final SvgDocument root;
    private final ArrayDeque<Matrix4f> matrices = new ArrayDeque<>();
    private Matrix4f ctm = new Matrix4f();
    private float vw, vh;

    public SvgPainter(CgCanvas canvas, SvgDocument root) {
        this.canvas = canvas;
        this.root = root;
    }

    /** Draws into the box {@code x, y, w, h}, the {@code viewBox} fitted into it. */
    public void paint(float x, float y, float w, float h) {
        float[] box = root.viewBox();
        float bx = box == null ? 0f : box[0], by = box == null ? 0f : box[1];
        vw = box == null ? w : box[2];
        vh = box == null ? h : box[3];
        float[] fit = fit(bx, by, vw, vh, root.aspect(), x, y, w, h);
        float tx = fit[0], ty = fit[1], sx = fit[2], sy = fit[3];
        canvas.save();
        try {
            canvas.translate(tx, ty);
            canvas.scale(sx, sy);
            ctm = new Matrix4f().translate(tx, ty, 0f).scale(sx, sy, 1f);
            children(root);
        } finally {
            canvas.restore();
        }
    }

    /** Where a viewBox {@code bx, by, bw, bh} lands in the box {@code x, y, w, h}: translation then scale, per {@code preserveAspectRatio}. */
    public static float[] fit(float bx, float by, float bw, float bh, String aspect, float x, float y, float w, float h) {
        String[] words = aspect.toLowerCase(Locale.ROOT).trim().split("\\s+");
        boolean none = words[0].equals("none"), slice = words.length > 1 && words[1].equals("slice");
        float sx = w / bw, sy = h / bh;
        if (!none) sx = sy = slice ? Math.max(sx, sy) : Math.min(sx, sy);
        float ax = !none && words[0].startsWith("xmin") ? 0f : !none && words[0].startsWith("xmax") ? 1f : 0.5f;
        float ay = !none && words[0].contains("ymin") ? 0f : !none && words[0].contains("ymax") ? 1f : 0.5f;
        return new float[] {x + (w - bw * sx) * ax - bx * sx, y + (h - bh * sy) * ay - by * sy, sx, sy};
    }

    private int uses;

    /** {@code use}: what it names drawn here, a symbol fitted into the use's size. */
    private void use(SvgUse use, SvgStyle style) {
        SvgNode target = root.find(use.href());
        if (target == null || target == use || uses >= 8) return;
        uses++;
        canvas.save();
        Matrix4f saved = new Matrix4f(ctm);
        try {
            float x = style.x(vw), y = style.y(vh);
            canvas.translate(x, y);
            ctm.translate(x, y, 0f);
            if (target instanceof SvgSymbol symbol) {
                float w = style.width().isAuto() ? vw : style.width().resolve(vw);
                float h = style.height().isAuto() ? vh : style.height().resolve(vh);
                float[] box = symbol.viewBox();
                if (box != null && w > 0f && h > 0f) {
                    float[] f = fit(box[0], box[1], box[2], box[3], symbol.aspect(), 0f, 0f, w, h);
                    canvas.translate(f[0], f[1]);
                    canvas.scale(f[2], f[3]);
                    ctm.translate(f[0], f[1], 0f).scale(f[2], f[3], 1f);
                }
                children(symbol);
            } else {
                nodeBody(target);
            }
        } finally {
            ctm = saved;
            canvas.restore();
            uses--;
        }
    }

    private void children(SvgNode parent) {
        boolean first = parent instanceof SvgGroup group && group.firstOnly();
        for (SvgNode child : parent.children()) {
            if (!(child instanceof SvgNode node) || !node.drawn()) continue;
            node(node);
            if (first) break;
        }
    }

    private void node(SvgNode node) {
        // Kept to be used, never drawn where they are
        if (!node.drawn()) return;
        nodeBody(node);
    }

    private void nodeBody(SvgNode node) {
        SvgStyle style = node.svgStyle();
        if (style.hidden()) return;
        canvas.save();
        matrices.push(new Matrix4f(ctm));
        CgCanvasLayer layer = null, maskLayer = null;
        try {
            CgVectorPath geometry = node instanceof SvgShape shape ? shape.geometry(style, vw, vh) : null;
            transform(style, geometry);
            float opacity = style.opacity();
            if (opacity < 1f) layer = canvas.layer().opacity(Math.max(0f, opacity));
            clip(style, geometry);
            SvgMask mask = mask(style);
            // The picture is drawn into a layer of its own, which the mask then cuts
            if (mask != null) maskLayer = canvas.layer();
            CgCanvasLayer filterLayer = filter(style, geometry);
            try {
                if (node instanceof SvgShape shape) draw(shape, style, geometry);
                else if (node instanceof SvgText text) drawText(text);
                else if (node instanceof SvgImage image) drawImage(image);
                else if (node instanceof SvgUse use) use(use, style);
                else children(node);
            } finally {
                if (filterLayer != null) filterLayer.close();
            }
            if (mask != null) applyMask(mask, maskLayer);
        } finally {
            if (maskLayer != null) maskLayer.close();
            if (layer != null) layer.close();
            ctm = matrices.pop();
            canvas.restore();
        }
    }

    /** The node's {@code transform} about its {@code transform-origin}, in the box {@code transform-box} names. */
    private void transform(SvgStyle style, CgVectorPath geometry) {
        Matrix4f m = style.transform(geometry, vw, vh);
        if (m == null) return;
        canvas.concat(m.m00(), m.m01(), m.m10(), m.m11(), m.m30(), m.m31());
        ctm.mul(m);
    }

    private void draw(SvgShape shape, SvgStyle style, CgVectorPath geometry) {
        if (geometry.isEmpty() || !style.visible()) return;
        float diagonal = (float) (Math.sqrt(vw * vw + vh * vh) / Math.sqrt(2.0));
        SvgStyle.Paint fillPaintSpec = style.fill(), linePaintSpec = style.stroke();
        float fillOpacity = style.fillOpacity(), strokeOpacity = style.strokeOpacity();
        CgPaint fillPaint = server(fillPaintSpec.server(), geometry, fillOpacity);
        SvgPattern pattern = pattern(fillPaintSpec.server());
        int fill = fillPaint != null ? 0xFFFFFFFF
                : pattern != null ? 0 : scaleAlpha(fillPaintSpec.argb(), fillOpacity);
        CgStroke stroke = stroke(style, geometry, diagonal);
        CgPaint linePaint = stroke == null ? null : server(linePaintSpec.server(), geometry, strokeOpacity);
        SvgPattern strokePattern = stroke == null ? null : pattern(linePaintSpec.server());
        int line = stroke == null ? 0 : linePaint != null ? 0xFFFFFFFF : strokePattern != null ? 0
                : scaleAlpha(linePaintSpec.argb(), strokeOpacity);
        CgFillRule rule = style.evenOdd() ? CgFillRule.EVEN_ODD : CgFillRule.NON_ZERO;
        CgVectorPath filled = geometry.fillRule(rule);
        boolean strokeFirst = style.strokeFirst();
        CgPaint linePaintOrColour = linePaint != null ? linePaint : CgPaint.color(line);
        if (pattern != null) tiles(pattern, geometry.fillRule(rule), null, geometry, fillOpacity);
        if (strokePattern != null) tiles(strokePattern, geometry, stroke, geometry, strokeOpacity);
        if (strokeFirst && stroke != null && (line >>> 24) != 0) canvas.stroke(geometry, stroke, linePaintOrColour);
        if ((fill >>> 24) != 0) canvas.fill(filled, fillPaint != null ? fillPaint : CgPaint.color(fill));
        if (!strokeFirst && stroke != null && (line >>> 24) != 0) canvas.stroke(geometry, stroke, linePaintOrColour);
        if (shape.markable() && !inMarker) markers(style, geometry, stroke == null ? 1f : style.strokeWidth(diagonal));
    }

    private float penX, penY;

    /** A {@code text} and the runs in it, drawn left to right from its point. */
    private void drawText(SvgText text) {
        if (text.tag().equals(SvgText.SPAN)) return;   // drawn by its text
        penX = penY = 0f;
        run(text);
    }

    private void run(SvgText text) {
        SvgStyle style = text.svgStyle();
        if (!style.visible() || style.hidden() || style.textHidden()) return;
        if (!Float.isNaN(text.x())) penX = text.x();
        if (!Float.isNaN(text.y())) penY = text.y();
        penX += text.dx();
        penY += text.dy();
        String content = text.content();
        if (text.pathId() != null) {
            alongPath(text, style, content);
            content = "";
        }
        if (!content.isEmpty()) {
            var face = style.font();
            var layout = com.crystalgraphics.api.text.CgTextLayout.of(content, face).build();
            float w = layout.totalWidth(), ascender = layout.metrics().getAscender(), height = layout.totalHeight();
            float left = switch (style.textAnchor()) {
                case MIDDLE -> penX - w / 2f;
                case END -> penX - w;
                default -> penX;
            };
            float top = switch (style.dominantBaseline()) {
                case HANGING -> penY - ascender * 0.8f;
                case MIDDLE -> penY - ascender + layout.metrics().getXHeight() / 2f;
                case CENTRAL, MATHEMATICAL -> penY - height / 2f;
                case TEXT_TOP -> penY;
                case TEXT_BOTTOM -> penY - height;
                default -> penY - ascender;
            };
            // The CSS text style draws it: fill (a colour or a gradient), stroke and shadows are the element's own
            var draw = canvas.textDraw().text(content).family(face);
            style.applyText(draw, face);
            draw.at(left, top).submit();
            penX += w;
        }
        for (SvgText child : text.runs()) run(child);
    }

    private void drawImage(SvgImage node) {
        if (node.href().isEmpty() || node.href().startsWith("data:") || node.href().contains("://")) return;
        com.crystalgraphics.image.CgImage image = com.crystalgraphics.image.CgImages.of(node.href());
        if (!image.ready() || image.width() <= 0 || image.height() <= 0) return;
        float w = node.width() > 0f ? node.width() : image.width(), h = node.height() > 0f ? node.height() : image.height();
        // The picture's own size fitted into the rectangle: a viewBox the size of the picture
        float[] f = fit(0f, 0f, image.width(), image.height(), node.aspect(), node.x(), node.y(), w, h);
        canvas.image(com.crystalgraphics.api.paint.brush.CgBrush.image(image), f[0], f[1], image.width() * f[2],
                image.height() * f[3]);
    }

    /** The characters of a run along its path: each centred on the point its middle falls at, turned with the path. */
    private void alongPath(SvgText text, SvgStyle style, String content) {
        if (!(root.find(text.pathId()) instanceof SvgShape shape) || content.isEmpty()) return;
        var contours = SvgHit.flatten(shape.geometry(shape.svgStyle(), vw, vh));
        float total = 0f;
        for (float[][] c : contours) for (int i = 0; i + 1 < c.length; i++) total += (float) Math.hypot(c[i + 1][0] - c[i][0], c[i + 1][1] - c[i][1]);
        if (!(total > 0f)) return;
        var face = style.font();
        float distance = text.startPercent() ? text.startOffset() * total : text.startOffset();
        for (int at = 0; at < content.length(); ) {
            int cp = content.codePointAt(at);
            String glyph = new String(Character.toChars(cp));
            at += Character.charCount(cp);
            var layout = com.crystalgraphics.api.text.CgTextLayout.of(glyph, face).build();
            float w = layout.totalWidth();
            float mid = distance + w / 2f;
            distance += w;
            if (mid < 0f || mid > total) continue;
            float[] p = SvgAnimation.pointAlong(contours, mid / total);
            float cos = (float) Math.cos(p[2]), sin = (float) Math.sin(p[2]);
            canvas.save();
            matrices.push(new Matrix4f(ctm));
            try {
                Matrix4f m = new Matrix4f().translate(p[0], p[1], 0f).rotateZ(p[2]);
                canvas.concat(m.m00(), m.m01(), m.m10(), m.m11(), m.m30(), m.m31());
                ctm.mul(m);
                var draw = canvas.textDraw().text(glyph).family(face);
                style.applyText(draw, face);
                draw.at(-w / 2f, -layout.metrics().getAscender()).submit();
            } finally {
                ctm = matrices.pop();
                canvas.restore();
            }
        }
    }

    private boolean inMarker;
    private final java.util.Set<String> patternWarned = new java.util.HashSet<>();

    @javax.annotation.Nullable
    private SvgPattern pattern(@javax.annotation.Nullable String id) {
        return id != null && root.find(id) instanceof SvgPattern pattern ? pattern : null;
    }

    /** The pattern's tile drawn at every place it repeats over the shape's bounds, clipped to the shape. */
    private void tiles(SvgPattern pattern, CgVectorPath shape, @javax.annotation.Nullable CgStroke pen, CgVectorPath bounds,
                       float opacity) {
        float bx = bounds.minX(), by = bounds.minY(), bw = bounds.maxX() - bx, bh = bounds.maxY() - by;
        float reach = pen == null ? 0f : pen.width() / 2f;
        float tw = pattern.userSpace() ? pattern.width() : pattern.width() * bw;
        float th = pattern.userSpace() ? pattern.height() : pattern.height() * bh;
        if (!(tw > 0f) || !(th > 0f) || !(bw > 0f) || !(bh > 0f)) return;
        float tx = pattern.userSpace() ? pattern.x() : bx + pattern.x() * bw;
        float ty = pattern.userSpace() ? pattern.y() : by + pattern.y() * bh;
        // The tiles that reach the shape, in the grid's own space: the bounds (grown by half a pen) taken back through
        // the pattern's transform
        Matrix4f grid = pattern.matrix();
        float[] box4 = {bx - reach, by - reach, bx + bw + reach, by + bh + reach};
        if (grid != null) {
            Matrix4f back = new Matrix4f(grid).invert();
            float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
            for (int c = 0; c < 4; c++) {
                float cx = (c & 1) == 0 ? box4[0] : box4[2], cy = (c & 2) == 0 ? box4[1] : box4[3];
                float qx = back.m00() * cx + back.m10() * cy + back.m30(), qy = back.m01() * cx + back.m11() * cy + back.m31();
                minX = Math.min(minX, qx);
                minY = Math.min(minY, qy);
                maxX = Math.max(maxX, qx);
                maxY = Math.max(maxY, qy);
            }
            box4 = new float[] {minX, minY, maxX, maxY};
        }
        int fromI = (int) Math.floor((box4[0] - tx) / tw), toI = (int) Math.ceil((box4[2] - tx) / tw);
        int fromJ = (int) Math.floor((box4[1] - ty) / th), toJ = (int) Math.ceil((box4[3] - ty) / th);
        if ((long) (toI - fromI) * (toJ - fromJ) > 4096L) {
            if (patternWarned.add("many")) SvgLog.warn("svg: a pattern needing over 4096 tiles is not drawn");
            return;
        }
        float[] box = pattern.viewBox();
        float[] f = box == null ? null : fit(box[0], box[1], box[2], box[3], pattern.aspect(), 0f, 0f, tw, th);
        canvas.save();
        CgCanvasLayer fade = null, content = null;
        try {
            if (pen == null) canvas.clip(shape);
            if (opacity < 1f) fade = canvas.layer().opacity(Math.max(0f, opacity));
            // A stroke keeps the tiles where the pen was: they are drawn into a layer the pen then cuts
            if (pen != null) content = canvas.layer();
            for (int j = fromJ; j < toJ; j++) {
                for (int i = fromI; i < toI; i++) {
                    Matrix4f m = grid == null ? new Matrix4f() : new Matrix4f(grid);
                    m.translate(tx + i * tw, ty + j * th, 0f);
                    if (f != null) m.translate(f[0], f[1], 0f).scale(f[2], f[3], 1f);
                    else if (pattern.contentBoundingBox()) m.scale(bw, bh, 1f);
                    canvas.save();
                    matrices.push(new Matrix4f(ctm));
                    try {
                        canvas.concat(m.m00(), m.m01(), m.m10(), m.m11(), m.m30(), m.m31());
                        ctm.mul(m);
                        children(pattern);
                    } finally {
                        ctm = matrices.pop();
                        canvas.restore();
                    }
                }
            }
            if (pen != null) {
                try (CgCanvasLayer cut = canvas.layer().blend(CgBlendMode.MASK)) {
                    canvas.stroke(shape, pen, 0xFFFFFFFF);
                }
            }
        } finally {
            if (content != null) content.close();
            if (fade != null) fade.close();
            canvas.restore();
        }
    }

    /** {@code marker-start}, {@code -mid} and {@code -end}: a copy of each named marker at its vertices. */
    private void markers(SvgStyle style, CgVectorPath geometry, float strokeWidth) {
        SvgMarker start = marker(style.markerStart());
        SvgMarker mid = marker(style.markerMid());
        SvgMarker end = marker(style.markerEnd());
        if (start == null && mid == null && end == null) return;
        java.util.List<SvgPaths.Vertex> vertices = SvgPaths.vertices(geometry);
        inMarker = true;
        try {
            for (int i = 0; i < vertices.size(); i++) {
                SvgPaths.Vertex vertex = vertices.get(i);
                SvgMarker marker = i == 0 ? start : i == vertices.size() - 1 ? end : mid;
                if (marker == null) continue;
                float turn = vertex.out();
                if (i == vertices.size() - 1) {
                    turn = vertex.in();
                } else if (i > 0) {
                    // Halfway between arriving and leaving, round the shorter way
                    float d = vertex.out() - vertex.in();
                    while (d > Math.PI) d -= 2 * Math.PI;
                    while (d < -Math.PI) d += 2 * Math.PI;
                    turn = vertex.in() + d / 2f;
                }
                drawMarker(marker, vertex.x(), vertex.y(), turn, strokeWidth, i == 0);
            }
        } finally {
            inMarker = false;
        }
    }

    @javax.annotation.Nullable
    private SvgMarker marker(@javax.annotation.Nullable String id) {
        return id != null && root.find(id) instanceof SvgMarker marker ? marker : null;
    }

    private void drawMarker(SvgMarker marker, float x, float y, float radians, float strokeWidth, boolean atStart) {
        float angle = 0f;
        String orient = marker.orient();
        if (orient.startsWith("auto")) {
            angle = (float) Math.toDegrees(radians) + (orient.equals("auto-start-reverse") && atStart ? 180f : 0f);
        } else {
            float[] n = SvgReader.numbersOf(orient);
            if (n.length > 0) angle = n[0];
        }
        float unit = marker.userSpace() ? 1f : strokeWidth;
        float[] box = marker.viewBox();
        float[] f = box == null ? new float[] {0f, 0f, 1f, 1f}
                : fit(box[0], box[1], box[2], box[3], marker.aspect(), 0f, 0f, marker.width(), marker.height());
        float bw = box == null ? marker.width() : box[2], bh = box == null ? marker.height() : box[3];
        // Vertex, turn, the stroke-width scale, then the viewBox into the marker's viewport, its ref on the vertex
        Matrix4f m = new Matrix4f().translate(x, y, 0f).rotateZ((float) Math.toRadians(angle)).scale(unit, unit, 1f);
        float refX = box == null ? marker.refX() : marker.refX() * f[2] + f[0];
        float refY = box == null ? marker.refY() : marker.refY() * f[3] + f[1];
        m.translate(-refX, -refY, 0f);
        canvas.save();
        matrices.push(new Matrix4f(ctm));
        try {
            canvas.concat(m.m00(), m.m01(), m.m10(), m.m11(), m.m30(), m.m31());
            ctm.mul(m);
            // The viewport clips what overflows it
            canvas.clip(0f, 0f, marker.width(), marker.height());
            if (box != null) {
                canvas.translate(f[0], f[1]);
                canvas.scale(f[2], f[3]);
                ctm.translate(f[0], f[1], 0f).scale(f[2], f[3], 1f);
            }
            children(marker);
        } finally {
            ctm = matrices.pop();
            canvas.restore();
        }
    }

    /** The clip the node names, applied until the canvas level it is drawn at is restored. */
    private void clip(SvgStyle style, @javax.annotation.Nullable CgVectorPath geometry) {
        String id = style.clipPathId();
        if (id == null || !(root.find(id) instanceof SvgClipPath clip)) return;
        CgVectorPath.Builder union = CgVectorPath.builder();
        boolean any = false;
        Matrix4f toBox = null;
        if (clip.boundingBox()) {
            if (geometry == null || geometry.isEmpty()) return;
            toBox = new Matrix4f().translate(geometry.minX(), geometry.minY(), 0f)
                    .scale(geometry.maxX() - geometry.minX(), geometry.maxY() - geometry.minY(), 1f);
        }
        for (SvgNode child : clip.children()) {
            if (!(child instanceof SvgShape shape)) continue;
            SvgStyle shapeStyle = shape.svgStyle();
            if (shapeStyle.hidden()) continue;
            CgVectorPath path = shape.geometry(shapeStyle, vw, vh);
            if (path.isEmpty()) continue;
            Matrix4f m = new Matrix4f();
            if (toBox != null) m.mul(toBox);
            Matrix4f own = shapeStyle.transform(path, vw, vh);
            if (own != null) m.mul(own);
            SvgPaths.append(union, path, m);
            any = true;
        }
        // A clip with nothing in it clips everything away
        canvas.clip(any ? union.build() : CgVectorPath.builder().addRect(0f, 0f, 0f, 0f).build());
    }

    /** A layer the node's {@code filter} is applied to, or null where it has none. */
    @javax.annotation.Nullable
    private CgCanvasLayer filter(SvgStyle style, @javax.annotation.Nullable CgVectorPath geometry) {
        var list = style.filter();
        if (list.isNone()) return null;
        CgFilter filter = list.toCg(style.currentColor(),
                id -> root.find(id) instanceof SvgFilter svgFilter ? svgFilter.compile(geometry, vw, vh) : CgFilter.NONE);
        if (filter.isNone()) return null;
        // The filter's region, in the shape's own units: what a primitive draws outside it is not there
        for (String id : list.references()) {
            if (root.find(id) instanceof SvgFilter svgFilter) {
                float[] r = svgFilter.regionFor(geometry, vw, vh);
                if (r[2] > 0f && r[3] > 0f) return canvas.layer(r[0], r[1], r[2], r[3]).filter(filter);
            }
        }
        return canvas.layer().filter(filter);
    }

    @javax.annotation.Nullable
    private SvgMask mask(SvgStyle style) {
        String id = style.maskId();
        return id != null && root.find(id) instanceof SvgMask mask ? mask : null;
    }

    /** Cuts the picture drawn since {@code content} opened by what the mask's own content shows. */
    private void applyMask(SvgMask mask, CgCanvasLayer content) {
        boolean alpha = mask.svgStyle().alphaMask();
        try (CgCanvasLayer cut = canvas.layer().blend(CgBlendMode.MASK)) {
            CgCanvasLayer inner = alpha ? null : canvas.layer().filter(CgFilter.matrix(LUMINANCE));
            try {
                children(mask);
            } finally {
                if (inner != null) inner.close();
            }
        }
    }

    /** Luminance to alpha, SVG's: the colour goes, and the alpha is the weighted sum of red, green and blue. */
    private static final float[] LUMINANCE = {
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            0.2125f, 0.7154f, 0.0721f, 0f, 0f};

    /** The paint a {@code url(#id)} names among the {@code svg}'s gradients, or null where it names none. */
    @javax.annotation.Nullable
    private CgPaint server(@javax.annotation.Nullable String id, CgVectorPath geometry, float opacity) {
        if (id == null || !(root.find(id) instanceof SvgGradient gradient)) return null;
        return gradient.paint(root, geometry.minX(), geometry.minY(), geometry.maxX() - geometry.minX(),
                geometry.maxY() - geometry.minY(), vw, vh, opacity);
    }

    private CgStroke stroke(SvgStyle style, CgVectorPath geometry, float diagonal) {
        float w = style.strokeWidth(diagonal);
        if (!(w > 0f)) return null;
        if (style.nonScalingStroke()) {
            // The pen stays as wide as it was asked on the screen, whatever the shape was scaled by
            float scale = (float) Math.sqrt(Math.abs(ctm.m00() * ctm.m11() - ctm.m10() * ctm.m01()));
            if (scale > 0f) w /= scale;
        }
        CgStroke out = CgStroke.of(w).cap(style.lineCap()).join(style.lineJoin()).miterLimit(Math.max(1f, style.miterLimit()));
        float[] dashes = style.dashes(diagonal);
        if (dashes.length > 0) {
            // `path-length` rescales the pattern, so a dash of 10 is a tenth of a path-length of 100
            float declared = style.pathLength();
            float scale = Float.isNaN(declared) || declared <= 0f ? 1f : geometry.length() / declared;
            float[] scaled = new float[dashes.length];
            for (int i = 0; i < dashes.length; i++) scaled[i] = dashes[i] * scale;
            out = out.dash(scaled).dashOffset(style.dashOffset(diagonal) * scale);
        }
        return out;
    }

    static int scaleAlpha(int argb, float opacity) {
        if (opacity >= 1f) return argb;
        int alpha = Math.round((argb >>> 24) * Math.max(0f, opacity));
        return alpha << 24 | argb & 0xFFFFFF;
    }
}
