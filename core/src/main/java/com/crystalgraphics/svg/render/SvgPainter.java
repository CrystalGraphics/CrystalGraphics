package com.crystalgraphics.svg.render;

import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.storage.web.CgDataUrl;
import com.crystalgraphics.svg.style.SvgMaskLayer;
import com.crystalgraphics.svg.SvgGeometry;
import com.crystalgraphics.api.texture.CgSampler;
import com.crystalgraphics.api.paint.effect.CgEffect;
import com.crystalgraphics.api.paint.effect.CgFilterGraph;
import com.crystalgraphics.text.render.CgTextDraw;
import com.crystalgraphics.text.style.CgTextStyle;
import java.util.ArrayList;
import java.util.function.Consumer;
import com.crystalgraphics.media.image.CgImages;
import java.util.HashSet;
import java.util.Set;
import com.crystalgraphics.api.paint.brush.CgBrush;
import com.crystalgraphics.api.paint.brush.CgFit;
import com.crystalgraphics.api.font.CgFontMetrics;
import com.crystalgraphics.svg.SvgPicture;
import com.crystalgraphics.media.image.CgImage;
import javax.annotation.Nullable;
import java.util.List;
import java.util.Arrays;
import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.SvgLog;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.element.SvgGroup;
import com.crystalgraphics.svg.element.SvgImage;
import com.crystalgraphics.svg.element.SvgShape;
import com.crystalgraphics.svg.element.SvgSymbol;
import com.crystalgraphics.svg.element.SvgText;
import com.crystalgraphics.svg.element.SvgUse;
import com.crystalgraphics.svg.element.SvgViewport;
import com.crystalgraphics.svg.paint.SvgClipPath;
import com.crystalgraphics.svg.paint.SvgFilter;
import com.crystalgraphics.svg.paint.SvgGradient;
import com.crystalgraphics.svg.paint.SvgMarker;
import com.crystalgraphics.svg.paint.SvgMask;
import com.crystalgraphics.svg.paint.SvgPattern;
import com.crystalgraphics.svg.parse.SvgReader;
import com.crystalgraphics.svg.style.SvgStyle;
import com.crystalgraphics.svg.style.SvgUsedStyle;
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
    private SvgDocument root;
    /** Saved transforms, a slot a level, reused across paints. */
    private Matrix4f[] saved = new Matrix4f[16];
    private int savedDepth;
    private final Matrix4f ctm = new Matrix4f();
    /** A step from here, built and applied at once. */
    private final Matrix4f step = new Matrix4f();
    private float vw, vh;

    /** The colour {@code currentcolor} paints in, and every paint of a flat picture. */
    private int color = 0xFF000000;
    private boolean flat;
    /** Multiplied into every colour drawn. */
    private int tint = 0xFFFFFFFF;
    /** Stroke width in canvas units for a flat picture, or 0 to keep the picture's own. */
    private float flatStroke;

    /** A painter of {@code root} onto {@code canvas}. */
    public SvgPainter(CgCanvas canvas, SvgDocument root) {
        this.canvas = canvas;
        this.root = root;
    }

    /** A painter with no document yet: {@link #document} sets what it paints next, so one painter serves a canvas for good. */
    public SvgPainter(CgCanvas canvas) {
        this.canvas = canvas;
    }

    /** Paints {@code root} next, with the plain colours a new painter has. */
    public SvgPainter document(SvgDocument root) {
        this.root = root;
        this.color = 0xFF000000;
        this.flat = false;
        this.tint = 0xFFFFFFFF;
        this.flatStroke = 0f;
        this.uses = 0;
        this.drawn = 0;
        this.selfDraws = 0;
        this.savedDepth = 0;
        this.underText = null;
        return this;
    }

    /**
     * Paints {@code currentcolor} in {@code color}, and every paint in it where {@code flat}; {@code tint} multiplies what
     * is drawn; {@code flatStroke} is the stroke width of a flat picture in the canvas's units (0 keeps each stroke's own).
     *
     * <pre>{@code
     * new SvgPainter(canvas, picture.document()).colors(theme.text(), false, 0xFFFFFFFF, 0f).paint(x, y, 16, 16);
     * }</pre>
     */
    public SvgPainter colors(int color, boolean flat, int tint, float flatStroke) {
        this.color = color;
        this.flat = flat;
        this.tint = tint;
        this.flatStroke = flatStroke;
        return this;
    }

    /** What a paint draws as: the picture's colour for {@code currentcolor} or a flat picture, times the tint. */
    private int paintArgb(SvgStyle.Paint paint, float opacity) {
        int base = paint.argb();
        if (flat || paint.current() && !ownColor) base = (color & 0xFFFFFF) | (Math.round((color >>> 24) * (base >>> 24) / 255f) << 24);
        return scaleAlpha(multiply(base, tint), opacity);
    }

    /** Each channel of {@code a} times that of {@code b}, alpha too. */
    public static int multiply(int a, int b) {
        if (b == 0xFFFFFFFF) return a;
        int r = ((a >>> 24) * (b >>> 24) + 127) / 255, g = (((a >> 16) & 255) * ((b >> 16) & 255) + 127) / 255;
        int bl = (((a >> 8) & 255) * ((b >> 8) & 255) + 127) / 255, c = ((a & 255) * (b & 255) + 127) / 255;
        return r << 24 | g << 16 | bl << 8 | c;
    }

    /**
     * Draws in the document's own units under the canvas's current transform, nothing fitted or clipped: what a brush that
     * places the picture itself uses. Percentages are of {@code viewportWidth} by {@code viewportHeight}; the transform
     * scales the units by {@code scaleX} and {@code scaleY}, which a stroke told to be so many canvas units wide needs.
     */
    public void paintUnits(float viewportWidth, float viewportHeight, float scaleX, float scaleY) {
        vw = viewportWidth;
        vh = viewportHeight;
        ctm.identity().scale(scaleX, scaleY, 1f);
        canvas.save();
        try {
            children(root);
        } finally {
            canvas.restore();
        }
    }

    /** Draws {@code node} alone, in its own user space under the canvas's transform, wherever it is kept. */
    public void paintNode(SvgNode node) {
        float[] box = root.viewBox();
        vw = box == null ? 0f : box[2];
        vh = box == null ? 0f : box[3];
        ctm.identity();
        canvas.save();
        try {
            nodeBody(node);
        } finally {
            canvas.restore();
        }
    }

    /** Draws into the box {@code x, y, w, h}, the {@code viewBox} fitted into it. */
    public void paint(float x, float y, float w, float h) {
        root.checkNames();
        if (root.collapsed()) return;
        float[] box = root.viewBox();
        float bx = box == null ? 0f : box[0], by = box == null ? 0f : box[1];
        vw = box == null ? w : box[2];
        vh = box == null ? h : box[3];
        float[] fit = root.panned(fit(bx, by, vw, vh, root.aspect(), x, y, w, h), x, y, w, h);
        float tx = fit[0], ty = fit[1], sx = fit[2], sy = fit[3];
        canvas.save();
        try {
            canvas.translate(tx, ty);
            canvas.scale(sx, sy);
            ctm.identity().translate(tx, ty, 0f).scale(sx, sy, 1f);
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
    /** What one paint may draw, {@code use}d nodes counted: a file made of nested {@code use}s multiplies. */
    private static final int MAX_NODES = 100_000;
    private int drawn;

    /** The {@code use} being drawn, the element it names and the style it hands down: null outside one. */
    private SvgNode usedBy, usedRoot;
    private SvgStyle usedFrom;

    /** The style {@code node} is drawn with: under a {@code use}, what is inherited comes from the {@code use}. */
    private SvgStyle styleOf(SvgNode node) {
        for (SvgNode n = node; usedRoot != null && n != null; n = n.parent()) {
            if (n == usedRoot) return new SvgUsedStyle(node, usedRoot, usedFrom);
        }
        return node.svgStyle();
    }

    /** {@code paint-order} as written: the {@code use}'s where nothing in what it draws writes one. */
    private SvgNode paintOrderSource(SvgNode shape) {
        return usedBy != null && !styleOf(shape).declares(SvgStyle.Inherited.PAINT_ORDER) ? usedBy : shape;
    }

    /** {@code use}: what it names drawn here, a symbol fitted into the use's size. */
    private void use(SvgUse use, SvgStyle style) {
        SvgNode target = root.find(use.href());
        // A target that draws nothing where it is (a symbol, a shape in defs) is what use is for; a failed g is not
        if (target == null || target == use || !target.conditionsMet() || uses >= 8 || ++drawn > MAX_NODES) return;
        uses++;
        SvgDocument outerDocument = root;
        if (target.document() != null) root = target.document();
        SvgNode outerBy = usedBy, outerRoot = usedRoot;
        SvgStyle outerFrom = usedFrom;
        Context outerFill = contextFill, outerStroke = contextStroke;
        canvas.save();
        pushCtm();
        try {
            float x = style.x(vw), y = style.y(vh);
            canvas.translate(x, y);
            ctm.translate(x, y, 0f);
            contextFill = context(0, use, "fill", style.fill(), outerFill, null, x, y);
            contextStroke = context(1, use, "stroke", style.stroke(), outerStroke, null, x, y);
            usedBy = use;
            usedRoot = target;
            usedFrom = style;
            if (target instanceof SvgSymbol symbol) {
                if (symbol.collapsed() || styleOf(symbol).hidden()) return;
                float w = use.sizedWidth(style, vw), h = use.sizedHeight(style, vh);
                if (Float.isNaN(w)) w = Float.isNaN(symbol.width()) ? vw : symbol.width();
                if (Float.isNaN(h)) h = Float.isNaN(symbol.height()) ? vh : symbol.height();
                float[] box = symbol.viewBox();
                if (!symbol.svgStyle().overflowVisible() && w > 0f && h > 0f) canvas.clip(0f, 0f, w, h);
                if (box != null && w > 0f && h > 0f) {
                    float[] f = fit(box[0], box[1], box[2], box[3], symbol.aspect(), 0f, 0f, w, h);
                    canvas.translate(f[0], f[1]);
                    canvas.scale(f[2], f[3]);
                    ctm.translate(f[0], f[1], 0f).scale(f[2], f[3], 1f);
                }
                // A percentage inside it is of the viewport it makes
                float outerW = vw, outerH = vh;
                vw = box != null ? box[2] : w;
                vh = box != null ? box[3] : h;
                try {
                    children(symbol);
                } finally {
                    vw = outerW;
                    vh = outerH;
                }
            } else {
                if (target instanceof SvgViewport) {
                    useWidth = use.sizedWidth(style, vw);
                    useHeight = use.sizedHeight(style, vh);
                }
                nodeBody(target);
            }
        } finally {
            popCtm();
            canvas.restore();
            contextFill = outerFill;
            contextStroke = outerStroke;
            usedBy = outerBy;
            usedRoot = outerRoot;
            usedFrom = outerFrom;
            root = outerDocument;
            uses--;
        }
    }

    @Nullable
    private Consumer<SvgText> underText;

    /**
     * Calls {@code paint} before each {@code text} is drawn, the canvas in that text's own units: what a selection or a
     * highlight is drawn with. Null for nothing.
     *
     * <pre>{@code
     * painter.underText(text -> canvas.box(0, 0, 10, 10).fill(0x5533AAFF).draw());
     * }</pre>
     */
    public SvgPainter underText(@Nullable Consumer<SvgText> paint) {
        underText = paint;
        return this;
    }

    /** The size a {@code use} gives the viewport it names, NaN where it gives none. */
    private float useWidth = Float.NaN, useHeight = Float.NaN;

    /** A nested {@code svg}: a viewport at its position and size, its {@code viewBox} fitted, clipped unless overflow shows. */
    private void viewport(SvgViewport viewport, SvgStyle style) {
        float ow = useWidth, oh = useHeight;
        useWidth = useHeight = Float.NaN;
        float x = style.x(vw), y = style.y(vh);
        float w = !Float.isNaN(ow) ? ow : viewport.size("width", style, vw);
        float h = !Float.isNaN(oh) ? oh : viewport.size("height", style, vh);
        if (!(w > 0f) || !(h > 0f) || viewport.collapsed()) return;
        float outerW = vw, outerH = vh;
        canvas.save();
        pushCtm();
        try {
            canvas.translate(x, y);
            ctm.translate(x, y, 0f);
            if (!style.overflowVisible()) canvas.clip(0f, 0f, w, h);
            float[] box = viewport.viewBox();
            if (box != null) {
                float[] f = fit(box[0], box[1], box[2], box[3], viewport.aspect(), 0f, 0f, w, h);
                canvas.translate(f[0], f[1]);
                canvas.scale(f[2], f[3]);
                ctm.translate(f[0], f[1], 0f).scale(f[2], f[3], 1f);
                vw = box[2];
                vh = box[3];
            } else {
                vw = w;
                vh = h;
            }
            children(viewport);
        } finally {
            vw = outerW;
            vh = outerH;
            popCtm();
            canvas.restore();
        }
    }

    private void children(SvgNode parent) {
        boolean first = parent instanceof SvgGroup group && group.firstOnly();
        for (SvgNode child : parent.children()) {
            if (!child.drawn()) continue;
            nodeBody(child);
            if (first) break;
        }
    }

    private void nodeBody(SvgNode node) {
        SvgStyle style = styleOf(node);
        if (style.hidden()) return;
        canvas.save();
        pushCtm();
        CgCanvasLayer layer = null, maskLayer = null, blendLayer = null, paintLayer = null;
        try {
            CgVectorPath geometry = node instanceof SvgShape shape ? shape.geometry(style, vw, vh) : null;
            Matrix4f own = SvgGeometry.transform(node, style, geometry, vw, vh);
            if (own != null) concat(own);
            CgVectorPath area = area(root, node, style, geometry, vw, vh);
            // A blended or isolated node is drawn into a group of its own, which then meets what is under it
            var blend = style.blendMode();
            if (blend != null) blendLayer = canvas.layer().blend(blend);
            else if (style.isolated()) blendLayer = canvas.layer();
            float opacity = style.opacity();
            boolean inPaint = opacity < 1f && node instanceof SvgShape shape && paintsOnce(shape, style);
            if (opacity < 1f && !inPaint) layer = canvas.layer().opacity(Math.max(0f, opacity));
            SvgClipPath textClip = clip(style, area);
            if (textClip != null) paintLayer = canvas.layer();
            List<SvgMaskLayer> masking = maskLayersOf(node, style, geometry);
            if (!masking.isEmpty()) maskLayer = canvas.layer();
            SvgMask mask = mask(style);
            // The picture is drawn into a layer of its own, which the mask then cuts
            if (mask != null && maskLayer == null) maskLayer = canvas.layer();
            CgCanvasLayer filterLayer = filter(style, area);
            try {
                if (node instanceof SvgShape shape) {
                    // Inside the filter: it rounds alpha, which is only coverage for an opaque paint
                    CgCanvasLayer crisp = style.crispEdges() && !inPaint && opaque(style) ? canvas.layer().filter(CRISP) : null;
                    try {
                        draw(shape, style, geometry, inPaint ? Math.max(0f, opacity) : 1f);
                    } finally {
                        if (crisp != null) crisp.close();
                    }
                }
                else if (node instanceof SvgText text) {
                    if (underText != null) underText.accept(text);
                    drawText(text);
                }
                else if (node instanceof SvgImage image) drawImage(image, style);
                else if (node instanceof SvgUse use) use(use, style);
                else if (node instanceof SvgViewport viewport) viewport(viewport, style);
                else children(node);
            } finally {
                if (filterLayer != null) filterLayer.close();
            }
            if (mask != null) applyMask(mask, area, style.maskAlpha());
            if (textClip != null) applyClip(textClip, area);
            if (!masking.isEmpty()) applyMaskLayers(masking, style.maskAlpha());
        } finally {
            if (maskLayer != null) maskLayer.close();
            if (paintLayer != null) paintLayer.close();
            if (layer != null) layer.close();
            if (blendLayer != null) blendLayer.close();
            popCtm();
            canvas.restore();
        }
    }

    /**
     * What a filter's region and {@code objectBoundingBox} units are fractions of: a shape's {@code geometry}, or the box
     * of a node that is no shape, measured only where its filter, mask or clip asks.
     */
    @Nullable
    static CgVectorPath area(SvgDocument root, SvgNode node, SvgStyle style, @Nullable CgVectorPath geometry, float vw, float vh) {
        if (geometry != null) return geometry;
        boolean asked = !style.filter().isNone() && !style.filter().references().isEmpty()
                || style.maskId() != null && root.find(style.maskId()) instanceof SvgMask
                || style.clipPathId() != null && root.find(style.clipPathId()) instanceof SvgClipPath clip && clip.boundingBox();
        return asked ? SvgGeometry.area(node, vw, vh) : null;
    }

    /** {@code m} applied to the canvas and to what is known of its transform. */
    private void concat(Matrix4f m) {
        canvas.concat(m.m00(), m.m01(), m.m10(), m.m11(), m.m30(), m.m31());
        ctm.mul(m);
    }

    /**
     * Whether {@code shape} covers each pixel once, with one colour or gradient: its {@code opacity} is then its paint's,
     * and it needs no layer. A drawing of a few hundred see-through shapes was as many passes.
     */
    static boolean paintsOnce(SvgShape shape, SvgStyle style) {
        if (style.crispEdges() || !style.filter().isNone()) return false;
        if (shape.markable() && (style.markerStart() != null || style.markerMid() != null || style.markerEnd() != null)) return false;
        return !paints(shape, "fill", style.fill()) || !paints(shape, "stroke", style.stroke());
    }

    private static boolean paints(SvgShape shape, String property, SvgStyle.Paint paint) {
        return shape.contextPaint(property) != null || paint.server() != null || paint.current() || paint.argb() >>> 24 != 0;
    }

    /**
     * @param shape   a shape, or the text a decoration line belongs to
     * @param opacity the shape's own, where it is painted in rather than given a layer
     */
    private void draw(SvgNode shape, SvgStyle style, CgVectorPath geometry, float opacity) {
        if (geometry.isEmpty() || !style.visible()) return;
        float diagonal = SvgPaths.diagonal(vw, vh);
        ownColor = shape.declaresColor() || usedBy != null && usedBy.declaresColor();
        Context fillContext = contextOf(shape.contextPaint("fill"), style.fill());
        Context lineContext = contextOf(shape.contextPaint("stroke"), style.stroke());
        SvgStyle.Paint fillPaintSpec = paintOf(fillContext, style.fill(), shape, style);
        SvgStyle.Paint linePaintSpec = paintOf(lineContext, style.stroke(), shape, style);
        float fillOpacity = style.fillOpacity() * opacity, strokeOpacity = style.strokeOpacity() * opacity;
        String fillServer = flat ? null : fillPaintSpec.server();
        if (!flat) {
            checkPaint(fillPaintSpec, "a fill");
            checkPaint(linePaintSpec, "a stroke");
        }
        // A server taken through a context is laid over the context's box, not this shape's
        boolean fillAway = fillServer != null && fillContext != null;
        CgVectorPath fillBox = fillAway ? boxOf(fillContext) : geometry;
        Matrix4f fillFrame = fillAway ? frameOf(fillContext) : null;
        if (fillAway && (fillBox == null || fillFrame == null)) fillServer = null;
        Matrix4f fillSpace = space(fillServer, fillBox, fillFrame);
        CgPaint fillPaint = server(fillServer, geometry, fillBox, fillSpace, fillOpacity);
        SvgPattern.Tile pattern = tile(fillServer);
        int fill = fillPaint != null ? 0xFFFFFFFF
                : pattern != null || stopless(fillServer) ? 0 : paintArgb(fillPaintSpec, fillOpacity);
        SvgShape own = shape instanceof SvgShape s ? s : null;
        CgStroke stroke = own != null ? own.stroke(this, style, geometry, diagonal) : stroke(style, geometry, diagonal);
        String lineServer = flat ? null : linePaintSpec.server();
        boolean lineAway = lineServer != null && lineContext != null;
        CgVectorPath lineBox = lineAway ? boxOf(lineContext) : geometry;
        Matrix4f lineFrame = lineAway ? frameOf(lineContext) : null;
        if (lineAway && (lineBox == null || lineFrame == null)) lineServer = null;
        Matrix4f lineSpace = stroke == null ? null : space(lineServer, lineBox, lineFrame);
        // Given in a space of its own, the stroke is filled: the paint maps onto what is filled
        CgVectorPath outline = lineSpace == null ? null : SvgPaths.outline(geometry, stroke);
        CgPaint linePaint = stroke == null ? null
                : server(lineServer, outline != null ? outline : geometry, lineAway ? lineBox : null, lineSpace,
                        strokeOpacity);
        SvgPattern.Tile strokePattern = stroke == null ? null : tile(lineServer);
        int line = stroke == null ? 0 : linePaint != null ? 0xFFFFFFFF : strokePattern != null || stopless(lineServer) ? 0
                : paintArgb(linePaintSpec, strokeOpacity);
        CgFillRule rule = style.evenOdd() ? CgFillRule.EVEN_ODD : CgFillRule.NON_ZERO;
        CgVectorPath filled = own != null ? own.filled(style, geometry, rule) : geometry.fillRule(rule);
        CgPaint linePaintOrColour = linePaint != null ? linePaint : CgPaint.color(line);
        int[] order = paintOrder(paintOrderSource(shape), style.strokeFirst());
        for (int step : order) {
            if (step == 0) {
                if (pattern != null) tiles(pattern, geometry.fillRule(rule), null, fillBox, fillOpacity, fillFrame);
                if ((fill >>> 24) != 0) {
                    if (fillPaint != null && fillSpace != null) fillIn(fillSpace, filled, fillPaint);
                    else canvas.fill(filled, fillPaint != null ? fillPaint : CgPaint.color(fill));
                }
            } else if (step == 1) {
                if (strokePattern != null) tiles(strokePattern, geometry, stroke, lineBox, strokeOpacity, lineFrame);
                if (stroke != null && (line >>> 24) != 0) {
                    if (linePaint != null && lineSpace != null) fillIn(lineSpace, outline, linePaint);
                    else canvas.stroke(geometry, stroke, linePaintOrColour);
                }
            } else if (own != null && own.markable() && marking.size() < 4) {
                markers(own, style, geometry, stroke == null ? 1f : screenWidth(style, style.strokeWidth(diagonal)));
            }
        }
    }

    private static final int[] FILL_FIRST = {0, 1, 2}, STROKE_FIRST = {1, 0, 2};

    /** {@code paint-order} as the steps 0 fill, 1 stroke, 2 markers, in the order they draw: what is written, then the rest as normal. */
    private static int[] paintOrder(SvgNode shape, boolean strokeFirst) {
        String written = shape.written("paint-order");
        if (written == null || !written.contains("markers")) return strokeFirst ? STROKE_FIRST : FILL_FIRST;
        int[] out = new int[3];
        boolean[] seen = new boolean[3];
        int n = 0;
        for (String token : written.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
            int step = token.equals("fill") ? 0 : token.equals("stroke") ? 1 : token.equals("markers") ? 2 : -1;
            if (step >= 0 && !seen[step]) {
                seen[step] = true;
                out[n++] = step;
            }
        }
        for (int step = 0; step < 3; step++) if (!seen[step]) out[n++] = step;
        return out;
    }

    /** The element a {@code context-fill} or {@code context-stroke} reads: a {@code use}, or the shape a marker is on. */
    @Nullable
    private Context contextFill, contextStroke;
    /** Two a level of {@code use} and marker, so drawing allocates none. */
    private final Context[] contexts = new Context[32];

    /**
     * What a context paint takes from the element it is read from: the paint, and the box and transform its gradient or
     * pattern is laid over.
     */
    private static final class Context {
        SvgStyle.Paint paint;
        /** It wrote {@code currentcolor}: that is the colour of whatever takes the paint. */
        boolean current;
        SvgNode owner;
        /** The shape's own path; null to measure what a {@code use} copies, past its {@code x} and {@code y}. */
        @Nullable
        CgVectorPath geometry;
        float x, y;
        final Matrix4f ctm = new Matrix4f();
    }

    /** The context {@code owner} gives what it references: its own paint, or the one it took from outside itself. */
    private Context context(int side, SvgNode owner, String property, SvgStyle.Paint own, @Nullable Context outer,
                            @Nullable CgVectorPath geometry, float x, float y) {
        Context taken = contextOf(owner.contextPaint(property), own);
        if (taken != null) return taken;
        // A marker on a shape is one level under the use the shape is in
        int slot = 2 * Math.min(15, uses + marking.size() + (geometry == null ? 0 : 1)) + side;
        Context c = contexts[slot];
        if (c == null || c == outer || c == contextFill || c == contextStroke) c = contexts[slot] = new Context();
        c.paint = resolved(own, owner);
        String written = owner.writtenPaint(property);
        c.current = written != null && written.equalsIgnoreCase("currentcolor");
        c.owner = owner;
        c.geometry = geometry;
        c.x = x;
        c.y = y;
        c.ctm.set(ctm);
        return c;
    }
    /** Whether the shape being drawn has a {@code color} of its own, so {@code currentcolor} is not the picture's colour. */
    private boolean ownColor;

    /** A paint as a context: {@code currentcolor} is already this node's own colour where it declares one. */
    private static SvgStyle.Paint resolved(SvgStyle.Paint paint, SvgNode node) {
        return paint.current() && node.declaresColor() ? new SvgStyle.Paint(paint.argb(), paint.server(), false) : paint;
    }

    /** What a context paint is outside any {@code use} or marker. */
    private static final Context NO_CONTEXT = new Context();

    static {
        NO_CONTEXT.paint = new SvgStyle.Paint(0, null);
    }

    /** The context a paint reads, or null for a paint of its own. */
    @Nullable
    private Context contextOf(@Nullable String written, SvgStyle.Paint own) {
        // A sheet's rule says it as the paint itself
        if (written == null && own.server() != null && own.server().startsWith("context-")) written = own.server();
        if (written == null) return null;
        Context from = written.equals("context-fill") ? contextFill : contextStroke;
        return from == null ? NO_CONTEXT : from;
    }

    /** The paint {@code node} draws with: {@code own}, or the context's. */
    private static SvgStyle.Paint paintOf(@Nullable Context context, SvgStyle.Paint own, SvgNode node, SvgStyle style) {
        if (context == null) return own;
        SvgStyle.Paint paint = context.paint;
        if (!context.current) return paint;
        return new SvgStyle.Paint(style.currentColor(), paint.server(), paint.current() && node.written("color") == null);
    }

    /** The box a server taken through {@code context} is laid over, in the context's own units. */
    @Nullable
    private CgVectorPath boxOf(Context context) {
        if (context.geometry != null) return context.geometry;
        float[] b = SvgGeometry.bounds(context.owner, vw, vh);
        // A flat one still takes a server in user space
        return b[2] > 0f || b[3] > 0f
                ? CgVectorPath.builder().addRect(b[0] - context.x, b[1] - context.y, b[2], b[3]).build() : null;
    }

    /** From the context's units to those being drawn in, or null where that cannot be told. */
    @Nullable
    private Matrix4f frameOf(Context context) {
        return ctm.determinant() == 0f ? null : new Matrix4f(ctm).invert().mul(context.ctm);
    }

    /** Whether the pen depends on how this paint scales it, so a shape must not keep it. */
    public boolean penDependsOnPaint(SvgStyle style) {
        return flat && flatStroke > 0f || style.nonScalingStroke();
    }

    private void pushCtm() {
        if (savedDepth == saved.length) saved = Arrays.copyOf(saved, savedDepth * 2);
        Matrix4f slot = saved[savedDepth];
        if (slot == null) slot = saved[savedDepth] = new Matrix4f();
        slot.set(ctm);
        savedDepth++;
    }

    private void popCtm() {
        ctm.set(saved[--savedDepth]);
    }

    /** A {@code text} and the runs in it, a stretch at a time. */
    private void drawText(SvgText text) {
        if (text.tag().equals(SvgText.SPAN)) return;   // drawn by its text
        List<SvgTextLayout.Glyph> runs = SvgTextLayout.runs(text, this::styleOf, vw, vh);
        for (int i = 0; i < runs.size(); i++) {
            SvgTextLayout.Glyph run = runs.get(i);
            SvgStyle style = styleOf(run.owner());
            if (!style.visible() || style.textHidden()) continue;
            int lines = style.decorations();
            float reach = lines == 0 ? 0f : reach(run, i + 1 < runs.size() ? runs.get(i + 1) : null, style);
            // A space has no letters to draw, but the line declared over it still crosses it
            if (run.text().isBlank()) {
                if (lines != 0) decorate(text, run, run.owner(), reach, ~0);
                continue;
            }
            Context fillContext = contextOf(run.owner().contextPaint("fill"), style.fill());
            Context lineContext = contextOf(run.owner().contextPaint("stroke"), style.stroke());
            SvgNode fill = textServer(paintOf(fillContext, style.fill(), run.owner(), style));
            SvgNode line = textServer(paintOf(lineContext, style.stroke(), run.owner(), style));
            // A run's opacity, and that of each run it is inside: the text's own is its box's
            float opacity = 1f;
            for (SvgNode each = run.owner(); each != null && each != text; each = each.parent()) {
                opacity *= Math.max(0f, styleOf(each).opacity());
            }
            CgCanvasLayer faded = opacity < 1f ? canvas.layer().opacity(opacity) : null;
            if (lines != 0) decorate(text, run, run.owner(), reach, ~SvgStyle.LINE_THROUGH);
            if (fill == null && line == null) {
                drawString(run, style, fillContext == null && lineContext == null ? null
                        : fromContext(run.owner(), style, fillContext, lineContext));
            }
            else drawPainted(run, style, SvgTextLayout.bounds(runs), fill, line, fillContext, lineContext);
            if (lines != 0) decorate(text, run, run.owner(), reach, SvgStyle.LINE_THROUGH);
            if (faded != null) faded.close();
        }
    }

    /** A run's letters in the plain colours {@code context-fill} and {@code context-stroke} give it, which its CSS has not. */
    private CgEffect fromContext(SvgNode run, SvgStyle style, @Nullable Context fill, @Nullable Context line) {
        List<CgEffect.Step.Builder> steps = new ArrayList<>(2);
        int argb = faded(paintOf(fill, style.fill(), run, style).argb(), style.fillOpacity());
        if (argb >>> 24 != 0) steps.add(CgEffect.fill("fill").paint(argb));
        float width = style.strokeWidth(SvgPaths.diagonal(vw, vh));
        argb = faded(paintOf(line, style.stroke(), run, style).argb(), style.strokeOpacity());
        if (argb >>> 24 != 0 && width > 0f) {
            steps.add(CgEffect.stroke("stroke").width(width).align(CgEffect.Align.CENTRE).paint(argb));
        }
        return CgEffect.of(steps.toArray(new CgEffect.Step.Builder[0]));
    }

    private static int faded(int argb, float opacity) {
        return Math.round((argb >>> 24) * Math.max(0f, Math.min(1f, opacity))) << 24 | argb & 0xFFFFFF;
    }

    /** How long {@code g}'s lines are: over the room {@code letter-spacing} or {@code textLength} left after it, too. */
    private static float reach(SvgTextLayout.Glyph g, @Nullable SvgTextLayout.Glyph next, SvgStyle style) {
        boolean spaced = style.letterSpacing() != 0f || style.wordSpacing() != 0f || !Float.isNaN(g.owner().textLength());
        if (!spaced || next == null || next.owner() != g.owner() || next.y() != g.y() || next.rotate() != g.rotate()) return g.width();
        return Math.max(g.width(), (next.x() - g.x()) / g.scale());
    }

    /**
     * The lines of {@code kinds} crossing {@code g}, one for each element from the outermost down to {@code at} that
     * declares one, painted as it is. A line declared above the text is painted as the text.
     */
    private void decorate(SvgText text, SvgTextLayout.Glyph g, SvgNode at, float reach, int kinds) {
        SvgNode up = at.parent();
        if (up != null) decorate(text, g, up, reach, kinds);
        int lines = styleOf(at).ownDecorations() & kinds;
        if (lines == 0) return;
        boolean above = true;
        for (SvgNode each = at; each != null; each = each.parent()) above &= each != text;
        SvgNode painted = above ? text : at;
        SvgStyle style = styleOf(painted);
        // At least a pixel on the screen, which is not one unit of a small viewBox
        float shown = (float) Math.sqrt(Math.abs(ctm.m00() * ctm.m11() - ctm.m10() * ctm.m01()));
        float auto = Math.max(shown > 0f ? 1f / shown : 0f, style.font().getTargetPx() / 10f);
        CgFontMetrics font = style.font().getLayoutMetrics();
        canvas.save();
        pushCtm();
        try {
            concat(step.identity().translate(g.x(), g.y(), 0f).rotateZ(g.rotate()).scale(g.scale(), 1f, 1f));
            // Browsers size these by the em rather than the face's own lines: a tenth thick, half that below
            if ((lines & SvgStyle.UNDERLINE) != 0) strip(painted, g, style, reach, auto / 2f, auto);
            if ((lines & SvgStyle.OVERLINE) != 0) strip(painted, g, style, reach, -font.getAscender(), auto);
            // Blink's: a third of the ascent above the baseline
            if ((lines & SvgStyle.LINE_THROUGH) != 0) strip(painted, g, style, reach, -font.getAscender() / 3f - auto / 2f, auto);
        } finally {
            popCtm();
            canvas.restore();
        }
    }

    private void strip(SvgNode painted, SvgTextLayout.Glyph g, SvgStyle style, float reach, float top, float thick) {
        draw(painted, style, CgVectorPath.builder().addRect(g.left(), top, reach, thick).build(), 1f);
    }

    /** The gradient or pattern a run's paint names, or null: a colour is the CSS text style's. */
    @Nullable
    private SvgNode textServer(SvgStyle.Paint spec) {
        String id = flat ? null : spec.server();
        if (!flat) checkPaint(spec, "a text's fill or stroke");
        SvgNode named = id == null ? null : root.find(id);
        return named instanceof SvgGradient || named instanceof SvgPattern pattern && tilable(pattern.resolve(root)) ? named : null;
    }

    private static final CgEffect LETTERS = CgEffect.of(CgEffect.fill("fill").paint(0xFFFFFFFF));

    /**
     * Draws {@code g} filled or outlined by a gradient or a pattern of the drawing: the steps of its CSS text style in
     * their order, with each fill or stroke the paint names drawn over the run in a layer that the letters then cut.
     *
     * @param box the whole text's: what {@code objectBoundingBox} means for every run in it
     */
    private void drawPainted(SvgTextLayout.Glyph g, SvgStyle style, CgVectorPath box, @Nullable SvgNode fill, @Nullable SvgNode line,
                             @Nullable Context fillContext, @Nullable Context lineContext) {
        float width = line == null ? 0f : style.strokeWidth(SvgPaths.diagonal(vw, vh));
        CgVectorPath cover = SvgTextLayout.cover(g, g.height() + width);
        List<CgEffect.Step> own = new ArrayList<>();
        boolean filled = false, lined = !(width > 0f);
        for (CgEffect.Step step : textDraw(g, style).style().effect().steps()) {
            boolean fills = fill != null && step.kind() == CgEffect.Kind.FILL, lines = line != null && step.kind() == CgEffect.Kind.STROKE;
            if (!fills && !lines) {
                own.add(step);
                continue;
            }
            own = drawSteps(g, style, own);
            if (fills && !filled) cut(g, style, cover, box, fill, fillContext, style.fillOpacity(), LETTERS);
            if (lines && !lined) {
                cut(g, style, cover, box, line, lineContext, style.strokeOpacity(), CgEffect.of(CgEffect.stroke("stroke").width(step.width())
                        .join(step.join()).align(step.align()).paint(0xFFFFFFFF)));
            }
            filled |= fills;
            lined |= lines;
        }
        drawSteps(g, style, own);
        // A style with no stroke of its own for the text
        if (!lined) cut(g, style, cover, box, line, lineContext, style.strokeOpacity(), CgEffect.of(CgEffect.stroke("stroke").width(width)
                .align(CgEffect.Align.CENTRE).paint(0xFFFFFFFF)));
    }

    private List<CgEffect.Step> drawSteps(SvgTextLayout.Glyph g, SvgStyle style, List<CgEffect.Step> steps) {
        if (!steps.isEmpty()) drawString(g, style, CgEffect.of(steps));
        return new ArrayList<>();
    }

    /** {@code server} painted over {@code cover}, cut to what {@code letters} draws of the run. */
    private void cut(SvgTextLayout.Glyph g, SvgStyle style, CgVectorPath cover, CgVectorPath box, SvgNode server,
                     @Nullable Context context, float opacity, CgEffect letters) {
        Matrix4f frame = null;
        if (context != null) {
            box = boxOf(context);
            frame = frameOf(context);
            if (box == null || frame == null) return;
        }
        try (CgCanvasLayer painted = canvas.layer()) {
            if (server instanceof SvgPattern pattern) {
                SvgPattern.Tile tile = pattern.resolve(root);
                if (tilable(tile)) tiles(tile, cover, null, box, opacity, frame);
            } else if (server instanceof SvgGradient gradient) {
                Matrix4f space = space(gradient, box, frame);
                CgPaint paint = paint(gradient, cover, box, space, opacity);
                if (paint != null && space != null) fillIn(space, cover, paint);
                else if (paint != null) canvas.fill(cover, paint);
            }
            try (CgCanvasLayer mask = canvas.layer().blend(CgBlendMode.MASK)) {
                drawString(g, style, letters);
            }
        }
    }

    private CgTextDraw textDraw(SvgTextLayout.Glyph g, SvgStyle style) {
        var face = style.font();
        CgTextDraw draw = canvas.textDraw().text(SvgTextLayout.ordered(style, g.text())).family(face);
        style.applyText(draw, face);
        CgTextLayout standing = SvgTextLayout.standing(g, face);
        return standing == null ? draw : draw.layout(standing);
    }

    /**
     * Draws {@code g} where it stands, by the CSS text style: fill, stroke and shadows are the element's, or
     * {@code only} in their place.
     */
    private void drawString(SvgTextLayout.Glyph g, SvgStyle style, @Nullable CgEffect only) {
        canvas.save();
        pushCtm();
        try {
            concat(step.identity().translate(g.x(), g.y(), 0f).rotateZ(g.rotate()).scale(g.scale(), 1f, 1f));
            CgTextDraw draw = textDraw(g, style);
            if (only != null) draw.style(draw.style().with(only)).color(0xFFFFFFFF);
            draw.at(g.left(), g.top()).submit();
        } finally {
            popCtm();
            canvas.restore();
        }
    }

    /** What a picture that can't be loaded is drawn as: Chromium's icon. */
    private static final String BROKEN_IMAGE = "crystalgraphics:textures/svg/broken_image.png";

    private void drawImage(SvgImage node, SvgStyle style) {
        if (node.href().isEmpty()) return;
        if (node.href().startsWith("#")) {
            drawItself(node, style);
            return;
        }
        String href = node.source();
        CgBrush brush = null;
        float iw = 0f, ih = 0f, nw = 0f, nh = 0f;
        // An SVG with no viewBox and no size: the image's rectangle is its window, as in a browser
        boolean windowed = false;
        // A picture inside the text is drawn; a file does not get to reach the network
        // A data: address holds namespace addresses of its own
        boolean broken = !CgDataUrl.is(href) && href.contains("://");
        if (broken) {
            if (warned.add("image")) SvgLog.warn("svg: an image of a web address is not loaded");
        } else if (SvgPicture.named(href)) {
            SvgPicture picture = SvgPicture.of(href);
            if (picture == null) {
                if (SvgPicture.loading(href)) {
                    canvas.loading();
                    return;
                }
                broken = true;
            } else {
                iw = picture.width();
                ih = picture.height();
                nw = picture.naturalWidth();
                nh = picture.naturalHeight();
                windowed = picture.document().viewBox() == null && !picture.sized();
                brush = CgBrush.svg(picture).fit(windowed ? CgFit.CONTAIN : CgFit.FILL);
            }
        }
        if (brush == null) {
            CgImage image = CgImages.of(broken ? BROKEN_IMAGE : href);
            if (!broken && image.error() != null) {
                broken = true;
                image = CgImages.of(BROKEN_IMAGE);
            }
            // As Chrome: a picture that failed is left out where it would be stretched
            if (broken && node.aspect().equals("none")) return;
            if (!image.ready()) {
                // Decoding: drawn at a later frame. The icon itself failing draws nothing
                if (image.error() == null) canvas.loading();
                return;
            }
            iw = nw = image.width();
            ih = nh = image.height();
            brush = CgBrush.image(image);
            if (style.pixelated()) brush = brush.sampler(CgSampler.NEAREST_CLAMP);
        }
        if (!(iw > 0f) || !(ih > 0f)) return;
        float[] size = SvgImage.size(node.width(style, vw), node.height(style, vh), iw, ih, nw, nh, windowed);
        float w = size[0], h = size[1];
        if (windowed) {
            iw = w;
            ih = h;
        }
        // The picture's own size fitted into the rectangle: a viewBox the size of the picture
        float[] f = fit(0f, 0f, iw, ih, node.aspect(), node.x(), node.y(), w, h);
        float dw = iw * f[2], dh = ih * f[3];
        // Slice covers the rectangle and is cut at it
        boolean cut = !style.overflowVisible() && (dw > w * 1.0001f || dh > h * 1.0001f);
        if (cut) canvas.save().clip(node.x(), node.y(), w, h);
        if (tint != 0xFFFFFFFF) brush = brush.tint(tint);
        canvas.image(brush, f[0], f[1], dw, dh);
        if (cut) canvas.restore();
    }

    /** Whether the document is being drawn inside itself, where an image naming it again draws nothing. */
    private boolean insideItself;
    /** Times it has been this paint: each is the whole document again, so a file of such images is held to a few. */
    private int selfDraws;
    private static final int MAX_SELF_DRAWS = 4;

    /** An image of the document it is in, {@code href="#..."}: Chromium draws the whole of it there, once. */
    private void drawItself(SvgImage node, SvgStyle style) {
        if (insideItself || selfDraws >= MAX_SELF_DRAWS) return;
        selfDraws++;
        float outerW = vw, outerH = vh;
        float[] box = root.viewBox();
        if (box == null) box = new float[] {0f, 0f, outerW, outerH};
        float w = node.width(style, outerW), h = node.height(style, outerH);
        if (!(w > 0f)) w = box[2];
        if (!(h > 0f)) h = box[3];
        float[] f = fit(box[0], box[1], box[2], box[3], node.aspect(), node.x(), node.y(), w, h);
        insideItself = true;
        canvas.save();
        pushCtm();
        try {
            canvas.clip(node.x(), node.y(), w, h);
            canvas.translate(f[0], f[1]);
            canvas.scale(f[2], f[3]);
            ctm.translate(f[0], f[1], 0f).scale(f[2], f[3], 1f);
            vw = box[2];
            vh = box[3];
            children(root);
        } finally {
            vw = outerW;
            vh = outerH;
            popCtm();
            canvas.restore();
            insideItself = false;
        }
    }

    /** The markers being drawn, so one that marks itself stops. */
    private final List<SvgMarker> marking = new ArrayList<>(2);
    private final Set<String> warned = new HashSet<>();

    @Nullable
    private SvgPattern.Tile tile(@Nullable String id) {
        if (id == null || !(root.find(id) instanceof SvgPattern pattern)) return null;
        SvgPattern.Tile tile = pattern.resolve(root);
        return tilable(tile) ? tile : null;
    }

    /**
     * Whether a pattern can paint: one with no size, a zero {@code viewBox}, a transform with no inverse or nothing drawn
     * in it leaves the paint to its fallback colour.
     */
    private static boolean tilable(SvgPattern.Tile tile) {
        if (!(tile.width() > 0f) || !(tile.height() > 0f)) return false;
        float[] view = tile.viewBox();
        if (view != null && (view[2] == 0f || view[3] == 0f)) return false;
        if (tile.matrix() != null && tile.matrix().determinant() == 0f) return false;
        for (SvgNode child : tile.content().children()) if (child.drawn()) return true;
        return false;
    }

    /**
     * Whether what {@code content} holds, its strokes included, reaches past the box {@code x, y, w, h} of its own units:
     * what is drawn into a viewport needs clipping only then.
     *
     * <pre>{@code
     * if (SvgPainter.outgrows(document, 0f, 0f, 24f, 24f)) canvas.clip(0f, 0f, 24f, 24f);
     * }</pre>
     */
    public static boolean outgrows(SvgNode content, float x, float y, float w, float h) {
        float[] r = reach(content, new float[] {-x, -y, 1f, 1f});
        float slack = 1e-3f * Math.max(w, h);
        return r[0] < -slack || r[1] < -slack || r[2] > w + slack || r[3] > h + slack;
    }

    /** The left, top, right and bottom of what a tile holds, its strokes included, once it's placed there. */
    private static float[] reach(SvgNode content, float[] placed) {
        float[] b = SvgGeometry.bounds(content);
        float pen = widestPen(content) / 2f;
        return new float[] {placed[0] + (b[0] - pen) * placed[2], placed[1] + (b[1] - pen) * placed[3],
                placed[0] + (b[0] + b[2] + pen) * placed[2], placed[1] + (b[1] + b[3] + pen) * placed[3]};
    }

    private static float widestPen(SvgNode node) {
        float widest = 0f;
        for (SvgNode child : node.children()) {
            SvgStyle style = child.svgStyle();
            SvgStyle.Paint line = style.stroke();
            if (child instanceof SvgShape && (line.server() != null || (line.argb() >>> 24) != 0)) {
                widest = Math.max(widest, style.strokeWidth(0f));
            }
            widest = Math.max(widest, widestPen(child));
        }
        return widest;
    }

    /** The pattern's tile drawn at every place it repeats over the shape's bounds, clipped to the shape. */
    private void tiles(SvgPattern.Tile pattern, CgVectorPath shape, @Nullable CgStroke pen, CgVectorPath bounds,
                       float opacity, @Nullable Matrix4f frame) {
        float[] tight = SvgPaths.bounds(bounds);
        float bx = tight[0], by = tight[1], bw = tight[2] - bx, bh = tight[3] - by;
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
        if (frame != null) {
            // The bounds are the context's: the tiles have to reach the shape
            grid = grid == null ? new Matrix4f(frame) : new Matrix4f(frame).mul(grid);
            float[] on = SvgPaths.bounds(shape);
            box4 = new float[] {on[0] - reach, on[1] - reach, on[2] + reach, on[3] + reach};
        }
        if (grid != null) box4 = through(new Matrix4f(grid).invert(), box4);
        float[] box = pattern.viewBox();
        float[] f = box == null ? null : fit(box[0], box[1], box[2], box[3], pattern.aspect(), 0f, 0f, tw, th);
        float[] placed = f != null ? f : pattern.contentBoundingBox() ? new float[] {0f, 0f, bw, bh} : new float[] {0f, 0f, 1f, 1f};
        float[] holds = reach(pattern.content(), placed);
        float slack = 1e-3f * Math.max(tw, th);
        boolean clipped = !pattern.content().svgStyle().overflowVisible()
                && (holds[0] < -slack || holds[1] < -slack || holds[2] > tw + slack || holds[3] > th + slack);
        // Where the content reaches the tile's edge, that edge goes on a whole device pixel, so two tiles meet without a seam
        boolean fitX = holds[0] <= slack || holds[2] >= tw - slack, fitY = holds[1] <= slack || holds[3] >= th - slack;
        // A turned edge has no whole pixels to go on: the grid is drawn square into a picture, and that is turned
        Matrix4f turned = new Matrix4f();
        float[] at = canvas.transform(new float[6]);
        turned.m00(at[0]).m01(at[1]).m10(at[2]).m11(at[3]).m30(at[4]).m31(at[5]);
        if (grid != null) turned.mul(grid);
        boolean squared = (fitX || fitY) && (Math.abs(turned.m01()) > 1e-5f || Math.abs(turned.m10()) > 1e-5f)
                && Math.abs(turned.m00() * turned.m11() - turned.m01() * turned.m10()) > 1e-9f;
        if (squared) {
            // What can show of it, and a little past that: a picture is as big as its rectangle, shown or not
            float edge = 2f / (float) Math.max(1e-6, Math.min(Math.hypot(turned.m00(), turned.m01()), Math.hypot(turned.m10(), turned.m11())));
            float[] clip = canvas.clipBounds(new float[4]);
            if (clip[2] - clip[0] < 1e6f && clip[3] - clip[1] < 1e6f) {
                clip = through(new Matrix4f(turned).invert(), clip);
                box4 = new float[] {Math.max(box4[0], clip[0]), Math.max(box4[1], clip[1]), Math.min(box4[2], clip[2]), Math.min(box4[3], clip[3])};
                if (!(box4[2] > box4[0]) || !(box4[3] > box4[1])) return;
            }
            box4 = new float[] {box4[0] - edge, box4[1] - edge, box4[2] + edge, box4[3] + edge};
        }
        int fromI = (int) Math.floor((box4[0] - tx) / tw), toI = (int) Math.ceil((box4[2] - tx) / tw);
        int fromJ = (int) Math.floor((box4[1] - ty) / th), toJ = (int) Math.ceil((box4[3] - ty) / th);
        if ((long) (toI - fromI) * (toJ - fromJ) > 4096L) {
            if (warned.add("many")) SvgLog.warn("svg: a pattern needing over 4096 tiles is not drawn");
            return;
        }
        canvas.save();
        CgCanvasLayer fade = null, content = null, square = null;
        try {
            if (pen == null) canvas.clip(shape);
            if (opacity < 1f) fade = canvas.layer().opacity(Math.max(0f, opacity));
            // A stroke keeps the tiles where the pen was: they are drawn into a layer the pen then cuts
            if (pen != null) content = canvas.layer();
            canvas.save();
            pushCtm();
            if (squared) {
                if (grid != null) concat(grid);
                grid = null;
                square = canvas.flatLayer(box4[0], box4[1], box4[2] - box4[0], box4[3] - box4[1]);
            }
            for (int j = fromJ; j < toJ; j++) {
                for (int i = fromI; i < toI; i++) {
                    Matrix4f m = grid == null ? step.identity() : step.set(grid);
                    m.translate(tx + i * tw, ty + j * th, 0f);
                    canvas.save();
                    pushCtm();
                    try {
                        concat(m);
                        float left = fitX ? canvas.snapX(0f) : 0f, top = fitY ? canvas.snapY(0f) : 0f;
                        float wide = (fitX ? canvas.snapX(tw) : tw) - left, tall = (fitY ? canvas.snapY(th) : th) - top;
                        if (!(wide > 0f) || !(tall > 0f)) continue;
                        if (clipped) canvas.clip(left, top, wide, tall);
                        if (fitX || fitY) concat(step.identity().translate(left, top, 0f).scale(wide / tw, tall / th, 1f));
                        concat(step.identity().translate(placed[0], placed[1], 0f).scale(placed[2], placed[3], 1f));
                        children(pattern.content());
                    } finally {
                        popCtm();
                        canvas.restore();
                    }
                }
            }
            if (square != null) square.close();
            square = null;
            popCtm();
            canvas.restore();
            if (pen != null) {
                try (CgCanvasLayer cut = canvas.layer().blend(CgBlendMode.MASK)) {
                    canvas.stroke(shape, pen, 0xFFFFFFFF);
                }
            }
        } finally {
            if (square != null) square.close();
            if (content != null) content.close();
            if (fade != null) fade.close();
            canvas.restore();
        }
    }

    /** The bounding box of the rectangle {@code r}, as {@code left, top, right, bottom}, taken through {@code m}. */
    private static float[] through(Matrix4f m, float[] r) {
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (int c = 0; c < 4; c++) {
            float cx = (c & 1) == 0 ? r[0] : r[2], cy = (c & 2) == 0 ? r[1] : r[3];
            float qx = m.m00() * cx + m.m10() * cy + m.m30(), qy = m.m01() * cx + m.m11() * cy + m.m31();
            minX = Math.min(minX, qx);
            minY = Math.min(minY, qy);
            maxX = Math.max(maxX, qx);
            maxY = Math.max(maxY, qy);
        }
        return new float[] {minX, minY, maxX, maxY};
    }

    /** {@code marker-start}, {@code -mid} and {@code -end}: a copy of each named marker at its vertices. */
    private void markers(SvgNode shape, SvgStyle style, CgVectorPath geometry, float strokeWidth) {
        SvgMarker start = marker(style.markerStart());
        SvgMarker mid = marker(style.markerMid());
        SvgMarker end = marker(style.markerEnd());
        if (start == null && mid == null && end == null) return;
        List<SvgPaths.Vertex> vertices = SvgPaths.vertices(geometry);
        Context outerFill = contextFill, outerStroke = contextStroke;
        contextFill = context(0, shape, "fill", style.fill(), outerFill, geometry, 0f, 0f);
        contextStroke = context(1, shape, "stroke", style.stroke(), outerStroke, geometry, 0f, 0f);
        try {
            for (int i = 0; i < vertices.size(); i++) {
                SvgPaths.Vertex vertex = vertices.get(i);
                SvgMarker marker = i == 0 ? start : i == vertices.size() - 1 ? end : mid;
                if (marker == null || marker.collapsed() || marking.contains(marker)) continue;
                // Halfway between arriving and leaving; an open end has only one of them. Chrome's rule, which also
                // says which side a turn straight back faces
                float in = vertex.in(), d = in - vertex.out();
                if (d > (float) Math.PI || d <= -(float) Math.PI) in += (float) (2 * Math.PI);
                float turn = (in + vertex.out()) / 2f;
                marking.add(marker);
                try {
                    drawMarker(marker, vertex.x(), vertex.y(), turn, strokeWidth, i == 0);
                } finally {
                    marking.remove(marking.size() - 1);
                }
            }
        } finally {
            contextFill = outerFill;
            contextStroke = outerStroke;
        }
    }

    @Nullable
    private SvgMarker marker(@Nullable String id) {
        if (id != null) root.expect(id, "a marker");
        SvgNode found = id == null ? null : root.find(id);
        // A data: file is read off this thread: drawn at a later frame
        if (found == null && id != null && CgDataUrl.is(id) && SvgPicture.loading(id.substring(0, id.indexOf('#')))) {
            canvas.loading();
        }
        return found instanceof SvgMarker marker ? marker : null;
    }

    private void drawMarker(SvgMarker marker, float x, float y, float radians, float strokeWidth, boolean atStart) {
        float angle = 0f;
        String orient = marker.orient();
        if (orient.startsWith("auto")) {
            angle = (float) Math.toDegrees(radians) + (orient.equals("auto-start-reverse") && atStart ? 180f : 0f);
        } else {
            angle = (float) Math.toDegrees(SvgReader.angleOf(orient));
        }
        float unit = marker.userSpace() ? 1f : strokeWidth;
        float[] box = marker.viewBox();
        float[] f = box == null ? new float[] {0f, 0f, 1f, 1f}
                : fit(box[0], box[1], box[2], box[3], marker.aspect(), 0f, 0f, marker.width(), marker.height());
        float bw = box == null ? marker.width() : box[2], bh = box == null ? marker.height() : box[3];
        // Vertex, turn, the stroke-width scale, then the viewBox into the marker's viewport, its ref on the vertex
        Matrix4f m = step.identity().translate(x, y, 0f).rotateZ((float) Math.toRadians(angle)).scale(unit, unit, 1f);
        float refX = box == null ? marker.refX() : marker.refX() * f[2] + f[0];
        float refY = box == null ? marker.refY() : marker.refY() * f[3] + f[1];
        m.translate(-refX, -refY, 0f);
        canvas.save();
        pushCtm();
        try {
            concat(m);
            // The viewport clips what overflows it
            if (!marker.svgStyle().overflowVisible()) canvas.clip(0f, 0f, marker.width(), marker.height());
            if (box != null) {
                canvas.translate(f[0], f[1]);
                canvas.scale(f[2], f[3]);
                ctm.translate(f[0], f[1], 0f).scale(f[2], f[3], 1f);
            }
            children(marker);
        } finally {
            popCtm();
            canvas.restore();
        }
    }

    /**
     * The clip the node names, and the clips that clip itself names, applied until the canvas level is restored. A clip
     * holding text cannot be a path: it is returned, to cut the drawn picture by what it paints.
     */
    @Nullable
    private SvgClipPath clip(SvgStyle style, @Nullable CgVectorPath geometry) {
        String id = style.clipPathId();
        for (int depth = 0; id != null && depth < 8; depth++) {
            if (!(root.find(id) instanceof SvgClipPath clip)) {
                root.expect(id, "a clip-path");
                return null;
            }
            if (needsLayer(clip, geometry)) return clip;
            CgVectorPath outline = clipOutline(clip, geometry);
            if (outline != null) canvas.clip(outline);
            id = clip.svgStyle().clipPathId();
        }
        return null;
    }

    /** Text cannot be a clip outline, and one outline has one fill rule. */
    private boolean needsLayer(SvgClipPath clip, @Nullable CgVectorPath geometry) {
        boolean cut = false;
        for (SvgNode child : clip.children()) {
            if (child instanceof SvgText) return true;
            cut |= child.svgStyle().clipPathId() != null;
        }
        // One shape is an outline as it is: every frame asks, so its parts are not built to find that out
        if (clip.children().size() < 2 && !cut) return false;
        List<SvgClipPath.Part> parts = clip.parts(root, geometry, vw, vh);
        if (parts != null) for (SvgClipPath.Part part : parts) {
            if (part.clipPath() != null || part.evenOdd() != parts.get(0).evenOdd()) return true;
        }
        return false;
    }

    /** Cuts what was drawn by everything the clip's shapes and text cover, and by the clip's own {@code clip-path}. */
    private void applyClip(SvgClipPath clip, @Nullable CgVectorPath geometry) {
        // Text in a clip is drawn as a node is, and may name a clip itself
        if (cutting.isEmpty()) cuts = 0;
        else if (cutting.contains(clip) || ++cuts > MOST_CUTS) return;
        applyClip(clip, geometry, 0);
    }

    /** The clips being applied, outermost first: one that comes back to itself cuts nothing. */
    private final List<SvgClipPath> cutting = new ArrayList<>(2);
    /** What the clips inside one clip may add up to: clips that share clips multiply at every level. */
    private static final int MOST_CUTS = 256;
    private int cuts;

    @Nullable
    private SvgClipPath cutBy(@Nullable String id, int depth) {
        if (id == null || depth >= 8 || !(root.find(id) instanceof SvgClipPath clip) || cutting.contains(clip)) return null;
        return ++cuts > MOST_CUTS ? null : clip;
    }

    private void applyClip(SvgClipPath clip, @Nullable CgVectorPath geometry, int depth) {
        cutting.add(clip);
        try {
            SvgClipPath outer = cutBy(clip.svgStyle().clipPathId(), depth);
            if (outer != null) applyClip(outer, geometry, depth + 1);
            try (CgCanvasLayer cut = canvas.layer().blend(CgBlendMode.MASK)) {
                List<SvgClipPath.Part> parts = clip.parts(root, geometry, vw, vh);
                if (parts != null) {
                    for (SvgClipPath.Part part : parts) clipPart(part, depth);
                }
                canvas.save();
                pushCtm();
                try {
                    if (clip.boundingBox() && geometry != null && !geometry.isEmpty()) {
                        canvas.translate(geometry.minX(), geometry.minY());
                        canvas.scale(geometry.maxX() - geometry.minX(), geometry.maxY() - geometry.minY());
                    }
                    for (SvgNode child : clip.children()) if (child instanceof SvgText) nodeBody(child);
                } finally {
                    popCtm();
                    canvas.restore();
                }
            }
        } finally {
            cutting.remove(cutting.size() - 1);
        }
    }

    private void clipPart(SvgClipPath.Part part, int depth) {
        CgVectorPath cover = SvgPaths.transformed(part.path(), part.toClipped())
                .fillRule(part.evenOdd() ? CgFillRule.EVEN_ODD : CgFillRule.NON_ZERO);
        SvgClipPath cut = cutBy(part.clipPath(), depth);
        if (cut == null) {
            canvas.fill(cover, 0xFFFFFFFF);
            return;
        }
        // A shape cut on its own is drawn apart, then joins the others
        try (CgCanvasLayer alone = canvas.layer()) {
            canvas.fill(cover, 0xFFFFFFFF);
            canvas.save();
            pushCtm();
            try {
                concat(part.toClipped());
                applyClip(cut, part.path(), depth + 1);
            } finally {
                popCtm();
                canvas.restore();
            }
        }
    }

    /** The layers of a {@code mask-image} of gradients and pictures, laid over the node; empty for none. */
    private List<SvgMaskLayer> maskLayersOf(SvgNode node, SvgStyle style, @Nullable CgVectorPath geometry) {
        float[] box;
        if (geometry != null) {
            if (geometry.isEmpty()) return List.of();
            box = new float[] {geometry.minX(), geometry.minY(), geometry.maxX() - geometry.minX(), geometry.maxY() - geometry.minY()};
        } else {
            // Asked of the viewport first: a group's bounds are only worth measuring where there is a mask to size
            float[] whole = {0f, 0f, vw, vh};
            if (style.maskLayers(whole, whole).isEmpty()) return List.of();
            box = SvgGeometry.bounds(node, vw, vh);
        }
        if (!(box[2] > 0f && box[3] > 0f)) return List.of();
        float half = style.stroke().server() == null && (style.stroke().argb() >>> 24) == 0 ? 0f
                : style.strokeWidth(SvgPaths.diagonal(vw, vh)) / 2f;
        return style.maskLayers(box, new float[] {box[0] - half, box[1] - half, box[2] + 2f * half, box[3] + 2f * half});
    }

    /** Cuts what was drawn by a {@code mask-image}'s layers, the last of them at the bottom. */
    private void applyMaskLayers(List<SvgMaskLayer> layers, @Nullable Boolean alpha) {
        boolean bright = alpha != null && !alpha;
        try (CgCanvasLayer cut = canvas.layer().blend(CgBlendMode.MASK)) {
            for (int i = layers.size() - 1; i >= 0; i--) {
                SvgMaskLayer layer = layers.get(i);
                if (i == layers.size() - 1 || layer.composite() == CgBlendMode.PREMULTIPLIED) {
                    maskLayer(layer, bright);
                    continue;
                }
                try (CgCanvasLayer over = canvas.layer().blend(layer.composite())) {
                    maskLayer(layer, bright);
                }
            }
        }
    }

    /** Each layer's brightness is taken before it meets the others, which combine by alpha. */
    private void maskLayer(SvgMaskLayer layer, boolean bright) {
        if (!bright) {
            tile(layer, false);
            return;
        }
        try (CgCanvasLayer lit = canvas.layer().filter(CgFilter.matrix(LUMINANCE))) {
            tile(layer, true);
        }
    }

    private static final int MOST_TILES = 4096;

    /** A mask layer's picture at every place it repeats over the viewport, over black where its brightness is read. */
    private void tile(SvgMaskLayer layer, boolean overBlack) {
        float w = layer.width(), h = layer.height();
        if (!(w > 0f && h > 0f)) return;
        float x = layer.x(), y = layer.y(), right = x + w, bottom = y + h;
        float across = layer.stepX(), down = layer.stepY();
        if (across > 0f) {
            x -= (float) Math.ceil((x + vw) / across) * across;
            right = 2f * vw;
        }
        if (down > 0f) {
            y -= (float) Math.ceil((y + vh) / down) * down;
            bottom = 2f * vh;
        }
        int drawn = 0;
        for (float top = y; top < bottom && drawn < MOST_TILES; top += down > 0f ? down : h) {
            for (float left = x; left < right && drawn < MOST_TILES; left += across > 0f ? across : w, drawn++) {
                canvas.save();
                canvas.translate(left, top);
                if (overBlack) canvas.fill(0f, 0f, w, h, 0xFF000000);
                canvas.fill(0f, 0f, w, h, layer.paint());
                canvas.restore();
            }
        }
    }

    /**
     * The area {@code clip} leaves, for something whose bounds are {@code geometry} (what {@code objectBoundingBox} units
     * are fractions of); empty where nothing is left, null where it cannot be told.
     */
    @Nullable
    public CgVectorPath clipOutline(SvgClipPath clip, @Nullable CgVectorPath geometry) {
        // Asked from outside a paint, a percentage is of the thing clipped
        if (vw <= 0f && geometry != null) {
            vw = geometry.maxX() - geometry.minX();
            vh = geometry.maxY() - geometry.minY();
        }
        List<SvgClipPath.Part> parts = clip.parts(root, geometry, vw, vh);
        if (parts == null) return null;
        // A clip with nothing in it clips everything away
        if (parts.isEmpty()) return CgVectorPath.builder().addRect(0f, 0f, 0f, 0f).build();
        CgVectorPath.Builder union = CgVectorPath.builder();
        for (SvgClipPath.Part part : parts) SvgPaths.append(union, part.path(), part.toClipped());
        // One rule fills the whole union: the first shape's
        return union.build().fillRule(parts.get(0).evenOdd() ? CgFillRule.EVEN_ODD : CgFillRule.NON_ZERO);
    }

    /** A layer the node's {@code filter} is applied to, or null where it has none. */
    @Nullable
    private CgCanvasLayer filter(SvgStyle style, @Nullable CgVectorPath geometry) {
        var list = style.filter();
        if (list.isNone()) return null;
        CgFilter filter = list.toCg(style.currentColor(),
                id -> root.find(id) instanceof SvgFilter svgFilter ? svgFilter.compile(geometry, vw, vh) : CgFilter.NONE);
        for (String id : list.references()) {
            root.expect(id, "a filter");
            // Something the filter draws from is made at the next frame's start
            if (root.find(id) instanceof SvgFilter svgFilter && svgFilter.pending()) canvas.loading();
        }
        if (filter.isNone()) return null;
        // The filter's region, in the shape's own units: what a primitive draws outside it is not there
        for (String id : list.references()) {
            if (root.find(id) instanceof SvgFilter svgFilter) {
                float[] r = svgFilter.regionFor(geometry, vw, vh);
                if (r[2] > 0f && r[3] > 0f) return canvas.layer(r[0], r[1], r[2], r[3]).filter(filter).evenIfEmpty();
            }
        }
        return canvas.layer().filter(filter);
    }

    @Nullable
    private SvgMask mask(SvgStyle style) {
        String id = style.maskId();
        if (id != null) root.expect(id, "a mask");
        return id != null && root.find(id) instanceof SvgMask mask ? mask : null;
    }

    /**
     * Draws {@code content} cut by {@code mask}, for something outside this document whose bounds are {@code geometry}, in
     * the canvas's current space.
     */
    public void masked(SvgMask mask, CgVectorPath geometry, Runnable content) {
        vw = geometry.maxX() - geometry.minX();
        vh = geometry.maxY() - geometry.minY();
        ctm.identity();
        CgCanvasLayer layer = canvas.layer();
        try {
            content.run();
            applyMask(mask, geometry, null);
        } finally {
            layer.close();
        }
    }

    /** Cuts the picture drawn since {@code content} opened by what the mask's own content shows. */
    private void applyMask(SvgMask mask, @Nullable CgVectorPath geometry, @Nullable Boolean mode) {
        boolean alpha = mode != null ? mode : mask.svgStyle().alphaMask();
        boolean bounds = geometry != null && !geometry.isEmpty();
        float bx = bounds ? geometry.minX() : 0f, by = bounds ? geometry.minY() : 0f;
        float bw = bounds ? geometry.maxX() - bx : 0f, bh = bounds ? geometry.maxY() - by : 0f;
        try (CgCanvasLayer cut = canvas.layer().blend(CgBlendMode.MASK)) {
            CgCanvasLayer inner = alpha ? null : canvas.layer().filter(CgFilter.matrix(LUMINANCE));
            canvas.save();
            pushCtm();
            try {
                // Outside the mask's region nothing shows; its content may be in fractions of the shape's bounds
                if (bounds || mask.userSpace()) {
                    float[] region = mask.regionFor(bx, by, bw, bh);
                    canvas.clip(region[0], region[1], region[2], region[3]);
                    if (inner != null) canvas.fill(region[0], region[1], region[2], region[3], 0xFF000000);
                } else if (inner != null) {
                    canvas.fill(-vw, -vh, 3f * vw, 3f * vh, 0xFF000000);
                }
                if (mask.contentBoundingBox() && bounds) {
                    canvas.translate(bx, by);
                    canvas.scale(bw, bh);
                    ctm.translate(bx, by, 0f).scale(bw, bh, 1f);
                }
                children(mask);
            } finally {
                popCtm();
                canvas.restore();
                if (inner != null) inner.close();
            }
        }
    }

    private static boolean opaque(SvgStyle style) {
        return opaque(style.fill(), style.fillOpacity()) && opaque(style.stroke(), style.strokeOpacity());
    }

    private static boolean opaque(SvgStyle.Paint paint, float opacity) {
        return paint.server() != null || paint.argb() >>> 24 == 0 || opacity >= 1f && paint.argb() >>> 24 == 255;
    }

    /** Alpha to all or nothing at the half: {@code shape-rendering: crispEdges}. */
    private static final CgFilter CRISP = crisp();

    private static CgFilter crisp() {
        CgFilterGraph.Builder graph = CgFilterGraph.builder().space(false);
        graph.transfer(CgFilterGraph.SOURCE_GRAPHIC, CgFilterGraph.Transfer.IDENTITY, CgFilterGraph.Transfer.IDENTITY,
                CgFilterGraph.Transfer.IDENTITY, new CgFilterGraph.Transfer(CgFilterGraph.TransferType.DISCRETE, new float[] {0f, 1f}, 0f, 0f, 0f));
        return CgFilter.graph(graph.build());
    }

    /**
     * Brightness as alpha. The matrix reads straight colour, so what it reads is drawn over black: a white edge pixel
     * hardly covered would count as all white.
     */
    private static final float[] LUMINANCE = {
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            0.2125f, 0.7154f, 0.0721f, 0f, 0f};

    /** Warns of a paint that names nothing and has no colour to fall back to: what it paints is not drawn. */
    private void checkPaint(SvgStyle.Paint paint, String who) {
        if (paint.server() != null && (paint.argb() >>> 24) == 0 && !paint.server().startsWith("context-")) root.expect(paint.server(), who);
    }

    /** The space the gradient {@code id} names is given in, where it is not the shape's own. */
    @Nullable
    private Matrix4f space(@Nullable String id, CgVectorPath box, @Nullable Matrix4f frame) {
        return id != null && root.find(id) instanceof SvgGradient gradient ? space(gradient, box, frame) : null;
    }

    /** {@code gradient}'s own space over {@code box}, then {@code frame} to the units drawn in. */
    @Nullable
    private static Matrix4f space(SvgGradient gradient, CgVectorPath box, @Nullable Matrix4f frame) {
        Matrix4f own = gradient.space(box);
        if (frame == null) return own;
        return own == null ? new Matrix4f(frame) : new Matrix4f(frame).mul(own);
    }

    private boolean stopless(@Nullable String id) {
        return id != null && root.find(id) instanceof SvgGradient gradient && !gradient.hasStops(root);
    }

    /** The paint a {@code url(#id)} names among the {@code svg}'s gradients, or null where it names none. */
    @Nullable
    private CgPaint server(@Nullable String id, CgVectorPath geometry, @Nullable CgVectorPath box, @Nullable Matrix4f space,
                           float opacity) {
        return id != null && root.find(id) instanceof SvgGradient gradient
                ? paint(gradient, geometry, box == null ? geometry : box, space, opacity) : null;
    }

    /** {@code gradient} over {@code geometry}, its fractions those of {@code box}. */
    @Nullable
    private CgPaint paint(SvgGradient gradient, CgVectorPath geometry, CgVectorPath box, @Nullable Matrix4f space, float opacity) {
        CgVectorPath in = space == null || space.determinant() == 0f ? geometry : SvgPaths.transformed(geometry, new Matrix4f(space).invert());
        float[] units = gradient.relative() ? SvgPaths.bounds(box) : null;
        return gradient.paint(root, in.minX(), in.minY(), in.maxX() - in.minX(), in.maxY() - in.minY(), units, vw, vh, tint, opacity, gradient.svgStyle().linearColor());
    }

    /** {@code path} filled with a paint that is given in {@code space}. */
    private void fillIn(Matrix4f space, CgVectorPath path, CgPaint paint) {
        if (space.determinant() == 0f) return;
        CgVectorPath local = SvgPaths.transformed(path, new Matrix4f(space).invert());
        canvas.save();
        canvas.concat(space.m00(), space.m01(), space.m10(), space.m11(), space.m30(), space.m31());
        canvas.fill(local, paint);
        canvas.restore();
    }

    /** The pen the style asks for on {@code geometry}, or null for none: kept by the shape where it cannot change. */
    public CgStroke stroke(SvgStyle style, CgVectorPath geometry, float diagonal) {
        float w = style.strokeWidth(diagonal);
        if (!(w > 0f)) return null;
        if (flat && flatStroke > 0f) {
            // A flat picture's pen is the brush's, in the canvas's units
            float scale = (float) Math.sqrt(Math.abs(ctm.m00() * ctm.m11() - ctm.m10() * ctm.m01()));
            w = scale > 0f ? flatStroke / scale : flatStroke;
        } else {
            w = screenWidth(style, w);
        }
        return SvgPaths.pen(style, geometry, w, diagonal);
    }

    /**
     * {@code width} in the shape's units, where its {@code vector-effect} keeps the stroke, and what is sized by it, as
     * wide on the screen whatever the shape was scaled by.
     */
    private float screenWidth(SvgStyle style, float width) {
        if (!style.nonScalingStroke()) return width;
        float scale = (float) Math.sqrt(Math.abs(ctm.m00() * ctm.m11() - ctm.m10() * ctm.m01()));
        return scale > 0f ? width / scale : width;
    }

    /** {@code argb} with its alpha times {@code opacity}. */
    public static int scaleAlpha(int argb, float opacity) {
        if (opacity >= 1f) return argb;
        int alpha = Math.round((argb >>> 24) * Math.max(0f, opacity));
        return alpha << 24 | argb & 0xFFFFFF;
    }
}
