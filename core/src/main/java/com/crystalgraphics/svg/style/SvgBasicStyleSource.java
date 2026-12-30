package com.crystalgraphics.svg.style;

import java.util.function.BooleanSupplier;
import java.util.Locale;
import java.util.Collections;
import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.SvgLog;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.anim.SvgAnimatedProperty;
import com.crystalgraphics.svg.anim.SvgAnimation;
import com.crystalgraphics.svg.element.SvgForeignObject;
import com.crystalgraphics.svg.element.SvgStyleNode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.Nullable;

/**
 * Styles an SVG with no UI engine behind it: presentation attributes, {@code style=""}, {@code class} and the simple
 * rules of {@code <style>} (type, class and id selectors, descendant and child). What needs a cascade is skipped, and
 * named in <b>one</b> warning when the document is loaded.
 *
 * <pre>{@code
 * SvgDocument icon = SvgDocument.parse(text, new SvgBasicStyleSource());
 * }</pre>
 *
 * <ul>
 *   <li>Skipped: {@code var()}, {@code calc()}, {@code attr()}, {@code env()}, {@code light-dark()}; selectors beyond
 *       type, class, id and the two combinators; at-rules; {@code foreignObject}; SMIL animation; CSS filter functions
 *       and gradients; the individual {@code translate}, {@code rotate} and {@code scale} properties.</li>
 *   <li>A document with none of them loads silently. An SVG that is not valid fails by name, as it always did.</li>
 *   <li>One source serves any number of documents.</li>
 * </ul>
 */
public final class SvgBasicStyleSource implements SvgStyleSource {

    private static final Pattern CASCADE_ONLY = Pattern.compile("(?i)\\b(var|calc|calc-size|attr|env|min|max|clamp|light-dark)\\s*\\(");
    private static final Pattern CSS_FILTER = Pattern.compile("(?i)\\b(blur|brightness|contrast|drop-shadow|grayscale|hue-rotate|invert|opacity|saturate|sepia)\\s*\\(");
    private static final Pattern CSS_GRADIENT = Pattern.compile("(?i)\\b(repeating-)?(linear|radial|conic)-gradient\\s*\\(");
    private static final Set<String> CSS_ONLY_PROPERTIES = Set.of("translate", "rotate", "scale", "transition", "animation",
            "offset-path", "offset-distance", "offset-rotate", "container-type", "mix-blend-mode", "isolation");

    private static final class Sheets {
        int version = -1;
        final List<SvgBasicSheet.Rule> rules = new ArrayList<>();
    }

    private final Map<SvgDocument, Sheets> sheets = new WeakHashMap<>();
    private final Map<SvgDocument, Set<String>> found = new WeakHashMap<>();
    private final Set<SvgDocument> warned = Collections.newSetFromMap(new WeakHashMap<>());

    /** Whether something else draws what this skips, so there is nothing to warn of. */
    private final BooleanSupplier handled;

    /** A source that warns of what it skips. */
    public SvgBasicStyleSource() {
        this(() -> false);
    }

    /** A source that stays quiet while {@code handled} answers true. */
    public SvgBasicStyleSource(BooleanSupplier handled) {
        this.handled = handled;
    }

    /** What {@code document} was read to hold that this cannot give, by name; empty for one it draws whole. */
    public synchronized Set<String> missing(SvgDocument document) {
        Set<String> features = found.get(document);
        return features == null ? Set.of() : Set.copyOf(features);
    }

    @Override
    public SvgStyle styleOf(SvgNode node) {
        return new SvgCachedStyle(new SvgBasicStyle(node, this));
    }

    @Override
    @Nullable
    public SvgAnimatedProperty animated(String cssName) {
        return null;
    }

    /** Whether {@code value} holds a construct only a cascade resolves. */
    static boolean needsCascade(String value) {
        return CASCADE_ONLY.matcher(value).find();
    }

    /** The rules of every {@code <style>} in {@code document}, read again when the document restyles. */
    synchronized List<SvgBasicSheet.Rule> rules(SvgDocument document) {
        Sheets cached = sheets.computeIfAbsent(document, d -> new Sheets());
        if (cached.version != document.styleVersion()) {
            cached.rules.clear();
            cached.version = document.styleVersion();
            readSheets(document, document, cached.rules, new int[1]);
        }
        return cached.rules;
    }

    private void readSheets(SvgDocument document, SvgNode from, List<SvgBasicSheet.Rule> into, int[] order) {
        if (from instanceof SvgStyleNode style) {
            SvgBasicSheet sheet = SvgBasicSheet.parse(style.applied(), what -> {});
            for (SvgBasicSheet.Rule rule : sheet.rules()) into.add(rule);
        }
        for (SvgNode child : from.children()) readSheets(document, child, into, order);
    }

    @Override
    public synchronized void loaded(SvgDocument document) {
        Set<String> features = found.computeIfAbsent(document, d -> new LinkedHashSet<>());
        scan(document, features);
        if (!features.isEmpty() && !handled.getAsBoolean() && warned.add(document)) {
            SvgLog.warn("svg: this document uses {} that only CrystalGUI provides; they are skipped. Install CrystalGUI to draw them.",
                    String.join(", ", features));
        }
    }

    @Override
    public synchronized void skipped(SvgDocument document, String what) {
        if (warned.contains(document)) return;
        found.computeIfAbsent(document, d -> new LinkedHashSet<>()).add(what);
    }

    private void scan(SvgNode node, Set<String> features) {
        if (node instanceof SvgForeignObject) features.add("foreignObject");
        else if (node instanceof SvgAnimation) features.add("SMIL animation");
        else if (node instanceof SvgStyleNode style) SvgBasicSheet.parse(style.applied(), features::add).rules().forEach(rule -> {
            for (SvgBasicSheet.Declaration each : rule.declarations()) check(each.property(), each.value(), features);
        });
        for (SvgNode.Presentation each : node.presentations()) check(each.property(), each.css(), features);
        for (SvgBasicSheet.Declaration each : SvgBasicSheet.declarations(node.inlineStyle())) check(each.property(), each.value(), features);
        for (SvgNode child : node.children()) scan(child, features);
    }

    private static final Pattern VIEWPORT_UNIT = Pattern.compile("(?i)[0-9.](?:vw|vh|vmin|vmax)\\b");

    private static void check(String property, String value, Set<String> features) {
        Matcher m = CASCADE_ONLY.matcher(value);
        if (m.find()) features.add(m.group(1).toLowerCase(Locale.ROOT) + "()");
        if (property.equals("filter") && CSS_FILTER.matcher(value).find()) features.add("CSS filter functions");
        if (CSS_GRADIENT.matcher(value).find()) features.add("CSS gradients");
        if (CSS_ONLY_PROPERTIES.contains(property)) features.add("the " + property + " property");
        if (VIEWPORT_UNIT.matcher(value).find()) features.add("viewport units");
    }
}
