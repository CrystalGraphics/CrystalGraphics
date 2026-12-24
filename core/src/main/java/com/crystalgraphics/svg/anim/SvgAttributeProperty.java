package com.crystalgraphics.svg.anim;

import javax.annotation.Nullable;

import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.element.SvgShape;
import com.crystalgraphics.svg.element.SvgSymbol;
import com.crystalgraphics.svg.element.SvgView;
import com.crystalgraphics.svg.element.SvgViewport;
import com.crystalgraphics.svg.paint.SvgMarker;
import com.crystalgraphics.svg.parse.SvgReader;

/**
 * An attribute that is not style and SMIL still animates: {@code viewBox}, a poly's {@code points}, a line's ends and
 * {@code class}.
 * The engine writes these itself, whichever style source the document has.
 *
 * <pre>{@code
 * svg.append(SvgAnimation.animate("viewBox").values("0 0 100 100", "25 25 50 50").dur("2s"));   // a zoom
 * }</pre>
 */
final class SvgAttributeProperty implements SvgAnimatedProperty {

    private final String name;

    private SvgAttributeProperty(String name) {
        this.name = name;
    }

    /** The property of {@code attributeName}, lowercased, on {@code target}, or null where it is style's to animate. */
    @Nullable
    static SvgAnimatedProperty named(String name, @Nullable SvgNode target) {
        return switch (name) {
            case "viewbox", "points", "class" -> new SvgAttributeProperty(name);
            // A gradient has these names too, and nothing here to write them
            case "x1", "y1", "x2", "y2" -> isLine(target) ? new SvgAttributeProperty(name) : null;
            default -> null;
        };
    }

    private static boolean isLine(@Nullable SvgNode target) {
        return target instanceof SvgShape shape && shape.kind() == SvgShape.Kind.LINE;
    }

    /** Whether this is one number of a line. */
    private boolean isEnd() {
        return name.length() == 2;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    @Nullable
    public Object parse(String css) {
        if (name.equals("class")) return css.trim();
        float[] numbers = SvgReader.numbersOf(css);
        if (name.equals("viewbox")) return numbers.length == 4 ? numbers : null;
        if (isEnd()) return numbers.length == 1 ? numbers : null;
        return numbers.length >= 4 ? numbers : null;
    }

    @Override
    public boolean interpolates() {
        return !name.equals("class");
    }

    @Override
    public Object interpolate(Object from, Object to, float t) {
        if (!(from instanceof float[] a) || !(to instanceof float[] b) || a.length != b.length) return t < 0.5f ? from : to;
        float[] out = new float[a.length];
        for (int i = 0; i < out.length; i++) out[i] = a[i] + (b[i] - a[i]) * t;
        return out;
    }

    @Override
    @Nullable
    public Object add(Object a, Object b) {
        if (!(a instanceof float[] x) || !(b instanceof float[] y) || x.length != y.length) return null;
        float[] out = new float[x.length];
        for (int i = 0; i < out.length; i++) out[i] = x[i] + y[i];
        return out;
    }

    @Override
    @Nullable
    public Object zero() {
        return name.equals("viewbox") ? new float[4] : isEnd() ? new float[1] : null;
    }

    @Override
    @Nullable
    public Object base(SvgNode target) {
        Object kept = target.shadowed(name);
        return kept != null ? kept : read(target);
    }

    @Override
    public void start(SvgNode target, Object value) {
        Object before = read(target);
        if (before != null) target.shadow(name, before);
        write(target, value);
    }

    @Override
    public void tick(SvgNode target, Object value) {
        write(target, value);
    }

    @Override
    public void end(SvgNode target) {
        Object before = target.shadowed(name);
        if (before != null) write(target, before);
        target.shadow(name, null);
    }

    /** What the node says now; empty where it says nothing. */
    @Nullable
    private Object read(SvgNode target) {
        if (name.equals("class")) return String.join(" ", target.classes());
        if (name.equals("points")) return target instanceof SvgShape shape ? shape.pointList() : null;
        if (isEnd()) {
            SvgShape line = (SvgShape) target;
            return new float[] {switch (name) {
                case "x1" -> line.x1();
                case "y1" -> line.y1();
                case "x2" -> line.x2();
                default -> line.y2();
            }};
        }
        float[] box = target instanceof SvgDocument d ? d.viewBox() : target instanceof SvgViewport v ? v.viewBox()
                : target instanceof SvgSymbol s ? s.viewBox() : target instanceof SvgMarker m ? m.viewBox()
                : target instanceof SvgView v ? v.viewBox() : null;
        return box != null ? box.clone() : new float[4];
    }

    private void write(SvgNode target, Object value) {
        if (name.equals("class")) {
            if (value instanceof String text) target.classes(text);
            return;
        }
        if (!(value instanceof float[] n)) return;
        if (name.equals("points")) {
            if (target instanceof SvgShape shape) shape.points(n);
        } else if (isEnd()) {
            SvgShape line = (SvgShape) target;
            switch (name) {
                case "x1" -> line.x1(n[0]);
                case "y1" -> line.y1(n[0]);
                case "x2" -> line.x2(n[0]);
                default -> line.y2(n[0]);
            }
        } else if (n.length == 4) {
            // A zero size clears it, which is what a node with none reads back as
            if (target instanceof SvgDocument d) d.viewBox(n[0], n[1], n[2], n[3]);
            else if (target instanceof SvgViewport v) v.viewBox(n[0], n[1], n[2], n[3]);
            else if (target instanceof SvgSymbol s) s.viewBox(n[0], n[1], n[2], n[3]);
            else if (target instanceof SvgMarker m) m.viewBox(n[0], n[1], n[2], n[3]);
            else if (target instanceof SvgView v) v.viewBox(n[0], n[1], n[2], n[3]);
        }
    }
}
