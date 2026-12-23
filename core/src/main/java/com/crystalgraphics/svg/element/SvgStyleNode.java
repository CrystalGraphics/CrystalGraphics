package com.crystalgraphics.svg.element;

import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.svg.SvgNode;

/**
 * {@code <style>}: the text of a stylesheet inside the document. A cascade source adds it to its rules; the basic source
 * reads the simple rules of it.
 *
 * <pre>{@code
 * svg.append(new SvgStyleNode(".track { stroke: #8cf }"));
 * }</pre>
 */
public final class SvgStyleNode extends SvgTypedNode<SvgStyleNode> {

    public static final String NAME = "style";

    private final String css;

    /** A {@code <style>} with its sheet's text. */
    public SvgStyleNode(String css) {
        super(NAME);
        this.css = css == null ? "" : css;
    }

    /** The sheet's text. */
    public String css() {
        return css;
    }

    @Override
    public boolean drawn() {
        return false;
    }

    private String type = "text/css", media = "", title = "";
    private boolean disabled;

    /** The {@code type}; anything but {@code text/css} applies nothing. */
    public String type() {
        return type;
    }

    /** The media query it applies under, or empty. */
    public String media() {
        return media;
    }

    public String title() {
        return title;
    }

    /** Whether it has been switched off. */
    public boolean disabled() {
        return disabled;
    }

    /** Sets {@code type}, {@code media} or {@code title}, by name. */
    public SvgStyleNode attribute(String name, String value) {
        if (name.equals("type")) type = value;
        else if (name.equals("media")) media = value;
        else if (name.equals("title")) title = value;
        changed();
        return this;
    }

    /**
     * Switches the sheet off or on, as {@code style.disabled} does.
     *
     * <pre>{@code
     * dark.disabled(true);
     * }</pre>
     */
    public SvgStyleNode disabled(boolean off) {
        disabled = off;
        changed();
        return this;
    }

    /** What it applies: nothing when off or not CSS, under its media query where it has one. */
    public String applied() {
        if (disabled || !(type.isEmpty() || type.equalsIgnoreCase("text/css"))) return "";
        return media.isBlank() || media.equalsIgnoreCase("all") ? css() : "@media " + media + " {\n" + css() + "\n}";
    }

    private void changed() {
        if (document() == null) return;
        document().listener().sheetChanged(this);
        document().restyled();
    }
}
