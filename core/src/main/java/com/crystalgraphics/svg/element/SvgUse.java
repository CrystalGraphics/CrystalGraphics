package com.crystalgraphics.svg.element;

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
public final class SvgUse extends SvgNode {

    public static final String NAME = "use";

    private String href;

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

    public SvgUse href(String id) {
        href = clean(id);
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

    public float width() {
        return width;
    }

    public float height() {
        return height;
    }

    public SvgUse at(float x, float y) {
        presentation("x", px(x));
        presentation("y", px(y));
        return this;
    }

    public SvgUse size(float width, float height) {
        this.width = width;
        this.height = height;
        presentation("width", px(width));
        presentation("height", px(height));
        return this;
    }
}
