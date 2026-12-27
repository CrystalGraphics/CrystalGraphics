package com.crystalgraphics.svg.element;

import com.crystalgraphics.svg.SvgGeometry;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.svg.SvgUnits;
import com.crystalgraphics.svg.style.SvgStyle;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.annotation.Nullable;

/**
 * An {@code <svg>} inside an {@code <svg>}: a viewport of its own at its {@code x}, {@code y}, {@code width} and
 * {@code height}, with a {@code viewBox} fitted into it. Its contents are clipped to it unless {@code overflow} is visible.
 *
 * <pre>{@code
 * SvgViewport inner = new SvgViewport().viewBox(0, 0, 10, 10);
 * inner.x(20).y(20).width(40).height(40);   // attributes: CSS width does not size it
 * inner.append(SvgShape.circle(5, 5, 5));
 * }</pre>
 */
public final class SvgViewport extends SvgTypedNode<SvgViewport> {

    public static final String NAME = "svg";

    private static final Pattern LENGTH = Pattern.compile("([+-]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?)\\s*([a-zA-Z]*|%)");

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
        return size("width", svgStyle(), v[0]);
    }

    /**
     * The {@code width} or {@code height} this viewport is drawn at, out of the {@code whole} view around it: its
     * attribute, or all of it where unwritten. CSS {@code width} and {@code height} do not size a nested
     * {@code svg}, as in a browser. A {@code rem}, a viewport unit or a {@code calc()} in the attribute is the
     * cascade's to work out, and is read back from {@code style}.
     *
     * <pre>{@code
     * // <svg style="width: 50px"/> inside a 100 wide view
     * inner.size("width", inner.svgStyle(), 100);   // 100
     * }</pre>
     */
    public float size(String property, SvgStyle style, float whole) {
        boolean across = property.equals("width");
        for (Presentation each : presentations()) {
            if (!each.property().equals(property)) continue;
            Length length = across ? writtenWidth : writtenHeight;
            // Asked on every draw: the attribute is read once, until it is written again
            if (length == null || length.of() != each) {
                length = Length.read(each);
                if (across) writtenWidth = length;
                else writtenHeight = length;
            }
            return switch (length.unit()) {
                case "%" -> length.number() / 100f * whole;
                case "em" -> length.number() * style.font().getTargetPx();
                case "" -> length.number();
                default -> (across ? style.width() : style.height()).or(whole, whole);
            };
        }
        return whole;
    }

    /** A written size: pixels under {@code ""}, {@code %}, {@code em}, or {@code "css"} for what is left to the cascade. */
    private record Length(Presentation of, float number, String unit) {
        private static Length read(Presentation of) {
            Matcher m = LENGTH.matcher(of.css().trim());
            if (!m.matches()) return new Length(of, 0f, "css");
            float n = Float.parseFloat(m.group(1));
            String unit = m.group(2).toLowerCase(Locale.ROOT);
            return switch (unit) {
                case "%", "em" -> new Length(of, n, unit);
                case "", "px", "in", "cm", "mm", "q", "pt", "pc" -> new Length(of, n * SvgUnits.pixels(unit), "");
                default -> new Length(of, n, "css");
            };
        }
    }

    @Nullable
    private Length writtenWidth, writtenHeight;

    /** Sets the {@code width} attribute, in units. */
    public SvgViewport width(float value) {
        presentation("width", px(value));
        return this;
    }

    /** {@code height} as it is now, an animation included, in the {@code svg}'s units. */
    public float height() {
        float[] v = SvgGeometry.viewport(this);
        return size("height", svgStyle(), v[1]);
    }

    /** Sets the {@code height} attribute, in units. */
    public SvgViewport height(float value) {
        presentation("height", px(value));
        return this;
    }
}
