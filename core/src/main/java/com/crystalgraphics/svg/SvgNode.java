package com.crystalgraphics.svg;

import com.crystalgraphics.svg.anim.SvgAnimation;
import com.crystalgraphics.svg.element.SvgDefs;
import com.crystalgraphics.svg.element.SvgStyleNode;
import com.crystalgraphics.svg.element.SvgSymbol;
import com.crystalgraphics.svg.paint.SvgClipPath;
import com.crystalgraphics.svg.paint.SvgFilter;
import com.crystalgraphics.svg.paint.SvgFilterPrimitive;
import com.crystalgraphics.svg.paint.SvgGradient;
import com.crystalgraphics.svg.paint.SvgMarker;
import com.crystalgraphics.svg.paint.SvgMask;
import com.crystalgraphics.svg.paint.SvgPattern;
import com.crystalgraphics.svg.paint.SvgStop;
import com.crystalgraphics.svg.style.SvgStyle;
import com.crystalgraphics.svg.style.SvgStyleSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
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
    @Nullable
    private SvgNode parent;
    private final List<SvgNode> children = new ArrayList<>();
    private final List<SvgNode> childView = Collections.unmodifiableList(children);
    @Nullable
    private SvgStyle style;
    @Nullable
    private SvgDocument document;
    @Nullable
    private Object host;

    protected SvgNode(String tag) {
        this.tag = tag;
    }

    /** The element's name: {@code circle}, {@code g}, {@code lineargradient}. */
    public final String tag() {
        return tag;
    }

    public final String id() {
        return id;
    }

    /** {@code id="..."}: what {@code use}, paint servers and {@code url(#id)} name. */
    public SvgNode id(String id) {
        this.id = id == null ? "" : id;
        if (document != null) {
            document.listener().idChanged(this);
            document.restyle();
        }
        return this;
    }

    public final Set<String> classes() {
        return Collections.unmodifiableSet(classes);
    }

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
        if (shadowed == null) shadowed = new java.util.HashMap<>(2);
        if (value == null) shadowed.remove(name);
        else shadowed.put(name, value);
    }

    @Nullable
    private java.util.Map<String, Object> shadowed;

    public SvgNode removeClass(String name) {
        if (classes.remove(name) && document != null) {
            document.listener().classesChanged(this);
            document.restyle();
        }
        return this;
    }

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
        child.parent = this;
        children.add(child);
        SvgDocument in = document();
        if (in != null) child.enter(in);
        return this;
    }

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
        in.listener().attached(this);
        for (SvgNode child : new ArrayList<>(children)) child.enter(in);
        attached();
        in.listener().repaint();
    }

    private void leave(SvgDocument in) {
        for (SvgNode child : new ArrayList<>(children)) child.leave(in);
        detached();
        in.listener().detached(this);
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

    /** The presentation attributes in the order they were written. */
    public final List<Presentation> presentations() {
        return Collections.unmodifiableList(presentations);
    }

    /** The nearest {@code paint-order} written as an attribute or in {@code style=""} at or above this node, or null. */
    @Nullable
    public final String writtenPaintOrder() {
        for (SvgNode n = this; n != null; n = n.parent) {
            String written = null;
            for (String declaration : n.inlineStyle.split(";")) {
                int colon = declaration.indexOf(':');
                if (colon > 0 && declaration.substring(0, colon).trim().equals("paint-order")) written = declaration.substring(colon + 1).trim();
            }
            if (written == null) {
                for (Presentation each : n.presentations) if (each.property().equals("paint-order")) written = each.css().trim();
            }
            if (written != null) return written;
        }
        return null;
    }

    @Nullable
    private Integer tabIndex;

    /** {@code tabindex}: null where the node is not focusable; below zero it takes focus by click and not by Tab. */
    @Nullable
    public final Integer tabIndex() {
        return tabIndex;
    }

    public final SvgNode tabIndex(@Nullable Integer index) {
        tabIndex = index;
        return this;
    }

    /** {@code property} as written on this node alone (attribute or {@code style=""}), or null: for what does not inherit. */
    @Nullable
    public final String writtenOwn(String property) {
        String written = null;
        for (String declaration : inlineStyle.split(";")) {
            int colon = declaration.indexOf(':');
            if (colon > 0 && declaration.substring(0, colon).trim().equals(property)) written = declaration.substring(colon + 1).trim();
        }
        if (written == null) for (Presentation each : presentations) if (each.property().equals(property)) written = each.css().trim();
        return written;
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

    private int colorVersion = -1;
    private boolean colorDeclared;

    /**
     * Whether this node or one above it writes {@code color} as an attribute or in {@code style=""}: {@code currentcolor}
     * is then that colour, where otherwise it is the colour the picture is drawn in. Rules in a sheet are not read.
     */
    public final boolean declaresColor() {
        int version = document == null ? 0 : document.styleVersion();
        if (colorVersion != version) {
            boolean found = false;
            for (SvgNode n = this; n != null && !found; n = n.parent) {
                for (Presentation each : n.presentations) found |= each.property().equals("color");
                for (String declaration : n.inlineStyle.split(";")) found |= declaration.trim().startsWith("color");
            }
            colorDeclared = found;
            colorVersion = version;
        }
        return colorDeclared;
    }

    /**
     * What {@code property} ({@code fill} or {@code stroke}) names as {@code context-fill} or {@code context-stroke}, from the
     * nearest node at or above this that writes it as an attribute or in {@code style=""}; null where it names neither.
     * Rules in a sheet are not read.
     */
    @Nullable
    public final String contextPaint(String property) {
        for (SvgNode n = this; n != null; n = n.parent) {
            String written = null;
            for (String declaration : n.inlineStyle.split(";")) {
                int colon = declaration.indexOf(':');
                if (colon > 0 && declaration.substring(0, colon).trim().equals(property)) written = declaration.substring(colon + 1).trim();
            }
            if (written == null) {
                // A colour is stored as the colour longhand, a server as the shorthand
                for (Presentation each : n.presentations) {
                    if (each.property().equals(property) || each.property().equals(property + "-color")) written = each.css().trim();
                }
            }
            if (written != null) return written.equals("context-fill") || written.equals("context-stroke") ? written : null;
        }
        return null;
    }

    /** {@code style="..."}: declarations that beat the sheets' rules. */
    public SvgNode inlineStyle(String declarations) {
        inlineStyle = declarations == null ? "" : declarations;
        if (document != null) {
            document.listener().inlineDeclared(this, inlineStyle);
            document.restyle();
        }
        return this;
    }

    public final String inlineStyle() {
        return inlineStyle;
    }

    /** What this node is in the host that drew it: the element that stands for it, or null. */
    @Nullable
    public final Object host() {
        return host;
    }

    public final void host(@Nullable Object host) {
        this.host = host;
    }

    /** Whether the {@code svg} draws this where it is: false for what is kept to be used or only describes. */
    public boolean drawn() {
        return !(this instanceof SvgDefs || this instanceof SvgSymbol || this instanceof SvgGradient
                || this instanceof SvgStop || this instanceof SvgClipPath || this instanceof SvgAnimation
                || this instanceof SvgPattern || this instanceof SvgFilter || this instanceof SvgFilterPrimitive
                || this instanceof SvgMarker || this instanceof SvgMask || this instanceof SvgInfo
                || this instanceof SvgStyleNode);
    }

    /** Draws the document this is in again. */
    public void repaint() {
        if (document != null) document.listener().repaint();
    }

    /** {@code value} in pixels as CSS text: never in an exponent form, which CSS does not read. */
    public static String px(float value) {
        return new java.math.BigDecimal(Float.toString(value)).toPlainString() + "px";
    }
}
