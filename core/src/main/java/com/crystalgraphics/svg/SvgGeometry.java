package com.crystalgraphics.svg;

import com.crystalgraphics.svg.element.SvgGroup;
import com.crystalgraphics.svg.element.SvgImage;
import com.crystalgraphics.svg.element.SvgPathSegment;
import com.crystalgraphics.svg.render.SvgPaths;
import com.crystalgraphics.api.text.CgTextLayout;
import java.util.ArrayList;
import com.crystalgraphics.svg.render.SvgTextLayout;
import com.crystalgraphics.svg.element.SvgShape;
import com.crystalgraphics.svg.element.SvgSymbol;
import com.crystalgraphics.svg.element.SvgText;
import com.crystalgraphics.svg.element.SvgUse;
import com.crystalgraphics.svg.element.SvgViewport;
import com.crystalgraphics.svg.render.SvgPainter;
import com.crystalgraphics.svg.style.SvgStyle;
import java.util.List;

import javax.annotation.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import com.crystalgraphics.api.vector.CgFillRule;
import com.crystalgraphics.api.vector.CgVectorPath;

/**
 * Questions about the shapes of a picture, answered in its own units: the part of the SVG DOM that measures, without
 * script. Every point and length is in the node's own user space unless a method says otherwise.
 *
 * <pre>{@code
 * SvgDocument doc = SvgPicture.parse(text).document();
 * SvgShape track = (SvgShape) doc.find("track");
 * float length = SvgGeometry.totalLength(track);
 * float[] mid = SvgGeometry.pointAtLength(track, length / 2f);          // x, y, direction in radians
 * boolean over = SvgGeometry.isPointInFill(track, 12f, 30f);
 * float[] box = SvgGeometry.bounds(doc.find("group"));                  // x, y, width, height
 * float[] inDocument = SvgGeometry.toDocument(track, mid[0], mid[1]);   // x, y in the root's viewBox
 * }</pre>
 *
 * <ul>
 *   <li>Lengths and points are of the path itself, curves measured as sixteen pieces each.</li>
 *   <li>{@code percent} lengths resolve against the document's viewBox, or 100 by 100 where it has none.</li>
 *   <li>{@link #isPointInStroke} asks the outline that is drawn: caps, joins, miters and dashes.</li>
 * </ul>
 */
public final class SvgGeometry {

    private SvgGeometry() {
    }

    /** The {@code width} and {@code height} percentages in {@code node} are of: the viewBox's, or 100 by 100. */
    public static float[] viewport(SvgNode node) {
        SvgDocument root = node.document();
        float[] box = root == null ? null : root.viewBox();
        return box == null ? new float[] {100f, 100f} : new float[] {box[2], box[3]};
    }

    private static CgVectorPath pathOf(SvgShape shape) {
        float[] v = viewport(shape);
        return shape.geometry(shape.svgStyle(), v[0], v[1]);
    }

    /**
     * {@code x, y, width, height} of a node's geometry in its own space: a shape's path, a text's characters, an image's
     * rectangle, what a {@code use} copies, or what a group's children cover. Strokes are not counted.
     */
    public static float[] bounds(SvgNode node) {
        float[] v = viewport(node);
        return bounds(node, v[0], v[1]);
    }

    /**
     * As {@link #bounds(SvgNode)}, with percentages of a view {@code vw} by {@code vh}: for a drawing with no viewBox,
     * whose view is as big as it is shown.
     *
     * <pre>{@code
     * float[] box = SvgGeometry.bounds(doc.find("group"), 800f, 150f);
     * }</pre>
     */
    public static float[] bounds(SvgNode node, float vw, float vh) {
        float[] box = box(node, new Matrix4f(), 0, new float[] {vw, vh});
        return box == null ? new float[] {0f, 0f, 0f, 0f} : new float[] {box[0], box[1], box[2] - box[0], box[3] - box[1]};
    }

    /** {@link #bounds} as a path, or null for a node that covers nothing. */
    @Nullable
    public static CgVectorPath area(SvgNode node) {
        float[] v = viewport(node);
        return area(node, v[0], v[1]);
    }

    /** As {@link #area(SvgNode)}, with percentages of a view {@code vw} by {@code vh}. */
    @Nullable
    public static CgVectorPath area(SvgNode node, float vw, float vh) {
        float[] box = box(node, new Matrix4f(), 0, new float[] {vw, vh});
        return box == null ? null
                : CgVectorPath.builder().addRect(box[0], box[1], box[2] - box[0], box[3] - box[1]).build();
    }

    /** {@code style}'s transform of {@code node}, whose path is {@code geometry} or null where it is no shape. */
    @Nullable
    public static Matrix4f transform(SvgNode node, SvgStyle style, @Nullable CgVectorPath geometry, float vw, float vh) {
        return style.transform(geometry == null && style.ownBox() ? area(node, vw, vh) : geometry, vw, vh);
    }

    private static final int MOST_USES = 8;

    /** Adds {@code x, y, width, height} under {@code m} to {@code box}. */
    private static void cover(float[] box, float x, float y, float width, float height, Matrix4f m) {
        for (int c = 0; c < 4; c++) {
            Vector3f at = m.transformPosition(new Vector3f(x + ((c & 1) == 0 ? 0f : width), y + ((c & 2) == 0 ? 0f : height), 0f));
            box[0] = Math.min(box[0], at.x);
            box[1] = Math.min(box[1], at.y);
            box[2] = Math.max(box[2], at.x);
            box[3] = Math.max(box[3], at.y);
        }
    }

    /** What a {@code use} copies, under its {@code x} and {@code y} and a symbol's fit. */
    @Nullable
    private static float[] copied(SvgUse use, Matrix4f into, float[] v, int uses) {
        SvgNode target = use.document() == null ? null : use.document().find(use.href());
        if (target == null || target == use || uses >= MOST_USES) return null;
        SvgStyle style = use.svgStyle(), its = target.svgStyle();
        Matrix4f m = new Matrix4f(into).translate(style.x(v[0]), style.y(v[1]), 0f);
        if (target instanceof SvgSymbol symbol) {
            if (symbol.collapsed() || its.hidden()) return null;
            float w = use.sizedWidth(style, v[0]), h = use.sizedHeight(style, v[1]);
            if (Float.isNaN(w)) w = symbol.width();
            if (Float.isNaN(h)) h = symbol.height();
            if (Float.isNaN(w)) w = v[0];
            if (Float.isNaN(h)) h = v[1];
            float[] box = symbol.viewBox();
            if (box != null) {
                float[] f = SvgPainter.fit(box[0], box[1], box[2], box[3], symbol.aspect(), 0f, 0f, w, h);
                m.translate(f[0], f[1], 0f).scale(f[2], f[3], 1f);
            }
            // A percentage inside it is of the viewport it makes
            v = new float[] {box != null ? box[2] : w, box != null ? box[3] : h};
        } else {
            Matrix4f own = transform(target, its, target instanceof SvgShape shape ? shape.geometry(its, v[0], v[1]) : null, v[0], v[1]);
            if (own != null) m.mul(own);
        }
        return box(target, m, uses + 1, v);
    }

    private static float[] box(SvgNode node, Matrix4f into, int uses, float[] v) {
        if (node instanceof SvgUse use) return copied(use, into, v, uses);
        if (node instanceof SvgText || node instanceof SvgImage) {
            float[] box = {Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
            if (node instanceof SvgImage image) {
                float[] size = image.size(image.svgStyle(), v[0], v[1]);
                cover(box, image.x(), image.y(), size[0], size[1], into);
            } else for (SvgTextLayout.Glyph g : glyphs((SvgText) node)) {
                float[] at = g.extent();
                cover(box, at[0], at[1], at[2], at[3], into);
            }
            return box[0] > box[2] ? null : box;
        }
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        boolean any = false;
        if (node instanceof SvgShape shape) {
            CgVectorPath path = shape.geometry(shape.svgStyle(), v[0], v[1]);
            if (!path.isEmpty()) {
                for (float[][] contour : SvgPaths.flatten(path)) {
                    for (float[] p : contour) {
                        Vector3f at = into.transformPosition(new Vector3f(p[0], p[1], 0f));
                        minX = Math.min(minX, at.x);
                        minY = Math.min(minY, at.y);
                        maxX = Math.max(maxX, at.x);
                        maxY = Math.max(maxY, at.y);
                        any = true;
                    }
                }
            }
        } else {
            if (node instanceof SvgViewport viewport && !(node instanceof SvgDocument)) {
                into = new Matrix4f(into);
                v = enter(into, viewport, viewport.svgStyle(), v[0], v[1]);
            }
            for (SvgNode child : node.children()) {
                if (!child.drawn() || child.svgStyle().hidden()) continue;
                Matrix4f m = new Matrix4f(into);
                CgVectorPath path = child instanceof SvgShape shape ? shape.geometry(child.svgStyle(), v[0], v[1]) : null;
                Matrix4f own = transform(child, child.svgStyle(), path, v[0], v[1]);
                if (own != null) m.mul(own);
                float[] inner = box(child, m, uses, v);
                if (node instanceof SvgGroup group && group.firstOnly()) {
                    // A switch draws its first such child alone, whatever that covers
                    return inner;
                }
                if (inner == null) continue;
                minX = Math.min(minX, inner[0]);
                minY = Math.min(minY, inner[1]);
                maxX = Math.max(maxX, inner[2]);
                maxY = Math.max(maxY, inner[3]);
                any = true;
            }
        }
        return any ? new float[] {minX, minY, maxX, maxY} : null;
    }

    /** The length of the shape's outline, in its own units. */
    public static float totalLength(SvgShape shape) {
        return SvgPaths.length(SvgPaths.flatten(pathOf(shape)));
    }

    /** {@code x, y} and the direction in radians at {@code distance} along the outline, clamped to its ends. */
    public static float[] pointAtLength(SvgShape shape, float distance) {
        float total = totalLength(shape);
        if (!(total > 0f)) return new float[] {0f, 0f, 0f};
        return SvgPaths.along(SvgPaths.flatten(pathOf(shape)), Math.max(0f, Math.min(1f, distance / total)));
    }

    /**
     * As {@link #pointAtLength}, by name and with its direction in degrees.
     *
     * <pre>{@code
     * SvgPoint half = SvgGeometry.pointAt(road, SvgGeometry.totalLength(road) / 2f);
     * }</pre>
     */
    public static SvgPoint pointAt(SvgShape shape, float distance) {
        float[] at = pointAtLength(shape, distance);
        return new SvgPoint(at[0], at[1], (float) Math.toDegrees(at[2]));
    }

    /** The box round {@code node} in the root's viewBox units, whatever it and the groups round it are moved by. */
    public static SvgBounds box(SvgNode node) {
        float[] box = box(node, ctm(node), 0, viewport(node));
        return box == null ? new SvgBounds(0f, 0f, 0f, 0f) : new SvgBounds(box[0], box[1], box[2] - box[0], box[3] - box[1]);
    }

    /** Whether the point is inside the shape's fill, by its {@code fill-rule}, whatever it is painted with. */
    public static boolean isPointInFill(SvgShape shape, float x, float y) {
        CgFillRule rule = shape.svgStyle().evenOdd() ? CgFillRule.EVEN_ODD : CgFillRule.NON_ZERO;
        return SvgPaths.contains(SvgPaths.flatten(pathOf(shape)), x, y, rule);
    }

    /** Whether the point is on the shape's stroke, with its width and caps, whatever it is painted with. */
    public static boolean isPointInStroke(SvgShape shape, float x, float y) {
        SvgStyle style = shape.svgStyle();
        float[] v = viewport(shape);
        float width = style.strokeWidth(SvgPaths.diagonal(v[0], v[1]));
        if (!(width > 0f)) return false;
        CgVectorPath path = pathOf(shape);
        return SvgPaths.onStroke(path, SvgPaths.pen(style, path, width, SvgPaths.diagonal(v[0], v[1])), x, y);
    }

    /**
     * The matrix taking the node's own user space to the root's viewBox space: every transform from the root down to and
     * including the node's own, and every nested viewport's offset and viewBox.
     */
    public static Matrix4f ctm(SvgNode node) {
        Matrix4f m = new Matrix4f();
        List<SvgNode> chain = new ArrayList<>();
        for (SvgNode n = node; n != null; n = n.parent()) chain.add(0, n);
        float[] v = viewport(node);
        float vw = v[0], vh = v[1];
        for (SvgNode n : chain) {
            if (n instanceof SvgDocument) continue;
            SvgStyle style = n.svgStyle();
            CgVectorPath path = n instanceof SvgShape shape ? shape.geometry(style, vw, vh) : null;
            Matrix4f own = transform(n, style, path, vw, vh);
            if (own != null) m.mul(own);
            if (n instanceof SvgViewport viewport && n != node) {
                float[] inside = enter(m, viewport, style, vw, vh);
                vw = inside[0];
                vh = inside[1];
            }
        }
        return m;
    }

    /** Moves {@code m} into a nested {@code svg}'s own units, and answers how big its view is in them. */
    private static float[] enter(Matrix4f m, SvgViewport viewport, SvgStyle style, float vw, float vh) {
        float w = viewport.size("width", style, vw), h = viewport.size("height", style, vh);
        m.translate(style.x(vw), style.y(vh), 0f);
        float[] box = viewport.viewBox();
        if (box == null) return new float[] {w, h};
        float[] f = SvgPainter.fit(box[0], box[1], box[2], box[3], viewport.aspect(), 0f, 0f, w, h);
        m.translate(f[0], f[1], 0f).scale(f[2], f[3], 1f);
        return new float[] {box[2], box[3]};
    }

    /** The number of characters in a text and the runs inside it. */
    public static int numberOfChars(SvgText text) {
        return text.plainText().codePointCount(0, text.plainText().length());
    }

    /** The advance of a text and the runs inside it, each in its own font: what {@code getComputedTextLength} answers. */
    public static float computedTextLength(SvgText text) {
        if (!Float.isNaN(text.textLength())) return text.textLength();
        float total = 0f;
        if (!text.content().isEmpty()) {
            var style = text.svgStyle();
            String content = text.content();
            total += CgTextLayout.of(content, style.font()).build().totalWidth()
                    + style.letterSpacing() * content.codePointCount(0, content.length())
                    + style.wordSpacing() * content.chars().filter(c -> c == ' ').count();
        }
        for (SvgText run : text.runs()) total += computedTextLength(run);
        return total > text.widest() ? text.widest() : total;
    }

    /**
     * Where character {@code i} starts on its baseline, as {@code getStartPositionOfChar}: in the text's own space.
     *
     * <pre>{@code
     * float[] at = SvgGeometry.startPositionOfChar(text, 0);      // x, y
     * }</pre>
     *
     * @throws IndexOutOfBoundsException for a character the text does not draw
     */
    public static float[] startPositionOfChar(SvgText text, int i) {
        SvgTextLayout.Glyph g = character(text, i);
        return new float[] {g.x(), g.y()};
    }

    /** Where character {@code i}'s advance ends on its baseline. */
    public static float[] endPositionOfChar(SvgText text, int i) {
        SvgTextLayout.Glyph g = character(text, i);
        return new float[] {g.x() + (float) Math.cos(g.rotate()) * g.advance(), g.y() + (float) Math.sin(g.rotate()) * g.advance()};
    }

    /** The box round character {@code i}: x, y, width, height. */
    public static float[] extentOfChar(SvgText text, int i) {
        return character(text, i).extent();
    }

    /** How character {@code i} is turned, in degrees clockwise. */
    public static float rotationOfChar(SvgText text, int i) {
        return (float) Math.toDegrees(character(text, i).rotate());
    }

    /** The topmost character whose box holds the point, or -1. */
    public static int charNumAtPosition(SvgText text, float x, float y) {
        int found = -1;
        for (SvgTextLayout.Glyph g : glyphs(text)) {
            float[] box = g.extent();
            if (x >= box[0] && y >= box[1] && x <= box[0] + box[2] && y <= box[1] + box[3]) found = g.index();
        }
        return found;
    }

    private static List<SvgTextLayout.Glyph> glyphs(SvgText text) {
        float[] box = text.document() == null ? null : text.document().viewBox();
        return SvgTextLayout.of(text, SvgNode::svgStyle, box == null ? 0f : box[2], box == null ? 0f : box[3]);
    }

    private static SvgTextLayout.Glyph character(SvgText text, int i) {
        for (SvgTextLayout.Glyph g : glyphs(text)) if (g.index() == i) return g;
        throw new IndexOutOfBoundsException("the text draws no character " + i);
    }

    /** A point in the node's own space as a point in the root's viewBox. */
    public static float[] toDocument(SvgNode node, float x, float y) {
        Vector3f at = ctm(node).transformPosition(new Vector3f(x, y, 0f));
        return new float[] {at.x, at.y};
    }

    /** A point in the root's viewBox as a point in the node's own space. */
    public static float[] fromDocument(SvgNode node, float x, float y) {
        Vector3f at = new Matrix4f(ctm(node)).invert().transformPosition(new Vector3f(x, y, 0f));
        return new float[] {at.x, at.y};
    }

    /**
     * The shapes of {@code svg} whose boxes meet the rectangle {@code x, y, width, height} in viewBox units:
     * {@code getIntersectionList}.
     *
     * <pre>{@code
     * List<SvgNode> inMarquee = SvgGeometry.intersectionList(document, x, y, w, h);
     * }</pre>
     */
    public static List<SvgNode> intersectionList(SvgDocument svg, float x, float y, float width, float height) {
        List<SvgNode> out = new ArrayList<>();
        collect(svg, x, y, width, height, false, out);
        return out;
    }

    /** The shapes whose boxes lie wholly inside the rectangle: {@code getEnclosureList}. */
    public static List<SvgNode> enclosureList(SvgDocument svg, float x, float y, float width, float height) {
        List<SvgNode> out = new ArrayList<>();
        collect(svg, x, y, width, height, true, out);
        return out;
    }

    /** Whether {@code node}'s box meets the rectangle, in viewBox units. */
    public static boolean checkIntersection(SvgNode node, float x, float y, float width, float height) {
        float[] box = documentBox(node);
        return box != null && box[0] <= x + width && box[2] >= x && box[1] <= y + height && box[3] >= y;
    }

    /** Whether {@code node}'s box lies wholly inside the rectangle. */
    public static boolean checkEnclosure(SvgNode node, float x, float y, float width, float height) {
        float[] box = documentBox(node);
        return box != null && box[0] >= x && box[2] <= x + width && box[1] >= y && box[3] <= y + height;
    }

    private static void collect(SvgNode from, float x, float y, float width, float height, boolean whole, List<SvgNode> out) {
        for (SvgNode child : from.children()) {
            if (!child.drawn() || child.svgStyle().hidden()) continue;
            if (child instanceof SvgShape) {
                if (whole ? checkEnclosure(child, x, y, width, height) : checkIntersection(child, x, y, width, height)) out.add(child);
            } else {
                collect(child, x, y, width, height, whole, out);
            }
        }
    }

    /** {@code minX, minY, maxX, maxY} of the node's geometry in viewBox units, or null for none. */
    private static float[] documentBox(SvgNode node) {
        float[] own = bounds(node);
        if (!(own[2] > 0f || own[3] > 0f)) return null;
        Matrix4f m = ctm(node);
        float[] box = {Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int c = 0; c < 4; c++) {
            Vector3f at = m.transformPosition(new Vector3f(own[0] + ((c & 1) == 0 ? 0f : own[2]), own[1] + ((c & 2) == 0 ? 0f : own[3]), 0f));
            box[0] = Math.min(box[0], at.x);
            box[1] = Math.min(box[1], at.y);
            box[2] = Math.max(box[2], at.x);
            box[3] = Math.max(box[3], at.y);
        }
        return box;
    }

    /** The advance of {@code count} characters of a text from its {@code from}th: {@code getSubStringLength}. */
    public static float subStringLength(SvgText text, int from, int count) {
        float total = 0f;
        for (SvgTextLayout.Glyph g : glyphs(text)) if (g.index() >= from && g.index() < from + count) total += g.advance();
        return total;
    }

    /** Which command of the outline the point {@code distance} along it is on: {@code getPathSegmentAtLength}. */
    public static int pathSegmentAtLength(SvgShape shape, float distance) {
        List<SvgPathSegment> segments = shape.getPathData();
        CgVectorPath.Builder so_far = CgVectorPath.builder();
        float x = 0f, y = 0f;
        for (int i = 0; i < segments.size(); i++) {
            float[] v = segments.get(i).values();
            switch (segments.get(i).type()) {
                case 'M' -> so_far.moveTo(v[0], v[1]);
                case 'L' -> so_far.lineTo(v[0], v[1]);
                case 'Q' -> so_far.quadTo(v[0], v[1], v[2], v[3]);
                case 'C' -> so_far.cubicTo(v[0], v[1], v[2], v[3], v[4], v[5]);
                default -> so_far.close();
            }
            if (i > 0 && SvgPaths.length(SvgPaths.flatten(so_far.build())) >= distance) return i;
        }
        return Math.max(0, segments.size() - 1);
    }
}
