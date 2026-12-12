package com.crystalgraphics.svg.paint;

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
 * SvgGradient sky = SvgGradient.linear().setId("sky");          // left to right across the shape
 * sky.append(new SvgStop(0f));                                   // colours are stop-color on each stop
 * sky.append(new SvgStop(1f));
 * defs.append(sky);
 * // .sheet { fill: url(#sky); }
 * }</pre>
 *
 * <ul>
 *   <li>Coordinates are fractions of the shape's bounds ({@code objectBoundingBox}); {@link #userSpace} makes them the
 *       {@code svg}'s own units.</li>
 *   <li>A gradient with no stops of its own takes those of the one {@link #href} names.</li>
 *   <li>{@code gradientTransform} moves the line or the centre and scales a radius; a turn or skew of the ramp's
 *       bands is not drawn.</li>
 *   <li>A radial's {@code fx}, {@code fy} and {@code fr} are a focal circle the first colour starts from.</li>
 *   <li>Its tags are {@code lineargradient} and {@code radialgradient}: a name here is lowercase, so a selector writes
 *       them so.</li>
 *   <li>One stop paints that colour; none paints nothing.</li>
 * </ul>
 */
public final class SvgGradient extends SvgNode {

    /** A coordinate and whether it was written as a percentage. */
    private record Coord(float value, boolean percent) {
    }

    private final boolean radial;
    private final Coord[] at;
    private boolean userSpace;
    private CgSpread spread = CgSpread.PAD;
    private String href = "";

    private SvgGradient(String name, boolean radial) {
        super(name);
        this.radial = radial;
        this.at = radial ? new Coord[] {half(), half(), half(), zero(), null, null} : new Coord[] {zero(), zero(), new Coord(1f, true), zero()};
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
     * span. An unset {@code fx} or {@code fy} is the centre's.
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
        if (i >= 0 && i < at.length) at[i] = new Coord(value, percent);
        repaint();
        return this;
    }

    /** Whether the coordinates are the {@code svg}'s own units rather than fractions of the shape. */
    public SvgGradient userSpace(boolean on) {
        userSpace = on;
        repaint();
        return this;
    }

    /** {@code pad}, {@code reflect} or {@code repeat}. */
    public SvgGradient spread(String method) {
        spread = "reflect".equals(method) ? CgSpread.REFLECT : "repeat".equals(method) ? CgSpread.REPEAT : CgSpread.PAD;
        repaint();
        return this;
    }

    /** The id of a gradient whose stops this one uses where it has none, without the {@code #}. */
    public SvgGradient href(String id) {
        href = id == null ? "" : id.startsWith("#") ? id.substring(1) : id;
        repaint();
        return this;
    }

    /**
     * The paint for a shape whose bounds are {@code (x, y, w, h)} in an {@code svg} {@code vw} by {@code vh}, every
     * stop's alpha times {@code opacity}; null where there is nothing to paint.
     */
    @Nullable
    public CgPaint paint(SvgDocument root, float x, float y, float w, float h, float vw, float vh, float opacity) {
        List<int[]> stops = new ArrayList<>();
        List<Float> offsets = new ArrayList<>();
        collect(root, 0, offsets, stops);
        if (stops.isEmpty() || !(w > 0f) || !(h > 0f)) return null;
        if (stops.size() == 1) {
            return CgPaint.color(scale(stops.get(0)[0], opacity));
        }
        float[] positions = new float[offsets.size()];
        int[] colours = new int[positions.length];
        float last = 0f;
        for (int i = 0; i < positions.length; i++) {
            last = Math.max(last, offsets.get(i));
            positions[i] = last;
            colours[i] = scale(stops.get(i)[0], opacity);
        }
        CgGradient g;
        Matrix4f m = matrix();
        if (radial) {
            float diagonal = (float) (Math.sqrt(vw * vw + vh * vh) / Math.sqrt(2.0));
            float[] c = {raw(0, vw), raw(1, vh)};
            float[] focus = {at[4] == null ? c[0] : raw(4, vw), at[5] == null ? c[1] : raw(5, vh)};
            boolean focal = at[3].value > 0f || focus[0] != c[0] || focus[1] != c[1];
            float inner = at[2].value > 0f ? at[3].value / at[2].value : 0f;
            float radius = userSpace ? (at[2].percent ? at[2].value * diagonal : at[2].value) : at[2].value;
            if (m != null) {
                float det = Math.abs(m.m00() * m.m11() - m.m10() * m.m01());
                move(m, c);
                move(m, focus);
                // A turn or skew of a circle is not drawn: only its scale is kept
                radius *= (float) Math.sqrt(det);
            }
            float cx = userSpace ? (c[0] - x) / w : c[0], cy = userSpace ? (c[1] - y) / h : c[1];
            float rx = userSpace ? radius / w : radius, ry = userSpace ? radius / h : radius;
            float px = userSpace ? (focus[0] - x) / w : focus[0], py = userSpace ? (focus[1] - y) / h : focus[1];
            g = focal ? CgGradient.focal(cx, cy, rx, ry, px, py, inner) : CgGradient.radial(cx, cy, rx, ry);
        } else {
            float[] p = {raw(0, vw), raw(1, vh), raw(2, vw), raw(3, vh)};
            if (m != null) {
                for (int i = 0; i < 4; i += 2) {
                    float px = p[i], py = p[i + 1];
                    p[i] = m.m00() * px + m.m10() * py + m.m30();
                    p[i + 1] = m.m01() * px + m.m11() * py + m.m31();
                }
            }
            g = userSpace ? CgGradient.between((p[0] - x) / w, (p[1] - y) / h, (p[2] - x) / w, (p[3] - y) / h)
                    : CgGradient.between(p[0], p[1], p[2], p[3]);
        }
        return g.stops(positions, colours).spread(spread);
    }

    /** Coordinate {@code i} as a fraction of the shape's span {@code size} that starts at {@code from}. */
    /** Coordinate {@code i} in the gradient's own space: a fraction of the shape, or the {@code svg}'s units. */
    private float raw(int i, float view) {
        Coord c = at[i];
        return userSpace && c.percent ? c.value * view : c.value;
    }

    private static void move(Matrix4f m, float[] point) {
        float x = m.m00() * point[0] + m.m10() * point[1] + m.m30(), y = m.m01() * point[0] + m.m11() * point[1] + m.m31();
        point[0] = x;
        point[1] = y;
    }

    private String transformText = "";

    /** {@code gradientTransform}, as the attribute writes it: {@code rotate(45 0.5 0.5)}. */
    public SvgGradient gradientTransform(String list) {
        transformText = list == null ? "" : list.trim();
        repaint();
        return this;
    }

    /** The transform of the gradient's space, or null for none. */
    @Nullable
    private Matrix4f matrix() {
        return transformText.isEmpty() ? null : SvgTransforms.parse(transformText);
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
