package com.crystalgraphics.svg.element;

import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.svg.SvgNode;

/**
 * {@code <foreignObject>}: a rectangle of the picture that a UI host fills with its own elements. The engine keeps only
 * the rectangle; a host without UI skips it, with one warning per document.
 *
 * <pre>{@code
 * svg.append(new SvgForeignObject().at(10, 10, 80, 30));
 * }</pre>
 */
public final class SvgForeignObject extends SvgTypedNode<SvgForeignObject> {

    public static final String NAME = "foreignobject";

    private float x, y, width, height;

    /** A {@code <foreignObject>}: a rectangle of the picture that holds the host's own elements. */
    public SvgForeignObject() {
        super(NAME);
    }

    /** The rectangle in the document's units. */
    public SvgForeignObject at(float x, float y, float width, float height) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        presentation("x", px(x));
        presentation("y", px(y));
        presentation("width", px(width));
        presentation("height", px(height));
        return this;
    }

    /** The left edge, in the {@code svg}'s units. */
    public float x() {
        return x;
    }

    /** The top edge. */
    public float y() {
        return y;
    }

    /** The width, in the {@code svg}'s units. */
    public float width() {
        return width;
    }

    /** The height. */
    public float height() {
        return height;
    }
}
