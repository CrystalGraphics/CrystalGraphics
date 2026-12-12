package com.crystalgraphics.svg.element;

import com.crystalgraphics.svg.SvgNode;
import javax.annotation.Nullable;


/**
 * {@code <symbol>}: a picture with a {@code viewBox} of its own, drawn only by a {@link SvgUse} that names it, fitted
 * into the use's {@code width} and {@code height}.
 *
 * <pre>{@code
 * SvgSymbol star = new SvgSymbol().viewBox(0, 0, 10, 10);
 * star.append(SvgShape.polygon(5, 0, 6, 4, 10, 4, 7, 6.5f, 8, 10, 5, 8, 2, 10, 3, 6.5f, 0, 4, 4, 4));
 * star.setId("star");
 * }</pre>
 */
public final class SvgSymbol extends SvgNode {

    public static final String NAME = "symbol";

    @Nullable
    private float[] viewBox;
    private String preserveAspectRatio = "xMidYMid meet";

    public SvgSymbol() {
        super(NAME);
    }

    public SvgSymbol viewBox(float x, float y, float width, float height) {
        viewBox = width > 0f && height > 0f ? new float[] {x, y, width, height} : null;
        repaint();
        return this;
    }

    public SvgSymbol preserveAspectRatio(String value) {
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
