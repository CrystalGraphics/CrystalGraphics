package com.crystalgraphics.svg;

import com.crystalgraphics.svg.parse.SvgReader;
import com.crystalgraphics.svg.element.SvgViewport;
import org.joml.Matrix4f;
import com.crystalgraphics.svg.element.SvgText;
import java.util.Locale;
import java.util.Map;
import java.util.HashMap;
import java.math.BigDecimal;
import com.crystalgraphics.svg.style.SvgStyle;
import com.crystalgraphics.svg.style.SvgStyleSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import javax.annotation.Nullable;

/**
 * A node of an SVG tree: its tag, id, classes, children and the presentation attributes written on it. A node holds no
 * style of its own; what its style resolves to is answered by the document's {@link SvgStyleSource}.
 *
 * <pre>{@code
 * SvgDocument svg = new SvgDocument().viewBox(0, 0, 100, 100);
 * svg.append(SvgShape.circle(50, 50, 40).id("dot").addClass("track"));
 * svg.find("dot");                       // the circle
 * }</pre>
 *
 * <ul>
 *   <li>A value set from Java ({@code corners(4, 4)}, {@code fill}) is a <i>presentation attribute</i>: CSS text the
 *       style source reads as a declaration weaker than every rule of a sheet.</li>
 *   <li>A node outside a document draws nothing and has no style; append it to one first.</li>
 *   <li>Changing a node repaints the document it is in.</li>
 * </ul>
 */
public abstract class SvgNode {

    /** One presentation attribute: a property's CSS name and its value as CSS text. */
    public record Presentation(String property, String css) {
    }

    private final String tag;
    private String id = "";
    private final Set<String> classes = new LinkedHashSet<>();
    private final List<Presentation> presentations = new ArrayList<>();
    private String inlineStyle = "";
    /** {@code style=""} by property, parsed as it is set: the painter reads it each draw. */
    private Map<String, String> inline = Map.of();
    @Nullable
    private SvgNode parent;
    private final List<SvgNode> children = new ArrayList<>();
    private final List<SvgNode> childView = Collections.unmodifiableList(children);
    @Nullable
    private Map<String, Object> shadowed;
    @Nullable
    private Integer tabIndex;
    @Nullable
    private SvgStyle style;
    @Nullable
    private SvgDocument document;
    @Nullable
    private Object host;
    private int sourceIndex = -1;

    protected SvgNode(String tag) {
        this.tag = tag;
    }

    /** The element's name: {@code circle}, {@code g}, {@code lineargradient}. */
    public final String tag() {
        return tag;
    }

    /**
     * Which element of the file this was read from, counting every element in the order its start tag comes, the root 0;
     * -1 for a node made in code. What links a shape to its line in an editor.
     *
     * <pre>{@code
     * int at = SvgHit.shapeAt(picture.document(), x, y).sourceIndex();   // the at-th start tag in the text
     * }</pre>
     */
    public final int sourceIndex() {
        return sourceIndex;
    }

    /** Set by what reads a file. */
    public final void sourceIndex(int index) {
        sourceIndex = index;
    }

    /** The {@code id}, or empty. */
    public final String id() {
        return id;
    }

    /** {@code id="..."}: what {@code use}, paint servers and {@code url(#id)} name. */
    public SvgNode id(String id) {
        this.id = id == null ? "" : id;
        if (document != null) {
            document.treeChanged();
            document.listener().idChanged(this);
            document.restyle();
        }
        return this;
    }

    /** The classes, read-only. */
    public final Set<String> classes() {
        return Collections.unmodifiableSet(classes);
    }

    /** Adds a class. */
    public SvgNode addClass(String name) {
        if (name != null && !name.isEmpty() && classes.add(name) && document != null) {
            document.listener().classesChanged(this);
            document.restyle();
        }
        return this;
    }

    /** Every class at once: the {@code class} attribute's value. */
    public SvgNode classes(String value) {
        Set<String> now = new LinkedHashSet<>();
        for (String each : value.trim().split("\\s+")) if (!each.isEmpty()) now.add(each);
        if (!now.equals(classes)) {
            classes.clear();
            classes.addAll(now);
            if (document != null) {
                document.listener().classesChanged(this);
                document.restyle();
            }
        }
        return this;
    }

    /** What an animation of the attribute {@code name} is writing over, or null where none is. */
    @Nullable
    public final Object shadowed(String name) {
        return shadowed == null ? null : shadowed.get(name);
    }

    /** Keeps what an animation writes over, to give back when it ends; null forgets it. */
    public final void shadow(String name, @Nullable Object value) {
        if (shadowed == null) shadowed = new HashMap<>(2);
        if (value == null) shadowed.remove(name);
        else shadowed.put(name, value);
    }

    /** Removes a class. */
    public SvgNode removeClass(String name) {
        if (classes.remove(name) && document != null) {
            document.listener().classesChanged(this);
            document.restyle();
        }
        return this;
    }

    /** The node it is in, or null. */
    @Nullable
    public final SvgNode parent() {
        return parent;
    }

    /** The children in order; read-only. */
    public final List<SvgNode> children() {
        return childView;
    }

    /** Appends {@code child} last; it leaves a parent it had. */
    public SvgNode append(SvgNode child) {
        if (child.parent != null) child.parent.remove(child);
        insert(children.size(), child);
        return this;
    }

    /** Puts {@code child}, which has no parent, at {@code index} among the children. */
    final void insert(int index, SvgNode child) {
        child.parent = this;
        children.add(index, child);
        SvgDocument in = document();
        if (in != null) child.enter(in);
    }

    /** Takes {@code child} out, where it is one of this node's. */
    public SvgNode remove(SvgNode child) {
        if (children.remove(child)) {
            SvgDocument in = child.document;
            child.parent = null;
            if (in != null) child.leave(in);
            in = document();
            if (in != null) in.listener().repaint();
        }
        return this;
    }

    /** The {@link SvgDocument} this is in, or null. */
    @Nullable
    public final SvgDocument document() {
        return document;
    }

    private void enter(SvgDocument in) {
        document = in;
        style = null;
        in.treeChanged();
        in.listener().attached(this);
        for (SvgNode child : new ArrayList<>(children)) child.enter(in);
        attached();
        in.listener().repaint();
    }

    private void leave(SvgDocument in) {
        for (SvgNode child : new ArrayList<>(children)) child.leave(in);
        detached();
        in.listener().detached(this);
        in.treeChanged();
        document = null;
        style = null;
    }

    /** Called once this and its subtree are in a document. */
    protected void attached() {
    }

    /** Called as this leaves its document. */
    protected void detached() {
    }

    final void clearStyle() {
        style = null;
    }

    final void setDocument(@Nullable SvgDocument in) {
        document = in;
    }

    /** What the painter reads of this node's style, as the document's style source resolves it. */
    public final SvgStyle svgStyle() {
        SvgStyle cached = style;
        if (cached == null) {
            if (document == null) throw new IllegalStateException(tag + " is not in an svg document");
            cached = style = document.source().styleOf(this);
        }
        return cached;
    }

    /** Sets {@code property} to the CSS {@code css} as a presentation attribute. */
    public final void presentation(String property, String css) {
        for (int i = 0; i < presentations.size(); i++) {
            if (presentations.get(i).property().equals(property)) {
                presentations.remove(i);
                break;
            }
        }
        presentations.add(new Presentation(property, css));
        if (document != null) {
            document.listener().declared(this, property, css);
            document.restyle();
        }
    }

    /** Takes back a presentation attribute. */
    private void unwrite(Presentation attribute) {
        if (presentations.remove(attribute) && document != null) {
            document.listener().undeclared(this, attribute.property() + ": " + attribute.css(), false);
        }
    }

    /**
     * Writes on this node what {@code now} has, in place of what {@code was} had: two readings of one file, the first null
     * where there was none. What was set since from Java differs from {@code was}, and stays.
     */
    final void rewrite(@Nullable SvgNode was, SvgNode now) {
        SvgNode before = was == null ? new SvgDocument() : was;
        if (id.equals(before.id) && !id.equals(now.id)) id(now.id);
        for (String each : before.classes) if (!now.classes.contains(each)) removeClass(each);
        for (String each : now.classes) if (!before.classes.contains(each)) addClass(each);
        for (Presentation each : before.presentations) if (!now.presentations.contains(each)) unwrite(each);
        for (Presentation each : now.presentations) {
            if (!before.presentations.contains(each) && writtenOwn(each.property()) == null) presentation(each.property(), each.css());
        }
        if (inlineStyle.equals(before.inlineStyle) && !inlineStyle.equals(now.inlineStyle)) inlineStyle(now.inlineStyle);
        if (lang.equals(before.lang) && !lang.equals(now.lang)) lang(now.lang);
        if (Objects.equals(tabIndex, before.tabIndex)) tabIndex = now.tabIndex;
        if (aria.equals(before.aria)) aria = now.aria;
        conditions(now.requiredExtensions, now.systemLanguage);
        unmet = now.unmet;
        written = now.written;
    }

    /** The presentation attributes in the order they were written. */
    public final List<Presentation> presentations() {
        return Collections.unmodifiableList(presentations);
    }

    /** {@code tabindex}: null where the node is not focusable; below zero it takes focus by click and not by Tab. */
    @Nullable
    public final Integer tabIndex() {
        return tabIndex;
    }

    /** Sets {@code tabindex}. A host wires focus as the node joins its document, so set it before appending. */
    public SvgNode tabIndex(@Nullable Integer index) {
        tabIndex = index;
        return this;
    }

    /** {@code property} as written on this node alone (attribute or {@code style=""}), or null: for what does not inherit. */
    @Nullable
    public final String writtenOwn(String property) {
        String written = inline.get(property);
        if (written != null) return written;
        for (int i = 0; i < presentations.size(); i++) {
            if (presentations.get(i).property().equals(property)) return presentations.get(i).css().trim();
        }
        return null;
    }

    /** {@code property} as written on this node or the nearest one above it, or null: for what no style source reads. */
    @Nullable
    public final String written(String property) {
        for (SvgNode n = this; n != null; n = n.parent) {
            String own = n.writtenOwn(property);
            if (own != null) return own;
        }
        return null;
    }

    /**
     * Whether this node or one above it writes {@code color} as an attribute or in {@code style=""}: {@code currentcolor}
     * is then that colour, where otherwise it is the colour the picture is drawn in. Rules in a sheet are not read.
     */
    public final boolean declaresColor() {
        return written("color") != null;
    }

    /**
     * What {@code property} ({@code fill} or {@code stroke}) names as {@code context-fill} or {@code context-stroke}, from the
     * nearest node at or above this that writes it as an attribute or in {@code style=""}; null where it names neither.
     * Rules in a sheet are not read.
     */
    @Nullable
    public final String contextPaint(String property) {
        String written = writtenPaint(property);
        return written != null && (written.equals("context-fill") || written.equals("context-stroke")) ? written : null;
    }

    /**
     * {@code property} ({@code fill} or {@code stroke}) as the nearest node at or above this writes it, as an attribute or
     * in {@code style=""}; null where none does. Rules in a sheet are not read.
     */
    @Nullable
    public final String writtenPaint(String property) {
        for (SvgNode n = this; n != null; n = n.parent) {
            String written = n.inline.get(property);
            // A colour is stored as the colour longhand, a server as the shorthand
            if (written == null) written = n.writtenOwn(property);
            if (written == null) written = n.writtenOwn("fill".equals(property) ? "fill-color" : "stroke-color");
            if (written != null) return written;
        }
        return null;
    }

    private String lang = "";
    /** {@code role} and the {@code aria-*} attributes. */
    private Map<String, String> aria = Map.of();

    /** The {@code lang} (or {@code xml:lang}) written on this node, or empty. */
    public final String lang() {
        return lang;
    }

    /** Sets the language of this node and what is in it: what {@code :lang()} matches and fonts are chosen by. */
    public SvgNode lang(String tag) {
        lang = tag == null ? "" : tag.trim();
        if (document != null) {
            document.listener().langChanged(this);
            document.restyle();
        }
        return this;
    }

    /** The language here: this node's or the nearest one's above it; empty where none says. */
    public final String contentLanguage() {
        for (SvgNode n = this; n != null; n = n.parent) if (!n.lang.isEmpty()) return n.lang;
        return "";
    }

    /** {@code role} or an {@code aria-*} attribute as written, or null. */
    @Nullable
    public final String aria(String name) {
        return aria.get(name);
    }

    public SvgNode aria(String name, String value) {
        if (aria.isEmpty()) aria = new HashMap<>(2);
        aria.put(name, value);
        return this;
    }

    /** What the node is to an assistive reader: its {@code role}, else what its tag stands for. */
    public String role() {
        String written = aria.get("role");
        if (written != null && !written.isBlank()) return written.trim();
        return switch (tag) {
            case "svg" -> "graphics-document";
            case "image" -> "image";
            case "a" -> "link";
            case "text", "tspan" -> "text";
            case "g" -> "group";
            default -> "graphics-symbol";
        };
    }

    /**
     * The name a reader of the screen would be told, or empty: {@code aria-labelledby}, else {@code aria-label}, else its
     * {@code <title>}, else its own words for a text or a link.
     *
     * <pre>{@code
     * String name = svg.find("close").accessibleName();
     * }</pre>
     */
    public String accessibleName() {
        String named = referred("aria-labelledby");
        if (!named.isEmpty()) return named;
        String label = aria.get("aria-label");
        if (label != null && !label.isBlank()) return label.trim();
        String title = child("title");
        if (!title.isEmpty()) return title;
        return tag.equals("text") || tag.equals("tspan") || tag.equals("a") ? words(this).strip() : "";
    }

    /** What more is said of it: {@code aria-describedby}, else its {@code <desc>}, else a title that was not its name. */
    public String accessibleDescription() {
        String described = referred("aria-describedby");
        if (!described.isEmpty()) return described;
        String desc = child("desc");
        if (!desc.isEmpty()) return desc;
        String title = child("title");
        return title.equals(accessibleName()) ? "" : title;
    }

    private String referred(String attribute) {
        String ids = aria.get(attribute);
        if (ids == null || document == null) return "";
        StringBuilder out = new StringBuilder();
        for (String id : ids.trim().split("\\s+")) {
            SvgNode other = document.find(id);
            if (other == null) continue;
            if (out.length() > 0) out.append(' ');
            out.append(words(other).strip());
        }
        return out.toString();
    }

    private String child(String tagName) {
        for (SvgNode each : children) if (each instanceof SvgInfo info && info.tag().equals(tagName)) return info.text().strip();
        return "";
    }

    private static String words(SvgNode node) {
        if (node instanceof SvgText text) return text.plainText();
        if (node instanceof SvgInfo info) return info.text();
        StringBuilder out = new StringBuilder();
        for (SvgNode each : node.children) {
            if (!(each instanceof SvgInfo)) out.append(words(each));
        }
        return out.toString();
    }

    /** The nearest {@code svg} above this one: {@code nearestViewportElement}; null for the root. */
    @Nullable
    public final SvgNode viewportElement() {
        for (SvgNode n = parent; n != null; n = n.parent) if (n instanceof SvgViewport || n instanceof SvgDocument) return n;
        return null;
    }

    /** The outermost {@code svg} above this one: {@code farthestViewportElement}; null for the root. */
    @Nullable
    public final SvgNode farthestViewportElement() {
        return document == this ? null : document;
    }

    /** The node's own transform as it is now, or null for none. */
    @Nullable
    public Matrix4f transform() {
        float[] v = SvgGeometry.viewport(this);
        return SvgGeometry.transform(this, svgStyle(), null, v[0], v[1]);
    }

    /**
     * Sets the {@code transform} attribute, in SVG's list syntax: {@code "rotate(45 10 10) scale(2)"}. What
     * {@link #moveTo}, {@link #turn} and {@link #resize} had set is gone.
     */
    public SvgNode transform(String list) {
        placement = null;
        presentation("transform", SvgReader.transform(list));
        return this;
    }

    /** What {@link #moveTo}, {@link #turn} and {@link #resize} have set, after the transform the node already had. */
    @Nullable
    private Placement placement;

    private record Placement(String under, float x, float y, float turn, float scale) {
    }

    private Placement placement() {
        if (placement != null) return placement;
        String had = "";
        for (Presentation each : presentations) if (each.property().equals("transform")) had = each.css().trim();
        return new Placement(had.equals("none") ? "" : had, 0f, 0f, 0f, 1f);
    }

    private void place(Placement to) {
        placement = to;
        StringBuilder css = new StringBuilder(to.under());
        if (to.x() != 0f || to.y() != 0f) css.append(" translate(").append(px(to.x())).append(", ").append(px(to.y())).append(')');
        if (to.turn() != 0f) css.append(" rotate(").append(number(to.turn())).append("deg)");
        if (to.scale() != 1f) css.append(" scale(").append(number(to.scale())).append(')');
        presentation("transform", css.length() == 0 ? "none" : css.toString().trim());
    }

    /**
     * Moves the node so that its own {@code 0 0} is at {@code x y}: a {@code transform}, so a shape drawn round
     * {@code 0 0} has its middle there.
     *
     * <pre>{@code
     * SvgShape gem = drawing.shape("gem");
     * gem.moveTo(60, 40).turn(45).resize(1.5f);   // each keeps the others, whichever comes first
     * gem.moveTo(80, 40);                         // still turned, still bigger
     * }</pre>
     *
     * <ul>
     *   <li>It is resized first, then turned round its own {@code 0 0}, then moved.</li>
     *   <li>A {@code transform} the file gave it stays, and this is done inside it.</li>
     *   <li>A stylesheet's {@code transform} rule replaces all of it, as it does the attribute.</li>
     * </ul>
     */
    public SvgNode moveTo(float x, float y) {
        Placement p = placement();
        place(new Placement(p.under(), x, y, p.turn(), p.scale()));
        return this;
    }

    /** Turns the node to {@code degrees}, clockwise, round its own {@code 0 0}. @see #moveTo */
    public SvgNode turn(float degrees) {
        Placement p = placement();
        place(new Placement(p.under(), p.x(), p.y(), degrees, p.scale()));
        return this;
    }

    /** Makes the node {@code times} its size, from its own {@code 0 0}. @see #moveTo */
    public SvgNode resize(float times) {
        Placement p = placement();
        place(new Placement(p.under(), p.x(), p.y(), p.turn(), times));
        return this;
    }

    private String requiredExtensions = "", systemLanguage = "";

    /** The {@code requiredExtensions} written, or empty. */
    public final String requiredExtensions() {
        return requiredExtensions;
    }

    /**
     * The {@code systemLanguage} written, or empty. An element whose condition failed was never read, but for a
     * {@code <g>}: that one is kept for a {@code use} to reach inside, and is not {@link #drawn()}.
     */
    public final String systemLanguage() {
        return systemLanguage;
    }

    /** What a reader keeps of the conditions a node passed. */
    public final void conditions(String extensions, String language) {
        requiredExtensions = extensions;
        systemLanguage = language;
    }

    private boolean unmet;

    /** False for a node kept though its condition failed. */
    public final boolean conditionsMet() {
        return !unmet;
    }

    /** What a reader says of a node kept though its condition failed. */
    public final void conditionsFailed() {
        unmet = true;
    }

    private Map<String, String> written = Map.of();

    /** What a reader keeps of the attribute {@code name} as the file wrote it. */
    public final void source(String name, String value) {
        if (written.isEmpty()) written = new HashMap<>(4);
        written.put(name, value);
    }

    /**
     * The attribute {@code name} as the file wrote it, or null: what an attribute selector sees.
     *
     * <pre>{@code
     * // <circle cx="50" data-kind="gem"/>
     * node.source("data-kind");   // "gem"
     * node.source("cy");          // null: not written, whatever the circle's centre is
     * }</pre>
     *
     * <p>A node made in Java, and a value set from Java since, answer nothing here.</p>
     */
    @Nullable
    public final String source(String name) {
        return written.get(name);
    }

    /** {@code style="..."}: declarations that beat the sheets' rules. */
    public SvgNode inlineStyle(String declarations) {
        if (!inlineStyle.isEmpty() && document != null) document.listener().undeclared(this, inlineStyle, true);
        inlineStyle = declarations == null ? "" : declarations;
        inline = new HashMap<>(4);
        for (String declaration : inlineStyle.split(";")) {
            int colon = declaration.indexOf(':');
            if (colon <= 0) continue;
            String name = declaration.substring(0, colon).trim();
            // A property's name ignores case; a custom property's does not
            if (!name.startsWith("--")) name = name.toLowerCase(Locale.ROOT);
            inline.put(name, declaration.substring(colon + 1).trim());
        }
        if (document != null) {
            document.listener().inlineDeclared(this, inlineStyle);
            document.restyle();
        }
        return this;
    }

    /** The {@code style} attribute, or empty. */
    public final String inlineStyle() {
        return inlineStyle;
    }

    /** What this node is in the host that drew it: the element that stands for it, or null. */
    @Nullable
    public final Object host() {
        return host;
    }

    /** Stands {@code host} for this node: what a host's listener does. */
    public final void host(@Nullable Object host) {
        this.host = host;
    }

    /** Whether the {@code svg} draws this where it is: false for what is kept to be used or only describes. */
    public boolean drawn() {
        return !unmet;
    }

    /** Draws the document this is in again. */
    public void repaint() {
        if (document != null) document.listener().repaint();
    }

    /** {@code value} in pixels as CSS text: never in an exponent form, which CSS does not read. */
    public static String px(float value) {
        return number(value) + "px";
    }

    private static String number(float value) {
        return new BigDecimal(Float.toString(value)).toPlainString();
    }
}
