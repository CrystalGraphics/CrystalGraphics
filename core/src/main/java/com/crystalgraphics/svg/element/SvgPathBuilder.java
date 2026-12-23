package com.crystalgraphics.svg.element;

import java.math.BigDecimal;

/**
 * A path from numbers, a method for each letter of {@code d}: for a line that code works out.
 *
 * <pre>{@code
 * SvgShape line = SvgShape.path(p -> {
 *     p.move(0, 40);
 *     for (int day = 1; day < 7; day++) p.line(day * 20, 40 - steps[day]);
 * });
 * SvgShape heart = SvgShape.path(p -> p.move(12, 21).curve(-6, 9, 6, -2, 12, 7).curve(18, -2, 30, 9, 12, 21).close());
 * }</pre>
 *
 * Every place is in the drawing's units, as capital letters are. A path starts with a {@link #move}.
 */
public final class SvgPathBuilder {

    private final StringBuilder d = new StringBuilder();

    /** {@code M}: lifts the pen and puts it down at {@code x y}. */
    public SvgPathBuilder move(float x, float y) {
        return write('M', x, y);
    }

    /** {@code L}: a straight line to {@code x y}. */
    public SvgPathBuilder line(float x, float y) {
        return write('L', x, y);
    }

    /** {@code C}: a curve to {@code x y}, which leaves towards {@code x1 y1} and arrives from {@code x2 y2}. */
    public SvgPathBuilder curve(float x1, float y1, float x2, float y2, float x, float y) {
        return write('C', x1, y1, x2, y2, x, y);
    }

    /** {@code Q}: a curve to {@code x y} pulled towards {@code x1 y1}. */
    public SvgPathBuilder quad(float x1, float y1, float x, float y) {
        return write('Q', x1, y1, x, y);
    }

    /**
     * {@code A}: part of an ellipse {@code rx} by {@code ry}, to {@code x y}.
     *
     * @param far       the long way round, more than half of it
     * @param clockwise which side it bends to
     */
    public SvgPathBuilder arc(float rx, float ry, boolean far, boolean clockwise, float x, float y) {
        return write('A', rx, ry, 0f, far ? 1f : 0f, clockwise ? 1f : 0f, x, y);
    }

    /** {@code Z}: a straight line back to the last {@link #move}. */
    public SvgPathBuilder close() {
        return write('Z');
    }

    private SvgPathBuilder write(char letter, float... numbers) {
        if (d.length() > 0) d.append(' ');
        d.append(letter);
        for (float n : numbers) {
            if (Float.isNaN(n) || Float.isInfinite(n)) throw new IllegalArgumentException("a path has no place " + n);
            d.append(' ').append(new BigDecimal(Float.toString(n)).toPlainString());
        }
        return this;
    }

    /** What it comes to as a {@code d} attribute. */
    @Override
    public String toString() {
        return d.toString();
    }
}
