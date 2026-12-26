package com.crystalgraphics.svg.element;

import com.crystalgraphics.svg.SvgTypedNode;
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
public final class SvgSymbol extends SvgTypedNode<SvgSymbol> {

    public static final String NAME = "symbol";

    @Nullable
    private float[] viewBox;
    private String preserveAspectRatio = "xMidYMid meet";
    private float width = Float.NaN, height = Float.NaN;
    private boolean collapsed;

    /** A {@code <symbol>}: drawn only where a {@code use} names it. */
    public SvgSymbol() {
        super(NAME);
    }

    /** {@code viewBox="x y w h"}: the part of the coordinates shown; nothing for a zero size. */
    public SvgSymbol viewBox(float x, float y, float width, float height) {
        viewBox = width > 0f && height > 0f ? new float[] {x, y, width, height} : null;
        collapsed = width == 0f || height == 0f;
        repaint();
        return this;
    }

    /** {@code preserveAspectRatio}: {@code none}, or an alignment and {@code meet} or {@code slice}. */
    public SvgSymbol preserveAspectRatio(String value) {
        preserveAspectRatio = value == null || value.isBlank() ? "xMidYMid meet" : value.trim();
        repaint();
        return this;
    }

    /** The {@code viewBox} as {@code x, y, w, h}, or null for none. */
    @Nullable
    public float[] viewBox() {
        return viewBox;
    }

    /**
     * The {@code width} and {@code height} attributes: its size under a {@code use} that gives none. NaN for none.
     *
     * <pre>{@code
     * symbol.size(16, 16);   // <use href="#star"/> draws it 16 square
     * }</pre>
     */
    public SvgSymbol size(float width, float height) {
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

    /** Whether its {@code viewBox} has a zero side, which draws nothing. */
    public boolean collapsed() {
        return collapsed;
    }

    /** The {@code preserveAspectRatio} as written. */
    public String aspect() {
        return preserveAspectRatio;
    }

    @Override
    public boolean drawn() {
        return false;
    }
}
