package com.crystalgraphics.svg.element;

import com.crystalgraphics.svg.SvgNode;

/**
 * {@code <foreignObject>}: a rectangle of the picture that a UI host fills with its own elements. The engine keeps only
 * the rectangle; a host without UI skips it, with one warning per document.
 *
 * <pre>{@code
 * svg.append(new SvgForeignObject().at(10, 10, 80, 30));
 * }</pre>
 */
public final class SvgForeignObject extends SvgNode {

    public static final String NAME = "foreignobject";

    private float x, y, width, height;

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

    public float x() {
        return x;
    }

    public float y() {
        return y;
    }

    public float width() {
        return width;
    }

    public float height() {
        return height;
    }
}
