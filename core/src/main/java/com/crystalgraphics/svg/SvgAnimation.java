package com.crystalgraphics.svg;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.annotation.Nullable;


/**
 * SMIL's {@code <animate>}, {@code <set>} and {@code <animateTransform>}: a property of the element it sits in (or
 * {@link #target names}) moving between values over time, on the clock of its {@link SvgDocument}.
 *
 * <pre>{@code
 * SvgAnimation pulse = SvgAnimation.animate("r").values("5", "12", "5").dur(2f).repeatIndefinitely();
 * circle.append(pulse);
 *
 * circle.append(SvgAnimation.animateTransform("rotate").values("0 50 50", "360 50 50").dur(4f).repeatIndefinitely());
 * circle.append(SvgAnimation.set("fill-color", "gold").begin(1f));
 * }</pre>
 *
 * <ul>
 *   <li>{@code attributeName} is any property the engine has, by its CSS name: {@code r}, {@code cx}, {@code opacity},
 *       {@code fill-color}, {@code stroke-dashoffset}, {@code d}. It animates as the property does in CSS, so a value that
 *       does not interpolate (a keyword) switches halfway, and {@code d} between paths of one shape morphs.</li>
 *   <li>The value is written where a CSS animation writes it, above every rule: when the animation ends and {@code fill}
 *       is not {@link #freeze}, the property goes back to what the cascade says.</li>
 *   <li>Times are offsets in seconds from when the {@code svg} began. Other timing (syncbase, events, {@code end},
 *       {@code min}/{@code max}), {@code keySplines}, {@code additive} and {@code accumulate} are not read.</li>
 *   <li>{@code calcMode} is {@code linear} or {@code discrete}; {@code paced} and {@code spline} are linear.</li>
 * </ul>
 *
 * <p>Tags: {@code animate}, {@code set} and {@code animatetransform}.</p>
 */
public final class SvgAnimation extends SvgNode {

    /** What drives it. */
    public enum Kind { ANIMATE, SET, TRANSFORM, MOTION }


    private final Kind kind;
    private String attribute = "";
    private String transformType = "translate";
    private List<String> values = new ArrayList<>();
    private float[] keyTimes = new float[0];
    private float begin;
    private float dur = Float.NaN;           // NaN: indefinite
    private float repeatCount = 1f;          // Infinity: indefinite
    private boolean freeze, discrete, rotateAuto;
    @Nullable
    private String motionData, motionId;
    @Nullable
    private String targetId;

    @Nullable
    private SvgAnimatedProperty property;
    private List<Object> parsed = new ArrayList<>();
    private boolean parsedAll, started, warned;
    @Nullable
    private SvgNode writing;

    private SvgAnimation(String name, Kind kind) {
        super(name);
        this.kind = kind;
    }

    /** {@code <animate attributeName="...">}. */
    public static SvgAnimation animate(String attributeName) {
        SvgAnimation a = new SvgAnimation("animate", Kind.ANIMATE);
        a.attribute = attributeName;
        return a;
    }

    /** {@code <set attributeName="..." to="...">}: the value from {@link #begin} on. */
    public static SvgAnimation set(String attributeName, String to) {
        SvgAnimation a = new SvgAnimation("set", Kind.SET);
        a.attribute = attributeName;
        a.values.add(to);
        a.freeze = true;
        return a;
    }

    /**
     * {@code <animateMotion path="...">}: the element carried along a path once through each {@link #dur}, turned along it
     * with {@link #rotateAuto}. It writes {@code transform}, so it replaces the element's own transform while it runs.
     *
     * <pre>{@code
     * dot.append(SvgAnimation.animateMotion("M10 50 C 30 10, 70 90, 90 50").dur(3f).repeatIndefinitely().rotateAuto(true));
     * }</pre>
     */
    public static SvgAnimation animateMotion(String pathData) {
        SvgAnimation a = new SvgAnimation("animatemotion", Kind.MOTION);
        a.attribute = "transform";
        a.motionData = pathData;
        return a;
    }

    /** {@code rotate="auto"}: turned to face along the path. */
    public SvgAnimation rotateAuto(boolean on) {
        rotateAuto = on;
        return this;
    }

    /** {@code <mpath href>}: the path of this element, by id, in place of {@code path}. */
    public SvgAnimation motionPath(String id) {
        motionId = id == null ? null : id.startsWith("#") ? id.substring(1) : id;
        return this;
    }

    /** {@code <animateTransform type="rotate|translate|scale|skewX|skewY">}: values as the attribute writes them ({@code "30 50 50"}). */
    public static SvgAnimation animateTransform(String type) {
        SvgAnimation a = new SvgAnimation("animatetransform", Kind.TRANSFORM);
        a.attribute = "transform";
        a.transformType = type;
        return a;
    }

    public SvgAnimation values(String... values) {
        this.values = new ArrayList<>(List.of(values));
        invalidate();
        return this;
    }

    /** {@code from} and {@code to}. */
    public SvgAnimation fromTo(String from, String to) {
        return values(from, to);
    }

    /** {@code keyTimes}: 0 to 1 for each value, ascending. */
    public SvgAnimation keyTimes(float... keyTimes) {
        this.keyTimes = keyTimes.clone();
        return this;
    }

    /** Seconds after the {@code svg} began. */
    public SvgAnimation begin(float seconds) {
        begin = seconds;
        return this;
    }

    /** The length of one run in seconds. */
    public SvgAnimation dur(float seconds) {
        dur = seconds;
        return this;
    }

    public SvgAnimation repeatCount(float count) {
        repeatCount = count;
        return this;
    }

    public SvgAnimation repeatIndefinitely() {
        repeatCount = Float.POSITIVE_INFINITY;
        return this;
    }

    /** {@code fill="freeze"}: keep the last value after the end. */
    public SvgAnimation freeze(boolean on) {
        freeze = on;
        return this;
    }

    public SvgAnimation discrete(boolean on) {
        discrete = on;
        return this;
    }

    /** The id of the element it animates, in place of the one it sits in. */
    public SvgAnimation target(String id) {
        targetId = id == null || id.isEmpty() ? null : id.startsWith("#") ? id.substring(1) : id;
        return this;
    }

    @Override
    protected void attached() {
        SvgDocument root = document();
        if (root != null) root.listener().animationAdded();
    }

    private void invalidate() {
        parsedAll = false;
        parsed.clear();
        property = null;
    }

    /** The value the animation gives at {@code time}, or none to let the cascade show; called by the {@code svg}'s clock. */
    public void apply(float time) {
        SvgNode target = resolveTarget();
        if (target == null) return;
        if (kind == Kind.MOTION) {
            applyMotion(target, time);
            return;
        }
        if (!parsedAll && !parse(target)) return;
        SvgAnimatedProperty p = property;
        if (p == null) return;
        float local = time - begin;
        float active = kind == Kind.SET || Float.isNaN(dur) || dur <= 0f ? Float.POSITIVE_INFINITY : dur * repeatCount;
        boolean before = local < 0f;
        boolean after = !before && local >= active;
        if (before || after && !freeze) {
            if (started) end(target, p);
            return;
        }
        Object value;
        if (after) {
            value = parsed.get(parsed.size() - 1);
        } else if (kind == Kind.SET || Float.isNaN(dur) || dur <= 0f) {
            value = parsed.get(parsed.size() - 1);
        } else {
            float t = (local % dur) / dur;
            value = at(p, t);
        }
        if (value == null) return;
        if (!started) {
            p.start(target, value);
            started = true;
        } else {
            p.tick(target, value);
        }
        writing = target;
        target.repaint();
    }


    @Nullable
    private SvgAnimatedProperty transformProperty() {
        SvgDocument in = document();
        return in == null ? null : in.source().animated("transform");
    }

    private void applyMotion(SvgNode target, float time) {
        SvgAnimatedProperty tp = transformProperty();
        if (tp == null) return;
        float local = time - begin;
        float active = Float.isNaN(dur) || dur <= 0f ? Float.POSITIVE_INFINITY : dur * repeatCount;
        boolean after = local >= active;
        if (local < 0f || after && !freeze) {
            if (started) end(target, tp);
            return;
        }
        List<float[][]> contours = motionContours();
        if (contours == null || contours.isEmpty()) return;
        float t = after ? 1f : Float.isNaN(dur) || dur <= 0f ? 0f : (local % dur) / dur;
        float[] at = along(contours, t);
        String css = "translate(" + at[0] + "px, " + at[1] + "px)" + (rotateAuto ? " rotate(" + Math.toDegrees(at[2]) + "deg)" : "");
        Object computed = tp.parse(css);
        if (computed == null) return;
        if (!started) {
            tp.start(target, computed);
            started = true;
        } else {
            tp.tick(target, computed);
        }
        property = tp;
        writing = target;
        target.repaint();
    }

    @Nullable
    private List<float[][]> motionContours() {
        com.crystalgraphics.api.vector.CgVectorPath path = null;
        if (motionId != null) {
            SvgDocument root = document();
            if (root != null && root.find(motionId) instanceof SvgShape shape) {
                path = shape.geometry(shape.svgStyle(), 100f, 100f);
            }
        } else if (motionData != null) {
            path = com.crystalgraphics.api.vector.svg.CgSvgPathData.parse(motionData);
        }
        return path == null || path.isEmpty() ? null : SvgHit.flatten(path);
    }

    /** The point {@code t} of the way along the polylines' total length, and the direction there in radians. */
    public static float[] pointAlong(List<float[][]> contours, float t) {
        return along(contours, t);
    }

    private static float[] along(List<float[][]> contours, float t) {
        float total = 0f;
        for (float[][] c : contours) for (int i = 0; i + 1 < c.length; i++) total += (float) Math.hypot(c[i + 1][0] - c[i][0], c[i + 1][1] - c[i][1]);
        float want = Math.max(0f, Math.min(1f, t)) * total, walked = 0f;
        float[] last = {0f, 0f, 0f};
        for (float[][] c : contours) {
            for (int i = 0; i + 1 < c.length; i++) {
                float dx = c[i + 1][0] - c[i][0], dy = c[i + 1][1] - c[i][1], len = (float) Math.hypot(dx, dy);
                last = new float[] {c[i + 1][0], c[i + 1][1], (float) Math.atan2(dy, dx)};
                if (len > 0f && walked + len >= want) {
                    float f = (want - walked) / len;
                    return new float[] {c[i][0] + dx * f, c[i][1] + dy * f, last[2]};
                }
                walked += len;
            }
        }
        return last;
    }

    private void end(SvgNode target, SvgAnimatedProperty p) {
        p.end(target);
        started = false;
        target.repaint();
    }

    /** Gives the property back to the cascade: what leaving the tree does. */
    @Override
    protected void detached() {
        if (started && writing != null && property != null) end(writing, property);
    }

    @Nullable
    private SvgNode resolveTarget() {
        if (targetId != null) {
            SvgDocument root = document();
            return root == null ? null : root.find(targetId);
        }
        return parent() instanceof SvgNode up ? up : null;
    }

    private boolean parse(SvgNode target) {
        String name = attribute.toLowerCase(Locale.ROOT);
        SvgDocument in = document();
        SvgAnimatedProperty found = in == null ? null : in.source().animated(name);
        if (found == null) {
            if (!warned && in != null) {
                warned = true;
                in.source().skipped(in, "attributeName '" + attribute + "' is not a property here");
            }
            return false;
        }
        List<Object> out = new ArrayList<>();
        for (String text : values) {
            String css = kind == Kind.TRANSFORM ? SvgReader.transform(transformType + "(" + text + ")") : text.trim();
            if (found.name().equals("d") && !css.startsWith("path(")) css = "path(\"" + css + "\")";
            // A bare number is pixels, as in an SVG attribute
            if (found.takesBarePixels() && css.matches("[+-]?(\\d+\\.?\\d*|\\.\\d+)")) {
                css += "px";
            }
            Object computed = found.parse(css);
            if (computed == null) {
                warnOnce("value '" + text + "' for " + attribute + " does not read");
                return false;
            }
            out.add(computed);
        }
        if (out.isEmpty()) return false;
        property = found;
        parsed = out;
        parsedAll = true;
        return true;
    }

    /** The value {@code t} of the way through one run: the segment the key times pick, interpolated. */
    @Nullable
    private Object at(SvgAnimatedProperty p, float t) {
        int n = parsed.size();
        if (n == 1) return parsed.get(0);
        float[] times = keyTimes.length == n ? keyTimes : null;
        int segment = n - 2;
        float local = 1f;
        for (int i = 0; i < n - 1; i++) {
            float a = times != null ? times[i] : (float) i / (n - 1), b = times != null ? times[i + 1] : (float) (i + 1) / (n - 1);
            if (t < b || i == n - 2) {
                segment = i;
                local = b > a ? Math.max(0f, Math.min(1f, (t - a) / (b - a))) : 1f;
                break;
            }
        }
        if (discrete || kind == Kind.SET) return parsed.get(segment);
        return p.interpolate(parsed.get(segment), parsed.get(segment + 1), local);
    }

    private void warnOnce(String what) {
        if (!warned) {
            warned = true;
            SvgLog.warn("svg animation: {}", what);
        }
    }

    public Kind kind() {
        return kind;
    }
}
