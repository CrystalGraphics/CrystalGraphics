package com.crystalgraphics.svg.element;

import java.util.function.Consumer;
import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.svg.SvgGeometry;
import java.util.List;
import com.crystalgraphics.svg.render.SvgPaths;
import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.render.SvgPainter;
import com.crystalgraphics.svg.style.SvgStyle;
import java.util.Locale;

import com.crystalgraphics.api.vector.CgFillRule;
import com.crystalgraphics.api.vector.CgStroke;
import com.crystalgraphics.api.vector.CgVectorPath;

/**
 * A shape of an {@link SvgDocument}: {@code path}, {@code rect}, {@code circle}, {@code ellipse}, {@code line},
 * {@code polyline} or {@code polygon}. Built in Java and styled by CSS, which can also set its geometry
 * ({@code d}, {@code cx}, {@code r}, {@code width}...).
 *
 * <pre>{@code
 * SvgDocument svg = new SvgDocument().viewBox(0, 0, 100, 100);
 * svg.append(SvgShape.circle(50, 50, 40).addClass("ring"));
 * svg.append(SvgShape.path("M20 50 L45 75 L80 25"));
 *
 * .ring { fill-color: transparent; stroke-color: gold; stroke-width: 6px; stroke-dasharray: 251px; }
 * }</pre>
 *
 * <ul>
 *   <li>Its Java setters write presentation attributes, so a sheet's rule beats them.</li>
 *   <li>{@code line}'s ends and a poly's points are not style: they are set from Java ({@link #line}, {@link #points}).</li>
 *   <li>Percentages in geometry are of the {@code svg}'s viewport: its width for {@code x}, {@code cx}, {@code rx},
 *       {@code width}, its height for {@code y}, {@code cy}, {@code ry}, {@code height}, its diagonal over root two for
 *       {@code r}.</li>
 * </ul>
 */
public final class SvgShape extends SvgTypedNode<SvgShape> {

    /** Which shape. */
    public enum Kind {
        PATH, RECT, CIRCLE, ELLIPSE, LINE, POLYLINE, POLYGON;

        String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Whether markers go on it: a path or a line, a polyline or a polygon. */
    public boolean markable() {
        return kind == Kind.PATH || kind == Kind.LINE || kind == Kind.POLYLINE || kind == Kind.POLYGON;
    }

    private final Kind kind;
    private float x1, y1, x2, y2;
    private float[] points = new float[0];

    private SvgShape(Kind kind) {
        super(kind.tag());
        this.kind = kind;
    }

    /** Which shape it is. */
    public Kind kind() {
        return kind;
    }

    // -- construction

    /** {@code <path d="…">}. */
    public static SvgShape path(String data) {
        SvgShape shape = new SvgShape(Kind.PATH);
        shape.presentation("d", "path(\"" + data.replace("\"", "'") + "\")");
        return shape;
    }

    /**
     * {@code <path>} from numbers.
     *
     * <pre>{@code
     * SvgShape roof = SvgShape.path(p -> p.move(10, 40).line(40, 10).line(70, 40).close());
     * }</pre>
     */
    public static SvgShape path(Consumer<SvgPathBuilder> draw) {
        return path(written(draw));
    }

    private static String written(Consumer<SvgPathBuilder> draw) {
        SvgPathBuilder path = new SvgPathBuilder();
        draw.accept(path);
        return path.toString();
    }

    /** {@code <rect>}. */
    public static SvgShape rect(float x, float y, float width, float height) {
        SvgShape shape = new SvgShape(Kind.RECT);
        shape.presentation("x", px(x));
        shape.presentation("y", px(y));
        shape.presentation("width", px(width));
        shape.presentation("height", px(height));
        return shape;
    }

    /** {@code <circle>}. */
    public static SvgShape circle(float cx, float cy, float r) {
        SvgShape shape = new SvgShape(Kind.CIRCLE);
        shape.presentation("cx", px(cx));
        shape.presentation("cy", px(cy));
        shape.presentation("r", px(r));
        return shape;
    }

    /**
     * An {@code <ellipse>} with no attribute written: a radius left out is {@code auto}, the other one's. Written as 0 it
     * would be 0.
     */
    public static SvgShape ellipse() {
        return new SvgShape(Kind.ELLIPSE);
    }

    /** {@code <ellipse>}. */
    public static SvgShape ellipse(float cx, float cy, float rx, float ry) {
        SvgShape shape = new SvgShape(Kind.ELLIPSE);
        shape.presentation("cx", px(cx));
        shape.presentation("cy", px(cy));
        shape.presentation("rx", px(rx));
        shape.presentation("ry", px(ry));
        return shape;
    }

    /** {@code <line>}. */
    public static SvgShape line(float x1, float y1, float x2, float y2) {
        SvgShape shape = new SvgShape(Kind.LINE);
        shape.x1 = x1;
        shape.y1 = y1;
        shape.x2 = x2;
        shape.y2 = y2;
        return shape;
    }

    /** An open run of points: x, y, x, y... */
    public static SvgShape polyline(float... points) {
        SvgShape shape = new SvgShape(Kind.POLYLINE);
        shape.points = points.clone();
        return shape;
    }

    /** A closed run of points: x, y, x, y... */
    public static SvgShape polygon(float... points) {
        SvgShape shape = new SvgShape(Kind.POLYGON);
        shape.points = points.clone();
        return shape;
    }

    /** {@code rx} and {@code ry} of a rectangle, in pixels. */
    public SvgShape corners(float rx, float ry) {
        presentation("rx", px(rx));
        presentation("ry", px(ry));
        return this;
    }

    /** A poly's or a line's points, x, y, x, y. */
    public float[] pointList() {
        return points.clone();
    }

    /** Moves a line's ends, or a poly's points, and draws again. */
    public SvgShape points(float... points) {
        if (this.points.length == points.length) System.arraycopy(points, 0, this.points, 0, points.length);
        else this.points = points.clone();
        kept = null;
        keptStrokeFor = null;
        keptFilledOf = null;
        repaint();
        return this;
    }

    // -- geometry

    private CgStroke keptStroke;
    private SvgStyle keptStrokeFor;
    private float keptStrokeDiagonal;
    private CgVectorPath keptFilled;
    private CgVectorPath keptFilledOf;
    private CgFillRule keptRule;

    /** The pen {@code painter} draws this shape's outline with: kept while the style is, where the paint does not scale it. */
    public CgStroke stroke(SvgPainter painter, SvgStyle style, CgVectorPath geometry, float diagonal) {
        if (!style.stable() || painter.penDependsOnPaint(style)) return painter.stroke(style, geometry, diagonal);
        if (keptStrokeFor == style && keptStrokeDiagonal == diagonal) return keptStroke;
        CgStroke made = painter.stroke(style, geometry, diagonal);
        keptStroke = made;
        keptStrokeFor = style;
        keptStrokeDiagonal = diagonal;
        return made;
    }

    /** {@code geometry} under {@code rule}: kept, since a path under another rule is a copy. */
    public CgVectorPath filled(SvgStyle style, CgVectorPath geometry, CgFillRule rule) {
        CgVectorPath same = geometry.fillRule(rule);
        if (same == geometry || !style.stable()) return same;
        if (keptFilledOf == geometry && keptRule == rule) return keptFilled;
        keptFilled = same;
        keptFilledOf = geometry;
        keptRule = rule;
        return same;
    }

    private CgVectorPath kept;
    private SvgStyle keptFor;
    private float keptWidth = Float.NaN, keptHeight = Float.NaN;

    /**
     * The shape in the {@code svg}'s own units: its style read against a viewport {@code vw} by {@code vh}.
     * Empty where a size is zero or negative, as SVG draws nothing for it.
     */
    public CgVectorPath geometry(SvgStyle style, float vw, float vh) {
        // A style that never changes gives the same shape for a viewport: built once
        if (!style.stable()) return build(style, vw, vh);
        CgVectorPath have = kept;
        if (have != null && keptFor == style && keptWidth == vw && keptHeight == vh) return have;
        CgVectorPath made = build(style, vw, vh);
        kept = made;
        keptFor = style;
        keptWidth = vw;
        keptHeight = vh;
        return made;
    }

    private CgVectorPath build(SvgStyle style, float vw, float vh) {
        float diagonal = SvgPaths.diagonal(vw, vh);
        return switch (kind) {
            case PATH -> style.path();
            case RECT -> rect(style, vw, vh);
            case CIRCLE -> {
                float r = style.r(diagonal);
                yield r > 0f ? CgVectorPath.builder().addCircle(style.cx(vw), style.cy(vh), r).build() : CgVectorPath.EMPTY;
            }
            case ELLIPSE -> ellipse(style, vw, vh);
            case LINE -> CgVectorPath.builder().moveTo(x1, y1).lineTo(x2, y2).build();
            case POLYLINE, POLYGON -> poly();
        };
    }

    private CgVectorPath rect(SvgStyle style, float vw, float vh) {
        float width = style.width().or(vw, 0f), height = style.height().or(vh, 0f);
        if (width <= 0f || height <= 0f) return CgVectorPath.EMPTY;
        float x = style.x(vw), y = style.y(vh);
        float radiusX = style.rx(vw), radiusY = style.ry(vh);
        // An auto radius takes the other's; both auto is square
        if (Float.isNaN(radiusX)) radiusX = Float.isNaN(radiusY) ? 0f : radiusY;
        if (Float.isNaN(radiusY)) radiusY = radiusX;
        radiusX = Math.min(radiusX, width / 2f);
        radiusY = Math.min(radiusY, height / 2f);
        CgVectorPath.Builder out = CgVectorPath.builder();
        if (radiusX <= 0f || radiusY <= 0f) return out.addRect(x, y, width, height).build();
        // Corners of a quarter ellipse each, as SVG: arcs between the straight runs
        out.moveTo(x + radiusX, y).lineTo(x + width - radiusX, y)
                .arcTo(radiusX, radiusY, 0f, false, true, x + width, y + radiusY).lineTo(x + width, y + height - radiusY)
                .arcTo(radiusX, radiusY, 0f, false, true, x + width - radiusX, y + height).lineTo(x + radiusX, y + height)
                .arcTo(radiusX, radiusY, 0f, false, true, x, y + height - radiusY).lineTo(x, y + radiusY)
                .arcTo(radiusX, radiusY, 0f, false, true, x + radiusX, y).close();
        return out.build();
    }

    private CgVectorPath ellipse(SvgStyle style, float vw, float vh) {
        float radiusX = style.rx(vw), radiusY = style.ry(vh);
        if (Float.isNaN(radiusX)) radiusX = Float.isNaN(radiusY) ? 0f : radiusY;
        if (Float.isNaN(radiusY)) radiusY = radiusX;
        if (radiusX <= 0f || radiusY <= 0f) return CgVectorPath.EMPTY;
        float cx = style.cx(vw), cy = style.cy(vh);
        return CgVectorPath.builder().addOval(cx - radiusX, cy - radiusY, radiusX * 2f, radiusY * 2f).build();
    }

    private CgVectorPath poly() {
        if (points.length < 4) return CgVectorPath.EMPTY;
        CgVectorPath.Builder out = CgVectorPath.builder().moveTo(points[0], points[1]);
        for (int i = 2; i + 1 < points.length; i += 2) out.lineTo(points[i], points[i + 1]);
        if (kind == Kind.POLYGON) out.close();
        return out.build();
    }

    /** {@code cx} as it is now, an animation included, in the {@code svg}'s units. */
    public float cx() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().cx(v[0]);
    }

    /** Sets the {@code cx} attribute, in units. */
    public SvgShape cx(float value) {
        presentation("cx", px(value));
        return this;
    }

    /** {@code cy} as it is now, an animation included, in the {@code svg}'s units. */
    public float cy() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().cy(v[1]);
    }

    /** Sets the {@code cy} attribute, in units. */
    public SvgShape cy(float value) {
        presentation("cy", px(value));
        return this;
    }

    /** {@code r} as it is now, an animation included, in the {@code svg}'s units. */
    public float r() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().r(SvgPaths.diagonal(v[0], v[1]));
    }

    /** Sets the {@code r} attribute, in units. */
    public SvgShape r(float value) {
        presentation("r", px(value));
        return this;
    }

    /** {@code rx} as it is now, an animation included, in the {@code svg}'s units. */
    public float rx() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().rx(v[0]);
    }

    /** Sets the {@code rx} attribute, in units. */
    public SvgShape rx(float value) {
        presentation("rx", px(value));
        return this;
    }

    /** {@code ry} as it is now, an animation included, in the {@code svg}'s units. */
    public float ry() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().ry(v[1]);
    }

    /** Sets the {@code ry} attribute, in units. */
    public SvgShape ry(float value) {
        presentation("ry", px(value));
        return this;
    }

    /** {@code x} as it is now, an animation included, in the {@code svg}'s units. */
    public float x() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().x(v[0]);
    }

    /** Sets the {@code x} attribute, in units. */
    public SvgShape x(float value) {
        presentation("x", px(value));
        return this;
    }

    /** {@code y} as it is now, an animation included, in the {@code svg}'s units. */
    public float y() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().y(v[1]);
    }

    /** Sets the {@code y} attribute, in units. */
    public SvgShape y(float value) {
        presentation("y", px(value));
        return this;
    }

    /** {@code width} as it is now, an animation included, in the {@code svg}'s units. */
    public float width() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().width().or(v[0], 0f);
    }

    /** Sets the {@code width} attribute, in units. */
    public SvgShape width(float value) {
        presentation("width", px(value));
        return this;
    }

    /** {@code height} as it is now, an animation included, in the {@code svg}'s units. */
    public float height() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().height().or(v[1], 0f);
    }

    /** Sets the {@code height} attribute, in units. */
    public SvgShape height(float value) {
        presentation("height", px(value));
        return this;
    }

    /** A line's {@code x1}. */
    public float x1() {
        return x1;
    }

    /** Moves a line's {@code x1} and draws again. */
    public SvgShape x1(float value) {
        x1 = value;
        kept = null;
        keptStrokeFor = null;
        keptFilledOf = null;
        repaint();
        return this;
    }

    /** A line's {@code y1}. */
    public float y1() {
        return y1;
    }

    /** Moves a line's {@code y1} and draws again. */
    public SvgShape y1(float value) {
        y1 = value;
        kept = null;
        keptStrokeFor = null;
        keptFilledOf = null;
        repaint();
        return this;
    }

    /** A line's {@code x2}. */
    public float x2() {
        return x2;
    }

    /** Moves a line's {@code x2} and draws again. */
    public SvgShape x2(float value) {
        x2 = value;
        kept = null;
        keptStrokeFor = null;
        keptFilledOf = null;
        repaint();
        return this;
    }

    /** A line's {@code y2}. */
    public float y2() {
        return y2;
    }

    /** Moves a line's {@code y2} and draws again. */
    public SvgShape y2(float value) {
        y2 = value;
        kept = null;
        keptStrokeFor = null;
        keptFilledOf = null;
        repaint();
        return this;
    }

    /** The shape's outline as commands, an animation of {@code d} included: {@code getPathData}. */
    public List<SvgPathSegment> getPathData() {
        float[] v = SvgGeometry.viewport(this);
        return SvgPathSegment.of(geometry(svgStyle(), v[0], v[1]));
    }

    /** Sets a path's {@code d} from commands: {@code setPathData}. */
    public SvgShape setPathData(List<SvgPathSegment> segments) {
        return d(SvgPathSegment.text(segments));
    }

    /** Sets a path's {@code d} from numbers. @see SvgPathBuilder */
    public SvgShape d(Consumer<SvgPathBuilder> draw) {
        return d(written(draw));
    }

    /** Sets a path's {@code d} attribute. */
    public SvgShape d(String data) {
        presentation("d", "path(\"" + data.replace("\"", "'") + "\")");
        kept = null;
        return this;
    }
}
