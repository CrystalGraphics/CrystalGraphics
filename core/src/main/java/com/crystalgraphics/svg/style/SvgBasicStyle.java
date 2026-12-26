package com.crystalgraphics.svg.style;

import com.crystalgraphics.svg.parse.SvgReader;
import com.crystalgraphics.svg.element.SvgUse;
import java.util.IdentityHashMap;
import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.render.SvgPainter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.Nullable;

import org.joml.Matrix4f;

import com.crystalgraphics.api.font.CgDefaultFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.paint.CgCssColors;
import com.crystalgraphics.api.paint.effect.CgFilter;
import com.crystalgraphics.api.vector.CgStrokeCap;
import com.crystalgraphics.api.vector.CgStrokeJoin;
import com.crystalgraphics.api.vector.CgVectorPath;
import com.crystalgraphics.svg.parse.SvgPathData;
import com.crystalgraphics.text.render.CgTextDraw;

/**
 * One node's style as the basic source reads it: its presentation attributes, the simple rules of the document's
 * {@code <style>} and its {@code style} attribute, with inheritance, in that order of weight.
 *
 * <pre>{@code
 * SvgStyle style = new SvgBasicStyleSource().styleOf(circle);
 * style.fill().argb();           // 0xFFFF0000 for fill="red"
 * style.strokeWidth(100f);       // 2 for stroke-width="2"
 * }</pre>
 *
 * <ul>
 *   <li>A value it cannot read ({@code var()}, {@code calc()}, an unknown keyword) is ignored, as the web ignores an
 *       invalid declaration: the property keeps its inherited or initial value.</li>
 *   <li>It resolves when asked and keeps the node's own declarations until the document restyles.</li>
 * </ul>
 */
final class SvgBasicStyle implements SvgStyle {

    private static final Pattern LENGTH = Pattern.compile("([+-]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?)(px|%|em|rem|pt|pc|mm|cm|in|q)?");
    private static final Pattern FUNCTION = Pattern.compile("([A-Za-z]+)\\s*\\(([^)]*)\\)");
    private static final Pattern URL = Pattern.compile("(?i)url\\(\\s*['\"]?([^#'\")\\s]*)#([^'\")\\s]+)['\"]?\\s*\\)");

    private final SvgNode node;
    private final SvgBasicStyleSource source;
    @Nullable
    private Map<String, String> own;
    @Nullable
    private CgFontFamily family;
    private int familyKey = -1;

    /** Where a {@code use}'s copy starts, for a style of one; else null. */
    @Nullable
    private final SvgNode copyRoot;
    @Nullable
    private Map<SvgNode, SvgStyle> instances;

    SvgBasicStyle(SvgNode node, SvgBasicStyleSource source) {
        this(node, source, null);
    }

    private SvgBasicStyle(SvgNode node, SvgBasicStyleSource source, @Nullable SvgNode copyRoot) {
        this.node = node;
        this.source = source;
        this.copyRoot = copyRoot;
    }

    @Override
    @Nullable
    public SvgStyle instance(SvgNode inside) {
        SvgDocument document = node.document();
        if (!(node instanceof SvgUse use) || document == null || source.rules(document).isEmpty()) return null;
        SvgNode target = document.find(use.href());
        if (target == null) return null;
        if (instances == null) instances = new IdentityHashMap<>();
        return instances.computeIfAbsent(inside, n -> new SvgCachedStyle(new SvgBasicStyle(n, source, target)));
    }

    /** The basic style of {@code node}, under its cache. */
    private static SvgBasicStyle basic(SvgNode node) {
        return (SvgBasicStyle) ((SvgCachedStyle) node.svgStyle()).inner();
    }

    // -- declarations

    /** This node's declarations, lowest weight first: presentation attributes, matching rules, the style attribute. */
    private Map<String, String> own() {
        Map<String, String> declared = own;
        if (declared != null) return declared;
        declared = new HashMap<>();
        for (SvgNode.Presentation each : node.presentations()) put(declared, each.property(), each.css());
        SvgDocument document = node.document();
        if (document != null) {
            List<SvgBasicSheet.Rule> matching = new ArrayList<>();
            for (SvgBasicSheet.Rule rule : source.rules(document)) if (rule.matches(node, copyRoot)) matching.add(rule);
            matching.sort((a, b) -> a.specificity() != b.specificity() ? Integer.compare(a.specificity(), b.specificity())
                    : Integer.compare(a.order(), b.order()));
            for (SvgBasicSheet.Rule rule : matching) {
                for (SvgBasicSheet.Declaration each : rule.declarations()) put(declared, each.property(), each.value());
            }
        }
        for (SvgBasicSheet.Declaration each : SvgBasicSheet.declarations(node.inlineStyle())) put(declared, each.property(), each.value());
        own = declared;
        return declared;
    }

    /** Files one declaration under the property it sets: {@code fill} is a colour or a server, by what it holds. */
    private static void put(Map<String, String> into, String property, String value) {
        if (SvgBasicStyleSource.needsCascade(value)) return;
        switch (property) {
            case "fill", "stroke" -> {
                Matcher url = URL.matcher(value);
                if (url.find()) {
                    into.put(property + "-server", referred(url));
                    String rest = value.substring(url.end()).trim();
                    // With no colour after it, a name nothing has paints nothing
                    into.put(property + "-color", rest.isEmpty() ? "none" : rest);
                } else {
                    into.put(property + "-server", value.trim().equalsIgnoreCase("inherit") ? "inherit" : "none");
                    into.put(property + "-color", value);
                }
            }
            case "fill-color", "stroke-color" -> into.put(property, value);
            case "fill-image", "stroke-image" -> into.put(property.substring(0, property.indexOf('-')) + "-server", value);
            case "marker" -> {
                into.put("marker-start", value);
                into.put("marker-mid", value);
                into.put("marker-end", value);
            }
            default -> into.put(property, value);
        }
    }

    private static boolean inherited(String property) {
        return switch (property) {
            case "fill-color", "fill-server", "stroke-color", "stroke-server", "fill-opacity", "stroke-opacity", "fill-rule",
                 "stroke-width", "stroke-linecap", "stroke-linejoin", "stroke-miterlimit", "stroke-dasharray",
                 "stroke-dashoffset", "visibility", "color", "pointer-events", "paint-order", "marker-start", "marker-mid",
                 "marker-end", "text-anchor", "letter-spacing", "word-spacing", "font-size", "font-weight", "color-interpolation-filters", "shape-rendering",
                 "image-rendering", "color-interpolation", "direction", "white-space" -> true;
            default -> false;
        };
    }

    @Override
    public boolean declares(Inherited property) {
        for (String name : switch (property) {
            case COLOR -> new String[] {"color"};
            case FILL -> new String[] {"fill-color", "fill-server"};
            case STROKE -> new String[] {"stroke-color", "stroke-server"};
            case FILL_OPACITY -> new String[] {"fill-opacity"};
            case STROKE_OPACITY -> new String[] {"stroke-opacity"};
            case FILL_RULE -> new String[] {"fill-rule"};
            case CLIP_RULE -> new String[] {"clip-rule"};
            case STROKE_WIDTH -> new String[] {"stroke-width"};
            case LINE_CAP -> new String[] {"stroke-linecap"};
            case LINE_JOIN -> new String[] {"stroke-linejoin"};
            case MITER_LIMIT -> new String[] {"stroke-miterlimit"};
            case DASHES -> new String[] {"stroke-dasharray"};
            case DASH_OFFSET -> new String[] {"stroke-dashoffset"};
            case PAINT_ORDER -> new String[] {"paint-order"};
            case VISIBILITY -> new String[] {"visibility"};
            case POINTER_EVENTS -> new String[] {"pointer-events"};
            case MARKER_START -> new String[] {"marker-start"};
            case MARKER_MID -> new String[] {"marker-mid"};
            case MARKER_END -> new String[] {"marker-end"};
            case TEXT_ANCHOR -> new String[] {"text-anchor"};
            case LETTER_SPACING -> new String[] {"letter-spacing"};
            case WORD_SPACING -> new String[] {"word-spacing"};
            case DOMINANT_BASELINE -> new String[] {"dominant-baseline"};
            case SHAPE_RENDERING -> new String[] {"shape-rendering"};
            case IMAGE_RENDERING -> new String[] {"image-rendering"};
            case COLOR_INTERPOLATION -> new String[] {"color-interpolation"};
            case FONT -> new String[] {"font-size", "font-weight", "font-family", "font-style"};
        }) {
            if (own().containsKey(name)) return true;
        }
        return false;
    }

    /** The value of {@code property} for this node: its own, else the nearest ancestor's where it inherits. */
    @Nullable
    String value(String property) {
        String mine = own().get(property);
        if (mine != null && !mine.equalsIgnoreCase("inherit")) return mine;
        SvgNode up = node.parent();
        if (up == null || !(mine != null || inherited(property))) return null;
        return basic(up).value(property);
    }

    /** The id of a paint server; {@code none} is what a colour leaves, so that no parent's is inherited. */
    private String server(String property) {
        String id = value(property);
        return id == null || id.equalsIgnoreCase("none") ? null : id;
    }

    private String keyword(String property, String initial) {
        String v = value(property);
        return v == null ? initial : v.trim().toLowerCase(Locale.ROOT);
    }

    // -- value readers

    /** A length against {@code reference}, or NaN where it is not one this source reads. */
    private float length(@Nullable String text, float reference, float initial) {
        if (text == null) return initial;
        Matcher m = LENGTH.matcher(text.trim().toLowerCase(Locale.ROOT));
        if (!m.matches()) return initial;
        float n = Float.parseFloat(m.group(1));
        String unit = m.group(2) == null ? "px" : m.group(2);
        return switch (unit) {
            case "%" -> n / 100f * reference;
            case "em", "rem" -> n * fontSize();
            case "pt" -> n * 4f / 3f;
            case "pc" -> n * 16f;
            case "mm" -> n * 96f / 25.4f;
            case "cm" -> n * 96f / 2.54f;
            case "in" -> n * 96f;
            case "q" -> n * 96f / 101.6f;
            default -> n;
        };
    }

    private float number(String property, float initial) {
        String v = value(property);
        if (v == null) return initial;
        try {
            String t = v.trim();
            return t.endsWith("%") ? Float.parseFloat(t.substring(0, t.length() - 1)) / 100f : Float.parseFloat(t);
        } catch (NumberFormatException wrong) {
            return initial;
        }
    }

    private float unit(String property) {
        return Math.max(0f, Math.min(1f, number(property, 1f)));
    }

    private int color(@Nullable String text, int initial) {
        if (text == null) return initial;
        String t = text.trim();
        if (t.equalsIgnoreCase("none")) return 0;
        if (t.equalsIgnoreCase("currentcolor")) return currentColor();
        Integer parsed = CgCssColors.parse(t);
        return parsed == null ? initial : parsed;
    }

    /** What a {@code url()} names: an id, or {@code file.svg#id}. */
    private static String referred(Matcher url) {
        return url.group(1).isEmpty() ? url.group(2) : url.group(1) + '#' + url.group(2);
    }

    @Nullable
    private static String urlId(@Nullable String text) {
        if (text == null) return null;
        Matcher m = URL.matcher(text);
        return m.find() ? referred(m) : null;
    }

    float fontSize() {
        String v = own().get("font-size");
        SvgNode up = node.parent();
        float parent = up == null ? 16f : basic(up).fontSize();
        if (v == null || v.equalsIgnoreCase("inherit")) return parent;
        Matcher m = LENGTH.matcher(v.trim().toLowerCase(Locale.ROOT));
        if (!m.matches()) return parent;
        float n = Float.parseFloat(m.group(1));
        String unit = m.group(2) == null ? "px" : m.group(2);
        return switch (unit) {
            case "%", "em" -> unit.equals("%") ? n / 100f * parent : n * parent;
            case "rem" -> n * 16f;
            case "pt" -> n * 4f / 3f;
            case "pc" -> n * 16f;
            case "mm" -> n * 96f / 25.4f;
            case "cm" -> n * 96f / 2.54f;
            case "in" -> n * 96f;
            default -> n;
        };
    }

    // -- SvgStyle: the node

    @Override
    public boolean rtl() {
        return keyword("direction", "ltr").equals("rtl");
    }

    @Override
    public boolean bidiOverride() {
        return own().getOrDefault("unicode-bidi", "").trim().toLowerCase(Locale.ROOT).endsWith("override");
    }

    @Override
    public boolean preservesSpace() {
        String v = keyword("white-space", "normal");
        return v.startsWith("pre") || v.equals("break-spaces");
    }

    @Override
    public boolean crispEdges() {
        String v = keyword("shape-rendering", "auto");
        return v.equals("crispedges") || v.equals("optimizespeed");
    }

    @Override
    public boolean pixelated() {
        String v = keyword("image-rendering", "auto");
        return v.equals("pixelated") || v.equals("crisp-edges") || v.equals("optimizespeed");
    }

    @Override
    public boolean linearColor() {
        return keyword("color-interpolation", "srgb").equals("linearrgb");
    }

    @Override
    @Nullable
    public Boolean maskAlpha() {
        String v = own().get("mask-mode");
        return v == null ? null : v.trim().equalsIgnoreCase("alpha") ? Boolean.TRUE : v.trim().equalsIgnoreCase("luminance") ? Boolean.FALSE : null;
    }

    /** No pictures or gradients without a UI engine. */
    @Override
    @Nullable
    public List<SvgMaskLayer> maskLayers(float[] fill, float[] stroke) {
        return List.of();
    }

    @Override
    public boolean hidden() {
        return "none".equals(own().getOrDefault("display", "").trim().toLowerCase(Locale.ROOT));
    }

    @Override
    public boolean visible() {
        String v = keyword("visibility", "visible");
        return !v.equals("hidden") && !v.equals("collapse");
    }

    @Override
    public float opacity() {
        String v = own().get("opacity");
        if (v == null) return 1f;
        try {
            String t = v.trim();
            float n = t.endsWith("%") ? Float.parseFloat(t.substring(0, t.length() - 1)) / 100f : Float.parseFloat(t);
            return Math.max(0f, Math.min(1f, n));
        } catch (NumberFormatException wrong) {
            return 1f;
        }
    }

    @Override
    @Nullable
    public Matrix4f transform(@Nullable CgVectorPath geometry, float vw, float vh) {
        String text = own().get("transform");
        if (text == null || text.trim().equalsIgnoreCase("none")) return null;
        Matrix4f m = transformOf(text);
        if (m == null) return null;
        String space = own().getOrDefault("transform-box", "view-box").trim().toLowerCase(Locale.ROOT);
        boolean fill = (space.equals("fill-box") || space.equals("stroke-box")) && geometry != null && !geometry.isEmpty();
        float bx = fill ? geometry.minX() : 0f, by = fill ? geometry.minY() : 0f;
        float bw = fill ? geometry.maxX() - geometry.minX() : vw, bh = fill ? geometry.maxY() - geometry.minY() : vh;
        float[] origin = origin(bw, bh);
        return new Matrix4f().translate(bx + origin[0], by + origin[1], 0f).mul(m).translate(-origin[0] - bx, -origin[1] - by, 0f);
    }

    @Override
    public boolean ownBox() {
        String space = own().get("transform-box");
        return space != null && own().containsKey("transform") && space.trim().toLowerCase(Locale.ROOT).matches("(fill|stroke)-box");
    }

    /** {@code transform-origin}: two lengths or keywords, {@code 0 0} where unwritten (the SVG initial). */
    private float[] origin(float bw, float bh) {
        String v = own().get("transform-origin");
        if (v == null) return new float[] {0f, 0f};
        String[] parts = v.trim().toLowerCase(Locale.ROOT).split("\\s+");
        float x = axis(parts[0], bw, true), y = axis(parts.length > 1 ? parts[1] : "center", bh, false);
        return new float[] {x, y};
    }

    private float axis(String part, float size, boolean horizontal) {
        return switch (part) {
            case "left", "top" -> 0f;
            case "right", "bottom" -> size;
            case "center" -> size / 2f;
            default -> length(part, size, 0f);
        };
    }

    /** A CSS {@code transform} list as one matrix, or null where nothing in it is read. */
    @Nullable
    private Matrix4f transformOf(String list) {
        Matrix4f m = new Matrix4f();
        boolean any = false;
        Matcher found = FUNCTION.matcher(list);
        while (found.find()) {
            String name = found.group(1);
            String[] args = found.group(2).trim().split("\\s*,\\s*|\\s+");
            switch (name) {
                case "translate" -> m.translate(length(args[0], 0f, 0f), args.length > 1 ? length(args[1], 0f, 0f) : 0f, 0f);
                case "translateX" -> m.translate(length(args[0], 0f, 0f), 0f, 0f);
                case "translateY" -> m.translate(0f, length(args[0], 0f, 0f), 0f);
                case "scale" -> m.scale(num(args[0], 1f), args.length > 1 ? num(args[1], 1f) : num(args[0], 1f), 1f);
                case "scaleX" -> m.scale(num(args[0], 1f), 1f, 1f);
                case "scaleY" -> m.scale(1f, num(args[0], 1f), 1f);
                case "rotate" -> m.rotateZ(SvgReader.angleOf(args[0]));
                case "skewX" -> m.mul(new Matrix4f().m10((float) Math.tan(SvgReader.angleOf(args[0]))));
                case "skewY" -> m.mul(new Matrix4f().m01((float) Math.tan(SvgReader.angleOf(args[0]))));
                case "matrix" -> {
                    if (args.length < 6) continue;
                    m.mul(new Matrix4f().m00(num(args[0], 1f)).m01(num(args[1], 0f)).m10(num(args[2], 0f))
                            .m11(num(args[3], 1f)).m30(num(args[4], 0f)).m31(num(args[5], 0f)));
                }
                default -> {
                    continue;
                }
            }
            any = true;
        }
        return any ? m : null;
    }

    private static float num(String text, float initial) {
        try {
            return Float.parseFloat(text.trim());
        } catch (NumberFormatException wrong) {
            return initial;
        }
    }

    @Override
    public SvgPointerEvents pointerEvents() {
        try {
            return SvgPointerEvents.valueOf(keyword("pointer-events", "auto").toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException unknown) {
            return SvgPointerEvents.AUTO;
        }
    }

    @Override
    public int currentColor() {
        String v = value("color");
        if (v == null || v.trim().equalsIgnoreCase("currentcolor")) return 0xFF000000;
        Integer parsed = CgCssColors.parse(v);
        return parsed == null ? 0xFF000000 : parsed;
    }

    // -- geometry

    @Override
    public float x(float vw) {
        return length(own().get("x"), vw, 0f);
    }

    @Override
    public float y(float vh) {
        return length(own().get("y"), vh, 0f);
    }

    @Override
    public float cx(float vw) {
        return length(own().get("cx"), vw, 0f);
    }

    @Override
    public float cy(float vh) {
        return length(own().get("cy"), vh, 0f);
    }

    @Override
    public float r(float diagonal) {
        return length(own().get("r"), diagonal, 0f);
    }

    @Override
    public float rx(float vw) {
        return length(own().get("rx"), vw, Float.NaN);
    }

    @Override
    public float ry(float vh) {
        return length(own().get("ry"), vh, Float.NaN);
    }

    @Override
    public Size width() {
        return size(own().get("width"));
    }

    @Override
    public Size height() {
        return size(own().get("height"));
    }

    private Size size(@Nullable String text) {
        if (text == null || text.trim().equalsIgnoreCase("auto")) return new Size(Size.Kind.AUTO, 0f);
        String t = text.trim();
        if (t.endsWith("%")) {
            float n = length(t, 100f, Float.NaN);
            return Float.isNaN(n) ? new Size(Size.Kind.AUTO, 0f) : new Size(Size.Kind.PERCENT, n / 100f);
        }
        float n = length(t, 0f, Float.NaN);
        return Float.isNaN(n) ? new Size(Size.Kind.AUTO, 0f) : new Size(Size.Kind.LENGTH, n);
    }

    @Override
    public CgVectorPath path() {
        String d = own().get("d");
        if (d == null) return CgVectorPath.EMPTY;
        Matcher m = Pattern.compile("(?is)path\\(\\s*(?:\"([^\"]*)\"|'([^']*)')\\s*\\)").matcher(d.trim());
        if (!m.matches()) return CgVectorPath.EMPTY;
        return SvgPathData.parse(m.group(1) != null ? m.group(1) : m.group(2));
    }

    @Override
    public float pathLength() {
        return number("path-length", Float.NaN);
    }

    // -- paint

    @Override
    public Paint fill() {
        return new Paint(color(value("fill-color"), 0xFF000000), server("fill-server"), isCurrent(value("fill-color")));
    }

    @Override
    public Paint stroke() {
        return new Paint(color(value("stroke-color"), 0), server("stroke-server"), isCurrent(value("stroke-color")));
    }

    private static boolean isCurrent(@Nullable String text) {
        return text != null && text.trim().equalsIgnoreCase("currentcolor");
    }

    @Override
    public float fillOpacity() {
        return unit("fill-opacity");
    }

    @Override
    public float strokeOpacity() {
        return unit("stroke-opacity");
    }

    @Override
    public boolean evenOdd() {
        return keyword("fill-rule", "nonzero").equals("evenodd");
    }

    @Override
    public float strokeWidth(float diagonal) {
        return length(value("stroke-width"), diagonal, 1f);
    }

    @Override
    public CgStrokeCap lineCap() {
        return switch (keyword("stroke-linecap", "butt")) {
            case "round" -> CgStrokeCap.ROUND;
            case "square" -> CgStrokeCap.SQUARE;
            default -> CgStrokeCap.BUTT;
        };
    }

    @Override
    public CgStrokeJoin lineJoin() {
        return switch (keyword("stroke-linejoin", "miter")) {
            case "round" -> CgStrokeJoin.ROUND;
            case "bevel" -> CgStrokeJoin.BEVEL;
            default -> CgStrokeJoin.MITER;
        };
    }

    @Override
    public float miterLimit() {
        return number("stroke-miterlimit", 4f);
    }

    @Override
    public float[] dashes(float diagonal) {
        String v = value("stroke-dasharray");
        if (v == null || v.trim().equalsIgnoreCase("none")) return new float[0];
        String[] parts = v.trim().split("\\s*,\\s*|\\s+");
        float[] out = new float[parts.length];
        float sum = 0f;
        for (int i = 0; i < parts.length; i++) {
            out[i] = length(parts[i], diagonal, Float.NaN);
            if (Float.isNaN(out[i]) || out[i] < 0f) return new float[0];
            sum += out[i];
        }
        if (sum <= 0f) return new float[0];
        if (out.length % 2 == 0) return out;
        float[] twice = new float[out.length * 2];
        System.arraycopy(out, 0, twice, 0, out.length);
        System.arraycopy(out, 0, twice, out.length, out.length);
        return twice;
    }

    @Override
    public float dashOffset(float diagonal) {
        return length(value("stroke-dashoffset"), diagonal, 0f);
    }

    @Override
    public boolean strokeFirst() {
        String v = value("paint-order");
        if (v == null || v.trim().equalsIgnoreCase("normal")) return false;
        for (String token : v.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
            if (token.equals("fill")) return false;
            if (token.equals("stroke")) return true;
        }
        return false;
    }

    @Override
    public boolean nonScalingStroke() {
        return "non-scaling-stroke".equals(own().getOrDefault("vector-effect", "").trim().toLowerCase(Locale.ROOT));
    }

    @Override
    public boolean clipEvenOdd() {
        return keyword("clip-rule", "nonzero").equals("evenodd");
    }

    @Override
    @Nullable
    public CgBlendMode blendMode() {
        String value = own().getOrDefault("mix-blend-mode", "").trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty() || value.equals("normal")) return null;
        try {
            return CgBlendMode.valueOf(value.replace('-', '_').toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    @Override
    public boolean isolated() {
        return "isolate".equals(own().getOrDefault("isolation", "").trim().toLowerCase(Locale.ROOT));
    }

    @Override
    public boolean overflowVisible() {
        String value = own().getOrDefault("overflow", "").trim().toLowerCase(Locale.ROOT);
        return value.equals("visible") || value.equals("auto");
    }

    // -- references

    @Override
    @Nullable
    public String clipPathId() {
        return urlId(own().get("clip-path"));
    }

    @Override
    @Nullable
    public String maskId() {
        return urlId(own().get("mask"));
    }

    @Override
    @Nullable
    public String markerStart() {
        return urlId(value("marker-start"));
    }

    @Override
    @Nullable
    public String markerMid() {
        return urlId(value("marker-mid"));
    }

    @Override
    @Nullable
    public String markerEnd() {
        return urlId(value("marker-end"));
    }

    @Override
    public Filters filter() {
        List<String> ids = new ArrayList<>();
        String v = own().get("filter");
        if (v != null) {
            Matcher m = URL.matcher(v);
            while (m.find()) ids.add(referred(m));
        }
        return new Filters() {
            @Override
            public boolean isNone() {
                return ids.isEmpty();
            }

            @Override
            public CgFilter toCg(int currentColor, Function<String, CgFilter> byId) {
                CgFilter filter = CgFilter.NONE;
                for (String id : ids) filter = filter.then(byId.apply(id));
                return filter;
            }

            @Override
            public List<String> references() {
                return ids;
            }
        };
    }

    // -- text

    @Override
    public TextAnchor textAnchor() {
        return switch (keyword("text-anchor", "start")) {
            case "middle" -> TextAnchor.MIDDLE;
            case "end" -> TextAnchor.END;
            default -> TextAnchor.START;
        };
    }

    @Override
    public float letterSpacing() {
        return length(value("letter-spacing"), fontSize(), 0f);
    }

    @Override
    public float wordSpacing() {
        return length(value("word-spacing"), fontSize(), 0f);
    }

    @Override
    @Nullable
    public String alignmentBaseline() {
        return own().get("alignment-baseline");
    }

    @Override
    @Nullable
    public String baselineShift() {
        return own().get("baseline-shift");
    }

    @Override
    public Baseline dominantBaseline() {
        return switch (own().getOrDefault("dominant-baseline", "auto").trim().toLowerCase(Locale.ROOT)) {
            case "text-bottom" -> Baseline.TEXT_BOTTOM;
            case "alphabetic" -> Baseline.ALPHABETIC;
            case "ideographic" -> Baseline.IDEOGRAPHIC;
            case "middle" -> Baseline.MIDDLE;
            case "central" -> Baseline.CENTRAL;
            case "mathematical" -> Baseline.MATHEMATICAL;
            case "hanging" -> Baseline.HANGING;
            case "text-top" -> Baseline.TEXT_TOP;
            default -> Baseline.AUTO;
        };
    }

    @Override
    public void applyText(CgTextDraw draw, CgFontFamily face) {
        draw.targetPx(Math.max(1, Math.round(fontSize()))).color(SvgPainter.scaleAlpha(fill().argb(), fillOpacity()));
    }

    @Override
    public CgFontFamily font() {
        int px = Math.max(1, Math.round(fontSize()));
        boolean bold = isBold();
        int key = px * 2 + (bold ? 1 : 0);
        if (family == null || familyKey != key) {
            family = CgFontFamily.of(bold ? CgDefaultFont.bold(px) : CgDefaultFont.regular(px));
            familyKey = key;
        }
        return family;
    }

    private boolean isBold() {
        String w = keyword("font-weight", "normal");
        if (w.equals("bold") || w.equals("bolder")) return true;
        try {
            return Integer.parseInt(w) >= 600;
        } catch (NumberFormatException no) {
            return false;
        }
    }

    @Override
    public int decorations() {
        int lines = 0;
        for (SvgNode at = node; at != null; at = at.parent()) {
            Map<String, String> own = basic(at).own();
            String written = own.getOrDefault("text-decoration-line", own.get("text-decoration"));
            if (written == null) continue;
            String lower = written.toLowerCase(Locale.ROOT);
            if (lower.contains("underline")) lines |= UNDERLINE;
            if (lower.contains("overline")) lines |= OVERLINE;
            if (lower.contains("line-through")) lines |= LINE_THROUGH;
        }
        return lines;
    }

    @Override
    public boolean textHidden() {
        return false;
    }

    // -- servers, filters, masks

    @Override
    public int stopColor() {
        return color(own().get("stop-color"), 0xFF000000);
    }

    @Override
    public float stopOpacity() {
        return opacityOf(own().get("stop-opacity"));
    }

    @Override
    public int floodColor() {
        return color(own().get("flood-color"), 0xFF000000);
    }

    @Override
    public float floodOpacity() {
        return opacityOf(own().get("flood-opacity"));
    }

    @Override
    public int lightingColor() {
        return color(own().get("lighting-color"), 0xFFFFFFFF);
    }

    @Override
    public boolean linearRgb() {
        return !keyword("color-interpolation-filters", "linearrgb").equals("srgb");
    }

    @Override
    public boolean alphaMask() {
        return "alpha".equals(own().getOrDefault("mask-type", "").trim().toLowerCase(Locale.ROOT));
    }

    private static float opacityOf(@Nullable String v) {
        if (v == null) return 1f;
        try {
            String t = v.trim();
            float n = t.endsWith("%") ? Float.parseFloat(t.substring(0, t.length() - 1)) / 100f : Float.parseFloat(t);
            return Math.max(0f, Math.min(1f, n));
        } catch (NumberFormatException wrong) {
            return 1f;
        }
    }
}
