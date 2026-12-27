package com.crystalgraphics.svg.anim;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.Nullable;

import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.SvgGeometry;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.element.SvgForeignObject;
import com.crystalgraphics.svg.element.SvgGroup;
import com.crystalgraphics.svg.element.SvgImage;
import com.crystalgraphics.svg.element.SvgShape;
import com.crystalgraphics.svg.element.SvgSymbol;
import com.crystalgraphics.svg.element.SvgText;
import com.crystalgraphics.svg.element.SvgUse;
import com.crystalgraphics.svg.element.SvgView;
import com.crystalgraphics.svg.element.SvgViewport;
import com.crystalgraphics.svg.paint.SvgClipPath;
import com.crystalgraphics.svg.paint.SvgFilter;
import com.crystalgraphics.svg.paint.SvgFilterPrimitive;
import com.crystalgraphics.svg.paint.SvgGradient;
import com.crystalgraphics.svg.paint.SvgMarker;
import com.crystalgraphics.svg.paint.SvgMask;
import com.crystalgraphics.svg.paint.SvgPattern;
import com.crystalgraphics.svg.paint.SvgStop;
import com.crystalgraphics.svg.parse.SvgReader;
import com.crystalgraphics.svg.render.SvgPaths;

/**
 * An attribute that is not style and SMIL still animates: a gradient's or a filter's numbers, a pattern's tile, a
 * text's positions, {@code viewBox}, {@code href} and the rest of what a browser animates. The engine writes these
 * itself, whichever style source the document has.
 *
 * <pre>{@code
 * stop.append(SvgAnimation.animate("offset").values("0", "1", "0").dur("2s").repeatIndefinitely());
 * blur.append(SvgAnimation.animate("stdDeviation").fromTo("0", "6").dur("1s").fill("freeze"));
 * gradient.append(SvgAnimation.animateTransform("rotate").attributeName("gradientTransform")
 *         .fromTo("0 0.5 0.5", "360 0.5 0.5").dur("4s").repeatIndefinitely());
 * }</pre>
 *
 * <p>A value is numbers, which mix and add one by one (an empty list is nothing, so adds to anything), or a word,
 * which switches. A transform list is its functions.</p>
 */
final class SvgAttributeProperty implements SvgAnimatedProperty {

    private enum Type {
        /** Any count of numbers. */
        NUMBERS,
        /** One number; a percentage is that over 100. A word ({@code auto}) switches. */
        NUMBER,
        /** One number, or two: {@code stdDeviation}. */
        PAIR,
        /** {@code {number, fraction}}: what keeps a percentage apart from a number of units. */
        LENGTH,
        WORD,
        TRANSFORMS
    }

    /** A transform list, and the text it was read from. */
    private record Transforms(String text, String[] names, float[][] numbers) {
    }

    private static final float[] EMPTY = new float[0];
    private static final Pattern FUNCTION = Pattern.compile("([A-Za-z]+)\\s*\\(([^)]*)\\)");

    private final String name;
    private final Type type;
    /** What an attribute that is not written stands for. */
    private final Object fallback;
    private final Function<SvgNode, Object> get;
    private final BiConsumer<SvgNode, Object> set;

    private SvgAttributeProperty(String name, Type type, Object fallback, Function<SvgNode, Object> get,
                                 BiConsumer<SvgNode, Object> set) {
        this.name = name;
        this.type = type;
        this.fallback = fallback;
        this.get = get;
        this.set = set;
    }

    @Override
    public String name() {
        return name;
    }

    // ── values ──

    @Override
    @Nullable
    public Object parse(String css) {
        String text = css.trim();
        if (type == Type.WORD) return text;
        if (type == Type.TRANSFORMS) return transforms(text);
        float[] n = SvgReader.numbersOf(text);
        return switch (type) {
            case NUMBERS -> n.length > 0 || text.isEmpty() ? n : null;
            case NUMBER -> {
                if (n.length == 0) yield text.startsWith("auto") ? text : null;
                yield new float[] {text.endsWith("%") ? n[0] / 100f : n[0]};
            }
            case PAIR -> n.length == 0 ? null : new float[] {n[0], n.length > 1 ? n[1] : n[0]};
            case LENGTH -> n.length == 0 ? null
                    : text.endsWith("%") ? new float[] {0f, n[0] / 100f} : new float[] {n[0], 0f};
            default -> null;
        };
    }

    private static Transforms transforms(String text) {
        List<String> names = new ArrayList<>(1);
        List<float[]> numbers = new ArrayList<>(1);
        Matcher found = FUNCTION.matcher(text);
        while (found.find()) {
            names.add(found.group(1));
            float[] n = SvgReader.numbersOf(found.group(2));
            float[] full = switch (found.group(1)) {
                case "translate" -> new float[] {n.length > 0 ? n[0] : 0f, n.length > 1 ? n[1] : 0f};
                case "scale" -> new float[] {n.length > 0 ? n[0] : 1f, n.length > 1 ? n[1] : n.length > 0 ? n[0] : 1f};
                case "rotate" -> new float[] {n.length > 0 ? n[0] : 0f, n.length > 2 ? n[1] : 0f, n.length > 2 ? n[2] : 0f};
                default -> n;
            };
            numbers.add(full);
        }
        return new Transforms(text, names.toArray(new String[0]), numbers.toArray(new float[0][]));
    }

    @Override
    public boolean interpolates() {
        return type != Type.WORD;
    }

    @Override
    public Object interpolate(Object from, Object to, float t) {
        return interpolate(from, to, t, null);
    }

    @Override
    public Object interpolate(Object from, Object to, float t, @Nullable Object into) {
        if (from instanceof float[] a && to instanceof float[] b && fits(a, b)) {
            float[] out = sized(into, Math.max(a.length, b.length));
            for (int i = 0; i < out.length; i++) {
                float x = a.length == 0 ? 0f : a[i], y = b.length == 0 ? 0f : b[i];
                out[i] = x + (y - x) * t;
            }
            return out;
        }
        if (from instanceof Transforms a && to instanceof Transforms b && alike(a, b)) {
            float[][] out = new float[b.numbers.length][];
            for (int f = 0; f < out.length; f++) {
                out[f] = (float[]) interpolate(a.numbers[f], b.numbers[f], t, null);
            }
            return new Transforms(write(b.names, out), b.names, out);
        }
        return t < 0.5f ? from : to;
    }

    @Override
    @Nullable
    public Object add(Object a, Object b) {
        return add(a, b, null);
    }

    @Override
    @Nullable
    public Object add(Object a, Object b, @Nullable Object into) {
        if (a instanceof float[] x && b instanceof float[] y && fits(x, y)) {
            float[] out = sized(into, Math.max(x.length, y.length));
            for (int i = 0; i < out.length; i++) out[i] = (x.length == 0 ? 0f : x[i]) + (y.length == 0 ? 0f : y[i]);
            return out;
        }
        // One list after the other, as additive="sum" does to a transform
        if (a instanceof Transforms x && b instanceof Transforms y) {
            String[] names = Arrays.copyOf(x.names, x.names.length + y.names.length);
            float[][] numbers = Arrays.copyOf(x.numbers, names.length);
            System.arraycopy(y.names, 0, names, x.names.length, y.names.length);
            System.arraycopy(y.numbers, 0, numbers, x.numbers.length, y.numbers.length);
            return new Transforms(write(names, numbers), names, numbers);
        }
        return null;
    }

    /** A repeat of a transform adds its numbers, where {@code additive} would put a second function after. */
    @Override
    @Nullable
    public Object accumulate(Object a, Object b) {
        if (a instanceof Transforms x && b instanceof Transforms y && alike(x, y)) {
            float[][] out = new float[x.numbers.length][];
            for (int f = 0; f < out.length; f++) out[f] = (float[]) add(x.numbers[f], y.numbers[f], null);
            return new Transforms(write(x.names, out), x.names, out);
        }
        return add(a, b);
    }

    private static boolean fits(float[] a, float[] b) {
        return a.length == b.length || a.length == 0 || b.length == 0;
    }

    private static float[] sized(@Nullable Object into, int length) {
        return into instanceof float[] out && out.length == length ? out : new float[length];
    }

    private static boolean alike(Transforms a, Transforms b) {
        if (!Arrays.equals(a.names, b.names)) return false;
        for (int i = 0; i < a.numbers.length; i++) if (a.numbers[i].length != b.numbers[i].length) return false;
        return true;
    }

    private static String write(String[] names, float[][] numbers) {
        StringBuilder out = new StringBuilder();
        for (int f = 0; f < names.length; f++) {
            out.append(f == 0 ? "" : " ").append(names[f]).append('(');
            for (int i = 0; i < numbers[f].length; i++) out.append(i == 0 ? "" : " ").append(numbers[f][i]);
            out.append(')');
        }
        return out.toString();
    }

    @Override
    @Nullable
    public Object zero() {
        return type == Type.WORD ? null : type == Type.TRANSFORMS ? transforms("") : EMPTY;
    }

    @Override
    public float distance(Object a, Object b) {
        // One function each, measured as browsers do: a rotation or a skew by its angle, the rest by both numbers
        if (a instanceof Transforms x && b instanceof Transforms y && x.names.length == 1 && alike(x, y)) {
            boolean angle = x.names[0].equals("rotate") || x.names[0].startsWith("skew");
            float dx = x.numbers[0][0] - y.numbers[0][0];
            return angle || x.numbers[0].length < 2 ? Math.abs(dx) : (float) Math.hypot(dx, x.numbers[0][1] - y.numbers[0][1]);
        }
        if (!(a instanceof float[] x) || !(b instanceof float[] y) || x.length != y.length) return -1f;
        float sum = 0f;
        for (int i = 0; i < x.length; i++) sum += (x[i] - y[i]) * (x[i] - y[i]);
        return (float) Math.sqrt(sum);
    }

    // ── on the node ──

    @Override
    public Object base(SvgNode target) {
        Object raw = target.shadowed(name);
        if (raw == null) raw = get.apply(target);
        boolean unset = raw instanceof float[] n ? n.length == 0 : "".equals(raw);
        return unset ? fallback : raw;
    }

    @Override
    public void start(SvgNode target, Object value) {
        if (target.shadowed(name) == null) target.shadow(name, get.apply(target));
        set.accept(target, value);
    }

    @Override
    public void tick(SvgNode target, Object value) {
        set.accept(target, value);
    }

    @Override
    public void end(SvgNode target) {
        Object before = target.shadowed(name);
        if (before != null) set.accept(target, before);
        target.shadow(name, null);
    }

    // ── which attributes, of which elements ──

    /**
     * The property of {@code attributeName}, lowercased, on {@code target}, or null where it is style's to animate, or
     * nothing's.
     */
    @Nullable
    static SvgAnimatedProperty named(String name, @Nullable SvgNode target) {
        if (target == null) return null;
        if (name.equals("class")) {
            return word(name, "", n -> String.join(" ", n.classes()), (n, v) -> n.classes(v));
        }
        if (target instanceof SvgGradient) return ofGradient(name, (SvgGradient) target);
        if (target instanceof SvgStop) {
            return name.equals("offset")
                    ? number(name, 0f, n -> one(((SvgStop) n).offset()), (n, v) -> ((SvgStop) n).offset(first(v, 0f))) : null;
        }
        if (target instanceof SvgPattern) return ofPattern(name);
        if (target instanceof SvgFilter) return ofFilter(name);
        if (target instanceof SvgFilterPrimitive primitive) return ofPrimitive(name, primitive);
        if (target instanceof SvgMask) return ofMask(name);
        if (target instanceof SvgClipPath) {
            return name.equals("clippathunits") ? word(name, "userSpaceOnUse",
                    n -> units(((SvgClipPath) n).boundingBox()),
                    (n, v) -> ((SvgClipPath) n).boundingBox(v.equals("objectBoundingBox"))) : null;
        }
        if (target instanceof SvgMarker) return ofMarker(name);
        if (target instanceof SvgText) return ofText(name);
        if (target instanceof SvgImage) return ofImage(name);
        if (target instanceof SvgUse) return ofUse(name);
        if (target instanceof SvgForeignObject) return ofForeignObject(name);
        if (target instanceof SvgGroup) return ofLink(name, (SvgGroup) target);
        if (target instanceof SvgShape shape) return ofShape(name, shape);
        if (target instanceof SvgDocument || target instanceof SvgViewport || target instanceof SvgSymbol
                || target instanceof SvgView) {
            if (target instanceof SvgViewport && (name.equals("width") || name.equals("height"))) return ofSize(name);
            return ofViewBox(name);
        }
        return null;
    }

    @Nullable
    private static SvgAnimatedProperty ofShape(String name, SvgShape shape) {
        if (name.equals("points")) {
            return numbers(name, EMPTY, n -> ((SvgShape) n).pointList(), (n, v) -> {
                if (v instanceof float[] p) ((SvgShape) n).points(p);
            });
        }
        if (shape.kind() != SvgShape.Kind.LINE) return null;
        return switch (name) {
            case "x1" -> number(name, 0f, n -> one(((SvgShape) n).x1()), (n, v) -> ((SvgShape) n).x1(first(v, 0f)));
            case "y1" -> number(name, 0f, n -> one(((SvgShape) n).y1()), (n, v) -> ((SvgShape) n).y1(first(v, 0f)));
            case "x2" -> number(name, 0f, n -> one(((SvgShape) n).x2()), (n, v) -> ((SvgShape) n).x2(first(v, 0f)));
            case "y2" -> number(name, 0f, n -> one(((SvgShape) n).y2()), (n, v) -> ((SvgShape) n).y2(first(v, 0f)));
            default -> null;
        };
    }

    @Nullable
    private static SvgAnimatedProperty ofGradient(String name, SvgGradient target) {
        switch (name) {
            case "gradientunits":
                return word(name, "objectBoundingBox", n -> ((SvgGradient) n).userSpace() ? "userSpaceOnUse" : "objectBoundingBox",
                        (n, v) -> ((SvgGradient) n).userSpace(v.equals("userSpaceOnUse")));
            case "spreadmethod":
                return word(name, "pad", n -> ((SvgGradient) n).spreadMethod(), (n, v) -> ((SvgGradient) n).spread(v));
            case "gradienttransform":
                return transformList(name, n -> ((SvgGradient) n).gradientTransform(),
                        (n, v) -> ((SvgGradient) n).gradientTransform(v));
            case "href":
                return word(name, "", n -> ((SvgGradient) n).href(), (n, v) -> ((SvgGradient) n).href(v));
            case "x1", "y1", "x2", "y2":
                if (target.isRadial()) return null;
                break;
            case "cx", "cy", "r", "fx", "fy", "fr":
                if (!target.isRadial()) return null;
                break;
            default:
                return null;
        }
        // An unset focus is the centre
        String centre = name.equals("fx") ? "cx" : name.equals("fy") ? "cy" : null;
        float[] unset = centre == null ? new float[2] : target.coordinate(centre);
        return new SvgAttributeProperty(name, Type.LENGTH, unset, n -> ((SvgGradient) n).coordinate(name), (n, v) -> {
            SvgGradient gradient = (SvgGradient) n;
            if (!(v instanceof float[] c) || c.length < 2) {
                gradient.set(name, Float.NaN, false);
            } else if (c[1] == 0f) {
                gradient.set(name, c[0], false);
            } else if (c[0] == 0f) {
                gradient.set(name, c[1], true);
            } else {
                // Part units, part percentage: the percentage is of the viewport only where the units are the svg's
                float whole = 1f;
                if (gradient.userSpace()) {
                    float[] view = SvgGeometry.viewport(gradient);
                    whole = switch (name) {
                        case "x1", "x2", "cx", "fx" -> view[0];
                        case "r", "fr" -> SvgPaths.diagonal(view[0], view[1]);
                        default -> view[1];
                    };
                }
                gradient.set(name, c[0] + c[1] * whole, false);
            }
        });
    }

    @Nullable
    private static SvgAnimatedProperty ofPattern(String name) {
        Function<SvgNode, SvgPattern> it = n -> (SvgPattern) n;
        return switch (name) {
            case "x" -> tile(name, 0);
            case "y" -> tile(name, 1);
            case "width" -> tile(name, 2);
            case "height" -> tile(name, 3);
            case "patternunits" -> word(name, "objectBoundingBox", n -> {
                Boolean user = it.apply(n).writtenUserSpace();
                return user == null ? "" : user ? "userSpaceOnUse" : "objectBoundingBox";
            }, (n, v) -> {
                if (v.isEmpty()) it.apply(n).unset("patternUnits");
                else it.apply(n).userSpace(v.equals("userSpaceOnUse"));
            });
            case "patterncontentunits" -> word(name, "userSpaceOnUse", n -> {
                Boolean box = it.apply(n).writtenContentBoundingBox();
                return box == null ? "" : units(box);
            }, (n, v) -> {
                if (v.isEmpty()) it.apply(n).unset("patternContentUnits");
                else it.apply(n).contentBoundingBox(v.equals("objectBoundingBox"));
            });
            case "patterntransform" -> transformList(name, n -> it.apply(n).patternTransform(),
                    (n, v) -> it.apply(n).patternTransform(v));
            case "viewbox" -> viewBox(name, n -> it.apply(n).viewBox(),
                    (n, v) -> it.apply(n).viewBox(v[0], v[1], v[2], v[3]));
            case "preserveaspectratio" -> word(name, "", n -> orEmpty(it.apply(n).aspect()),
                    (n, v) -> it.apply(n).preserveAspectRatio(v));
            case "href" -> word(name, "", n -> it.apply(n).href(), (n, v) -> it.apply(n).href(v));
            default -> null;
        };
    }

    private static SvgAnimatedProperty tile(String name, int i) {
        return number(name, 0f, n -> {
            float v = ((SvgPattern) n).tileAttributes()[i];
            return Float.isNaN(v) ? EMPTY : one(v);
        }, (n, v) -> {
            float[] t = ((SvgPattern) n).tileAttributes();
            t[i] = first(v, Float.NaN);
            ((SvgPattern) n).tile(t[0], t[1], t[2], t[3]);
        });
    }

    @Nullable
    private static SvgAnimatedProperty ofFilter(String name) {
        Function<SvgNode, SvgFilter> it = n -> (SvgFilter) n;
        return switch (name) {
            case "x", "y", "width", "height" -> {
                int i = side(name);
                yield number(name, i < 2 ? -0.1f : 1.2f, n -> one(it.apply(n).region()[i]), (n, v) -> {
                    float[] r = it.apply(n).region();
                    r[i] = first(v, r[i]);
                    it.apply(n).region(r[0], r[1], r[2], r[3], it.apply(n).userSpace());
                });
            }
            case "filterunits" -> word(name, "objectBoundingBox",
                    n -> it.apply(n).userSpace() ? "userSpaceOnUse" : "objectBoundingBox", (n, v) -> {
                        float[] r = it.apply(n).region();
                        it.apply(n).region(r[0], r[1], r[2], r[3], v.equals("userSpaceOnUse"));
                    });
            case "primitiveunits" -> word(name, "userSpaceOnUse", n -> units(it.apply(n).primitiveBox()),
                    (n, v) -> it.apply(n).primitiveBox(v.equals("objectBoundingBox")));
            default -> null;
        };
    }

    /**
     * A filter step's attribute, or a light's or transfer function's. Numbers go over what is written, unformatted;
     * a word, and a side of the subregion, is written as its text.
     */
    @Nullable
    private static SvgAnimatedProperty ofPrimitive(String name, SvgFilterPrimitive target) {
        boolean light = target.primitive().endsWith("Light");
        boolean shadow = target.primitive().equals("feDropShadow");
        return switch (name) {
            case "in" -> text("in");
            case "in2" -> text("in2");
            case "result" -> text("result");
            case "type" -> text("type");
            case "mode" -> text("mode");
            case "operator" -> text("operator");
            case "href" -> text("href");
            case "stitchtiles" -> text("stitchTiles");
            case "xchannelselector" -> text("xChannelSelector");
            case "ychannelselector" -> text("yChannelSelector");
            case "edgemode" -> text("edgeMode");
            case "preservealpha" -> text("preserveAlpha");
            case "preserveaspectratio" -> text("preserveAspectRatio");
            case "x", "y" -> light ? attribute(name, 0f) : subregion(name);
            case "width", "height" -> subregion(name);
            case "z" -> attribute("z", 0f);
            case "pointsatx" -> attribute("pointsAtX", 0f);
            case "pointsaty" -> attribute("pointsAtY", 0f);
            case "pointsatz" -> attribute("pointsAtZ", 0f);
            case "azimuth" -> attribute("azimuth", 0f);
            case "elevation" -> attribute("elevation", 0f);
            case "limitingconeangle" -> attribute("limitingConeAngle", 0f);
            case "specularexponent" -> attribute("specularExponent", 1f);
            case "specularconstant" -> attribute("specularConstant", 1f);
            case "diffuseconstant" -> attribute("diffuseConstant", 1f);
            case "surfacescale" -> attribute("surfaceScale", 1f);
            case "dx" -> attribute("dx", shadow ? 2f : 0f);
            case "dy" -> attribute("dy", shadow ? 2f : 0f);
            case "k1", "k2", "k3", "k4", "seed", "scale", "bias", "offset", "intercept" -> attribute(name, 0f);
            case "slope", "amplitude", "exponent", "divisor" -> attribute(name, 1f);
            case "numoctaves" -> integer("numOctaves", 1f);
            case "targetx" -> integer("targetX", 0f);
            case "targety" -> integer("targetY", 0f);
            case "stddeviation" -> pair("stdDeviation", shadow ? 2f : 0f);
            case "radius" -> pair("radius", 0f);
            case "basefrequency" -> pair("baseFrequency", 0f);
            case "order" -> pair("order", 3f);
            case "values" -> list("values");
            case "tablevalues" -> list("tableValues");
            case "kernelmatrix" -> list("kernelMatrix");
            default -> null;
        };
    }

    private static SvgAnimatedProperty text(String attribute) {
        return word(attribute, "", n -> orEmpty(((SvgFilterPrimitive) n).attribute(attribute)),
                (n, v) -> ((SvgFilterPrimitive) n).attribute(attribute, v.isEmpty() ? null : v));
    }

    private static SvgAnimatedProperty attribute(String attribute, float fallback) {
        return numeric(attribute, Type.NUMBER, one(fallback));
    }

    private static SvgAnimatedProperty pair(String attribute, float fallback) {
        return numeric(attribute, Type.PAIR, new float[] {fallback, fallback});
    }

    private static SvgAnimatedProperty list(String attribute) {
        return numeric(attribute, Type.NUMBERS, EMPTY);
    }

    private static SvgAnimatedProperty numeric(String attribute, Type type, float[] fallback) {
        return new SvgAttributeProperty(attribute, type, fallback, n -> {
            String written = ((SvgFilterPrimitive) n).attribute(attribute);
            if (written == null) return EMPTY;
            float[] read = SvgReader.numbersOf(written);
            if (type == Type.PAIR && read.length == 1) return new float[] {read[0], read[0]};
            return read;
        }, (n, v) -> {
            // What was kept comes back by taking the animation's numbers off
            SvgFilterPrimitive step = (SvgFilterPrimitive) n;
            step.animated(attribute, v instanceof float[] f && f.length > 0 && step.shadowed(attribute) != v ? f : null);
        });
    }

    private static SvgAnimatedProperty integer(String attribute, float fallback) {
        return new SvgAttributeProperty(attribute, Type.NUMBER, one(fallback),
                n -> {
                    String written = ((SvgFilterPrimitive) n).attribute(attribute);
                    return written == null ? EMPTY : SvgReader.numbersOf(written);
                }, (n, v) -> {
                    SvgFilterPrimitive step = (SvgFilterPrimitive) n;
                    float[] over = v instanceof float[] f && f.length > 0 && step.shadowed(attribute) != v ? f : null;
                    // Rounded in a copy: the array may be one of the animation's own values
                    if (over != null && over[0] != Math.round(over[0])) over = one(Math.round(over[0]));
                    step.animated(attribute, over);
                });
    }

    private static SvgAnimatedProperty subregion(String side) {
        return new SvgAttributeProperty(side, Type.LENGTH, new float[2], n -> {
            String written = ((SvgFilterPrimitive) n).attribute(side);
            if (written == null) return EMPTY;
            float[] read = SvgReader.numbersOf(written);
            if (read.length == 0) return EMPTY;
            return written.trim().endsWith("%") ? new float[] {0f, read[0] / 100f} : new float[] {read[0], 0f};
        }, (n, v) -> {
            SvgFilterPrimitive step = (SvgFilterPrimitive) n;
            if (!(v instanceof float[] c) || c.length < 2) step.attribute(side, null);
            else step.attribute(side, c[1] != 0f && c[0] == 0f ? c[1] * 100f + "%" : Float.toString(c[0] + c[1]));
        });
    }

    @Nullable
    private static SvgAnimatedProperty ofMask(String name) {
        Function<SvgNode, SvgMask> it = n -> (SvgMask) n;
        return switch (name) {
            case "x", "y", "width", "height" -> {
                int i = side(name);
                yield number(name, i < 2 ? -0.1f : 1.2f, n -> one(it.apply(n).region()[i]), (n, v) -> {
                    float[] r = it.apply(n).region();
                    r[i] = first(v, r[i]);
                    it.apply(n).region(r[0], r[1], r[2], r[3], it.apply(n).userSpace());
                });
            }
            case "maskunits" -> word(name, "objectBoundingBox",
                    n -> it.apply(n).userSpace() ? "userSpaceOnUse" : "objectBoundingBox", (n, v) -> {
                        float[] r = it.apply(n).region();
                        it.apply(n).region(r[0], r[1], r[2], r[3], v.equals("userSpaceOnUse"));
                    });
            case "maskcontentunits" -> word(name, "userSpaceOnUse", n -> units(it.apply(n).contentBoundingBox()),
                    (n, v) -> it.apply(n).contentBoundingBox(v.equals("objectBoundingBox")));
            default -> null;
        };
    }

    @Nullable
    private static SvgAnimatedProperty ofMarker(String name) {
        Function<SvgNode, SvgMarker> it = n -> (SvgMarker) n;
        return switch (name) {
            case "refx" -> number(name, 0f, n -> one(it.apply(n).refX()),
                    (n, v) -> it.apply(n).ref(first(v, 0f), it.apply(n).refY()));
            case "refy" -> number(name, 0f, n -> one(it.apply(n).refY()),
                    (n, v) -> it.apply(n).ref(it.apply(n).refX(), first(v, 0f)));
            case "markerwidth" -> number(name, 3f, n -> one(it.apply(n).width()),
                    (n, v) -> it.apply(n).size(first(v, 3f), it.apply(n).height()));
            case "markerheight" -> number(name, 3f, n -> one(it.apply(n).height()),
                    (n, v) -> it.apply(n).size(it.apply(n).width(), first(v, 3f)));
            case "markerunits" -> word(name, "strokeWidth",
                    n -> it.apply(n).userSpace() ? "userSpaceOnUse" : "strokeWidth",
                    (n, v) -> it.apply(n).userSpaceUnits(v.equals("userSpaceOnUse")));
            case "orient" -> new SvgAttributeProperty(name, Type.NUMBER, one(0f), n -> {
                String written = it.apply(n).orient();
                float[] read = SvgReader.numbersOf(written);
                return written.startsWith("auto") || read.length == 0 ? written : one(read[0]);
            }, (n, v) -> it.apply(n).orient(v instanceof float[] f && f.length > 0 ? Float.toString(f[0]) : String.valueOf(v)));
            case "viewbox" -> viewBox(name, n -> it.apply(n).viewBox(),
                    (n, v) -> it.apply(n).viewBox(v[0], v[1], v[2], v[3]));
            case "preserveaspectratio" -> word(name, "", n -> it.apply(n).aspect(),
                    (n, v) -> it.apply(n).preserveAspectRatio(v));
            default -> null;
        };
    }

    @Nullable
    private static SvgAnimatedProperty ofText(String name) {
        Function<SvgNode, SvgText> it = n -> (SvgText) n;
        return switch (name) {
            case "x", "y", "dx", "dy", "rotate" -> numbers(name, EMPTY, n -> it.apply(n).list(name).clone(), (n, v) -> {
                if (v instanceof float[] f) it.apply(n).list(name, f);
            });
            case "textlength" -> number(name, 0f, n -> {
                float length = it.apply(n).textLength();
                return Float.isNaN(length) ? EMPTY : one(length);
            }, (n, v) -> it.apply(n).textLength(first(v, Float.NaN), it.apply(n).lengthGlyphs()));
            case "lengthadjust" -> word(name, "spacing",
                    n -> it.apply(n).lengthGlyphs() ? "spacingAndGlyphs" : "spacing",
                    (n, v) -> it.apply(n).textLength(it.apply(n).textLength(), v.equals("spacingAndGlyphs")));
            case "startoffset" -> new SvgAttributeProperty(name, Type.LENGTH, new float[2], n -> {
                SvgText run = it.apply(n);
                return run.startPercent() ? new float[] {0f, run.startOffset()} : new float[] {run.startOffset(), 0f};
            }, (n, v) -> {
                if (v instanceof float[] c && c.length > 1) {
                    boolean percent = c[1] != 0f;
                    it.apply(n).startOffset(percent && c[0] == 0f ? c[1] : c[0], percent && c[0] == 0f);
                }
            });
            case "href" -> word(name, "", n -> orEmpty(it.apply(n).pathId()), (n, v) -> it.apply(n).href(v));
            case "path" -> word(name, "", n -> orEmpty(it.apply(n).pathData()), (n, v) -> it.apply(n).pathData(v));
            case "side" -> word(name, "left", n -> it.apply(n).rightSide() ? "right" : "left",
                    (n, v) -> it.apply(n).rightSide(v.equals("right")));
            default -> null;
        };
    }

    @Nullable
    private static SvgAnimatedProperty ofImage(String name) {
        Function<SvgNode, SvgImage> it = n -> (SvgImage) n;
        return switch (name) {
            case "x" -> number(name, 0f, n -> one(it.apply(n).x()), (n, v) -> {
                SvgImage i = it.apply(n);
                i.at(first(v, 0f), i.y(), i.width(), i.height());
            });
            case "y" -> number(name, 0f, n -> one(it.apply(n).y()), (n, v) -> {
                SvgImage i = it.apply(n);
                i.at(i.x(), first(v, 0f), i.width(), i.height());
            });
            case "width" -> number(name, 0f, n -> one(it.apply(n).width()), (n, v) -> {
                SvgImage i = it.apply(n);
                i.at(i.x(), i.y(), first(v, 0f), i.height());
            });
            case "height" -> number(name, 0f, n -> one(it.apply(n).height()), (n, v) -> {
                SvgImage i = it.apply(n);
                i.at(i.x(), i.y(), i.width(), first(v, 0f));
            });
            case "href" -> word(name, "", n -> it.apply(n).href(), (n, v) -> it.apply(n).href(v));
            case "preserveaspectratio" -> word(name, "", n -> it.apply(n).aspect(),
                    (n, v) -> it.apply(n).preserveAspectRatio(v));
            default -> null;
        };
    }

    /** A use's {@code width} and {@code height} are its own where written, and beat the style's. */
    @Nullable
    private static SvgAnimatedProperty ofUse(String name) {
        Function<SvgNode, SvgUse> it = n -> (SvgUse) n;
        return switch (name) {
            case "width" -> number(name, 0f, n -> Float.isNaN(it.apply(n).width()) ? EMPTY : one(it.apply(n).width()),
                    (n, v) -> it.apply(n).attributeSize(first(v, Float.NaN), it.apply(n).height()));
            case "height" -> number(name, 0f, n -> Float.isNaN(it.apply(n).height()) ? EMPTY : one(it.apply(n).height()),
                    (n, v) -> it.apply(n).attributeSize(it.apply(n).width(), first(v, Float.NaN)));
            case "href" -> word(name, "", n -> it.apply(n).href(), (n, v) -> it.apply(n).href(v));
            default -> null;
        };
    }

    @Nullable
    private static SvgAnimatedProperty ofForeignObject(String name) {
        int i = side(name);
        if (i < 0) return null;
        Function<SvgNode, float[]> box = n -> {
            SvgForeignObject o = (SvgForeignObject) n;
            return new float[] {o.x(), o.y(), o.width(), o.height()};
        };
        return number(name, 0f, n -> one(box.apply(n)[i]), (n, v) -> {
            float[] b = box.apply(n);
            b[i] = first(v, 0f);
            ((SvgForeignObject) n).at(b[0], b[1], b[2], b[3]);
        });
    }

    @Nullable
    private static SvgAnimatedProperty ofLink(String name, SvgGroup group) {
        if (!group.tag().equals("a")) return null;
        return switch (name) {
            case "href" -> word(name, "", n -> ((SvgGroup) n).href(), (n, v) -> ((SvgGroup) n).href(v));
            case "target" -> word(name, "", n -> ((SvgGroup) n).target(), (n, v) -> ((SvgGroup) n).link("target", v));
            default -> null;
        };
    }

    /** A nested svg's size is its attribute, which CSS does not reach. */
    private static SvgAnimatedProperty ofSize(String name) {
        boolean wide = name.equals("width");
        return number(name, 0f, n -> one(wide ? ((SvgViewport) n).width() : ((SvgViewport) n).height()), (n, v) -> {
            SvgViewport inner = (SvgViewport) n;
            if (wide) inner.width(first(v, 0f));
            else inner.height(first(v, 0f));
        });
    }

    @Nullable
    private static SvgAnimatedProperty ofViewBox(String name) {
        if (name.equals("viewbox")) {
            return viewBox(name, n -> n instanceof SvgDocument d ? d.viewBox() : n instanceof SvgViewport v ? v.viewBox()
                    : n instanceof SvgSymbol s ? s.viewBox() : ((SvgView) n).viewBox(), (n, b) -> {
                if (n instanceof SvgDocument d) d.viewBox(b[0], b[1], b[2], b[3]);
                else if (n instanceof SvgViewport v) v.viewBox(b[0], b[1], b[2], b[3]);
                else if (n instanceof SvgSymbol s) s.viewBox(b[0], b[1], b[2], b[3]);
                else ((SvgView) n).viewBox(b[0], b[1], b[2], b[3]);
            });
        }
        if (!name.equals("preserveaspectratio")) return null;
        return word(name, "", n -> n instanceof SvgDocument d ? d.aspect() : n instanceof SvgViewport v ? v.aspect()
                : n instanceof SvgSymbol s ? s.aspect() : orEmpty(((SvgView) n).aspect()), (n, v) -> {
            if (n instanceof SvgDocument d) d.preserveAspectRatio(v);
            else if (n instanceof SvgViewport inner) inner.preserveAspectRatio(v);
            else if (n instanceof SvgSymbol s) s.preserveAspectRatio(v);
            else ((SvgView) n).preserveAspectRatio(v);
        });
    }

    // ── the kinds ──

    private static SvgAttributeProperty word(String name, String fallback, Function<SvgNode, Object> get,
                                             BiConsumer<SvgNode, String> set) {
        return new SvgAttributeProperty(name, Type.WORD, fallback, get, (n, v) -> {
            // A word holds from frame to frame, and setting one can rebuild what refers: a use's instance, an href
            String word = Objects.toString(v, "");
            if (!word.equals(get.apply(n))) set.accept(n, word);
        });
    }

    private static SvgAttributeProperty number(String name, float fallback, Function<SvgNode, Object> get,
                                               BiConsumer<SvgNode, Object> set) {
        return new SvgAttributeProperty(name, Type.NUMBER, one(fallback), get, set);
    }

    private static SvgAttributeProperty numbers(String name, float[] fallback, Function<SvgNode, Object> get,
                                                BiConsumer<SvgNode, Object> set) {
        return new SvgAttributeProperty(name, Type.NUMBERS, fallback, get, set);
    }

    /** A zero size clears a view box, which is what a node with none reads back as. */
    private static SvgAttributeProperty viewBox(String name, Function<SvgNode, float[]> get, BiConsumer<SvgNode, float[]> set) {
        return numbers(name, new float[4], n -> {
            float[] box = get.apply(n);
            return box == null ? new float[4] : box.clone();
        }, (n, v) -> {
            if (v instanceof float[] b && b.length == 4) set.accept(n, b);
        });
    }

    private static SvgAttributeProperty transformList(String name, Function<SvgNode, String> get, BiConsumer<SvgNode, String> set) {
        return new SvgAttributeProperty(name, Type.TRANSFORMS, transforms(""), n -> transforms(get.apply(n)),
                (n, v) -> set.accept(n, ((Transforms) v).text));
    }

    private static int side(String name) {
        return switch (name) {
            case "x" -> 0;
            case "y" -> 1;
            case "width" -> 2;
            case "height" -> 3;
            default -> -1;
        };
    }

    private static String units(boolean boundingBox) {
        return boundingBox ? "objectBoundingBox" : "userSpaceOnUse";
    }

    private static String orEmpty(@Nullable String value) {
        return value == null ? "" : value;
    }

    private static float[] one(float value) {
        return new float[] {value};
    }

    private static float first(Object value, float otherwise) {
        return value instanceof float[] f && f.length > 0 ? f[0] : otherwise;
    }
}
