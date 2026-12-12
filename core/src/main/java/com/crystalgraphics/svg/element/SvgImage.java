package com.crystalgraphics.svg.element;

import com.crystalgraphics.svg.SvgNode;


/**
 * {@code <image>}: a picture drawn in a rectangle of the {@code svg}, fitted by {@code preserveAspectRatio}.
 *
 * <pre>{@code
 * svg.append(new SvgImage("mymod:textures/ui/badge.png").at(10, 10, 40, 40));
 * }</pre>
 *
 * <ul>
 *   <li>The tag is {@code svg|image}: {@code image} alone is the UI's own element.</li>
 *   <li>{@code href} is a resource id ({@code mymod:textures/x.png}); a {@code data:} address or a web address is not read.</li>
 *   <li>It draws nothing until the picture has loaded, and nothing if the size is zero. Where the {@code width} and
 *       {@code height} are 0, it takes the picture's own size.</li>
 *   <li>Its own {@code opacity}, {@code transform}, {@code clip-path} and {@code filter} apply as for a shape.</li>
 * </ul>
 */
public final class SvgImage extends SvgNode {

    public static final String NAME = "image";

    private String href;
    private float x, y, width, height;
    private String aspect = "xMidYMid meet";

    public SvgImage(String href) {
        super(NAME);
        this.href = href == null ? "" : href;
    }

    public SvgImage at(float x, float y, float width, float height) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        repaint();
        return this;
    }

    public SvgImage href(String href) {
        this.href = href == null ? "" : href;
        repaint();
        return this;
    }

    public SvgImage preserveAspectRatio(String value) {
        aspect = value == null || value.isBlank() ? "xMidYMid meet" : value.trim();
        repaint();
        return this;
    }

    public String href() {
        return href;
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

    public String aspect() {
        return aspect;
    }
}
