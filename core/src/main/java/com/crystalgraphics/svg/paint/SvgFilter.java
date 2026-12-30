package com.crystalgraphics.svg.paint;

import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.media.image.CgImages;
import com.crystalgraphics.media.image.gpu.CgImageTexture;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import javax.annotation.Nullable;
import com.crystalgraphics.api.vector.CgVectorPath;
import com.crystalgraphics.media.image.CgImage;
import com.crystalgraphics.svg.SvgLog;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.parse.SvgReader;
import com.crystalgraphics.svg.render.SvgPainter;
import java.util.HashSet;
import java.util.Set;

import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.paint.effect.CgFilter;
import com.crystalgraphics.api.canvas.CgVectorTiles;
import com.crystalgraphics.api.paint.effect.CgFilterGraph;

/**
 * {@code <filter>}: effects a shape or group names in {@code filter: url(#id)}, applied one after another to the
 * picture it draws.
 *
 * <pre>{@code
 * SvgFilter glow = new SvgFilter().setId("glow");
 * glow.append(new SvgFilterPrimitive("feGaussianBlur").attribute("stdDeviation", "3"));
 * defs.append(glow);
 * // .lamp { filter: url(#glow) drop-shadow(2px 2px 2px black); }
 * }</pre>
 *
 * <ul>
 *   <li>These primitives are drawn: {@code feGaussianBlur}, {@code feOffset}, {@code feFlood}, {@code feMerge},
 *       {@code feBlend}, {@code feComposite}, {@code feMorphology}, {@code feColorMatrix}, {@code feDropShadow},
 *       {@code feComponentTransfer}, {@code feTurbulence}, {@code feConvolveMatrix}, {@code feDisplacementMap},
 *       {@code feDiffuseLighting}, {@code feSpecularLighting}, {@code feTile} and {@code feImage} of a file or an element.
 *       Inputs are {@code SourceGraphic}, {@code SourceAlpha}, the one before, or a {@code result} by name; any other
 *       name reads the one before, as Chromium does.</li>
 *   <li>Each primitive works in its {@code color-interpolation-filters} space (linearRGB by default) and is cut to its
 *       {@code x y width height}; {@code primitiveUnits} makes lengths fractions of the shape's bounds.</li>
 *   <li>An {@code feImage} of a web address draws nothing, named once in a warning.</li>
 *   <li>The tag is {@code filter}.</li>
 * </ul>
 */
public final class SvgFilter extends SvgTypedNode<SvgFilter> {

    public static final String NAME = "filter";

    private static final Set<String> WARNED = new HashSet<>();

    /** The widest and tallest kernel of a feConvolveMatrix: svg_filter.shader's loops stop there. */
    private static final int MAX_KERNEL = 64;

    private float rx = -0.1f, ry = -0.1f, rw = 1.2f, rh = 1.2f;
    private boolean userSpace, primitiveBox, pending;
    private int viewportSides;

    /** A {@code <filter>} with no primitives yet. */
    public SvgFilter() {
        super(NAME);
    }

    /**
     * The filter region: {@code x y width height}, fractions of the shape's bounds ({@code -0.1 -0.1 1.2 1.2} by
     * default), or the {@code svg}'s units where {@code userSpace}. What a primitive draws outside it is cut.
     */
    public SvgFilter region(float x, float y, float width, float height, boolean userSpace) {
        rx = x;
        ry = y;
        rw = width;
        rh = height;
        this.userSpace = userSpace;
        repaint();
        return this;
    }

    /**
     * Which of the {@code userSpace} region's {@code x y width height} are fractions of the viewport, as
     * {@code x="-50%"} is: bit 0 is {@code x}, bit 3 {@code height}. Call after {@link #region}.
     *
     * <pre>{@code
     * filter.region(-0.5f, -0.5f, 2f, 2f, true).regionOfViewport(0b1111);
     * }</pre>
     */
    public SvgFilter regionOfViewport(int sides) {
        viewportSides = sides;
        return this;
    }

    /** The region for a shape whose bounds are {@code bounds} (null: the whole svg {@code vw} by {@code vh}), as x y w h. */
    public float[] regionFor(@Nullable CgVectorPath bounds, float vw, float vh) {
        if (userSpace || bounds == null || bounds.isEmpty()) {
            if (!userSpace) return new float[] {0f, 0f, vw, vh};
            int of = viewportSides;
            return new float[] {(of & 1) != 0 ? rx * vw : rx, (of & 2) != 0 ? ry * vh : ry,
                    (of & 4) != 0 ? rw * vw : rw, (of & 8) != 0 ? rh * vh : rh};
        }
        float bx = bounds.minX(), by = bounds.minY(), bw = bounds.maxX() - bx, bh = bounds.maxY() - by;
        return new float[] {bx + rx * bw, by + ry * bh, rw * bw, rh * bh};
    }

    /** Whether lengths and subregions on the primitives are fractions of the shape's bounds ({@code primitiveUnits}). */
    public SvgFilter primitiveBox(boolean objectBoundingBox) {
        primitiveBox = objectBoundingBox;
        repaint();
        return this;
    }

    private static boolean same(float[] a, float[] b) {
        for (int i = 0; i < 4; i++) if (Math.abs(a[i] - b[i]) > 1e-3f) return false;
        return true;
    }

    /** A length or fraction as written, a percentage of {@code whole}. */
    private static float length(@Nullable String text, float whole, float fallback) {
        if (text == null || text.isBlank()) return fallback;
        String t = text.trim();
        try {
            if (t.endsWith("%")) return Float.parseFloat(t.substring(0, t.length() - 1)) / 100f * whole;
            float[] n = SvgReader.numbersOf(t);
            return n.length > 0 ? n[0] : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * The graph its primitives make, as one filter step, for a shape of {@code bounds} (null: the whole {@code svg}, which
     * is {@code vw} by {@code vh}). Each primitive works in its own {@code color-interpolation-filters} space and is cut
     * to its subregion, as Chromium does.
     */
    public CgFilter compile(@Nullable CgVectorPath bounds, float vw, float vh) {
        CgFilterGraph.Builder g = CgFilterGraph.builder();
        pending = false;
        float[] region = regionFor(bounds, vw, vh);
        boolean box = primitiveBox && bounds != null && !bounds.isEmpty();
        float bx = box ? bounds.minX() : 0f, by = box ? bounds.minY() : 0f;
        float bw = box ? bounds.maxX() - bx : 1f, bh = box ? bounds.maxY() - by : 1f;
        float bd = (float) Math.sqrt((bw * bw + bh * bh) / 2f);
        Map<String, Integer> named = new HashMap<>();
        Map<Integer, float[]> rects = new HashMap<>();
        int previous = CgFilterGraph.SOURCE_GRAPHIC;
        boolean any = false;
        // The steps whose result can lie outside the region: the canvas adds room round it for what a filter spreads
        Set<Integer> spilt = new HashSet<>();
        boolean room = false;
        for (SvgNode child : children()) if (child instanceof SvgFilterPrimitive p) room |= SPREADS.contains(p.primitive());
        for (SvgNode child : children()) {
            if (!(child instanceof SvgFilterPrimitive p)) continue;
            g.space(p.svgStyle().linearRgb());
            int in = input(p.attribute("in"), previous, named, p);
            int in2 = input(p.attribute("in2"), previous, named, p);
            // The subregion: what the inputs cover, or the filter region; the attributes then move each side
            float[] sub = region.clone();
            String name = p.primitive();
            boolean generates = name.equals("feFlood") || name.equals("feImage") || name.equals("feTurbulence") || name.equals("feTile");
            if (!generates) {
                float[] a = rects.getOrDefault(in, region), b = name.equals("feMerge") || p.attribute("in2") != null
                        ? rects.getOrDefault(in2, region) : a;
                float x0 = Math.min(a[0], b[0]), y0 = Math.min(a[1], b[1]);
                float x1 = Math.max(a[0] + a[2], b[0] + b[2]), y1 = Math.max(a[1] + a[3], b[1] + b[3]);
                sub = new float[] {x0, y0, x1 - x0, y1 - y0};
            }
            boolean explicit = p.attribute("x") != null || p.attribute("y") != null || p.attribute("width") != null
                    || p.attribute("height") != null;
            if (explicit) {
                float whole = box ? 1f : vw, wholeY = box ? 1f : vh;
                float x = length(p.attribute("x"), whole, Float.NaN), y = length(p.attribute("y"), wholeY, Float.NaN);
                float w = length(p.attribute("width"), whole, Float.NaN), h = length(p.attribute("height"), wholeY, Float.NaN);
                if (!Float.isNaN(x)) sub[0] = box ? bx + x * bw : x;
                if (!Float.isNaN(y)) sub[1] = box ? by + y * bh : y;
                if (!Float.isNaN(w)) sub[2] = box ? w * bw : w;
                if (!Float.isNaN(h)) sub[3] = box ? h * bh : h;
            }
            float ux = box ? bw : 1f, uy = box ? bh : 1f;
            int made;
            switch (name) {
                case "feGaussianBlur" -> {
                    float[] s = p.numbers("stdDeviation");
                    float x = (s.length > 0 ? s[0] : 0f) * ux, y = (s.length > 1 ? s[1] : s.length > 0 ? s[0] : 0f) * uy;
                    made = x <= 0f && y <= 0f ? in : g.blur(in, Math.max(0f, x), Math.max(0f, y));
                }
                case "feOffset" -> made = g.offset(in, p.number("dx", 0f) * ux, p.number("dy", 0f) * uy);
                case "feFlood" -> made = g.flood(floodColor(p));
                case "feMerge" -> {
                    List<Integer> inputs = new ArrayList<>();
                    for (SvgNode node : p.children()) {
                        if (node instanceof SvgFilterPrimitive m && m.primitive().equals("feMergeNode")) {
                            inputs.add(input(m.attribute("in"), previous, named, p));
                        }
                    }
                    made = inputs.isEmpty() ? in : g.merge(inputs.stream().mapToInt(Integer::intValue).toArray());
                }
                case "feBlend" -> made = g.blend(in, in2, blendMode(p.attribute("mode")));
                case "feComposite" -> {
                    String operator = p.attribute("operator") == null ? "over" : p.attribute("operator");
                    switch (operator) {
                        case "arithmetic" -> made = g.arithmetic(in, in2, p.number("k1", 0f), p.number("k2", 0f), p.number("k3", 0f), p.number("k4", 0f));
                        case "lighter" -> made = g.composite(in, in2, CgFilterGraph.Operator.LIGHTER);
                        case "in" -> made = g.composite(in, in2, CgFilterGraph.Operator.IN);
                        case "out" -> made = g.composite(in, in2, CgFilterGraph.Operator.OUT);
                        case "atop" -> made = g.composite(in, in2, CgFilterGraph.Operator.ATOP);
                        case "xor" -> made = g.composite(in, in2, CgFilterGraph.Operator.XOR);
                        default -> made = g.composite(in, in2, CgFilterGraph.Operator.OVER);
                    }
                }
                case "feMorphology" -> {
                    float[] r = p.numbers("radius");
                    float rx = (r.length > 0 ? r[0] : 0f) * ux, ry = (r.length > 1 ? r[1] : r.length > 0 ? r[0] : 0f) * uy;
                    boolean erode = "erode".equals(p.attribute("operator"));
                    made = rx <= 0f && ry <= 0f ? in : g.morphology(in, erode ? -Math.max(rx, 1e-3f) : Math.max(rx, 0f), erode ? -Math.max(ry, 1e-3f) : Math.max(ry, 0f));
                }
                case "feColorMatrix" -> {
                    float[] m = colorMatrixOf(p);
                    made = m == null ? in : g.matrix(in, m);
                }
                case "feDropShadow" -> {
                    float[] s = p.numbers("stdDeviation");
                    float x = (s.length > 0 ? s[0] : 2f) * ux, y = (s.length > 1 ? s[1] : s.length > 0 ? s[0] : 2f) * uy;
                    made = g.dropShadow(in, p.number("dx", 2f) * ux, p.number("dy", 2f) * uy, x, y, 0f, floodColor(p));
                }
                case "feComponentTransfer" -> made = componentTransfer(g, in, p);
                case "feTurbulence" -> {
                    float[] f = p.numbers("baseFrequency");
                    float fx = f.length > 0 ? f[0] : 0f, fy = f.length > 1 ? f[1] : fx;
                    // A frequency is per unit: in a bounding box's units it is per box
                    made = g.turbulence(fx / ux, fy / uy, (int) p.number("numOctaves", 1f), p.number("seed", 0f),
                            "fractalNoise".equals(p.attribute("type")), "stitch".equals(p.attribute("stitchTiles")), sub);
                }
                case "feConvolveMatrix" -> {
                    float[] order = p.numbers("order");
                    int ox = order.length > 0 ? (int) order[0] : 3, oy = order.length > 1 ? (int) order[1] : ox;
                    float[] kernel = p.numbers("kernelMatrix");
                    if (ox < 1 || oy < 1 || ox > MAX_KERNEL || oy > MAX_KERNEL || kernel.length != ox * oy) {
                        // Chromium draws nothing for a filter primitive in error
                        made = g.flood(0x00000000);
                    } else {
                        float sum = 0f;
                        for (float k : kernel) sum += k;
                        String edge = p.attribute("edgeMode");
                        made = g.convolve(in, ox, oy, kernel, p.number("divisor", sum == 0f ? 1f : sum), p.number("bias", 0f),
                                (int) p.number("targetX", ox / 2), (int) p.number("targetY", oy / 2),
                                "wrap".equals(edge) ? 1 : "none".equals(edge) ? 2 : 0, "true".equals(p.attribute("preserveAlpha")));
                    }
                }
                case "feDisplacementMap" -> made = g.displace(in, in2, p.number("scale", 0f) * (box ? bd : 1f),
                        channelOf(p.attribute("xChannelSelector")), channelOf(p.attribute("yChannelSelector")));
                case "feDiffuseLighting", "feSpecularLighting" -> made = lighting(g, in, p, box, bx, by, bw, bh, bd);
                case "feTile" -> {
                    float[] from = rects.getOrDefault(in, region);
                    made = g.tile(in, from[0], from[1], from[2], from[3]);
                }
                case "feImage" -> made = image(g, p, sub);
                default -> {
                    warn(name, "it");
                    made = in;
                }
            }
            any = true;
            // What lies outside a step's subregion is cut there, and outside the filter's region once, at the end
            if (!same(sub, region)) made = g.crop(made, sub[0], sub[1], sub[2], sub[3]);
            else if (room && spills(name, p, in, in2, spilt)) spilt.add(made);
            rects.put(made, sub);
            previous = made;
            String result = p.attribute("result");
            if (result != null && !result.isBlank()) named.put(result.trim(), made);
        }
        // A filter with no step in it draws nothing, as SVG says
        if (!any && children().stream().noneMatch(SvgFilterPrimitive.class::isInstance)) {
            g.flood(0);
            return CgFilter.graph(g.build());
        }
        // What a graph of no node, or one that only passes the picture through, adds is nothing
        if (!any || previous < 0) return CgFilter.NONE;
        if (spilt.contains(previous)) g.crop(previous, region[0], region[1], region[2], region[3]);
        return CgFilter.graph(g.build());
    }

    /** The primitives that carry the picture past where it was. */
    private static final Set<String> SPREADS =
            Set.of("feGaussianBlur", "feOffset", "feDropShadow", "feMorphology", "feDisplacementMap");

    /** Whether a step can draw outside the region: it spreads, covers everything, or an input did. */
    private static boolean spills(String name, SvgFilterPrimitive p, int in, int in2, Set<Integer> spilt) {
        if (SPREADS.contains(name)) return true;
        return switch (name) {
            case "feFlood", "feTurbulence", "feTile", "feDiffuseLighting", "feSpecularLighting", "feComponentTransfer" -> true;
            case "feComposite" -> "in".equals(p.attribute("operator")) ? spilt.contains(in) && spilt.contains(in2) : true;
            default -> !spilt.isEmpty();
        };
    }

    /** Inputs the format has and no browser gives. */
    private static final Set<String> NOT_HERE = Set.of("BackgroundImage", "BackgroundAlpha", "FillPaint", "StrokePaint");

    private int input(String name, int previous, Map<String, Integer> named, SvgFilterPrimitive at) {
        if (name == null || name.isBlank()) return previous;
        return switch (name.trim()) {
            case "SourceGraphic" -> CgFilterGraph.SOURCE_GRAPHIC;
            case "SourceAlpha" -> CgFilterGraph.SOURCE_ALPHA;
            default -> {
                // A name nothing made, BackgroundImage and the paints among them, reads the result before it
                Integer found = named.get(name.trim());
                if (found == null && document() != null && !NOT_HERE.contains(name.trim())) {
                    document().missingResult(name.trim(), at.tag(), id());
                }
                yield found == null ? previous : found;
            }
        };
    }

    /** Whether the last {@link #compile} drew from a picture not yet made: draw again next frame. */
    public boolean pending() {
        return pending;
    }

    /** {@code feImage}: a file fitted into the subregion, or an element of this document drawn where it says. */
    private int image(CgFilterGraph.Builder g, SvgFilterPrimitive p, float[] sub) {
        String href = p.attribute("href") != null ? p.attribute("href") : p.attribute("xlink:href");
        if (href != null && href.startsWith("#")) {
            SvgNode named = document() == null ? null : document().find(href.substring(1));
            if (named == null) return g.flood(0x00000000);
            // Its own user space, moved to the subregion's corner as Blink places it; twice the units, so it stays
            // sharp at a moderate zoom
            var drawn = CgVectorTiles.element(named, 0f, 0f, sub[2], sub[3], (int) Math.ceil(sub[2] * 2f),
                    (int) Math.ceil(sub[3] * 2f));
            pending = drawn == null;
            return drawn == null ? g.flood(0x00000000) : g.premultipliedImage(drawn, sub[0], sub[1], sub[2], sub[3]);
        }
        if (href == null || href.contains("://")) {
            warn("feImage href=" + href, "a web address; it draws nothing");
            return g.flood(0x00000000);
        }
        CgImage image = CgImages.of(document() == null ? href : document().pictureHref(href)).loadNow(1 << 22);
        if (!image.ready() || image.width() <= 0 || image.height() <= 0) return g.flood(0x00000000);
        var texture = CgImageTexture.of(image).flat();
        if (texture == null) return g.flood(0x00000000);
        String aspect = p.attribute("preserveAspectRatio") == null ? "xMidYMid meet" : p.attribute("preserveAspectRatio");
        float[] f = SvgPainter.fit(0f, 0f, image.width(), image.height(), aspect, sub[0], sub[1], sub[2], sub[3]);
        return g.image(texture, f[0], f[1], image.width() * f[2], image.height() * f[3]);
    }

    private static int floodColor(SvgFilterPrimitive p) {
        var style = p.svgStyle();
        return SvgPainter.scaleAlpha(style.floodColor(), style.floodOpacity());
    }

    private static CgBlendMode blendMode(String mode) {
        return switch (mode == null ? "normal" : mode) {
            case "multiply" -> CgBlendMode.MULTIPLY;
            case "screen" -> CgBlendMode.SCREEN;
            case "darken" -> CgBlendMode.DARKEN;
            case "lighten" -> CgBlendMode.LIGHTEN;
            case "overlay" -> CgBlendMode.OVERLAY;
            case "color-dodge" -> CgBlendMode.COLOR_DODGE;
            case "color-burn" -> CgBlendMode.COLOR_BURN;
            case "hard-light" -> CgBlendMode.HARD_LIGHT;
            case "soft-light" -> CgBlendMode.SOFT_LIGHT;
            case "difference" -> CgBlendMode.DIFFERENCE;
            case "exclusion" -> CgBlendMode.EXCLUSION;
            case "hue" -> CgBlendMode.HUE;
            case "saturation" -> CgBlendMode.SATURATION;
            case "color" -> CgBlendMode.COLOR;
            case "luminosity" -> CgBlendMode.LUMINOSITY;
            default -> CgBlendMode.PREMULTIPLIED;
        };
    }

    private static float[] colorMatrixOf(SvgFilterPrimitive p) {
        String type = p.attribute("type") == null ? "matrix" : p.attribute("type");
        float[] v = p.numbers("values");
        return switch (type) {
            case "saturate" -> saturateMatrix(v.length > 0 ? Math.max(0f, v[0]) : 1f);
            case "hueRotate" -> hueMatrix(v.length > 0 ? v[0] : 0f);
            case "luminanceToAlpha" -> new float[] {
                    0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0.2125f, 0.7154f, 0.0721f, 0f, 0f};
            default -> v.length == 20 ? v : null;
        };
    }

    /** SVG's {@code saturate} matrix. */
    private static float[] saturateMatrix(float s) {
        return new float[] {
                0.213f + 0.787f * s, 0.715f - 0.715f * s, 0.072f - 0.072f * s, 0f, 0f,
                0.213f - 0.213f * s, 0.715f + 0.285f * s, 0.072f - 0.072f * s, 0f, 0f,
                0.213f - 0.213f * s, 0.715f - 0.715f * s, 0.072f + 0.928f * s, 0f, 0f,
                0f, 0f, 0f, 1f, 0f};
    }

    /** SVG's {@code hueRotate} matrix. */
    private static float[] hueMatrix(float degrees) {
        double r = Math.toRadians(degrees);
        float c = (float) Math.cos(r), s = (float) Math.sin(r);
        return new float[] {
                0.213f + c * 0.787f - s * 0.213f, 0.715f - c * 0.715f - s * 0.715f, 0.072f - c * 0.072f + s * 0.928f, 0f, 0f,
                0.213f - c * 0.213f + s * 0.143f, 0.715f + c * 0.285f + s * 0.140f, 0.072f - c * 0.072f - s * 0.283f, 0f, 0f,
                0.213f - c * 0.213f - s * 0.787f, 0.715f - c * 0.715f + s * 0.715f, 0.072f + c * 0.928f + s * 0.072f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f};
    }

    private static int channelOf(String name) {
        return switch (name == null ? "A" : name) {
            case "R" -> 0;
            case "G" -> 1;
            case "B" -> 2;
            default -> 3;
        };
    }

    private int componentTransfer(CgFilterGraph.Builder g, int in, SvgFilterPrimitive p) {
        CgFilterGraph.Transfer[] fns = {CgFilterGraph.Transfer.IDENTITY, CgFilterGraph.Transfer.IDENTITY,
                CgFilterGraph.Transfer.IDENTITY, CgFilterGraph.Transfer.IDENTITY};
        boolean any = false;
        for (SvgNode child : p.children()) {
            if (!(child instanceof SvgFilterPrimitive f)) continue;
            int row = switch (f.primitive()) {
                case "feFuncR" -> 0;
                case "feFuncG" -> 1;
                case "feFuncB" -> 2;
                case "feFuncA" -> 3;
                default -> -1;
            };
            if (row < 0) continue;
            String type = f.attribute("type") == null ? "identity" : f.attribute("type");
            fns[row] = switch (type) {
                case "table" -> new CgFilterGraph.Transfer(CgFilterGraph.TransferType.TABLE, f.numbers("tableValues"), 0f, 0f, 0f);
                case "discrete" -> new CgFilterGraph.Transfer(CgFilterGraph.TransferType.DISCRETE, f.numbers("tableValues"), 0f, 0f, 0f);
                case "linear" -> new CgFilterGraph.Transfer(CgFilterGraph.TransferType.LINEAR, new float[0],
                        f.number("slope", 1f), f.number("intercept", 0f), 0f);
                case "gamma" -> new CgFilterGraph.Transfer(CgFilterGraph.TransferType.GAMMA, new float[0],
                        f.number("amplitude", 1f), f.number("exponent", 1f), f.number("offset", 0f));
                default -> CgFilterGraph.Transfer.IDENTITY;
            };
            any |= fns[row] != CgFilterGraph.Transfer.IDENTITY;
        }
        return any ? g.transfer(in, fns[0], fns[1], fns[2], fns[3]) : in;
    }

    private int lighting(CgFilterGraph.Builder g, int in, SvgFilterPrimitive p, boolean box, float bx, float by, float bw,
                         float bh, float bd) {
        boolean specular = p.primitive().equals("feSpecularLighting");
        int rgb = p.svgStyle().lightingColor() & 0xFFFFFF;
        for (SvgNode child : p.children()) {
            if (!(child instanceof SvgFilterPrimitive l)) continue;
            float scale = p.number("surfaceScale", 1f);
            float constant = p.number(specular ? "specularConstant" : "diffuseConstant", 1f);
            float exponent = p.number("specularExponent", 1f);
            switch (l.primitive()) {
                case "feDistantLight" -> {
                    return g.light(in, specular, constant, exponent, scale, rgb, CgFilterGraph.LightType.DISTANT,
                            l.number("azimuth", 0f), l.number("elevation", 0f));
                }
                case "fePointLight" -> {
                    return g.light(in, specular, constant, exponent, scale, rgb, CgFilterGraph.LightType.POINT,
                            bx + l.number("x", 0f) * bw, by + l.number("y", 0f) * bh, l.number("z", 0f) * bd);
                }
                case "feSpotLight" -> {
                    return g.light(in, specular, constant, exponent, scale, rgb, CgFilterGraph.LightType.SPOT,
                            bx + l.number("x", 0f) * bw, by + l.number("y", 0f) * bh, l.number("z", 0f) * bd,
                            bx + l.number("pointsAtX", 0f) * bw, by + l.number("pointsAtY", 0f) * bh, l.number("pointsAtZ", 0f) * bd,
                            l.number("specularExponent", 1f),
                            !l.has("limitingConeAngle") ? -1f : Math.abs(l.number("limitingConeAngle", 0f)));
                }
                default -> {
                }
            }
        }
        warn(p.primitive(), "it without a light source");
        return in;
    }

    private static void warn(String what, String subject) {
        synchronized (WARNED) {
            if (WARNED.add(what)) SvgLog.warn("svg filter: {} is not drawn yet, leaving {} out", what, subject);
        }
    }

    /** The region as written, {@code x y width height}; see {@link #userSpace}. */
    public float[] region() {
        return new float[] {rx, ry, rw, rh};
    }

    /** Whether the region is in the {@code svg}'s units: {@code filterUnits="userSpaceOnUse"}. */
    public boolean userSpace() {
        return userSpace;
    }

    /** Whether {@code primitiveUnits} is {@code objectBoundingBox}. */
    public boolean primitiveBox() {
        return primitiveBox;
    }

    @Override
    public boolean drawn() {
        return false;
    }
}
