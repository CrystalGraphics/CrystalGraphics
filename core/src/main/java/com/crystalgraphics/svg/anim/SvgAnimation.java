package com.crystalgraphics.svg.anim;

import java.util.Objects;
import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.svg.render.SvgPaths;
import java.util.Arrays;
import com.crystalgraphics.svg.parse.SvgPathData;
import com.crystalgraphics.api.vector.CgVectorPath;
import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.SvgLog;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.element.SvgShape;
import com.crystalgraphics.svg.parse.SvgReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.IntToDoubleFunction;

import javax.annotation.Nullable;

import com.crystalgraphics.easing.CgCubicBezier;
import com.crystalgraphics.easing.CgEasings;

/**
 * SMIL's {@code <animate>}, {@code <set>}, {@code <animateTransform>} and {@code <animateMotion>}: a property of the
 * element it sits in (or {@link #target names}) moving between values over time, on the clock of its {@link SvgDocument}.
 *
 * <pre>{@code
 * SvgAnimation pulse = SvgAnimation.animate("r").values("5", "12", "5").dur("2s").repeatCount("indefinite");
 * circle.append(pulse);
 *
 * circle.append(SvgAnimation.animateTransform("rotate").fromTo("0 50 50", "360 50 50").dur("4s").repeatCount("indefinite"));
 * circle.append(SvgAnimation.set("fill-color", "gold").begin("1s"));
 * // another animation begins when this one ends, and one waits for a click on #button
 * circle.append(SvgAnimation.animate("opacity").fromTo("1", "0").dur("1s").begin("pulse.end + 0.5s").fill("freeze"));
 * circle.append(SvgAnimation.animate("cx").fromTo("10", "90").dur("1s").begin("button.click").restart("whenNotActive"));
 * }</pre>
 *
 * <ul>
 *   <li>{@code attributeName} is any property the engine has, by its CSS name: {@code r}, {@code cx}, {@code opacity},
 *       {@code fill-color}, {@code stroke-dashoffset}, {@code d}. It animates as the property does in CSS, so a value that
 *       does not interpolate (a keyword) switches halfway, and {@code d} between paths of one shape morphs.</li>
 *   <li>It is also any attribute a browser animates that is not style, by its SVG name, on the element that has it: a
 *       {@code stop}'s {@code offset}; a gradient's {@code x1 y1 x2 y2 cx cy r fx fy fr gradientUnits spreadMethod
 *       gradientTransform}; a pattern's, mask's and filter's region and units; every filter primitive's, light's and
 *       transfer function's own ({@code stdDeviation}, {@code values}, {@code baseFrequency}...); a marker's; a
 *       {@code text}'s {@code x y dx dy rotate textLength} and a {@code textPath}'s {@code startOffset}; {@code viewBox},
 *       {@code preserveAspectRatio}, {@code href}, {@code points}, {@code class} and a line's ends.</li>
 *   <li>Timing is SMIL's: {@code begin} and {@code end} lists of offsets, {@code id.begin}, {@code id.end},
 *       {@code id.repeat(n)} and events, {@code dur}, {@code min}, {@code max}, {@code repeatCount}, {@code repeatDur},
 *       {@code restart} and {@code fill} (see {@link SmilTiming}).</li>
 *   <li>The value is written where a CSS animation writes it, above every rule: when the animation ends and {@code fill}
 *       is not {@code freeze}, the property goes back to what the cascade says.</li>
 *   <li>{@code values}, or {@code from}, {@code to} and {@code by}; {@code keyTimes}, {@code keySplines},
 *       {@code keyPoints} and {@code calcMode} ({@code linear}, {@code discrete}, {@code paced}, {@code spline});
 *       {@code additive="sum"} and {@code accumulate="sum"} on properties whose values add (numbers, lengths,
 *       transforms). Two animations of one property stack, the one that began last on top.</li>
 * </ul>
 *
 * <p>A time counts from when the animation appears. One in the file starts with the drawing, and one added later starts
 * as it is added, so {@code shape.append(SvgAnimation.animate("opacity").fromTo("1", "0").dur("1s"))} fades it out now.</p>
 *
 * <p>Easy to get wrong: a {@code by} animation is additive on its own, a {@code to} animation starts from whatever is
 * beneath it, and {@code set} only ever gives its {@code to} value. An animation that is not valid (a wrong number of
 * {@code keyTimes}, {@code keySplines} not matching them) does nothing, as in a browser.</p>
 *
 * <p>The value rules follow Blink's {@code SVGAnimationElement} and {@code SVGAnimateElement} (Copyright Apple Inc.,
 * BSD-2-Clause).</p>
 *
 * <p>Tags: {@code animate}, {@code set}, {@code animatetransform} and {@code animatemotion}.</p>
 */
public final class SvgAnimation extends SvgTypedNode<SvgAnimation> {

    /** What drives it. */
    public enum Kind { ANIMATE, SET, TRANSFORM, MOTION }

    private enum Mode { NONE, VALUES, FROM_TO, TO, FROM_BY, BY, PATH }

    private enum Calc { LINEAR, DISCRETE, PACED, SPLINE }

    /** A value written {@code inherit}: the parent's, without what animates it, read when it is wanted. */
    private static final Object INHERIT = new Object();

    private final Kind kind;
    private final SmilTiming timing;
    private String attribute = "";
    private String transformType = "translate";
    private List<String> values = new ArrayList<>();
    @Nullable
    private String from, to, by;
    private float[] keyTimes = new float[0];
    private float[] keyPoints = new float[0];
    private List<CgCubicBezier> keySplines = new ArrayList<>();
    @Nullable
    private Calc calc;
    private boolean additive, accumulate;
    private boolean rotateAuto;
    /** Degrees added to the path's direction where {@code rotateAuto}, else the fixed angle. */
    private float rotateBy;
    @Nullable
    private String motionData, motionId, targetId;

    @Nullable
    private SvgAnimatedProperty property;
    private Mode mode = Mode.NONE;
    private Boolean valid;
    private List<Object> parsed = new ArrayList<>();
    private float[] pacedTimes = new float[0];
    private boolean warned;
    @Nullable
    private List<float[][]> contours;
    /** {@code animateMotion}'s {@code values}, {@code from}/{@code to}/{@code by}: points {@code x,y}, in place of a path. */
    @Nullable
    private List<float[]> motionPoints;
    private Consumer<SmilTiming.Event> listener = e -> { };

    private SvgAnimation(String name, Kind kind) {
        super(name);
        this.kind = kind;
        this.timing = new SmilTiming(new DocumentHost());
    }

    /** Reaches the container of the document this is in, when it is in one. */
    private final class DocumentHost implements SmilTiming.Host {
        @Nullable
        private SmilContainer container() {
            SvgDocument d = document();
            return d == null ? null : d.smil();
        }

        @Override
        @Nullable
        public SmilTiming timed(String id) {
            SmilContainer c = container();
            return c == null ? null : c.timed(id);
        }

        @Override
        public long latestUpdateTime() {
            SmilContainer c = container();
            return c == null ? 0L : c.latestUpdateTime();
        }

        @Override
        public void changed(SmilTiming t) {
            SmilContainer c = container();
            if (c != null) c.changed(t);
        }

        @Override
        public void dispatch(SmilTiming t, SmilTiming.Event event) {
            fire(event);
        }
    }

    /** {@code <animate attributeName="...">}. */
    public static SvgAnimation animate(String attributeName) {
        SvgAnimation a = new SvgAnimation("animate", Kind.ANIMATE);
        a.attribute = attributeName;
        return a;
    }

    /** {@code <set attributeName="..." to="...">}: the value from {@code begin} on, until {@code end} or {@code dur}. */
    public static SvgAnimation set(String attributeName, String to) {
        SvgAnimation a = new SvgAnimation("set", Kind.SET);
        a.attribute = attributeName;
        a.to = to;
        return a;
    }

    /**
     * {@code <animateMotion path="...">}: the element carried along a path once through each {@code dur}, turned along it
     * with {@link #rotateAuto}. It adds a translation to the element's own transform while it runs.
     *
     * <pre>{@code
     * dot.append(SvgAnimation.animateMotion("M10 50 C 30 10, 70 90, 90 50").dur("3s").repeatCount("indefinite").rotateAuto(true));
     * }</pre>
     */
    public static SvgAnimation animateMotion(String pathData) {
        SvgAnimation a = new SvgAnimation("animatemotion", Kind.MOTION);
        a.attribute = "transform";
        a.motionData = pathData;
        return a;
    }

    /** {@code <animateTransform type="rotate|translate|scale|skewX|skewY">}: values as the attribute writes them ({@code "30 50 50"}). */
    public static SvgAnimation animateTransform(String type) {
        SvgAnimation a = new SvgAnimation("animatetransform", Kind.TRANSFORM);
        a.attribute = "transform";
        a.transformType = type;
        return a;
    }

    // ── what moves ──

    /**
     * {@code rotate}: {@code auto} faces along the path, {@code auto-reverse} faces back, and a number is a fixed angle in
     * degrees.
     */
    public SvgAnimation rotate(@Nullable String value) {
        String v = value == null ? "" : value.trim();
        rotateAuto(v.equals("auto") || v.equals("auto-reverse"));
        if (v.equals("auto-reverse")) rotateBy = 180f;
        else if (!rotateAuto && !v.isEmpty()) {
            float[] n = numbers(v);
            if (n != null && n.length == 1) rotateBy = n[0];
        }
        return this;
    }

    /** The turn of a motion going in {@code direction} radians, as a transform function; empty for none. */
    private String facing(double direction) {
        double degrees = (rotateAuto ? Math.toDegrees(direction) : 0d) + rotateBy;
        return degrees == 0d && !rotateAuto ? "" : " rotate(" + degrees + "deg)";
    }

    /** {@code rotate="auto"}: turned to face along the path. */
    public SvgAnimation rotateAuto(boolean on) {
        rotateBy = 0f;
        rotateAuto = on;
        return this;
    }

    /** {@code <mpath href>}: the path of this element, by id, in place of {@code path}. */
    public SvgAnimation motionPath(String id) {
        motionId = id == null ? null : id.startsWith("#") ? id.substring(1) : id;
        contours = null;
        return this;
    }

    /** {@code values}: the values it passes through, in order. */
    public SvgAnimation values(String... values) {
        this.values = new ArrayList<>(List.of(values));
        invalidate();
        return this;
    }

    /** {@code from} and {@code to}. */
    public SvgAnimation fromTo(String from, String to) {
        this.from = from == null || from.isEmpty() ? null : from;
        this.to = to;
        invalidate();
        return this;
    }

    /** {@code by}: the change from the underlying value (or from {@code from}). */
    public SvgAnimation by(String by) {
        this.by = by;
        invalidate();
        return this;
    }

    /** {@code keyTimes}: 0 to 1 for each value, ascending. */
    public SvgAnimation keyTimes(float... keyTimes) {
        this.keyTimes = keyTimes.clone();
        invalidate();
        return this;
    }

    /** {@code keyTimes="0; .5; 1"}. Not valid ones leave the animation with none, which makes it invalid. */
    public SvgAnimation keyTimes(String list) {
        float[] parsed = floats(list, true);
        keyTimes = parsed == null ? new float[] {Float.NaN} : parsed;
        invalidate();
        return this;
    }

    /**
     * {@code keyPoints}: for {@code animateMotion}, how far along the path to be at each key time, from 0 to 1.
     *
     * <pre>{@code
     * // <animateMotion id="drive" keyTimes="0;1" calcMode="linear" begin="indefinite" fill="freeze" dur="1s"><mpath href="#road"/></animateMotion>
     * trip.animation("drive").keyPoints(0.25f, 0.5f);          // the second quarter of the road
     * trip.play("drive");
     * }</pre>
     */
    public SvgAnimation keyPoints(float... keyPoints) {
        this.keyPoints = keyPoints.clone();
        invalidate();
        return this;
    }

    /** {@code keyPoints}: for {@code animateMotion}, how far along the path at each key time. */
    public SvgAnimation keyPoints(String list) {
        float[] parsed = floats(list, false);
        keyPoints = parsed == null ? new float[] {Float.NaN} : parsed;
        invalidate();
        return this;
    }

    /** {@code keySplines="x1 y1 x2 y2; ..."}: one bezier for each pair of key times, with {@code calcMode="spline"}. */
    public SvgAnimation keySplines(String list) {
        keySplines = new ArrayList<>();
        if (list != null && !list.isBlank()) {
            for (String each : list.split(";")) {
                if (each.isBlank()) continue;
                float[] n = numbers(each);
                if (n == null || n.length != 4 || out(n[0]) || out(n[1]) || out(n[2]) || out(n[3])) {
                    keySplines = new ArrayList<>();
                    keySplines.add(null);
                    break;
                }
                keySplines.add(CgEasings.cubicBezier(n[0], n[1], n[2], n[3]));
            }
        }
        invalidate();
        return this;
    }

    /** {@code calcMode}: {@code linear}, {@code discrete}, {@code paced} or {@code spline}; null for the element's own default. */
    public SvgAnimation calcMode(@Nullable String mode) {
        calc = mode == null ? null : switch (mode.trim()) {
            case "discrete" -> Calc.DISCRETE;
            case "paced" -> Calc.PACED;
            case "spline" -> Calc.SPLINE;
            case "linear" -> Calc.LINEAR;
            default -> null;
        };
        invalidate();
        return this;
    }

    /** {@code calcMode="discrete"} as a flag. */
    public SvgAnimation discrete(boolean on) {
        calc = on ? Calc.DISCRETE : null;
        invalidate();
        return this;
    }

    /** {@code additive="sum"}: added to what is beneath, instead of replacing it. */
    public SvgAnimation additive(@Nullable String value) {
        additive = "sum".equals(value == null ? null : value.trim());
        return this;
    }

    /** {@code accumulate="sum"}: each repeat adds the end value of the one before. */
    public SvgAnimation accumulate(@Nullable String value) {
        accumulate = "sum".equals(value == null ? null : value.trim());
        return this;
    }

    /**
     * {@code attributeName}: what it moves. Only {@link #animateTransform} needs it, to move a gradient's or a
     * pattern's transform instead of the element's own.
     *
     * <pre>{@code
     * gradient.append(SvgAnimation.animateTransform("rotate").attributeName("gradientTransform")
     *         .fromTo("0 0.5 0.5", "360 0.5 0.5").dur("4s").repeatIndefinitely());
     * }</pre>
     *
     * Set it before the animation is appended.
     */
    public SvgAnimation attributeName(String name) {
        attribute = name == null ? "" : name.trim();
        property = null;
        invalidate();
        return this;
    }

    /** The id of the element it animates, in place of the one it sits in. */
    public SvgAnimation target(String id) {
        targetId = id == null || id.isEmpty() ? null : id.startsWith("#") ? id.substring(1) : id;
        SvgDocument in = document();
        if (in != null) in.smil().relink();
        return this;
    }

    // ── when ──

    /** {@code begin="..."}: offsets, {@code id.begin}, {@code id.end}, {@code id.repeat(n)} and events, separated by {@code ;}. */
    public SvgAnimation begin(String list) {
        timing.begin(list);
        return this;
    }

    /** Seconds after it appeared: with its {@code svg}, or when it was added to one. */
    public SvgAnimation begin(float seconds) {
        return begin(seconds + "s");
    }

    /** {@code end="..."}: the same forms; the end of the interval is the first of them after its begin. */
    public SvgAnimation end(String list) {
        timing.end(list);
        return this;
    }

    /** {@code dur="2s"}, or {@code indefinite} for none. */
    public SvgAnimation dur(String clock) {
        timing.dur(clock);
        return this;
    }

    /** The length of one run in seconds; NaN for none. */
    public SvgAnimation dur(float seconds) {
        if (Float.isNaN(seconds)) timing.dur((String) null);
        else timing.dur(SmilTime.fromSeconds(seconds));
        return this;
    }

    /** {@code repeatCount}: how many runs. */
    public SvgAnimation repeatCount(String value) {
        timing.repeatCount(value);
        return this;
    }

    /** {@code repeatCount}: how many runs. */
    public SvgAnimation repeatCount(float count) {
        timing.repeatCount(count);
        return this;
    }

    /** {@code repeatCount="indefinite"}. */
    public SvgAnimation repeatIndefinitely() {
        timing.repeatCount(Double.POSITIVE_INFINITY);
        return this;
    }

    /** {@code repeatDur}: how long its repeats may take together. */
    public SvgAnimation repeatDur(String clock) {
        timing.repeatDur(clock);
        return this;
    }

    /** {@code min}: the shortest its active time may be. */
    public SvgAnimation min(String clock) {
        timing.min(clock);
        return this;
    }

    /** {@code max}: the longest its active time may be. */
    public SvgAnimation max(String clock) {
        timing.max(clock);
        return this;
    }

    /** {@code restart}: {@code always}, {@code whenNotActive} or {@code never}. */
    public SvgAnimation restart(String value) {
        timing.restart(value);
        return this;
    }

    /** {@code fill}: {@code freeze} keeps the last value after the end, {@code remove} gives the property back. */
    public SvgAnimation fill(String value) {
        timing.fill("freeze".equals(value == null ? null : value.trim()) ? SmilTiming.Fill.FREEZE : SmilTiming.Fill.REMOVE);
        return this;
    }

    /** {@code fill="freeze"} as a flag. */
    public SvgAnimation freeze(boolean on) {
        timing.fill(on ? SmilTiming.Fill.FREEZE : SmilTiming.Fill.REMOVE);
        return this;
    }

    /** Hears {@code beginEvent}, {@code repeatEvent} and {@code endEvent}, in place of whatever heard them before. */
    public SvgAnimation onEvent(Consumer<SmilTiming.Event> listener) {
        this.listener = listener == null ? e -> { } : listener;
        return this;
    }

    /**
     * Runs {@code action} each time it ends: {@code endEvent}. As many as are given run, in order.
     *
     * <pre>{@code
     * burst.onEnd(() -> page.close());
     * }</pre>
     *
     * One that repeats ends once, after its last run; one that repeats for ever never does.
     */
    public SvgAnimation onEnd(Runnable action) {
        return on(SmilTiming.Event.END, action);
    }

    /** Runs {@code action} each time it begins: {@code beginEvent}. */
    public SvgAnimation onBegin(Runnable action) {
        return on(SmilTiming.Event.BEGIN, action);
    }

    /** Runs {@code action} each time it starts another run: {@code repeatEvent}. */
    public SvgAnimation onRepeat(Runnable action) {
        return on(SmilTiming.Event.REPEAT, action);
    }

    private SvgAnimation on(SmilTiming.Event which, Runnable action) {
        Objects.requireNonNull(action, "action");
        Consumer<SmilTiming.Event> before = listener;
        listener = e -> {
            before.accept(e);
            if (e == which) action.run();
        };
        return this;
    }

    /** {@code beginElement()}: begins now. */
    public void beginElement() {
        timing.beginAt(0L);
        apply();
    }

    /** {@code beginElementAt(offset)}: begins {@code seconds} from now. */
    public void beginElementAt(float seconds) {
        timing.beginAt(SmilTime.fromSeconds(seconds));
        apply();
    }

    /** {@code endElement()}: ends now, if it is running. */
    public void endElement() {
        timing.endAt(0L);
        apply();
    }

    /** {@code endElementAt(offset)}. */
    public void endElementAt(float seconds) {
        timing.endAt(SmilTime.fromSeconds(seconds));
        apply();
    }

    /** Warns, once, of what it names that is not there: the node it moves, its path, and what it begins or ends by. */
    void checkNames() {
        SvgDocument in = document();
        if (in == null) return;
        if (targetId != null) in.expect(targetId, "an animation's href");
        if (motionId != null) in.expect(motionId, "an mpath");
        for (String base : timing.baseIds()) in.expect(base, "an animation's begin or end");
    }

    /** The time-keeping of this element, for a host that wants to read it. */
    public SmilTiming timing() {
        return timing;
    }

    /** Which of the four elements it is. */
    public Kind kind() {
        return kind;
    }

    void fire(SmilTiming.Event event) {
        listener.accept(event);
    }

    private void apply() {
        SvgDocument d = document();
        if (d != null) d.applyAnimations();
    }

    @Override
    protected void attached() {
        SvgDocument root = document();
        if (root == null) return;
        root.listener().animationAdded();
        root.smil().relink();
    }

    /** Gives the property back to the cascade: what leaving the tree does. */
    @Override
    protected void detached() {
        SvgDocument root = document();
        if (root != null) root.smil().relink();
    }

    // ── what the container asks ──

    @Nullable
    String targetIdentifier() {
        SvgNode t = resolveTarget();
        return t == null ? null : t.id();
    }

    @Nullable
    SvgNode resolveTarget() {
        if (targetId != null) {
            SvgDocument root = document();
            return root == null ? null : root.find(targetId);
        }
        return parent() instanceof SvgNode up ? up : null;
    }

    @Nullable
    String propertyName() {
        if (attribute.isEmpty()) return null;
        String name = attribute.toLowerCase(Locale.ROOT);
        if (name.startsWith("xlink:")) name = name.substring(6);
        // The one attribute whose property is spelled otherwise
        return name.equals("pathlength") ? "path-length" : name;
    }

    @Nullable
    SvgAnimatedProperty property() {
        if (property == null) {
            SvgDocument in = document();
            String name = propertyName();
            // A document still being read has no style source, and nothing to animate yet
            if (in == null || !in.hasSource()) return null;
            if (name != null) property = SvgAttributeProperty.named(name, resolveTarget());
            if (property == null && name != null) property = in.source().animated(name);
            if (property == null && name != null) warnOnce(attribute + " can't be animated: it isn't a CSS property");
        }
        return property;
    }

    /** Whether what is beneath it in the sandwich shows through: {@code additive}, {@code accumulate}, {@code by} and {@code to} do. */
    boolean overwritesUnderlying() {
        if (additive || accumulate) return false;
        if (mode == Mode.NONE) prepare();
        return mode != Mode.BY && mode != Mode.TO && mode != Mode.NONE && kind != Kind.MOTION;
    }

    // ── values ──

    private void invalidate() {
        valid = null;
        parsed = new ArrayList<>();
        mixed = summed = null;
        pacedTimes = new float[0];
        mode = Mode.NONE;
        motionPoints = null;
        contours = null;
    }

    private static boolean out(float v) {
        return !(v >= 0f && v <= 1f);
    }

    private static float[] numbers(String text) {
        String[] parts = text.trim().split("[\\s,]+");
        float[] out = new float[parts.length];
        try {
            for (int i = 0; i < parts.length; i++) out[i] = Float.parseFloat(parts[i]);
        } catch (NumberFormatException e) {
            return null;
        }
        return out;
    }

    /** {@code 0; .5; 1}: numbers from 0 to 1, in order for key times; null where it does not read. */
    @Nullable
    private static float[] floats(@Nullable String list, boolean ascending) {
        if (list == null) return new float[0];
        List<Float> out = new ArrayList<>();
        String[] parts = list.split(";", -1);
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            if (p.isEmpty()) {
                if (i == parts.length - 1) continue;
                return null;
            }
            float v;
            try {
                v = Float.parseFloat(p);
            } catch (NumberFormatException e) {
                return null;
            }
            if (out(v)) return null;
            if (ascending && !out.isEmpty() && v < out.get(out.size() - 1)) return null;
            out.add(v);
        }
        float[] a = new float[out.size()];
        for (int i = 0; i < a.length; i++) a[i] = out.get(i);
        return a;
    }

    private Calc calcMode() {
        if (calc != null) return calc;
        return kind == Kind.MOTION ? Calc.PACED : Calc.LINEAR;
    }

    /** Reads what is written into values; false where it is not a valid animation. */
    private boolean prepare() {
        if (valid != null) return valid;
        valid = false;
        mode = kind == Kind.MOTION ? Mode.PATH : !values.isEmpty() ? Mode.VALUES
                : to != null ? (from != null ? Mode.FROM_TO : Mode.TO)
                : by != null ? (from != null ? Mode.FROM_BY : Mode.BY) : Mode.NONE;
        if (mode == Mode.NONE) return false;
        SvgAnimatedProperty p = property();
        if (p == null) return false;
        if (kind != Kind.MOTION) {
            parsed = new ArrayList<>();
            switch (mode) {
                case VALUES -> {
                    for (String each : values) if (!add(p, each)) return false;
                }
                case FROM_TO -> {
                    if (!add(p, from) || !add(p, to)) return false;
                }
                case TO -> {
                    parsed.add(null);
                    if (!add(p, to)) return false;
                }
                case FROM_BY -> {
                    if (!add(p, from)) return false;
                    Object f = parsed.get(0), b = parse(p, by);
                    Object sum = b == null ? null : p.add(f, b);
                    if (sum == null) return false;
                    parsed.add(sum);
                }
                case BY -> {
                    // A transform's nothing is its own function at 0: a scale grows from no size
                    Object zero = kind == Kind.TRANSFORM ? parse(p, "0") : p.zero(), b = parse(p, by);
                    if (zero == null || b == null) return false;
                    parsed.add(zero);
                    parsed.add(b);
                }
                default -> {
                    return false;
                }
            }
        }
        String wrong = mismatch();
        if (wrong != null) {
            warnOnce(wrong);
            return false;
        }
        if (mode == Mode.VALUES && calcMode() == Calc.PACED) pace(p);
        valid = true;
        return true;
    }

    private boolean add(SvgAnimatedProperty p, @Nullable String text) {
        Object v = parse(p, text);
        if (v == null) return false;
        parsed.add(v);
        return true;
    }

    @Nullable
    private Object parse(SvgAnimatedProperty p, @Nullable String text) {
        if (text == null) return null;
        if (kind == Kind.ANIMATE || kind == Kind.SET) {
            if (!(p instanceof SvgAttributeProperty) && text.trim().equals("inherit")) return INHERIT;
        }
        // An attribute's transform is read in SVG's own syntax; the element's is style, so in CSS's
        String css = kind != Kind.TRANSFORM ? text.trim() : p instanceof SvgAttributeProperty ? transformType + "(" + text + ")"
                : SvgReader.transform(transformType + "(" + text + ")");
        if (p.name().equals("d") && !css.startsWith("path(")) css = "path(\"" + css + "\")";
        Object v = p.parse(css);
        if (v == null) warnOnce("value '" + text + "' for " + attribute + " does not read");
        return v;
    }

    /** What SMIL checks of key times, key points and key splines against each other and the values: what is wrong, or null. */
    @Nullable
    private String mismatch() {
        boolean hasPoints = keyPoints.length > 0, hasTimes = keyTimes.length > 0;
        for (float k : keyTimes) if (Float.isNaN(k)) return "keyTimes has to be numbers from 0 to 1, each no less than the one before";
        for (float k : keyPoints) if (Float.isNaN(k)) return "keyPoints has to be numbers from 0 to 1";
        for (CgCubicBezier b : keySplines) if (b == null) return "each of keySplines has to be four numbers from 0 to 1";
        Calc c = calcMode();
        if (hasPoints && (keyTimes.length != keyPoints.length || keyTimes.length < 2)) {
            return "keyPoints has " + keyPoints.length + " and keyTimes has " + keyTimes.length + ": it needs as many of each, at least 2";
        }
        int steps = mode == Mode.VALUES ? parsed.size() : hasPoints ? keyPoints.length : hasTimes ? keyTimes.length : 2;
        if (mode == Mode.VALUES && c != Calc.PACED && !hasPoints && hasTimes && steps != keyTimes.length) {
            return "values has " + steps + " and keyTimes has " + keyTimes.length + ": it needs as many of each";
        }
        if (c == Calc.SPLINE && keySplines.isEmpty()) return "calcMode is spline, and it has no keySplines";
        if (c == Calc.SPLINE && (mode == Mode.VALUES || hasPoints || hasTimes) && keySplines.size() != steps - 1) {
            return "keySplines has " + keySplines.size() + " and it needs " + (steps - 1) + ", one for each step between " + steps + " values";
        }
        if (hasTimes && c != Calc.DISCRETE && (keyTimes[0] != 0f || keyTimes[keyTimes.length - 1] != 1f)) {
            return "keyTimes has to start at 0 and end at 1";
        }
        return null;
    }

    /** {@code calcMode="paced"}: key times from the distance between values, where the property can measure it. */
    private void pace(SvgAnimatedProperty p) {
        pace(parsed.size(), i -> p.distance(parsed.get(i), parsed.get(i + 1)));
    }

    /** Key times in proportion to {@code distance} from each value to the next; none where one is negative. */
    private void pace(int n, IntToDoubleFunction distance) {
        pacedTimes = new float[0];
        if (n <= 1) return;
        float[] times = new float[n];
        float total = 0f;
        for (int i = 0; i < n - 1; i++) {
            float d = (float) distance.applyAsDouble(i);
            if (d < 0f) return;
            total += d;
            times[i + 1] = d;
        }
        if (!Float.isFinite(total) || total == 0f) return;
        for (int i = 1; i < n - 1; i++) times[i] = times[i - 1] + times[i] / total;
        times[n - 1] = 1f;
        pacedTimes = times;
    }

    private float[] times() {
        return pacedTimes.length > 0 ? pacedTimes : keyTimes;
    }

    private int keyTimesIndex(float percent) {
        float[] t = times();
        int count = t.length;
        if (count > 0 && calcMode() != Calc.DISCRETE) count--;
        int index;
        for (index = 1; index < count; index++) if (t[index] > percent) break;
        return index - 1;
    }

    private float spline(float percent, int index) {
        CgCubicBezier b = keySplines.get(Math.max(0, Math.min(index, keySplines.size() - 1)));
        return (float) Math.max(0d, Math.min(1d, b.ease(percent)));
    }

    private float percentFromKeyPoints(float percent) {
        if (percent == 1f) return keyPoints[keyPoints.length - 1];
        int index = keyTimesIndex(percent);
        float fromPoint = keyPoints[index];
        if (calcMode() == Calc.DISCRETE) return fromPoint;
        float fromPercent = keyTimes[index], toPercent = keyTimes[index + 1];
        float toPoint = keyPoints[index + 1];
        float local = toPercent > fromPercent ? (percent - fromPercent) / (toPercent - fromPercent) : 1f;
        if (calcMode() == Calc.SPLINE) local = spline(local, index);
        return (toPoint - fromPoint) * local + fromPoint;
    }

    /** The value this animation gives over {@code underlying} at {@code time}, or null for none. */
    @Nullable
    Object valueOver(SvgAnimatedProperty p, @Nullable Object underlying, long time) {
        if (!prepare()) return null;
        if (mode == Mode.PATH) return motionValue(p, underlying);
        float percent = timing.progress();
        int repeat = timing.repeat();
        int fromIndex, toIndex;
        float effective;
        Calc c = calcMode();
        if (!p.interpolates() && mode == Mode.VALUES) c = Calc.DISCRETE;
        int n = parsed.size();
        if (mode == Mode.VALUES) {
            pick(percent, n, c);
            fromIndex = pickedFrom;
            toIndex = pickedTo;
            effective = pickedAt;
        } else {
            fromIndex = 0;
            toIndex = 1;
            if (keyPoints.length > 0 && c != Calc.PACED) effective = percentFromKeyPoints(percent);
            else if (c == Calc.SPLINE && keyTimes.length > 1) effective = spline(percent, keyTimesIndex(percent));
            else if (c == Calc.DISCRETE && keyTimes.length == 2) effective = percent > keyTimes[1] ? 1f : 0f;
            else effective = percent;
        }
        // set: only ever its to value
        if (kind == Kind.SET) {
            if (parsed.isEmpty()) return null;
            return inherited(p, parsed.get(parsed.size() - 1));
        }
        if (c == Calc.DISCRETE && mode != Mode.VALUES) effective = effective < 0.5f ? 0f : 1f;
        Object fromValue = mode == Mode.TO ? underlying : parsed.get(fromIndex);
        Object toValue = parsed.get(toIndex);
        fromValue = inherited(p, fromValue);
        toValue = inherited(p, toValue);
        if (fromValue == null || toValue == null) return toValue;
        // A keyword gives way past halfway, not at it (Blink's DiscreteSelectValue)
        if (!p.interpolates()) return effective > 0.5f ? toValue : fromValue;
        Object result = p.interpolate(fromValue, toValue, effective, mixed);
        if (result != fromValue && result != toValue) mixed = result;
        boolean cumulative = accumulate && mode != Mode.TO;
        boolean addsToUnderlying = (additive || mode == Mode.BY) && mode != Mode.TO;
        if (cumulative && repeat > 0) {
            Object atEnd = mode == Mode.VALUES ? parsed.get(parsed.size() - 1) : toValue;
            for (int i = 0; i < repeat; i++) {
                Object sum = p.accumulate(result, atEnd);
                if (sum == null) break;
                result = sum;
            }
        }
        if (addsToUnderlying && underlying != null) {
            Object sum = p.add(underlying, result, summed);
            if (sum != null) result = summed = sum;
        }
        return result;
    }

    @Nullable
    private Object inherited(SvgAnimatedProperty p, @Nullable Object value) {
        if (value != INHERIT) return value;
        SvgNode target = resolveTarget();
        return target != null && target.parent() instanceof SvgNode up ? p.base(up) : null;
    }

    /** Buffers this animation's values are mixed and summed into, so that playing one makes nothing each frame. */
    @Nullable
    private Object mixed, summed;
    private int pickedFrom, pickedTo;
    private float pickedAt;

    /** The two values {@code percent} of the way through lies between, and how far between them, for {@code n} values. */
    private void pick(float percent, int n, Calc c) {
        int fromIndex, toIndex;
        float effective;
        if (percent == 1f || n == 1) {
            fromIndex = toIndex = n - 1;
            effective = 1f;
        } else if (keyPoints.length > 0 && c != Calc.PACED) {
            effective = percentFromKeyPoints(percent);
            int index = effective == 1f ? n - 2 : (int) (effective * (n - 1));
            fromIndex = index;
            toIndex = index + 1;
        } else {
            int index = keyTimesIndex(percent);
            if (c == Calc.DISCRETE) {
                if (times().length == 0) index = (int) (percent * n);
                fromIndex = toIndex = Math.min(index, n - 1);
                effective = 0f;
            } else {
                float fromPercent, toPercent;
                if (times().length > 0) {
                    fromPercent = times()[index];
                    toPercent = times()[index + 1];
                } else {
                    index = (int) Math.floor(percent * (n - 1));
                    fromPercent = (float) index / (n - 1);
                    toPercent = (float) (index + 1) / (n - 1);
                }
                if (index == n - 1) index--;
                fromIndex = index;
                toIndex = index + 1;
                effective = toPercent > fromPercent ? (percent - fromPercent) / (toPercent - fromPercent) : 1f;
                if (c == Calc.SPLINE) effective = spline(effective, index);
            }
        }
        pickedFrom = fromIndex;
        pickedTo = toIndex;
        pickedAt = effective;
    }

    // ── animateMotion ──

    @Nullable
    private Object motionValue(SvgAnimatedProperty p, @Nullable Object underlying) {
        List<float[]> points = motionPoints();
        if (points != null) return motionPointValue(p, underlying, points);
        List<float[][]> path = motionContours();
        if (path == null || path.isEmpty()) return null;
        float percent = timing.progress();
        if (keyPoints.length > 0) percent = percentFromKeyPoints(percent);
        else if (calcMode() == Calc.SPLINE && keyTimes.length > 1) percent = spline(percent, keyTimesIndex(percent));
        float[] at = SvgPaths.along(path, percent);
        String css = "translate(" + at[0] + "px, " + at[1] + "px)" + facing(at[2]);
        Object motion = p.parse(css);
        if (motion == null) return null;
        // Added after the element's own transform, as the specification says
        if (underlying != null) {
            Object sum = p.add(underlying, motion);
            if (sum != null) return sum;
        }
        return motion;
    }

    /** The points of {@code values}, or of {@code from} and {@code to} or {@code by}; null where the animation moves along a path. */
    @Nullable
    private List<float[]> motionPoints() {
        if (motionData != null && !motionData.isBlank() || motionId != null) return null;
        if (motionPoints != null) return motionPoints;
        List<String> written = !values.isEmpty() ? values : to != null ? Arrays.asList(from == null ? "0,0" : from, to)
                : by != null ? Arrays.asList(from == null ? "0,0" : from, by) : null;
        if (written == null) return null;
        List<float[]> out = new ArrayList<>();
        for (String each : written) {
            float[] n = numbers(each);
            if (n == null || n.length != 2) return null;
            out.add(n);
        }
        if (to == null && by != null && values.isEmpty() && out.size() == 2) {
            out.set(1, new float[] {out.get(0)[0] + out.get(1)[0], out.get(0)[1] + out.get(1)[1]});
        }
        motionPoints = out;
        if (calcMode() == Calc.PACED) {
            pace(out.size(), i -> Math.hypot(out.get(i + 1)[0] - out.get(i)[0], out.get(i + 1)[1] - out.get(i)[1]));
        }
        return out;
    }

    @Nullable
    private Object motionPointValue(SvgAnimatedProperty p, @Nullable Object underlying, List<float[]> points) {
        int n = points.size();
        if (n == 0) return null;
        pick(timing.progress(), n, calcMode() == Calc.PACED ? Calc.LINEAR : calcMode());
        float[] a = points.get(pickedFrom), b = points.get(pickedTo);
        float t = pickedAt;
        float x = a[0] + (b[0] - a[0]) * t, y = a[1] + (b[1] - a[1]) * t;
        // The way the points are going: what rotate="auto" faces
        Object motion = p.parse("translate(" + x + "px, " + y + "px)" + facing(Math.atan2(b[1] - a[1], b[0] - a[0])));
        if (motion == null) return null;
        if (underlying != null) {
            Object sum = p.add(underlying, motion);
            if (sum != null) return sum;
        }
        return motion;
    }

    @Nullable
    private List<float[][]> motionContours() {
        if (contours != null) return contours;
        CgVectorPath path = null;
        if (motionId != null) {
            SvgDocument root = document();
            if (root != null && root.find(motionId) instanceof SvgShape shape) {
                path = shape.geometry(shape.svgStyle(), 100f, 100f);
            }
        } else if (motionData != null) {
            path = SvgPathData.parse(motionData);
        }
        contours = path == null || path.isEmpty() ? null : SvgPaths.flatten(path);
        return contours;
    }

    private void warnOnce(String what) {
        if (!warned) {
            warned = true;
            SvgDocument in = document();
            SvgNode moved = in == null ? null : resolveTarget();
            SvgLog.warn("svg {}: <{}>{} does nothing: {}", in == null ? "" : in.name(), tag(),
                    !id().isEmpty() ? " " + id() : moved == null ? "" : " in <" + moved.tag() + (moved.id().isEmpty() ? "" : " " + moved.id()) + ">", what);
        }
    }

    @Override
    public boolean drawn() {
        return false;
    }

    /** The node it animates, or null: {@code targetElement}. */
    @Nullable
    public SvgNode targetElement() {
        return resolveTarget();
    }

    /** When the interval it is in, or will be, begins: seconds on the document's clock; NaN for none. */
    public float getStartTime() {
        SmilTiming.Interval interval = timing.interval();
        return interval.resolved() ? (float) SmilTime.toSeconds(interval.begin) : Float.NaN;
    }

    /** One run's length in seconds, {@code getSimpleDuration}; NaN where {@code dur} is unsaid or {@code indefinite}. */
    public float getSimpleDuration() {
        long simple = timing.simpleDurationTime();
        return SmilTime.isFinite(simple) ? (float) SmilTime.toSeconds(simple) : Float.NaN;
    }

    /** The document's clock in seconds: {@code getCurrentTime}; 0 outside a document. */
    public float getCurrentTime() {
        SvgDocument in = document();
        return in == null ? 0f : in.currentTime();
    }
}
