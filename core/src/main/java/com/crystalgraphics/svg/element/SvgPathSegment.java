package com.crystalgraphics.svg.element;

import java.util.ArrayList;
import java.util.List;

import com.crystalgraphics.api.vector.CgVectorPath;

/**
 * One command of a path, absolute: {@code M}, {@code L}, {@code Q}, {@code C} or {@code Z} and its numbers. What
 * {@code getPathData} answers on the web, with arcs and the shorthands already turned into these.
 *
 * <pre>{@code
 * for (SvgPathSegment s : shape.getPathData()) {
 *     // s.type() == 'C', s.values() = {x1, y1, x2, y2, x, y}
 * }
 * shape.setPathData(List.of(new SvgPathSegment('M', 0, 0), new SvgPathSegment('L', 10, 10)));
 * }</pre>
 */
public record SvgPathSegment(char type, float... values) {

    /** The commands of {@code path}, in order. */
    public static List<SvgPathSegment> of(CgVectorPath path) {
        List<SvgPathSegment> out = new ArrayList<>();
        path.forEach(new CgVectorPath.Visitor() {
            @Override
            public void moveTo(float x, float y) {
                out.add(new SvgPathSegment('M', x, y));
            }

            @Override
            public void lineTo(float x, float y) {
                out.add(new SvgPathSegment('L', x, y));
            }

            @Override
            public void quadTo(float cx, float cy, float x, float y) {
                out.add(new SvgPathSegment('Q', cx, cy, x, y));
            }

            @Override
            public void cubicTo(float c1x, float c1y, float c2x, float c2y, float x, float y) {
                out.add(new SvgPathSegment('C', c1x, c1y, c2x, c2y, x, y));
            }

            @Override
            public void close() {
                out.add(new SvgPathSegment('Z'));
            }
        });
        return out;
    }

    /** Segments as path data text. */
    public static String text(List<SvgPathSegment> segments) {
        StringBuilder out = new StringBuilder();
        for (SvgPathSegment segment : segments) {
            out.append(segment.type());
            for (float value : segment.values()) out.append(' ').append(value);
        }
        return out.toString();
    }
}
