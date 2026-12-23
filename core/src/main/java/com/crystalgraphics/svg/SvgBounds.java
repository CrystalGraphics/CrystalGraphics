package com.crystalgraphics.svg;

/**
 * The smallest upright rectangle round a node, its strokes left out.
 *
 * <pre>{@code
 * SvgBounds wood = SvgGeometry.box(map.find("wood"));
 * label.at(wood.middleX(), wood.top() - 4);
 * }</pre>
 */
public record SvgBounds(float left, float top, float width, float height) {

    public float right() {
        return left + width;
    }

    public float bottom() {
        return top + height;
    }

    public float middleX() {
        return left + width / 2f;
    }

    public float middleY() {
        return top + height / 2f;
    }

    /** Whether it covers nothing: a node with nothing drawn in it. */
    public boolean isEmpty() {
        return !(width > 0f) && !(height > 0f);
    }
}
