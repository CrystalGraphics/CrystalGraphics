package com.crystalgraphics.svg.paint;

import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.svg.render.SvgPaths;
import com.crystalgraphics.api.vector.CgVectorPath;
import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.parse.SvgTransforms;
import com.crystalgraphics.svg.render.SvgPainter;
import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import org.joml.Matrix4f;

import com.crystalgraphics.api.paint.CgPaint;
import com.crystalgraphics.api.paint.gradient.CgGradient;
import com.crystalgraphics.api.paint.gradient.CgSpread;

/**
 * {@code <linearGradient>} and {@code <radialGradient>}: a colour ramp a shape names as its paint,
 * {@code fill: url(#sky)}, in a stylesheet or an attribute.
 *
 * <pre>{@code
 * SvgGradient sky = SvgGradient.linear().id("sky").stop(0f, 0xFF24405E).stop(1f, 0xFF6EC6FF);   // left to right
 * sky.append(new SvgStop(0.5f).addClass("middle"));              // or a rule gives the colour: stop-color
 * defs.append(sky);
 * // .sheet { fill: url(#sky); }
 * }</pre>
 *
 * <ul>
 *   <li>Coordinates are fractions of the shape's bounds ({@code objectBoundingBox}); {@link #userSpace} makes them the
 *       {@code svg}'s own units.</li>
 *   <li>An attribute it does not write, and its stops where it has none, come from the gradient {@link #href} names, as
 *       on the web. The getters answer what it draws with.</li>
 *   <li>{@link #gradientTransform} moves, turns, scales or skews the ramp.</li>
 *   <li>A radial's {@code fx}, {@code fy} and {@code fr} are a focal circle the first colour starts from.</li>
 *   <li>Its tags are {@code lineargradient} and {@code radialgradient}: a name here is lowercase, so a selector writes
 *       them so.</li>
 *   <li>One stop paints that colour; none paints nothing. A transform with no inverse ({@code scale(0)}) paints nothing
 *       either, so the shape takes the paint's fallback colour.</li>
 * </ul>
 */
public final class SvgGradient extends SvgTypedNode<SvgGradient> {

    /** A coordinate and whether it was written as a percentage. */
    private static final class Coord {
        private float value;
        private boolean percent;

        Coord(float value, boolean percent) {
            this.value = value;
            this.percent = percent;
        }
    }

    /** Bits of {@link #written}: a coordinate's is its index in {@link #at}, the rest follow. */
    private static final int UNITS = 1 << 6, SPREAD = 1 << 7, TRANSFORM = 1 << 8;

    private final boolean radial;
    private final Coord[] at;
    private int written;
    private boolean userSpace;
    private CgSpread spread = CgSpread.PAD;
    private String href = "";

    private SvgGradient(String name, boolean radial) {
        super(name);
        this.radial = radial;
        this.at = new Coord[radial ? 6 : 4];
        for (int i = 0; i < at.length; i++) at[i] = initial(i);
    }

    @Nullable
    private Coord initial(int i) {
        if (!radial) return i == 2 ? new Coord(1f, true) : zero();
        return i < 3 ? half() : i == 3 ? zero() : null;
    }

    private static Coord zero() {
        return new Coord(0f, true);
    }

    private static Coord half() {
        return new Coord(0.5f, true);
    }

    /** A gradient along a line, {@code x1 y1 x2 y2}, left to right by default. */
    public static SvgGradient linear() {
        return new SvgGradient("lineargradient", false);
    }

    /** A gradient outward from a centre, {@code cx cy r}, the middle and half the shape by default. */
    public static SvgGradient radial() {
        return new SvgGradient("radialgradient", true);
    }

    /**
     * Sets one of {@code x1 y1 x2 y2} (linear) or {@code cx cy r fx fy fr} (radial); a fraction, or a percentage of the
     * span. An unset {@code fx} or {@code fy} is the centre's; NaN takes back what was set.
     */
    public SvgGradient set(String name, float value, boolean percent) {
        int i = switch (name) {
            case "x1", "cx" -> 0;
            case "y1", "cy" -> 1;
            case "x2", "r" -> 2;
            case "y2" -> radial ? -1 : 3;
            case "fr" -> radial ? 3 : -1;
            case "fx" -> radial ? 4 : -1;
            case "fy" -> radial ? 5 : -1;
            default -> -1;
        };
        if (i >= 0 && i < at.length) {
            if (Float.isNaN(value)) {
                at[i] = initial(i);
                written &= ~(1 << i);
            } else {
                if (at[i] == null) at[i] = new Coord(value, percent);
                at[i].value = value;
                at[i].percent = percent;
                written |= 1 << i;
            }
        }
        repaint();
        return this;
    }

    /**
     * Adds a stop: {@code argb} ({@code 0xAARRGGBB}) at {@code offset}, 0 to 1 along the gradient.
     *
     * <pre>{@code
     * defs.append(SvgGradient.linear().id("bar").stop(0f, 0xFFFF5A4E).stop(1f, 0xFFFFD257));
     * }</pre>
     */
    public SvgGradient stop(float offset, int argb) {
        return append(new SvgStop(offset).color(argb));
    }

    /**
     * The line a linear gradient runs along, from its first colour at {@code x1 y1} to its last at {@code x2 y2}: parts
     * of the shape, 0 to 1, or the drawing's units after {@link #userSpace}.
     *
     * <pre>{@code
     * SvgGradient.linear().line(0, 0, 0, 1)        // top to bottom
     * }</pre>
     */
    public SvgGradient line(float x1, float y1, float x2, float y2) {
        return set("x1", x1, false).set("y1", y1, false).set("x2", x2, false).set("y2", y2, false);
    }

    /** The circle a radial gradient's last colour is on, round {@code cx cy}, {@code r} across; in what {@link #line} is. */
    public SvgGradient circle(float cx, float cy, float r) {
        return set("cx", cx, false).set("cy", cy, false).set("r", r, false);
    }

    /** Where a radial gradient's first colour is, instead of the middle of its {@link #circle}. */
    public SvgGradient focus(float fx, float fy) {
        return set("fx", fx, false).set("fy", fy, false);
    }

    /** Whether the coordinates are the {@code svg}'s own units rather than fractions of the shape. */
    public SvgGradient userSpace(boolean on) {
        userSpace = on;
        written |= UNITS;
        repaint();
        return this;
    }

    /** {@code pad}, {@code reflect} or {@code repeat}. */
    public SvgGradient spread(String method) {
        spread = "reflect".equals(method) ? CgSpread.REFLECT : "repeat".equals(method) ? CgSpread.REPEAT : CgSpread.PAD;
        written |= SPREAD;
        repaint();
        return this;
    }

    /** The id of a gradient giving this one what it does not write, and its stops where it has none. */
    public SvgGradient href(String id) {
        href = id == null ? "" : id.startsWith("#") ? id.substring(1) : id;
        repaint();
        return this;
    }

    /** The id of the gradient this one takes what it does not write from, or empty. */
    public String href() {
        return href;
    }

    /**
     * Where this gradient's coordinates sit in the shape's units for a shape of {@code bounds}, or null where they are the
     * shape's own: with a {@code gradientTransform}, the shape is drawn through this matrix so a turn or a skew of the
     * bands is exact.
     */
    @Nullable
    public Matrix4f space(CgVectorPath shape) {
        Matrix4f m = matrix();
        if (m == null) return null;
        if (userSpace()) return m;
        float[] box = SvgPaths.bounds(shape);
        return new Matrix4f().translate(box[0], box[1], 0f).scale(box[2] - box[0], box[3] - box[1], 1f).mul(m);
    }

    /** Whether its coordinates are fractions of the shape's box, rather than units or a space of their own. */
    public boolean relative() {
        return !userSpace() && gradientTransform().isEmpty();
    }

    /**
     * The paint for a shape whose bounds, in this gradient's space ({@link #space}), are {@code x, y, w, h}, in a viewport
     * {@code vw} by {@code vh}; {@code tint} multiplies its colours, and {@code linear} mixes them in linear light. Null
     * where it has no stops.
     */
    @Nullable
    public CgPaint paint(SvgDocument root, float x, float y, float w, float h, @Nullable float[] units, float vw, float vh,
                         int tint, float opacity, boolean linear) {
        List<int[]> stops = new ArrayList<>();
        List<Float> offsets = new ArrayList<>();
        collect(root, 0, offsets, stops);
        if (stops.isEmpty()) return null;
        Matrix4f transform = matrix();
        if (transform != null && transform.determinant() == 0f) return null;
        boolean userSpace = userSpace();
        if (!(w > 0f) || !(h > 0f)) {
            // A level or upright line has no box to be a fraction of; the drawing's own units still mean something on
            // it, over the least size a canvas lays a gradient over
            if (!userSpace) return null;
            w = Math.max(w, 1e-3f);
            h = Math.max(h, 1e-3f);
        }
        if (stops.size() == 1) {
            return CgPaint.color(scale(SvgPainter.multiply(stops.get(0)[0], tint), opacity));
        }
        // Between two stops, the colours a browser passes through that CgGradient's own mix does not, as stops of their
        // own: in linear light, and where both colour and opacity change, which SVG mixes unpremultiplied
        int between = linear || fades(stops) ? 8 : 1;
        float[] positions = new float[(offsets.size() - 1) * between + 1];
        int[] colours = new int[positions.length];
        float last = 0f;
        for (int i = 0, n = 0; i < offsets.size(); i++) {
            float at = Math.max(last, offsets.get(i));
            int colour = scale(SvgPainter.multiply(stops.get(i)[0], tint), opacity);
            for (int k = 1; n > 0 && k < between; k++, n++) {
                float share = k / (float) between;
                positions[n] = last + (at - last) * share;
                colours[n] = mix(colours[n - k], colour, share, linear ? 2.2d : 1d);
            }
            positions[n] = at;
            colours[n++] = colour;
            last = at;
        }
        // Fractions of the shape's box are put in its units first, where that box is not the one painted over
        boolean relative = units != null && relative();
        float ux = relative ? units[0] : 0f, uy = relative ? units[1] : 0f;
        float uw = relative ? units[2] - units[0] : 1f, uh = relative ? units[3] - units[1] : 1f;
        // Mapped, the coordinates are in the gradient's space and the bounds with them
        boolean absolute = userSpace || transform != null || relative;
        CgGradient g;
        if (radial) {
            float diagonal = (float) (Math.sqrt(vw * vw + vh * vh) / Math.sqrt(2.0));
            float[] c = {raw(0, vw), raw(1, vh)};
            Coord r = coord(2), fr = coord(3);
            float[] focus = {coord(4) == null ? c[0] : raw(4, vw), coord(5) == null ? c[1] : raw(5, vh)};
            boolean focal = fr.value > 0f || focus[0] != c[0] || focus[1] != c[1];
            float inner = r.value > 0f ? fr.value / r.value : 0f;
            float radius = userSpace && r.percent ? r.value * diagonal : r.value;
            float cx = absolute ? (ux + c[0] * uw - x) / w : c[0], cy = absolute ? (uy + c[1] * uh - y) / h : c[1];
            float rx = absolute ? radius * uw / w : radius, ry = absolute ? radius * uh / h : radius;
            float px = absolute ? (ux + focus[0] * uw - x) / w : focus[0], py = absolute ? (uy + focus[1] * uh - y) / h : focus[1];
            g = focal ? CgGradient.focal(cx, cy, rx, ry, px, py, inner) : CgGradient.radial(cx, cy, rx, ry);
        } else {
            float[] p = {raw(0, vw), raw(1, vh), raw(2, vw), raw(3, vh)};
            float x1 = ux + p[0] * uw, y1 = uy + p[1] * uh, x2 = ux + p[2] * uw, y2 = uy + p[3] * uh;
            float dx = p[2] - p[0], dy = p[3] - p[1];
            if (relative && dx != 0f && dy != 0f && uw > 0f && uh > 0f) {
                // The bands are square to the vector in the box's fractions, and stretch with the box: the end that
                // says so in units
                float nx = dx / uw / (dx * dx + dy * dy), ny = dy / uh / (dx * dx + dy * dy);
                float length = nx * nx + ny * ny;
                x2 = x1 + nx / length;
                y2 = y1 + ny / length;
            }
            g = absolute ? CgGradient.between((x1 - x) / w, (y1 - y) / h, (x2 - x) / w, (y2 - y) / h)
                    : CgGradient.between(p[0], p[1], p[2], p[3]);
        }
        return g.stops(positions, colours).spread(writing(SPREAD).spread);
    }

    private static boolean fades(List<int[]> stops) {
        for (int i = 1; i < stops.size(); i++) {
            int a = stops.get(i - 1)[0], b = stops.get(i)[0];
            if (a >>> 24 != b >>> 24 && (a & 0xFFFFFF) != (b & 0xFFFFFF)) return true;
        }
        return false;
    }

    /** Colour and alpha each mixed on its own, the colour raised to {@code gamma} first. */
    private static int mix(int a, int b, float t, double gamma) {
        int out = Math.round((a >>> 24) + ((b >>> 24) - (a >>> 24)) * t) << 24;
        for (int shift = 0; shift <= 16; shift += 8) {
            double x = Math.pow(((a >> shift) & 255) / 255d, gamma), y = Math.pow(((b >> shift) & 255) / 255d, gamma);
            out |= (int) Math.round(Math.pow(x + (y - x) * t, 1d / gamma) * 255d) << shift;
        }
        return out;
    }

    /**
     * A coordinate by name as {@code {number, fraction}}, one of them 0: {@code 50%} is {@code {0, 0.5}}. Empty for an
     * unset {@code fx} or {@code fy}, or a name this kind of gradient has not got.
     */
    public float[] coordinate(String name) {
        int i = switch (name) {
            case "x1", "cx" -> 0;
            case "y1", "cy" -> 1;
            case "x2", "r" -> 2;
            case "y2" -> radial ? -1 : 3;
            case "fr" -> radial ? 3 : -1;
            case "fx" -> radial ? 4 : -1;
            case "fy" -> radial ? 5 : -1;
            default -> -1;
        };
        if (i < 0 || i >= at.length) return new float[0];
        Coord c = coord(i);
        if (c == null) return new float[0];
        return c.percent ? new float[] {0f, c.value} : new float[] {c.value, 0f};
    }

    /** Whether coordinates are the {@code svg}'s units: {@code gradientUnits="userSpaceOnUse"}. */
    public boolean userSpace() {
        return writing(UNITS).userSpace;
    }

    /** {@code pad}, {@code reflect} or {@code repeat}. */
    public String spreadMethod() {
        CgSpread used = writing(SPREAD).spread;
        return used == CgSpread.REFLECT ? "reflect" : used == CgSpread.REPEAT ? "repeat" : "pad";
    }

    /** The {@code gradientTransform} it draws with, as written, or empty. */
    public String gradientTransform() {
        return writing(TRANSFORM).transformText;
    }

    /** Whether this is a {@code radialGradient}. */
    public boolean isRadial() {
        return radial;
    }

    private float raw(int i, float view) {
        Coord c = coord(i);
        return userSpace() && c.percent ? c.value * view : c.value;
    }

    @Nullable
    private Coord coord(int i) {
        return writing(1 << i).at[i];
    }

    /**
     * The first along the {@code href}s that writes the attribute {@code bit}, or this one. A coordinate comes only from
     * the same kind of gradient.
     */
    private SvgGradient writing(int bit) {
        SvgGradient from = this;
        for (int depth = 0; depth < 8; depth++) {
            if ((from.written & bit) != 0 && (bit >= UNITS || from.radial == radial)) return from;
            if (from.href.isEmpty() || from.document() == null || !(from.document().find(from.href) instanceof SvgGradient next)
                    || next == from) break;
            from = next;
        }
        return this;
    }

    private String transformText = "";

    /** {@code gradientTransform}, as the attribute writes it: {@code rotate(45 0.5 0.5)}. */
    public SvgGradient gradientTransform(String list) {
        transformText = list == null ? "" : list.trim();
        // An empty attribute does not stop one being taken from href
        written = transformText.isEmpty() ? written & ~TRANSFORM : written | TRANSFORM;
        repaint();
        return this;
    }

    /** The transform of the gradient's space, or null for none. */
    @Nullable
    private Matrix4f matrix() {
        String text = gradientTransform();
        return text.isEmpty() ? null : SvgTransforms.parse(text);
    }

    /** Whether it has a stop, its own or one its {@code href} brings: with none it paints nothing, not its fallback. */
    public boolean hasStops(SvgDocument root) {
        List<int[]> stops = new ArrayList<>();
        collect(root, 0, new ArrayList<>(), stops);
        return !stops.isEmpty();
    }

    private void collect(SvgDocument root, int depth, List<Float> offsets, List<int[]> stops) {
        if (depth > 8) return;
        for (SvgNode child : children()) {
            if (child instanceof SvgStop stop) {
                var style = stop.svgStyle();
                int argb = SvgPainter.scaleAlpha(style.stopColor(), style.stopOpacity());
                offsets.add(stop.offset());
                stops.add(new int[] {argb});
            }
        }
        if (stops.isEmpty() && !href.isEmpty() && (document() == null ? root : document()).find(href) instanceof SvgGradient other && other != this) {
            other.collect(root, depth + 1, offsets, stops);
        }
    }

    private static int scale(int argb, float opacity) {
        return SvgPainter.scaleAlpha(argb, opacity);
    }

    @Override
    public boolean drawn() {
        return false;
    }
}
