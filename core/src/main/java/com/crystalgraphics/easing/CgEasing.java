package com.crystalgraphics.easing;

/**
 * A timing function: maps progress through an animation, 0 to 1, to how far its value has gone, usually 0 to 1 as
 * well (BACK and ELASTIC leave that range on the way). What a transition, a tween and an effect's curve all ease by.
 *
 * <pre>{@code
 * CgEasing out = CgEasings.OUT_CUBIC;
 * double k = out.ease(0.5);                         // 0.875
 * CgEasing css = CgEasings.cubicBezier(0.42, 0, 0.58, 1);
 * CgEasing mine = t -> t * t;                       // any lambda
 * }</pre>
 *
 * Its slope is how fast the value moves at a point, in eased units per whole duration: what carries a motion's speed
 * into the next one when it is interrupted.
 *
 * <pre>{@code
 * double slope = CgEasings.EASE.velocity(0.5);            // d(eased) / d(progress) at the halfway point
 * double pxPerSecond = slope * (to - from) / durationSeconds;
 * }</pre>
 *
 * <ul>
 *   <li>{@link #ease(double)} may be asked outside 0..1; the library's easings clamp.</li>
 *   <li>{@link #velocity(double)} is exact for the library's curves; a lambda's is measured, a hair either side.</li>
 *   <li>{@link #bake} trades a costly curve (a cubic Bézier) for a piecewise-linear copy that evaluates in a binary
 *       search, for something evaluated many times a frame.</li>
 * </ul>
 */
@FunctionalInterface
public interface CgEasing {

    static double clamp(double t) {
        if (t < 0) return 0;
        if (t > 1) return 1;
        return t;
    }

    double ease(double progress);

    /**
     * The slope at {@code progress}: how fast the eased value changes, per whole duration. Measured by a central
     * difference unless the curve knows its own; 0 outside 0..1, where the library's easings hold still.
     */
    default double velocity(double progress) {
        if (progress < 0 || progress > 1) return 0;
        final double h = 1e-5;
        double low = Math.max(0, progress - h), high = Math.min(1, progress + h);
        return (ease(high) - ease(low)) / (high - low);
    }

    /** {@code current / max} of the way through, clamped. */
    default double ease(double current, double max) {
        return ease(clamp(current / max));
    }

    default double ease(double startTime, double duration, double currentTime) {
        return ease(currentTime - startTime, duration);
    }

    /** For high-precision clocks: nanoseconds or milliseconds. */
    default double ease(long current, long max) {
        return ease(clamp((double) current / max));
    }

    default double ease(long startTime, long duration, long currentTime) {
        return ease(currentTime - startTime, duration);
    }

    /** A piecewise-linear copy sampled at {@code segments} even steps; itself when that is no cheaper. */
    default CgEasing bake(int segments) {
        if (this instanceof CgLinearEasing) return this;
        if (this instanceof CgPiecewiseLinear piecewise && segments >= piecewise.getSegmentCount()) return this;
        return CgEasings.bake(this, segments);
    }
}
