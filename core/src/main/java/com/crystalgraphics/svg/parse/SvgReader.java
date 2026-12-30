package com.crystalgraphics.svg.parse;

import java.util.IdentityHashMap;
import java.util.Collections;
import java.util.Arrays;
import javax.xml.XMLConstants;
import com.crystalgraphics.svg.SvgUnits;
import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.SvgInfo;
import com.crystalgraphics.svg.SvgLog;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.anim.SvgAnimation;
import com.crystalgraphics.svg.element.SvgDefs;
import com.crystalgraphics.svg.element.SvgForeignObject;
import com.crystalgraphics.svg.element.SvgGroup;
import com.crystalgraphics.svg.element.SvgImage;
import com.crystalgraphics.svg.element.SvgShape;
import com.crystalgraphics.svg.element.SvgStyleNode;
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
import com.crystalgraphics.svg.style.SvgStyleSource;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.Nullable;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Reads SVG text into an {@link SvgDocument} and the nodes inside it: what {@link SvgDocument#parse} does.
 *
 * <ul>
 *   <li>An attribute that is style ({@code fill}, {@code stroke-width}, {@code transform}, {@code d}, {@code cx}...)
 *       becomes a presentation attribute: a rule of no specificity before every rule of a sheet, so a sheet's own rule
 *       beats it. A bare number is pixels. {@code style="..."} is inline.</li>
 *   <li>{@code fill} and {@code stroke} are this engine's {@code fill-color} and {@code stroke-color}; {@code none} is
 *       {@code transparent}.</li>
 *   <li>{@code transform} is SVG's list: {@code rotate(30 50 50)}, {@code translate(10,20)} and the rest, with no
 *       units.</li>
 *   <li>An element this engine has not got is skipped, with what is inside it, and named once in a warning.</li>
 *   <li>Entities a document type declares itself are expanded, except in a file from outside the game; nothing it
 *       names outside the text is fetched.</li>
 * </ul>
 */
public final class SvgReader {

    private static final Pattern NUMBER = Pattern.compile("[+-]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?");
    private static final Pattern FUNCTION = Pattern.compile("([A-Za-z]+)\\s*\\(([^)]*)\\)");
    private static final Set<String> LENGTHS = Set.of("x", "y", "cx", "cy", "r", "rx", "ry", "width", "height",
            "stroke-width", "stroke-dashoffset", "font-size", "letter-spacing", "word-spacing", "baseline-shift");

    /** An XML parser feature name, which looks like an address and is not one. */
    private static final String APACHE = "http:" + "//apache.org/xml/features/";
    private static final String DOCTYPE_FEATURE = APACHE + "disallow-doctype-decl";

    private final Set<String> warned = new HashSet<>();

    private SvgReader() {
    }

    /** The {@code svg} {@code text} holds, or null where it is not SVG or not well formed. */
    @Nullable
    public static SvgDocument parse(String text, SvgStyleSource source) {
        return parse(text, source, null);
    }

    /** As {@link #parse}, the warning naming the file {@code name} the text is from. */
    @Nullable
    public static SvgDocument parse(String text, SvgStyleSource source, @Nullable String name) {
        try {
            return parseStrict(text, source, Integer.MAX_VALUE, Integer.MAX_VALUE);
        } catch (Exception wrong) {
            String where = name == null ? "" : name + ": ";
            if (wrong instanceof SAXParseException at && at.getLineNumber() > 0) where += "line " + at.getLineNumber() + ": ";
            SvgLog.warn("svg is not well formed: {}{}", where, wrong.getMessage());
            return null;
        }
    }

    /**
     * As {@link #parse} but a document that is not SVG or not well formed throws, naming why, and one of more than
     * {@code maxElements} elements or nested deeper than {@code maxDepth} is refused: what a file from outside is read with.
     */
    @Nullable
    public static SvgDocument parseStrict(String text, SvgStyleSource source, int maxElements, int maxDepth) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        // A DOCTYPE is read (W3C's files carry one), but nothing it names is fetched
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature(DOCTYPE_FEATURE, false);
        factory.setFeature("http:" + "//xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http:" + "//xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature(APACHE + "nonvalidating/load-external-dtd", false);
        factory.setXIncludeAware(false);
        // A file's own entities are expanded, as a browser does; one from outside the game gets none
        factory.setExpandEntityReferences(maxElements == Integer.MAX_VALUE);
        DocumentBuilder builder = factory.newDocumentBuilder();
        // The default handler prints to the console as well as throwing
        builder.setErrorHandler(new DefaultHandler());
        Document document = builder.parse(new InputSource(new StringReader(text)));
        Element root = document.getDocumentElement();
        if (!"svg".equals(root.getLocalName())) {
            throw new IllegalArgumentException("the document's root is '" + root.getLocalName() + "', not svg");
        }
        number(root);
        SvgReader reader = new SvgReader();
        reader.maxElements = maxElements;
        reader.outside = maxElements != Integer.MAX_VALUE;
        reader.maxDepth = maxDepth;
        SvgDocument read = ((SvgDocument) reader.read(root, true)).source(source);
        source.loaded(read);
        return read;
    }

    private int maxElements = Integer.MAX_VALUE, maxDepth = Integer.MAX_VALUE, elements, depth;
    /** Whether the file is from outside the game, whose CSS names no resource. */
    private boolean outside;
    /** The runs that keep their spaces, under {@code xml:space="preserve"}. */
    private final Set<SvgText> preserving = Collections.newSetFromMap(new IdentityHashMap<>());

    /** An attribute marking an element that was added to the text before it was read, which the file does not have. */
    public static final String ADDED = "data-cg-added";

    private static final String SOURCE_INDEX = "cg-source-index";

    /** Each element of the file, numbered in the order their start tags come. */
    private static void number(Element root) {
        NodeList all = root.getElementsByTagName("*");
        root.setUserData(SOURCE_INDEX, 0, null);
        for (int i = 0, at = 1; i < all.getLength(); i++) {
            Element each = (Element) all.item(i);
            if (!each.hasAttribute(ADDED)) each.setUserData(SOURCE_INDEX, at++, null);
        }
    }

    private String css(String written) {
        return outside ? SvgOutsideCss.clean(written) : written;
    }

    @Nullable
    private SvgNode read(Element e, boolean root) {
        if (++elements > maxElements) throw new IllegalArgumentException("over " + maxElements + " elements");
        if (++depth > maxDepth) throw new IllegalArgumentException("nested over " + maxDepth + " deep");
        try {
            SvgNode made = readElement(e, root);
            if (made != null && e.getUserData(SOURCE_INDEX) instanceof Integer at) made.sourceIndex(at);
            return made;
        } finally {
            depth--;
        }
    }

    /** The language {@code systemLanguage} is matched against. */
    private static final String USER_LANGUAGE = "en-US";

    /** SVG's conditional processing: an element whose {@code systemLanguage} or {@code requiredExtensions} fails is not rendered. */
    static boolean conditionsPass(Element e) {
        if (e.hasAttribute("requiredExtensions")) return false;
        if (!e.hasAttribute("systemLanguage")) return true;
        for (String tag : e.getAttribute("systemLanguage").split(",")) {
            tag = tag.trim();
            if (!tag.isEmpty() && (tag.equalsIgnoreCase(USER_LANGUAGE)
                    || USER_LANGUAGE.regionMatches(true, 0, tag + "-", 0, tag.length() + 1))) return true;
        }
        return false;
    }

    private static final Set<String> RESOURCES = Set.of("linearGradient", "radialGradient", "pattern", "clipPath",
            "mask", "filter", "marker");

    /** {@code xml:space="preserve"} here or on the nearest element above that says. */
    private static boolean preservesSpace(Element e) {
        for (Node n = e; n instanceof Element each; n = each.getParentNode()) {
            String space = each.getAttribute("xml:space");
            if (!space.isEmpty()) return space.equals("preserve");
        }
        return false;
    }

    @Nullable
    private SvgNode readElement(Element e, boolean root) {
        // Another namespace's element is no part of the drawing, whatever it is named, and neither is what it holds
        String space = e.getNamespaceURI();
        if (!root && space != null && !space.equals("http://www.w3.org/2000/svg")) return null;
        String tag = e.getLocalName();
        // What is never rendered of itself takes no condition: clipPath, gradient and the rest work all the same
        boolean resource = RESOURCES.contains(tag);
        // Among a text's words it is nothing to refer to
        if (resource && inText(e)) return null;
        boolean unmet = !root && !resource && !conditionsPass(e);
        // A use still reaches what is inside a failed g
        if (unmet && !tag.equals("g")) return null;
        SvgNode made;
        switch (tag) {
            case "svg" -> {
                SvgDocument svg = new SvgDocument();
                float[] box = numbers(e.getAttribute("viewBox"));
                if (box.length == 4) svg.viewBox(box[0], box[1], box[2], box[3]);
                if (e.hasAttribute("preserveAspectRatio")) svg.preserveAspectRatio(e.getAttribute("preserveAspectRatio"));
                if (root) {
                    made = svg;
                } else {
                    SvgViewport inner = new SvgViewport();
                    if (box.length == 4) inner.viewBox(box[0], box[1], box[2], box[3]);
                    if (e.hasAttribute("preserveAspectRatio")) inner.preserveAspectRatio(e.getAttribute("preserveAspectRatio"));
                    made = inner;
                }
            }
            case "g" -> made = new SvgGroup();
            case "a" -> made = SvgGroup.link();
            case "switch" -> made = SvgGroup.switching();
            case "defs" -> made = new SvgDefs();
            case "symbol" -> {
                SvgSymbol symbol = new SvgSymbol();
                float[] box = numbers(e.getAttribute("viewBox"));
                if (box.length == 4) symbol.viewBox(box[0], box[1], box[2], box[3]);
                if (e.hasAttribute("preserveAspectRatio")) symbol.preserveAspectRatio(e.getAttribute("preserveAspectRatio"));
                symbol.size(ownSize(e, "width"), ownSize(e, "height"));
                made = symbol;
            }
            case "view" -> {
                SvgView view = new SvgView();
                float[] box = numbers(e.getAttribute("viewBox"));
                if (box.length == 4) view.viewBox(box[0], box[1], box[2], box[3]);
                view.preserveAspectRatio(e.getAttribute("preserveAspectRatio"));
                made = view;
            }
            case "use" -> {
                String href = e.hasAttribute("href") ? e.getAttribute("href") : e.getAttribute("xlink:href");
                SvgUse use = new SvgUse(href);
                use.attributeSize(e.hasAttribute("width") && !e.getAttribute("width").endsWith("%") ? number(e, "width") : Float.NaN,
                        e.hasAttribute("height") && !e.getAttribute("height").endsWith("%") ? number(e, "height") : Float.NaN);
                made = use;
            }
            case "foreignObject" -> {
                // Its content is markup the UI cannot read: build the elements in Java and append them to it
                if (warned.add("foreignObject-content") && e.hasChildNodes()) {
                    SvgLog.warn("svg: the content of a foreignObject is not read from text; append elements in Java");
                }
                SvgForeignObject object = new SvgForeignObject().at(number(e, "x"), number(e, "y"), number(e, "width"), number(e, "height"));
                made = object;
            }
            case "image" -> {
                String href = e.hasAttribute("href") ? e.getAttribute("href") : e.getAttribute("xlink:href");
                SvgImage image = new SvgImage(href);
                image.at(number(e, "x"), number(e, "y"), number(e, "width"), number(e, "height"));
                if (e.hasAttribute("preserveAspectRatio")) image.preserveAspectRatio(e.getAttribute("preserveAspectRatio"));
                made = image;
            }
            case "path" -> made = SvgShape.path("");
            case "rect" -> made = SvgShape.rect(0, 0, 0, 0);
            case "circle" -> made = SvgShape.circle(0, 0, 0);
            case "ellipse" -> made = SvgShape.ellipse();
            case "line" -> {
                float[] ends = {number(e, "x1"), number(e, "y1"), number(e, "x2"), number(e, "y2")};
                made = SvgShape.line(ends[0], ends[1], ends[2], ends[3]);
            }
            case "polyline" -> made = SvgShape.polyline(numbers(e.getAttribute("points")));
            case "polygon" -> made = SvgShape.polygon(numbers(e.getAttribute("points")));
            case "clipPath" -> {
                SvgClipPath clip = new SvgClipPath();
                clip.boundingBox("objectBoundingBox".equals(e.getAttribute("clipPathUnits")));
                made = clip;
            }
            case "mask" -> {
                SvgMask mask = new SvgMask();
                boolean user = "userSpaceOnUse".equals(e.getAttribute("maskUnits"));
                if (e.hasAttribute("x") || e.hasAttribute("y") || e.hasAttribute("width") || e.hasAttribute("height") || user) {
                    mask.region(e.hasAttribute("x") ? fractionOf(e, "x") : user ? 0f : -0.1f,
                            e.hasAttribute("y") ? fractionOf(e, "y") : user ? 0f : -0.1f,
                            e.hasAttribute("width") ? fractionOf(e, "width") : user ? 1e6f : 1.2f,
                            e.hasAttribute("height") ? fractionOf(e, "height") : user ? 1e6f : 1.2f, user);
                }
                mask.contentBoundingBox("objectBoundingBox".equals(e.getAttribute("maskContentUnits")));
                made = mask;
            }
            case "pattern" -> {
                SvgPattern pattern = new SvgPattern();
                // What is not written is left for the pattern an href names
                pattern.tile(e.hasAttribute("x") ? number(e, "x") : Float.NaN, e.hasAttribute("y") ? number(e, "y") : Float.NaN,
                        e.hasAttribute("width") ? fractionOf(e, "width") : Float.NaN,
                        e.hasAttribute("height") ? fractionOf(e, "height") : Float.NaN);
                if (e.hasAttribute("patternUnits")) pattern.userSpace("userSpaceOnUse".equals(e.getAttribute("patternUnits")));
                if (e.hasAttribute("patternContentUnits")) {
                    pattern.contentBoundingBox("objectBoundingBox".equals(e.getAttribute("patternContentUnits")));
                }
                String inherits = e.hasAttribute("href") ? e.getAttribute("href") : e.getAttribute("xlink:href");
                if (!inherits.isEmpty()) pattern.href(inherits);
                float[] box = numbers(e.getAttribute("viewBox"));
                if (box.length == 4) pattern.viewBox(box[0], box[1], box[2], box[3]);
                if (e.hasAttribute("preserveAspectRatio")) pattern.preserveAspectRatio(e.getAttribute("preserveAspectRatio"));
                if (e.hasAttribute("patternTransform")) pattern.patternTransform(e.getAttribute("patternTransform"));
                made = pattern;
            }
            case "filter" -> {
                SvgFilter filter = new SvgFilter();
                boolean user = "userSpaceOnUse".equals(e.getAttribute("filterUnits"));
                if (e.hasAttribute("x") || e.hasAttribute("y") || e.hasAttribute("width") || e.hasAttribute("height") || user) {
                    filter.region(e.hasAttribute("x") ? fractionOf(e, "x") : -0.1f,
                            e.hasAttribute("y") ? fractionOf(e, "y") : -0.1f,
                            e.hasAttribute("width") ? fractionOf(e, "width") : 1.2f,
                            e.hasAttribute("height") ? fractionOf(e, "height") : 1.2f, user);
                    // A side left out is a percentage too
                    int sides = 0, bit = 1;
                    for (String side : new String[] {"x", "y", "width", "height"}) {
                        if (user && (!e.hasAttribute(side) || e.getAttribute(side).trim().endsWith("%"))) sides |= bit;
                        bit <<= 1;
                    }
                    filter.regionOfViewport(sides);
                }
                filter.primitiveBox("objectBoundingBox".equals(e.getAttribute("primitiveUnits")));
                made = filter;
            }
            case "marker" -> {
                SvgMarker marker = new SvgMarker();
                float[] box = numbers(e.getAttribute("viewBox"));
                if (box.length == 4) marker.viewBox(box[0], box[1], box[2], box[3]);
                marker.ref(number(e, "refX"), number(e, "refY"));
                marker.size(e.hasAttribute("markerWidth") ? number(e, "markerWidth") : 3f,
                        e.hasAttribute("markerHeight") ? number(e, "markerHeight") : 3f);
                marker.userSpaceUnits("userSpaceOnUse".equals(e.getAttribute("markerUnits")));
                marker.orient(e.getAttribute("orient"));
                if (e.hasAttribute("preserveAspectRatio")) marker.preserveAspectRatio(e.getAttribute("preserveAspectRatio"));
                made = marker;
            }
            case "text", "tspan" -> {
                StringBuilder own = new StringBuilder();
                boolean seenElement = false;
                SvgText text = tag.equals("text") ? SvgText.text("") : SvgText.span("");
                for (Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) {
                    if (c instanceof Element) seenElement = true;
                    else if (!seenElement && c.getNodeType() == Node.TEXT_NODE) own.append(c.getNodeValue());
                }
                // Runs of space collapse to one, and a text's edges are trimmed, as SVG's default does
                String written = own.toString().replaceAll("[\\t\\r\\n]", " ");
                String collapsed = written.replaceAll(" +", " ");
                if (tag.equals("text")) collapsed = seenElement ? collapsed.stripLeading() : collapsed.strip();
                if (preservesSpace(e)) collapsed = written;
                text.content(collapsed);
                if (!written.equals(collapsed)) text.preserved(written);
                text.lists(list(e, "x"), list(e, "y"), list(e, "dx"), list(e, "dy"), list(e, "rotate"));
                for (String name : new String[] {"x", "y", "dx", "dy"}) units(e, text, name);
                if (e.hasAttribute("textLength")) {
                    text.textLength(number(e, "textLength"), "spacingAndGlyphs".equals(e.getAttribute("lengthAdjust")));
                }
                made = text;
            }
            case "linearGradient" -> made = SvgGradient.linear();
            case "radialGradient" -> made = SvgGradient.radial();
            case "stop" -> made = new SvgStop(offset(e.getAttribute("offset")));
            case "animate", "set", "animateTransform" -> made = animation(e, tag);
            case "mpath" -> {
                return null;   // read by its animateMotion
            }
            case "animateMotion" -> {
                SvgAnimation motion = SvgAnimation.animateMotion(e.getAttribute("path"));
                timing(motion, e);
                if (e.hasAttribute("values")) {
                    motion.values(Arrays.stream(e.getAttribute("values").split(";")).map(String::trim).filter(v -> !v.isEmpty()).toArray(String[]::new));
                } else if (e.hasAttribute("to")) {
                    motion.fromTo(e.hasAttribute("from") ? e.getAttribute("from") : "", e.getAttribute("to"));
                } else if (e.hasAttribute("by")) {
                    if (e.hasAttribute("from")) motion.fromTo(e.getAttribute("from"), null);
                    motion.by(e.getAttribute("by"));
                }
                if (e.hasAttribute("keyTimes")) motion.keyTimes(e.getAttribute("keyTimes"));
                if (e.hasAttribute("keyPoints")) motion.keyPoints(e.getAttribute("keyPoints"));
                if (e.hasAttribute("keySplines")) motion.keySplines(e.getAttribute("keySplines"));
                if (e.hasAttribute("calcMode")) motion.calcMode(e.getAttribute("calcMode"));
                motion.rotate(e.getAttribute("rotate"));
                for (Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) {
                    if (c instanceof Element inner && "mpath".equals(inner.getLocalName())) {
                        motion.motionPath(inner.hasAttribute("href") ? inner.getAttribute("href") : inner.getAttribute("xlink:href"));
                    }
                }
                made = motion;
            }
            case "textPath" -> {
                String href = e.hasAttribute("href") ? e.getAttribute("href") : e.getAttribute("xlink:href");
                // Its own words are those before its first element; the elements and what follows them are its runs
                StringBuilder own = new StringBuilder();
                boolean elements = false;
                for (Node c = e.getFirstChild(); c != null && !elements; c = c.getNextSibling()) {
                    if (c instanceof Element) elements = true;
                    else if (c.getNodeType() == Node.TEXT_NODE) own.append(c.getNodeValue());
                }
                String words = own.toString().replaceAll("\\s+", " ");
                SvgText run = SvgText.onPath(elements ? words.stripLeading() : words.strip(), href);
                String offset = e.getAttribute("startOffset");
                if (!offset.isBlank() && numbers(offset).length > 0) {
                    run.startOffset(offset.trim().endsWith("%") ? numbers(offset)[0] / 100f : numbers(offset)[0], offset.trim().endsWith("%"));
                }
                run.rightSide("right".equals(e.getAttribute("side")));
                run.pathData(e.getAttribute("path"));
                made = run;
            }
            case "title" -> made = SvgInfo.title(e.getTextContent());
            case "desc" -> made = SvgInfo.desc(e.getTextContent());
            case "metadata" -> made = SvgInfo.metadata(e.getTextContent());
            case "style" -> {
                SvgStyleNode sheet = new SvgStyleNode(css(e.getTextContent()));
                for (String each : new String[] {"type", "media", "title"}) if (e.hasAttribute(each)) sheet.attribute(each, e.getAttribute(each));
                made = sheet;
            }
            default -> {
                if (tag.startsWith("fe")) {
                    SvgFilterPrimitive primitive = new SvgFilterPrimitive(tag);
                    NamedNodeMap own = e.getAttributes();
                    for (int i = 0; i < own.getLength(); i++) primitive.attribute(own.item(i).getNodeName(), own.item(i).getNodeValue().trim());
                    made = primitive;
                    break;
                }
                if (warned.add(tag)) SvgLog.warn("svg: no '{}' element yet, skipped with what is inside it", tag);
                return null;
            }
        }
        attributes(made, e, tag);
        made.conditions(e.getAttribute("requiredExtensions"), e.getAttribute("systemLanguage"));
        if (unmet) made.conditionsFailed();
        // Text of its own, or markup the UI cannot read
        if (made instanceof SvgInfo || made instanceof SvgStyleNode || made instanceof SvgForeignObject) return made;
        boolean afterElement = false;
        // A link among a text's words: all of its own are runs of it
        boolean linkInText = tag.equals("a") && inText(e);
        for (Node child = e.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element inner) {
                afterElement = true;
                SvgNode read = read(inner, false);
                if (read != null) made.append(read);
            } else if ((linkInText || afterElement && made instanceof SvgText) && child.getNodeType() == Node.TEXT_NODE) {
                // Words after a run are a run of their own, in the style of the text round them
                String words = child.getNodeValue().replaceAll("\\s+", " ");
                // The text's own end is trimmed, as its start is
                if (child.getNextSibling() == null && tag.equals("text") && !preservesSpace(e)) words = words.stripTrailing();
                if (words.isEmpty()) continue;
                SvgText after = SvgText.span(words);
                if (preservesSpace(e)) preserving.add(after);
                made.append(after);
            }
        }
        if (made instanceof SvgText text) {
            if (preservesSpace(e)) preserving.add(text);
            if (tag.equals("text")) collapse(text, false);
        }
        return made;
    }

    private static boolean inText(Element e) {
        for (Node up = e.getParentNode(); up instanceof Element parent; up = parent.getParentNode()) {
            String tag = parent.getLocalName() == null ? parent.getNodeName() : parent.getLocalName();
            if (tag.equals("text") || tag.equals("tspan") || tag.equals("textPath")) return true;
        }
        return false;
    }

    /** Collapses space across the runs of a text: one that follows a space is no character at all. */
    private boolean collapse(SvgText run, boolean spaced) {
        String content = run.content();
        if (spaced && content.startsWith(" ") && !preserving.contains(run)) run.content(content = content.substring(1));
        if (!content.isEmpty()) spaced = content.endsWith(" ");
        for (SvgText child : run.runs()) spaced = collapse(child, spaced);
        return spaced;
    }

    private static SvgAnimation animation(Element e, String tag) {
        String name = e.getAttribute("attributeName");
        SvgAnimation a = tag.equals("set") ? SvgAnimation.set(name, e.getAttribute("to"))
                : tag.equals("animateTransform") ? SvgAnimation.animateTransform(e.hasAttribute("type") ? e.getAttribute("type") : "translate")
                : SvgAnimation.animate(name);
        if (tag.equals("animateTransform") && !name.isEmpty()) a.attributeName(name);
        if (!tag.equals("set")) {
            String values = e.getAttribute("values");
            if (e.hasAttribute("values")) {
                a.values(Arrays.stream(values.split(";")).map(String::trim).filter(v -> !v.isEmpty()).toArray(String[]::new));
            } else if (e.hasAttribute("to")) {
                a.fromTo(e.hasAttribute("from") ? e.getAttribute("from") : "", e.getAttribute("to"));
            } else if (e.hasAttribute("by")) {
                if (e.hasAttribute("from")) a.fromTo(e.getAttribute("from"), null);
                a.by(e.getAttribute("by"));
            }
            if (e.hasAttribute("keyTimes")) a.keyTimes(e.getAttribute("keyTimes"));
            if (e.hasAttribute("keySplines")) a.keySplines(e.getAttribute("keySplines"));
            if (e.hasAttribute("calcMode")) a.calcMode(e.getAttribute("calcMode"));
            if (e.hasAttribute("additive")) a.additive(e.getAttribute("additive"));
            if (e.hasAttribute("accumulate")) a.accumulate(e.getAttribute("accumulate"));
        }
        timing(a, e);
        String href = e.hasAttribute("href") ? e.getAttribute("href") : e.getAttribute("xlink:href");
        if (!href.isEmpty()) a.target(href);
        return a;
    }

    /** The attributes every timed element reads. */
    private static void timing(SvgAnimation a, Element e) {
        if (e.hasAttribute("begin")) a.begin(e.getAttribute("begin"));
        if (e.hasAttribute("end")) a.end(e.getAttribute("end"));
        if (e.hasAttribute("dur")) a.dur(e.getAttribute("dur"));
        if (e.hasAttribute("min")) a.min(e.getAttribute("min"));
        if (e.hasAttribute("max")) a.max(e.getAttribute("max"));
        if (e.hasAttribute("repeatCount")) a.repeatCount(e.getAttribute("repeatCount"));
        if (e.hasAttribute("repeatDur")) a.repeatDur(e.getAttribute("repeatDur"));
        if (e.hasAttribute("restart")) a.restart(e.getAttribute("restart"));
        if (e.hasAttribute("fill")) a.fill(e.getAttribute("fill"));
    }

    private static final Pattern CSS_WIDE = Pattern.compile("inherit|initial|unset|revert", Pattern.CASE_INSENSITIVE);

    private static final Pattern PAINT_REFERENCE = Pattern.compile("url\\(|context-(?:fill|stroke)", Pattern.CASE_INSENSITIVE);

    private static final Set<String> STEP_STYLE = Set.of("id", "class", "style", "flood-color", "flood-opacity", "lighting-color",
            "color-interpolation-filters");

    private void attributes(SvgNode node, Element e, String tag) {
        NamedNodeMap all = e.getAttributes();
        for (int i = 0; i < all.getLength(); i++) {
            String name = all.item(i).getLocalName() == null ? all.item(i).getNodeName() : all.item(i).getLocalName();
            String value = css(all.item(i).getNodeValue().trim());
            node.source(name, all.item(i).getNodeValue());
            // A primitive keeps its own attributes (stdDeviation, in, type...); only these are style
            if (node instanceof SvgAnimation && !Set.of("id", "class").contains(name)) continue;
            if (node instanceof SvgFilterPrimitive && !STEP_STYLE.contains(name)) {
                continue;
            }
            if (name.equals("role") || name.startsWith("aria-")) {
                node.aria(name, value);
                continue;
            }
            if (node instanceof SvgStyleNode && (name.equals("type") || name.equals("media") || name.equals("title"))) continue;
            switch (name) {
                case "lang" -> node.lang(value);
                case "marker" -> {
                    // CSS's shorthand only: as an attribute it means nothing
                }
                case "target", "rel", "download" -> {
                    if (node instanceof SvgGroup link) link.link(name, value);
                }
                case "tabindex" -> {
                    float[] n = numbers(value);
                    if (n.length > 0) node.tabIndex((int) n[0]);
                }
                case "id" -> node.id(value);
                case "class" -> {
                    for (String each : value.split("\\s+")) if (!each.isEmpty()) node.addClass(each);
                }
                case "style" -> node.inlineStyle(value);
                case "requiredExtensions", "systemLanguage", "viewBox", "preserveAspectRatio", "points", "xmlns", "version", "offset", "clipPathUnits", "maskUnits", "maskContentUnits", "refX", "refY", "filterUnits", "primitiveUnits",  "startOffset", "method", "spacing", "side",  "path", "rotate",  "attributeName", "values", "keyTimes", "keySplines", "begin", "dur", "repeatCount", "calcMode", "type", "from", "to", "by", "additive", "accumulate", "fill-mode",  "dx", "dy", "textLength", "lengthAdjust",  "patternUnits", "patternContentUnits", "patternTransform",  "markerWidth", "markerHeight", "markerUnits", "orient" -> {
                    // read with the element, or nothing to style
                }
                case "href", "xlink:href", "gradientUnits", "spreadMethod", "gradientTransform" -> {
                    // href wins where both are written
                    if (all.item(i).getNodeName().equals("xlink:href") && e.hasAttribute("href")) continue;
                    if (node instanceof SvgGroup link && (name.equals("href") || name.equals("xlink:href"))) link.href(value);
                    if (node instanceof SvgGradient gradient) {
                        switch (name) {
                            case "href", "xlink:href" -> gradient.href(value);
                            case "gradientUnits" -> gradient.userSpace("userSpaceOnUse".equals(value));
                            case "spreadMethod" -> gradient.spread(value);
                            case "gradientTransform" -> gradient.gradientTransform(value);
                            default -> warnOnce(name + " on a gradient");
                        }
                    }
                }
                case "x1", "y1", "x2", "y2" -> {
                    if (node instanceof SvgGradient gradient) gradient.set(name, fraction(value), value.endsWith("%"));
                }
                case "d" -> node.presentation("d", "path(\"" + value.replace("\"", "'") + "\")");
                case "transform" -> node.presentation("transform", transform(value));
                case "pathLength" -> node.presentation("path-length", value);
                case "fr", "fx", "fy" -> {
                    if (node instanceof SvgGradient gradient) gradient.set(name, fraction(value), value.endsWith("%"));
                }
                case "cx", "cy", "r" -> {
                    if (node instanceof SvgGradient gradient) {
                        gradient.set(name, fraction(value), value.endsWith("%"));
                    } else {
                        node.presentation(name, pixels(value));
                    }
                }
                default -> {
                    // XML's names are case-sensitive, CSS's are not: FiLl="red" is no fill. The camelCase ones are above
                    if (!name.equals(name.toLowerCase(Locale.ROOT))) continue;
                    boolean server = (name.equals("fill") || name.equals("stroke")) && PAINT_REFERENCE.matcher(value).lookingAt();
                    // A paint server, or the paint of what a marker is on, is the shorthand's image; a colour is its colour
                    String property = server ? name : name.equals("fill") ? "fill-color" : name.equals("stroke") ? "stroke-color" : name;
                    // A paint of none is this engine's transparent
                    boolean none = (name.equals("fill") || name.equals("stroke")) && value.equalsIgnoreCase("none");
                    String css = none ? "transparent" : value;
                    // x, y and the sizes of a shape or a use are style; on a use they move it, on an svg they size it
                    node.presentation(property, lengths(name, css));
                    // fill and stroke are shorthands: a colour takes away the image the node would otherwise inherit
                    if (!server && (name.equals("fill") || name.equals("stroke"))) {
                        node.presentation(name + "-image", CSS_WIDE.matcher(value).matches() ? value : "none");
                    }
                }
            }
        }
    }

    private static String lengths(String name, String value) {
        if (name.equals("stroke-dasharray")) {
            StringBuilder out = new StringBuilder();
            for (String token : value.split("[\\s,]+")) {
                if (token.isEmpty()) continue;
                if (!out.isEmpty()) out.append(' ');
                out.append(pixels(token));
            }
            return out.toString();
        }
        return LENGTHS.contains(name) ? pixels(value) : value;
    }

    private static String pixels(String token) {
        return NUMBER.matcher(token).matches() && !token.matches("[+-]?0+(\\.0*)?") ? token + "px" : token;
    }

    /** SVG's transform list as CSS's: units added, {@code rotate(a cx cy)} about its centre. */
    public static String transform(String list) {
        StringBuilder out = new StringBuilder();
        Matcher found = FUNCTION.matcher(list);
        while (found.find()) {
            String name = found.group(1);
            float[] n = numbers(found.group(2));
            if (!out.isEmpty()) out.append(' ');
            switch (name) {
                case "translate" -> out.append("translate(").append(n.length > 0 ? n[0] : 0).append("px, ")
                        .append(n.length > 1 ? n[1] : 0).append("px)");
                case "scale" -> out.append("scale(").append(n.length > 0 ? n[0] : 1).append(", ")
                        .append(n.length > 1 ? n[1] : n.length > 0 ? n[0] : 1).append(')');
                case "rotate" -> {
                    float angle = n.length > 0 ? n[0] : 0;
                    if (n.length >= 3) {
                        out.append("translate(").append(n[1]).append("px, ").append(n[2]).append("px) rotate(").append(angle)
                                .append("deg) translate(").append(-n[1]).append("px, ").append(-n[2]).append("px)");
                    } else {
                        out.append("rotate(").append(angle).append("deg)");
                    }
                }
                case "skewX", "skewY" -> out.append(name).append('(').append(n.length > 0 ? n[0] : 0).append("deg)");
                case "matrix" -> out.append("matrix(").append(found.group(2).trim().replaceAll("[\\s,]+", ", ")).append(')');
                default -> {
                }
            }
        }
        return out.isEmpty() ? "none" : out.toString();
    }

    /** {@code 0.5} or {@code 50%}, as a fraction. */
    private static float fraction(String value) {
        float[] n = numbers(value);
        if (n.length == 0) return 0f;
        String v = value.trim().toLowerCase(Locale.ROOT);
        if (v.endsWith("%")) return n[0] / 100f;
        int unit = v.length();
        while (unit > 0 && Character.isLetter(v.charAt(unit - 1))) unit--;
        return n[0] * SvgUnits.pixels(v.substring(unit));
    }

    private static float offset(String value) {
        return Math.max(0f, Math.min(1f, fraction(value)));
    }

    private void warnOnce(String what) {
        if (warned.add(what)) SvgLog.warn("svg: {} is not drawn yet", what);
    }

    /** A length or percentage as a number: {@code 25%} is 0.25, for a pattern's size in fractions of the shape. */
    private static float fractionOf(Element e, String name) {
        String value = e.getAttribute(name);
        if (value.isBlank()) return 0f;
        float[] n = numbers(value);
        return n.length == 0 ? 0f : value.trim().endsWith("%") ? n[0] / 100f : n[0];
    }

    private static void units(Element e, SvgText text, String name) {
        String written = e.getAttribute(name).trim().toLowerCase(Locale.ROOT);
        StringBuilder units = new StringBuilder();
        boolean any = false;
        for (String each : written.split("[\\s,]+")) {
            char unit = each.endsWith("%") ? '%' : each.endsWith("em") ? 'e' : each.endsWith("ex") ? 'x' : ' ';
            any |= unit != ' ';
            units.append(unit);
        }
        if (any) text.units(name, units.toString());
    }

    private static float[] list(Element e, String name) {
        return e.hasAttribute(name) ? numbers(e.getAttribute(name)) : null;
    }

    /** A symbol's own size: NaN where it gives none, {@code auto} or a share of what it is drawn in. */
    private static float ownSize(Element e, String name) {
        String value = e.getAttribute(name).trim();
        return value.endsWith("%") || numbers(value).length == 0 ? Float.NaN : number(e, name);
    }

    private static float number(Element e, String name) {
        float[] n = numbers(e.getAttribute(name));
        return n.length > 0 ? n[0] : 0f;
    }

    /** An angle in radians: {@code deg}, {@code rad}, {@code grad} or {@code turn}; a bare number is degrees; else 0. */
    public static float angleOf(String text) {
        String t = text.trim().toLowerCase(Locale.ROOT);
        try {
            if (t.endsWith("deg")) return (float) Math.toRadians(Float.parseFloat(t.substring(0, t.length() - 3)));
            if (t.endsWith("grad")) return (float) Math.toRadians(Float.parseFloat(t.substring(0, t.length() - 4)) * 0.9);
            if (t.endsWith("rad")) return Float.parseFloat(t.substring(0, t.length() - 3));
            if (t.endsWith("turn")) return (float) (Float.parseFloat(t.substring(0, t.length() - 4)) * 2 * Math.PI);
            return (float) Math.toRadians(Float.parseFloat(t));
        } catch (NumberFormatException wrong) {
            return 0f;
        }
    }

    /** The numbers in {@code text}, for what lives beside the reader. */
    public static float[] numbersOf(String text) {
        return numbers(text);
    }

    private static float[] numbers(String text) {
        if (text == null || text.isBlank()) return new float[0];
        List<Float> out = new ArrayList<>();
        Matcher found = NUMBER.matcher(text);
        while (found.find()) out.add(Float.parseFloat(found.group()));
        float[] result = new float[out.size()];
        for (int i = 0; i < result.length; i++) result[i] = out.get(i);
        return result;
    }
}
