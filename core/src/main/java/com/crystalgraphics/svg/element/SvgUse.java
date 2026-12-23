package com.crystalgraphics.svg.element;

import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.svg.SvgGeometry;
import com.crystalgraphics.svg.style.SvgStyle;
import com.crystalgraphics.svg.SvgNode;

/**
 * {@code <use>}: another element of the same {@code svg}, drawn here, moved by {@code x} and {@code y}. A
 * {@link SvgSymbol} it names is fitted into its {@code width} and {@code height} (the whole viewport where they are
 * not set).
 *
 * <pre>{@code
 * svg.append(new SvgUse("star").at(10, 10).size(30, 30));
 * }</pre>
 *
 * <ul>
 *   <li>The element is found by its id among the {@code svg}'s own; a name that finds nothing draws nothing.</li>
 *   <li>The copy inherits from the {@code use}: {@code <use fill="gold">} colours what names no fill of its own.
 *       Rules match the element where it sits.</li>
 *   <li>A chain of uses that comes round to itself stops after eight.</li>
 * </ul>
 */
public final class SvgUse extends SvgTypedNode<SvgUse> {

    public static final String NAME = "use";

    private String href;

    /** A {@code <use>} of the node with id {@code href}. */
    public SvgUse(String href) {
        super(NAME);
        this.href = clean(href);
    }

    private static String clean(String href) {
        String text = href == null ? "" : href.trim();
        return text.startsWith("#") ? text.substring(1) : text;
    }

    /** The id of what it draws, without the {@code #}. */
    public String href() {
        return href;
    }

    /** The id it names. */
    public SvgUse href(String id) {
        href = clean(id);
        if (document() != null) document().listener().referenceChanged(this);
        repaint();
        return this;
    }

    private float width = Float.NaN, height = Float.NaN;

    /**
     * The size written as the {@code width} and {@code height} attributes, NaN where not written. It sizes what the use
     * names ahead of any CSS {@code width}.
     */
    public SvgUse attributeSize(float width, float height) {
        this.width = width;
        this.height = height;
        repaint();
        return this;
    }

    /** Its {@code width} attribute, or NaN. */
    public float width() {
        return width;
    }

    /** Its {@code height} attribute, or NaN. */
    public float height() {
        return height;
    }

    /** Where the copy is put. */
    public SvgUse at(float x, float y) {
        presentation("x", px(x));
        presentation("y", px(y));
        return this;
    }

    /** Its {@code width} and {@code height}, in pixels. */
    public SvgUse size(float width, float height) {
        this.width = width;
        this.height = height;
        presentation("width", px(width));
        presentation("height", px(height));
        return this;
    }

    /**
     * The width this gives what it names: the {@code width} attribute, else its style's against {@code reference}, else
     * NaN, where the named element keeps its own.
     */
    public float sizedWidth(SvgStyle style, float reference) {
        return Float.isNaN(width) ? style.width().or(reference, Float.NaN) : width;
    }

    /** As {@link #sizedWidth}, for the height. */
    public float sizedHeight(SvgStyle style, float reference) {
        return Float.isNaN(height) ? style.height().or(reference, Float.NaN) : height;
    }

    /** {@code x} as it is now, an animation included, in the {@code svg}'s units. */
    public float x() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().x(v[0]);
    }

    /** Sets the {@code x} attribute, in units. */
    public SvgUse x(float value) {
        presentation("x", px(value));
        return this;
    }

    /** {@code y} as it is now, an animation included, in the {@code svg}'s units. */
    public float y() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().y(v[1]);
    }

    /** Sets the {@code y} attribute, in units. */
    public SvgUse y(float value) {
        presentation("y", px(value));
        return this;
    }
}
