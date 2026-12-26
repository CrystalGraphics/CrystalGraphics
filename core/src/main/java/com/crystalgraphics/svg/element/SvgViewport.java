package com.crystalgraphics.svg.element;

import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.svg.SvgGeometry;
import com.crystalgraphics.svg.SvgNode;
import javax.annotation.Nullable;

/**
 * An {@code <svg>} inside an {@code <svg>}: a viewport of its own at its {@code x}, {@code y}, {@code width} and
 * {@code height}, with a {@code viewBox} fitted into it. Its contents are clipped to it unless {@code overflow} is visible.
 *
 * <pre>{@code
 * SvgViewport inner = new SvgViewport().viewBox(0, 0, 10, 10);
 * inner.inlineStyle("x: 20px; y: 20px; width: 40px; height: 40px");
 * inner.append(SvgShape.circle(5, 5, 5));
 * }</pre>
 */
public final class SvgViewport extends SvgTypedNode<SvgViewport> {

    public static final String NAME = "svg";

    @Nullable
    private float[] viewBox;
    private String preserveAspectRatio = "xMidYMid meet";

    /** An {@code <svg>} inside an {@code svg}: a viewport at its {@code x y width height}. */
    public SvgViewport() {
        super(NAME);
    }

    private boolean collapsed;

    /** Whether its {@code viewBox} has a zero side, which draws nothing. */
    public boolean collapsed() {
        return collapsed;
    }

    /** {@code viewBox="x y w h"}: the part of the coordinates shown; nothing for a zero size. */
    public SvgViewport viewBox(float x, float y, float width, float height) {
        viewBox = width > 0f && height > 0f ? new float[] {x, y, width, height} : null;
        collapsed = width == 0f || height == 0f;
        repaint();
        return this;
    }

    /** {@code preserveAspectRatio}: {@code none}, or an alignment and {@code meet} or {@code slice}. */
    public SvgViewport preserveAspectRatio(String value) {
        preserveAspectRatio = value == null || value.isBlank() ? "xMidYMid meet" : value.trim();
        repaint();
        return this;
    }

    /** The {@code viewBox} as {@code x, y, w, h}, or null for none. */
    @Nullable
    public float[] viewBox() {
        return viewBox;
    }

    /** The {@code preserveAspectRatio} as written. */
    public String aspect() {
        return preserveAspectRatio;
    }

    /** {@code x} as it is now, an animation included, in the {@code svg}'s units. */
    public float x() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().x(v[0]);
    }

    /** Sets the {@code x} attribute, in units. */
    public SvgViewport x(float value) {
        presentation("x", px(value));
        return this;
    }

    /** {@code y} as it is now, an animation included, in the {@code svg}'s units. */
    public float y() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().y(v[1]);
    }

    /** Sets the {@code y} attribute, in units. */
    public SvgViewport y(float value) {
        presentation("y", px(value));
        return this;
    }

    /** {@code width} as it is now, an animation included, in the {@code svg}'s units. */
    public float width() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().width().or(v[0], 0f);
    }

    /** Sets the {@code width} attribute, in units. */
    public SvgViewport width(float value) {
        presentation("width", px(value));
        return this;
    }

    /** {@code height} as it is now, an animation included, in the {@code svg}'s units. */
    public float height() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().height().or(v[1], 0f);
    }

    /** Sets the {@code height} attribute, in units. */
    public SvgViewport height(float value) {
        presentation("height", px(value));
        return this;
    }
}
