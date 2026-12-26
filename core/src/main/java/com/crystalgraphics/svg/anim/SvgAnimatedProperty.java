package com.crystalgraphics.svg.anim;

import com.crystalgraphics.svg.SvgNode;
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

    /** The value {@code css} says, or null where it does not read. */
    @Nullable
    Object parse(String css);

    /** {@code t} of the way from {@code from} to {@code to}, each a value this property parsed. */
    Object interpolate(Object from, Object to, float t);

    /**
     * {@link #interpolate}, reusing {@code into} where it can: an earlier answer of this method that nothing else holds,
     * or null. What a property may skip.
     */
    default Object interpolate(Object from, Object to, float t, @Nullable Object into) {
        return interpolate(from, to, t);
    }

    /** {@link #add}, reusing {@code into} as {@link #interpolate(Object, Object, float, Object)} does. */
    @Nullable
    default Object add(Object a, Object b, @Nullable Object into) {
        return add(a, b);
    }

    /**
     * {@code a} and {@code b} summed, for {@code additive} and {@code accumulate}; null where this property's values do
     * not add (a keyword, a colour), and then an animation of it only switches between its values.
     */
    @Nullable
    default Object add(Object a, Object b) {
        return null;
    }

    /** {@code a} with one more repeat's end {@code b} on top, for {@code accumulate}: the sum, unless a property says. */
    @Nullable
    default Object accumulate(Object a, Object b) {
        return add(a, b);
    }

    /** What adds nothing: the {@code from} of a {@code by} animation. Null where values do not add. */
    @Nullable
    default Object zero() {
        return null;
    }

    /** Whether values of this property add and mix, so {@code additive} and a {@code by} animation mean something. */
    default boolean supportsAddition() {
        return zero() != null;
    }

    /** Whether values between two of its values mean something (a path of one shape), though they may not add. */
    default boolean interpolates() {
        return supportsAddition();
    }

    /** How far apart two values are, in any one unit, for {@code calcMode="paced"}; negative where it cannot say. */
    default float distance(Object a, Object b) {
        return -1f;
    }

    /** The value the cascade gives {@code target} with no animation running, or null where it cannot say. */
    @Nullable
    default Object base(SvgNode target) {
        return null;
    }

    /** Begins writing {@code value} onto {@code target}, over what the cascade says. */
    void start(SvgNode target, Object value);

    /** Writes the next {@code value}. */
    void tick(SvgNode target, Object value);

    /** Gives the property back to the cascade. */
    void end(SvgNode target);
}
