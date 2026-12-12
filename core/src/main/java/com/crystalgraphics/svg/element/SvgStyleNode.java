package com.crystalgraphics.svg.element;

import com.crystalgraphics.svg.SvgNode;

/**
 * {@code <style>}: the text of a stylesheet inside the document. A cascade source adds it to its rules; the basic source
 * reads the simple rules of it.
 *
 * <pre>{@code
 * svg.append(new SvgStyleNode(".track { stroke: #8cf }"));
 * }</pre>
 */
public final class SvgStyleNode extends SvgNode {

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
}
