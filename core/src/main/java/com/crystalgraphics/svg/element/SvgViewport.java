package com.crystalgraphics.svg.element;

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
public final class SvgViewport extends SvgNode {

    public static final String NAME = "svg";

    @Nullable
    private float[] viewBox;
    private String preserveAspectRatio = "xMidYMid meet";

    public SvgViewport() {
        super(NAME);
    }

    public SvgViewport viewBox(float x, float y, float width, float height) {
        viewBox = width > 0f && height > 0f ? new float[] {x, y, width, height} : null;
        repaint();
        return this;
    }

    public SvgViewport preserveAspectRatio(String value) {
        preserveAspectRatio = value == null || value.isBlank() ? "xMidYMid meet" : value.trim();
        repaint();
        return this;
    }

    @Nullable
    public float[] viewBox() {
        return viewBox;
    }

    public String aspect() {
        return preserveAspectRatio;
    }
}
