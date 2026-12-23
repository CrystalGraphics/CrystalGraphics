package com.crystalgraphics.svg.paint;

import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.parse.SvgReader;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import javax.annotation.Nullable;

/**
 * Any element inside a {@code <filter>}: {@code feGaussianBlur}, {@code feColorMatrix}, {@code feDropShadow},
 * {@code feFuncR}... with its attributes as written ({@code stdDeviation}, {@code type}, {@code values}). Colours
 * ({@code flood-color}, {@code flood-opacity}) are style, so a sheet can set them.
 *
 * <pre>{@code
 * SvgFilterPrimitive blur = new SvgFilterPrimitive("feGaussianBlur").attribute("stdDeviation", "3");
 * filter.append(blur);
 * }</pre>
 *
 * <p>The tag is the name lowercased ({@code fegaussianblur}); {@link #primitive()} keeps the SVG spelling.</p>
 */
public final class SvgFilterPrimitive extends SvgTypedNode<SvgFilterPrimitive> {

    private final String primitive;
    private final Map<String, String> attributes = new HashMap<>();

    /** A primitive by its SVG name: {@code feGaussianBlur}, {@code feFuncR}, {@code fePointLight}. */
    public SvgFilterPrimitive(String primitive) {
        super(primitive.toLowerCase(Locale.ROOT));
        this.primitive = primitive;
    }

    /** The element's SVG name: {@code feGaussianBlur}. */
    public String primitive() {
        return primitive;
    }

    /** An attribute by its SVG name, as written; null where it is not. */
    public SvgFilterPrimitive attribute(String name, String value) {
        attributes.put(name, value);
        repaint();
        return this;
    }

    /** An attribute by its SVG name, as written; null where it is not. */
    @Nullable
    public String attribute(String name) {
        return attributes.get(name);
    }

    /** The first number of the attribute, or {@code fallback}. */
    public float number(String name, float fallback) {
        float[] n = SvgReader.numbersOf(attributes.getOrDefault(name, ""));
        return n.length > 0 ? n[0] : fallback;
    }

    /** Every number of the attribute; empty where it is not written. */
    public float[] numbers(String name) {
        return SvgReader.numbersOf(attributes.getOrDefault(name, ""));
    }

    @Override
    public boolean drawn() {
        return false;
    }

    /** {@code stdDeviation} along each axis: {@code setStdDeviation}. */
    public SvgFilterPrimitive setStdDeviation(float x, float y) {
        return attribute("stdDeviation", x + " " + y);
    }
}
