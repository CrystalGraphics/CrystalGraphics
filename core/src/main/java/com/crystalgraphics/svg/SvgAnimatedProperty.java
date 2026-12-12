package com.crystalgraphics.svg;

import javax.annotation.Nullable;


/**
 * A style property SMIL can animate: what {@code attributeName} names. It reads a value's CSS text, mixes two values and
 * writes one onto an element for as long as the animation runs, then gives the property back.
 *
 * <pre>{@code
 * SvgAnimatedProperty r = CascadeAnimatedProperty.named("r");      // null where there is no such property
 * Object from = r.parse("10"), to = r.parse("30");
 * r.start(circle, from);                                           // the cascade's value is shadowed...
 * r.tick(circle, r.interpolate(from, to, 0.5f));
 * r.end(circle);                                                   // ...and comes back
 * }</pre>
 *
 * <ul>
 *   <li>A value is opaque: only the property that parsed it can mix or write it.</li>
 *   <li>{@link #start} once, {@link #tick} each frame after, {@link #end} to give the property back.</li>
 * </ul>
 */
public interface SvgAnimatedProperty {

    /** The property's CSS name. */
    String name();

    /** Whether a bare number is a length in pixels, as in an SVG attribute. */
    boolean takesBarePixels();

    /** The value {@code css} says, or null where it does not read. */
    @Nullable
    Object parse(String css);

    /** {@code t} of the way from {@code from} to {@code to}, each a value this property parsed. */
    Object interpolate(Object from, Object to, float t);

    /** Begins writing {@code value} onto {@code target}, over what the cascade says. */
    void start(SvgNode target, Object value);

    /** Writes the next {@code value}. */
    void tick(SvgNode target, Object value);

    /** Gives the property back to the cascade. */
    void end(SvgNode target);
}
