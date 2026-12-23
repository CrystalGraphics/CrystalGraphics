package com.crystalgraphics.svg;

/**
 * A place on a shape's line, and which way the line goes there.
 *
 * <pre>{@code
 * SvgPoint at = SvgGeometry.pointAt(road, 40);
 * car.moveTo(at.x(), at.y()).turn(at.angle());
 * }</pre>
 *
 * @param angle degrees, clockwise from pointing right, as {@link SvgNode#turn} takes
 */
public record SvgPoint(float x, float y, float angle) {
}
