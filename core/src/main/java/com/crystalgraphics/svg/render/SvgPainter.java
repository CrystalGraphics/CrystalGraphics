package com.crystalgraphics.svg.render;

import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.SvgLog;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.anim.SvgAnimation;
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
    private Matrix4f ctm = new Matrix4f();
    private float vw, vh;

    /** The colour {@code currentcolor} paints in, and every paint of a flat picture. */
    private int color = 0xFF000000;
    private boolean flat;
    /** Multiplied into every colour drawn. */
    private int tint = 0xFFFFFFFF;
    /** Stroke width in canvas units for a flat picture, or 0 to keep the picture's own. */
    private float flatStroke;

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
        this.savedDepth = 0;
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

    private static int multiply(int a, int b) {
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
        ctm = new Matrix4f().scale(scaleX, scaleY, 1f);
        canvas.save();
        try {
            children(root);
        } finally {
            canvas.restore();
        }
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
        if (target == null || target == use || uses >= 8 || ++drawn > MAX_NODES) return;
        uses++;
        SvgNode outerBy = usedBy, outerRoot = usedRoot;
        SvgStyle outerFrom = usedFrom;
        SvgStyle.Paint outerFill = contextFill, outerStroke = contextStroke;
        contextFill = resolved(style.fill(), use);
        contextStroke = resolved(style.stroke(), use);
        canvas.save();
        pushCtm();
        try {
            float x = style.x(vw), y = style.y(vh);
            canvas.translate(x, y);
            ctm.translate(x, y, 0f);
            usedBy = use;
            usedRoot = target;
            usedFrom = style;
            if (target instanceof SvgSymbol symbol) {
                float w = !Float.isNaN(use.width()) ? use.width() : style.width().isAuto() ? vw : style.width().resolve(vw);
                float h = !Float.isNaN(use.height()) ? use.height() : style.height().isAuto() ? vh : style.height().resolve(vh);
                float[] box = symbol.viewBox();
                if (!symbol.svgStyle().overflowVisible() && w > 0f && h > 0f) canvas.clip(0f, 0f, w, h);
                if (box != null && w > 0f && h > 0f) {
                    float[] f = fit(box[0], box[1], box[2], box[3], symbol.aspect(), 0f, 0f, w, h);
                    canvas.translate(f[0], f[1]);
                    canvas.scale(f[2], f[3]);
                    ctm.translate(f[0], f[1], 0f).scale(f[2], f[3], 1f);
                }
                children(symbol);
            } else {
                if (target instanceof SvgViewport) {
                    useWidth = !Float.isNaN(use.width()) ? use.width() : style.width().isAuto() ? Float.NaN : style.width().resolve(vw);
                    useHeight = !Float.isNaN(use.height()) ? use.height() : style.height().isAuto() ? Float.NaN : style.height().resolve(vh);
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
            uses--;
        }
    }

    /** The size a {@code use} gives the viewport it names, NaN where it gives none. */
    private float useWidth = Float.NaN, useHeight = Float.NaN;

    /** A nested {@code svg}: a viewport at its position and size, its {@code viewBox} fitted, clipped unless overflow shows. */
    private void viewport(SvgViewport viewport, SvgStyle style) {
        float ow = useWidth, oh = useHeight;
        useWidth = useHeight = Float.NaN;
        float x = style.x(vw), y = style.y(vh);
        float w = !Float.isNaN(ow) ? ow : style.width().isAuto() ? vw : style.width().resolve(vw);
        float h = !Float.isNaN(oh) ? oh : style.height().isAuto() ? vh : style.height().resolve(vh);
        if (!(w > 0f) || !(h > 0f)) return;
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
        SvgStyle style = styleOf(node);
        if (style.hidden()) return;
        canvas.save();
        pushCtm();
        CgCanvasLayer layer = null, maskLayer = null, blendLayer = null;
        try {
            CgVectorPath geometry = node instanceof SvgShape shape ? shape.geometry(style, vw, vh) : null;
            transform(style, geometry);
            // A blended or isolated node is drawn into a group of its own, which then meets what is under it
            var blend = style.blendMode();
            if (blend != null) blendLayer = canvas.layer().blend(blend);
            else if (style.isolated()) blendLayer = canvas.layer();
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
                else if (node instanceof SvgViewport viewport) viewport(viewport, style);
                else children(node);
            } finally {
                if (filterLayer != null) filterLayer.close();
            }
            if (mask != null) applyMask(mask, geometry);
        } finally {
            if (maskLayer != null) maskLayer.close();
            if (layer != null) layer.close();
            if (blendLayer != null) blendLayer.close();
            popCtm();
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
        ownColor = shape.declaresColor() || usedBy != null && usedBy.declaresColor();
        SvgStyle.Paint fillPaintSpec = contextual(shape.contextPaint("fill"), style.fill());
        SvgStyle.Paint linePaintSpec = contextual(shape.contextPaint("stroke"), style.stroke());
        float fillOpacity = style.fillOpacity(), strokeOpacity = style.strokeOpacity();
        String fillServer = flat ? null : fillPaintSpec.server();
        CgPaint fillPaint = server(fillServer, geometry, fillOpacity * alphaOf(tint));
        SvgPattern pattern = pattern(fillServer);
        int fill = fillPaint != null ? 0xFFFFFFFF
                : pattern != null ? 0 : paintArgb(fillPaintSpec, fillOpacity);
        CgStroke stroke = shape.stroke(this, style, geometry, diagonal);
        String lineServer = flat ? null : linePaintSpec.server();
        CgPaint linePaint = stroke == null ? null : server(lineServer, geometry, strokeOpacity * alphaOf(tint));
        SvgPattern strokePattern = stroke == null ? null : pattern(lineServer);
        int line = stroke == null ? 0 : linePaint != null ? 0xFFFFFFFF : strokePattern != null ? 0
                : paintArgb(linePaintSpec, strokeOpacity);
        CgFillRule rule = style.evenOdd() ? CgFillRule.EVEN_ODD : CgFillRule.NON_ZERO;
        CgVectorPath filled = shape.filled(style, geometry, rule);
        CgPaint linePaintOrColour = linePaint != null ? linePaint : CgPaint.color(line);
        int[] order = paintOrder(paintOrderSource(shape), style.strokeFirst());
        for (int step : order) {
            if (step == 0) {
                if (pattern != null) tiles(pattern, geometry.fillRule(rule), null, geometry, fillOpacity);
                if ((fill >>> 24) != 0) canvas.fill(filled, fillPaint != null ? fillPaint : CgPaint.color(fill));
            } else if (step == 1) {
                if (strokePattern != null) tiles(strokePattern, geometry, stroke, geometry, strokeOpacity);
                if (stroke != null && (line >>> 24) != 0) canvas.stroke(geometry, stroke, linePaintOrColour);
            } else if (shape.markable() && !inMarker) {
                markers(shape, style, geometry, stroke == null ? 1f : style.strokeWidth(diagonal));
            }
        }
    }

    private static final int[] FILL_FIRST = {0, 1, 2}, STROKE_FIRST = {1, 0, 2};

    /** {@code paint-order} as the steps 0 fill, 1 stroke, 2 markers, in the order they draw: what is written, then the rest as normal. */
    private static int[] paintOrder(SvgNode shape, boolean strokeFirst) {
        String written = shape.writtenPaintOrder();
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
    private SvgStyle.Paint contextFill, contextStroke;
    /** Whether the shape being drawn has a {@code color} of its own, so {@code currentcolor} is not the picture's colour. */
    private boolean ownColor;

    /** A paint as a context: {@code currentcolor} is already this node's own colour where it declares one. */
    private static SvgStyle.Paint resolved(SvgStyle.Paint paint, SvgNode node) {
        return paint.current() && node.declaresColor() ? new SvgStyle.Paint(paint.argb(), paint.server(), false) : paint;
    }

    private static final SvgStyle.Paint NO_PAINT = new SvgStyle.Paint(0, null);

    private SvgStyle.Paint contextual(@javax.annotation.Nullable String written, SvgStyle.Paint own) {
        if (written == null) return own;
        SvgStyle.Paint from = written.equals("context-fill") ? contextFill : contextStroke;
        return from == null ? NO_PAINT : from;
    }

    /** Whether the pen depends on how this paint scales it, so a shape must not keep it. */
    public boolean penDependsOnPaint(SvgStyle style) {
        return flat && flatStroke > 0f || style.nonScalingStroke();
    }

    private static float alphaOf(int argb) {
        return (argb >>> 24) / 255f;
    }

    private void pushCtm() {
        if (savedDepth == saved.length) saved = java.util.Arrays.copyOf(saved, savedDepth * 2);
        Matrix4f slot = saved[savedDepth];
        if (slot == null) slot = saved[savedDepth] = new Matrix4f();
        slot.set(ctm);
        savedDepth++;
    }

    private void popCtm() {
        ctm.set(saved[--savedDepth]);
    }

    private float penX, penY;

    /** A {@code text} and the runs in it, drawn left to right from its point. */
    private void drawText(SvgText text) {
        if (text.tag().equals(SvgText.SPAN)) return;   // drawn by its text
        penX = penY = 0f;
        if (text.perCharacter()) {
            perCharacter(text);
            return;
        }
        run(text);
    }

    /** One character placed by {@link #collect}: its own place, turn and width. */
    private record Glyph(SvgText owner, String text, float x, float y, float rotate, float width, float scale, boolean chunk) {
    }

    private final java.util.List<Glyph> glyphs = new java.util.ArrayList<>();
    private final java.util.List<SvgText> openRuns = new java.util.ArrayList<>();
    private final java.util.List<Integer> openBases = new java.util.ArrayList<>();
    private int charIndex;

    /** A text whose characters have places of their own: laid out one by one, anchored a chunk at a time, then drawn. */
    private void perCharacter(SvgText text) {
        glyphs.clear();
        openRuns.clear();
        openBases.clear();
        charIndex = 0;
        collect(text);
        for (int i = 0; i < glyphs.size(); ) {
            int end = i + 1;
            while (end < glyphs.size() && !glyphs.get(end).chunk()) end++;
            Glyph first = glyphs.get(i), last = glyphs.get(end - 1);
            float span = last.x() + last.width() - first.x();
            float shift = switch (styleOf(first.owner()).textAnchor()) {
                case MIDDLE -> -span / 2f;
                case END -> -span;
                default -> 0f;
            };
            for (int k = i; k < end; k++) drawGlyph(glyphs.get(k), shift);
            i = end;
        }
    }

    /** The value of a per-character list for the character at {@code index}: the innermost element's that has one. */
    private float listed(int index, java.util.function.Function<SvgText, float[]> list, boolean carryOn) {
        for (int k = openRuns.size() - 1; k >= 0; k--) {
            float[] values = list.apply(openRuns.get(k));
            int at = index - openBases.get(k);
            if (at < 0 || values.length == 0) continue;
            if (at < values.length) return values[at];
            if (carryOn) return values[values.length - 1];
        }
        return Float.NaN;
    }

    private void collect(SvgText text) {
        SvgStyle style = styleOf(text);
        if (style.hidden()) return;
        openRuns.add(text);
        openBases.add(charIndex);
        int from = glyphs.size();
        float startX = penX, startY = penY;
        boolean startsRun = true;
        var face = style.font();
        String content = text.content();
        if (text.pathId() != null) content = "";
        for (int at = 0; at < content.length(); ) {
            int cp = content.codePointAt(at);
            at += Character.charCount(cp);
            String glyph = new String(Character.toChars(cp));
            int i = charIndex++;
            float x = listed(i, SvgText::xs, false), y = listed(i, SvgText::ys, false);
            boolean chunk = !Float.isNaN(x) || !Float.isNaN(y) || glyphs.isEmpty();
            if (!Float.isNaN(x)) penX = x;
            if (!Float.isNaN(y)) penY = y;
            float dx = listed(i, SvgText::dxs, false), dy = listed(i, SvgText::dys, false);
            if (!Float.isNaN(dx)) penX += dx;
            if (!Float.isNaN(dy)) penY += dy;
            float turn = listed(i, SvgText::rotates, true);
            float w = com.crystalgraphics.api.text.CgTextLayout.of(glyph, face).build().totalWidth();
            glyphs.add(new Glyph(text, glyph, penX, penY, Float.isNaN(turn) ? 0f : (float) Math.toRadians(turn), w, 1f, chunk));
            penX += w;
        }
        for (SvgText child : text.runs()) collect(child);
        float length = text.textLength();
        int count = glyphs.size() - from;
        if (!Float.isNaN(length) && count > 0) {
            float natural = penX - startX;
            if (text.lengthGlyphs() && natural > 0f) {
                float f = length / natural;
                for (int k = from; k < glyphs.size(); k++) {
                    Glyph g = glyphs.get(k);
                    glyphs.set(k, new Glyph(g.owner(), g.text(), startX + (g.x() - startX) * f, g.y(), g.rotate(), g.width() * f, f, g.chunk()));
                }
            } else if (count > 1) {
                float gap = (length - natural) / (count - 1);
                for (int k = from; k < glyphs.size(); k++) {
                    Glyph g = glyphs.get(k);
                    glyphs.set(k, new Glyph(g.owner(), g.text(), g.x() + (k - from) * gap, g.y(), g.rotate(), g.width(), g.scale(), g.chunk()));
                }
            }
            penX = startX + length;
        }
        openRuns.remove(openRuns.size() - 1);
        openBases.remove(openBases.size() - 1);
    }

    private void drawGlyph(Glyph g, float shift) {
        SvgStyle style = styleOf(g.owner());
        if (!style.visible() || style.textHidden() || g.text().isBlank()) return;
        var face = style.font();
        var layout = com.crystalgraphics.api.text.CgTextLayout.of(g.text(), face).build();
        float top = baselineTop(style, g.owner(), layout, 0f);
        canvas.save();
        pushCtm();
        try {
            Matrix4f m = new Matrix4f().translate(g.x() + shift, g.y(), 0f).rotateZ(g.rotate()).scale(g.scale(), 1f, 1f);
            canvas.concat(m.m00(), m.m01(), m.m10(), m.m11(), m.m30(), m.m31());
            ctm.mul(m);
            var draw = canvas.textDraw().text(g.text()).family(face);
            style.applyText(draw, face);
            draw.at(0f, top).submit();
        } finally {
            popCtm();
            canvas.restore();
        }
    }

    /** Where the top of a line sits relative to its baseline {@code y}: {@code dominant-baseline}, {@code alignment-baseline}, {@code baseline-shift}. */
    private float baselineTop(SvgStyle style, SvgText owner, com.crystalgraphics.api.text.CgTextLayout layout, float y) {
        float ascender = layout.metrics().getAscender(), height = layout.totalHeight();
        SvgStyle.Baseline base = style.dominantBaseline();
        String align = owner.writtenOwn("alignment-baseline");
        if (align != null) {
            SvgStyle.Baseline named = switch (align.toLowerCase(Locale.ROOT)) {
                case "hanging" -> SvgStyle.Baseline.HANGING;
                case "middle" -> SvgStyle.Baseline.MIDDLE;
                case "central" -> SvgStyle.Baseline.CENTRAL;
                case "mathematical" -> SvgStyle.Baseline.MATHEMATICAL;
                case "text-top", "text-before-edge" -> SvgStyle.Baseline.TEXT_TOP;
                case "text-bottom", "text-after-edge" -> SvgStyle.Baseline.TEXT_BOTTOM;
                case "alphabetic" -> SvgStyle.Baseline.ALPHABETIC;
                default -> null;
            };
            if (named != null) base = named;
        }
        float top = switch (base) {
            case HANGING -> y - ascender * 0.8f;
            case MIDDLE -> y - ascender + layout.metrics().getXHeight() / 2f;
            case CENTRAL, MATHEMATICAL -> y - height / 2f;
            case TEXT_TOP -> y;
            case TEXT_BOTTOM -> y - height;
            default -> y - ascender;
        };
        return top - baselineShift(style, owner, height);
    }

    /** {@code baseline-shift}: up by a length, a percentage of the font size, or {@code sub} and {@code super}. */
    private static float baselineShift(SvgStyle style, SvgText owner, float lineHeight) {
        String written = owner.writtenOwn("baseline-shift");
        if (written == null) return 0f;
        String v = written.trim().toLowerCase(Locale.ROOT);
        if (v.equals("sub")) return -lineHeight * 0.2f;
        if (v.equals("super")) return lineHeight * 0.33f;
        float[] n = SvgReader.numbersOf(v);
        if (n.length == 0) return 0f;
        return v.endsWith("%") ? n[0] / 100f * lineHeight : n[0];
    }

    private void run(SvgText text) {
        SvgStyle style = styleOf(text);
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
            float top = baselineTop(style, text, layout, penY);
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
        if (text.rightSide()) {
            // The other side of the path is the same path walked backwards
            java.util.List<float[][]> back = new java.util.ArrayList<>();
            for (int c = contours.size() - 1; c >= 0; c--) {
                float[][] contour = contours.get(c).clone();
                for (int a = 0, b = contour.length - 1; a < b; a++, b--) {
                    float[] swap = contour[a];
                    contour[a] = contour[b];
                    contour[b] = swap;
                }
                back.add(contour);
            }
            contours = back;
        }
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
            pushCtm();
            try {
                Matrix4f m = new Matrix4f().translate(p[0], p[1], 0f).rotateZ(p[2]);
                canvas.concat(m.m00(), m.m01(), m.m10(), m.m11(), m.m30(), m.m31());
                ctm.mul(m);
                var draw = canvas.textDraw().text(glyph).family(face);
                style.applyText(draw, face);
                draw.at(-w / 2f, -layout.metrics().getAscender()).submit();
            } finally {
                popCtm();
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
                    pushCtm();
                    try {
                        canvas.concat(m.m00(), m.m01(), m.m10(), m.m11(), m.m30(), m.m31());
                        ctm.mul(m);
                        children(pattern);
                    } finally {
                        popCtm();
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
    private void markers(SvgNode shape, SvgStyle style, CgVectorPath geometry, float strokeWidth) {
        SvgMarker start = marker(style.markerStart());
        SvgMarker mid = marker(style.markerMid());
        SvgMarker end = marker(style.markerEnd());
        if (start == null && mid == null && end == null) return;
        java.util.List<SvgPaths.Vertex> vertices = SvgPaths.vertices(geometry);
        SvgStyle.Paint outerFill = contextFill, outerStroke = contextStroke;
        contextFill = resolved(style.fill(), shape);
        contextStroke = resolved(style.stroke(), shape);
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
            contextFill = outerFill;
            contextStroke = outerStroke;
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
        pushCtm();
        try {
            canvas.concat(m.m00(), m.m01(), m.m10(), m.m11(), m.m30(), m.m31());
            ctm.mul(m);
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
        boolean evenOdd = false;
        for (SvgNode child : clip.children()) {
            SvgShape shape;
            Matrix4f lead = new Matrix4f();
            if (child instanceof SvgShape own) {
                shape = own;
            } else if (child instanceof SvgUse use && root.find(use.href()) instanceof SvgShape named && !named.svgStyle().hidden()) {
                // A use in a clip is the shape it names, moved by the use's x and y and its own transform
                shape = named;
                SvgStyle useStyle = use.svgStyle();
                if (useStyle.hidden()) continue;
                Matrix4f ownUse = useStyle.transform(null, vw, vh);
                if (ownUse != null) lead.mul(ownUse);
                lead.translate(useStyle.x(vw), useStyle.y(vh), 0f);
            } else {
                continue;
            }
            SvgStyle shapeStyle = shape.svgStyle();
            if (shapeStyle.hidden()) continue;
            CgVectorPath path = shape.geometry(shapeStyle, vw, vh);
            if (path.isEmpty()) continue;
            Matrix4f m = new Matrix4f();
            if (toBox != null) m.mul(toBox);
            m.mul(lead);
            Matrix4f own = shapeStyle.transform(path, vw, vh);
            if (own != null) m.mul(own);
            SvgPaths.append(union, path, m);
            // One rule fills the whole union: the first shape's
            if (!any) evenOdd = (child instanceof SvgShape ? shapeStyle : child.svgStyle()).clipEvenOdd();
            any = true;
        }
        // A clip with nothing in it clips everything away
        canvas.clip(any ? union.build().fillRule(evenOdd ? CgFillRule.EVEN_ODD : CgFillRule.NON_ZERO)
                : CgVectorPath.builder().addRect(0f, 0f, 0f, 0f).build());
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
    private void applyMask(SvgMask mask, @javax.annotation.Nullable CgVectorPath geometry) {
        boolean alpha = mask.svgStyle().alphaMask();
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

    /** The pen the style asks for on {@code geometry}, or null for none: kept by the shape where it cannot change. */
    public CgStroke stroke(SvgStyle style, CgVectorPath geometry, float diagonal) {
        float w = style.strokeWidth(diagonal);
        if (!(w > 0f)) return null;
        if (flat && flatStroke > 0f) {
            // A flat picture's pen is the brush's, in the canvas's units
            float scale = (float) Math.sqrt(Math.abs(ctm.m00() * ctm.m11() - ctm.m10() * ctm.m01()));
            w = scale > 0f ? flatStroke / scale : flatStroke;
        } else if (style.nonScalingStroke()) {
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

    public static int scaleAlpha(int argb, float opacity) {
        if (opacity >= 1f) return argb;
        int alpha = Math.round((argb >>> 24) * Math.max(0f, opacity));
        return alpha << 24 | argb & 0xFFFFFF;
    }
}
