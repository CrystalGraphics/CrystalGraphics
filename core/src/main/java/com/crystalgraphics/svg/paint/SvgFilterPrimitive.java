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

    /** Numbers an animation puts over what is written, so that moving one formats and parses nothing. */
    @Nullable
    private Map<String, float[]> moving;

    /** Sets an attribute by its SVG name, as written; null takes it back. */
    public SvgFilterPrimitive attribute(String name, @Nullable String value) {
        if (value == null) attributes.remove(name);
        else attributes.put(name, value);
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
        float[] n = numbers(name);
        return n.length > 0 ? n[0] : fallback;
    }

    /** Every number of the attribute; empty where it is not written. */
    public float[] numbers(String name) {
        float[] now = moving == null ? null : moving.get(name);
        return now != null ? now : SvgReader.numbersOf(attributes.getOrDefault(name, ""));
    }

    /**
     * Puts {@code values} over the numbers of {@code name} until given null; the array is kept, not copied. What an
     * animation writes: {@link #attribute} still says what is written.
     */
    public SvgFilterPrimitive animated(String name, @Nullable float[] values) {
        if (values != null) {
            if (moving == null) moving = new HashMap<>(2);
            moving.put(name, values);
        } else if (moving != null) {
            moving.remove(name);
        }
        repaint();
        return this;
    }

    /** Whether the numbers of {@code name} are written or animated. */
    public boolean has(String name) {
        return attributes.containsKey(name) || moving != null && moving.containsKey(name);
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
