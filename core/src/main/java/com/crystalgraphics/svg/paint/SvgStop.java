package com.crystalgraphics.svg.paint;

import com.crystalgraphics.svg.SvgNode;

/**
 * {@code <stop>}: one colour of an {@link SvgGradient}, at {@code offset} along it. Its colour is
 * {@code stop-color} and {@code stop-opacity}, so a sheet can set both.
 *
 * <pre>{@code
 * gradient.append(new SvgStop(0f).setStyle("stop-color: gold"));
 * }</pre>
 */
public final class SvgStop extends SvgNode {

    public static final String NAME = "stop";

    private float offset;

    /** @param offset 0 to 1, along the gradient; one below an earlier stop's is raised to it */
    public SvgStop(float offset) {
        super(NAME);
        this.offset = Math.max(0f, Math.min(1f, offset));
    }

    /** Where it is along the gradient, 0 to 1. */
    public float offset() {
        return offset;
    }

    /** Moves the stop, clamped to 0 to 1. */
    public SvgStop offset(float offset) {
        this.offset = Math.max(0f, Math.min(1f, offset));
        repaint();
        return this;
    }

    @Override
    public boolean drawn() {
        return false;
    }
}
