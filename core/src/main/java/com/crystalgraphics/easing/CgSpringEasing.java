package com.crystalgraphics.easing;

import lombok.Getter;

/**
 * A spring as an easing over a whole duration: it settles by the end and lands exactly on 1 there, so it times like any
 * other curve. Its shape comes from its bounce alone, whatever the duration. Made through {@link CgEasings#spring}.
 *
 * <pre>{@code
 * CgEasing settle = CgEasings.spring(0);                 // no overshoot: critically damped
 * CgEasing lively = CgEasings.spring(0.4);               // overshoots and settles
 * double k = lively.ease(0.3);                           // past 1 on the way
 *
 * // A motion interrupted at 900 px/s, now 200 px from its new end over 0.4 s: its speed carried in
 * CgEasing carried = CgEasings.spring(0.2, 900 * 0.4 / 200);
 * }</pre>
 *
 * <ul>
 *   <li>The starting velocity is in progress per whole duration: {@code pxPerSecond · seconds / distance}.</li>
 *   <li>It settles to within a thousandth of the distance before the end; the end snaps the rest.</li>
 *   <li>Evaluating allocates nothing; making one solves its settle time, so make it once per motion.</li>
 * </ul>
 */
public final class CgSpringEasing implements CgEasing {

    /** Within a thousandth of the distance, and of unit speed, counts as settled. */
    private static final double REST = 1e-3;

    @Getter
    private final double bounce, initialVelocity;
    /** The unit spring: mass 1, stiffness 1. */
    private final double damping;
    /** The spring's seconds that one whole duration spans. */
    private final double span;

    CgSpringEasing(double bounce, double initialVelocity) {
        this.bounce = bounce;
        this.initialVelocity = initialVelocity;
        this.damping = 2 * CgEasings.dampingRatio(bounce);
        // The starting speed in the spring's own time depends on the span it is stretched over, which depends on it
        double span = settle(0), last = -1;
        for (int i = 0; i < 16 && Math.abs(span - last) > 1e-9 * span; i++) {
            last = span;
            span = Math.max(settle(initialVelocity / span), 1e-6);
        }
        this.span = span;
    }

    private double settle(double velocity) {
        return CgSmoothing.springSettleTime(1, 1, damping, -1, velocity, REST, REST);
    }

    @Override
    public double ease(double progress) {
        if (progress <= 0) return 0;
        if (progress >= 1) return 1;
        return 1 + CgSmoothing.springPosition(1, 1, damping, -1, initialVelocity / span, progress * span);
    }

    @Override
    public double velocity(double progress) {
        if (progress < 0 || progress >= 1) return 0;   // snapped at the end, as ease is
        return CgSmoothing.springVelocity(1, 1, damping, -1, initialVelocity / span, progress * span) * span;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CgSpringEasing other && Double.compare(bounce, other.bounce) == 0
                && Double.compare(initialVelocity, other.initialVelocity) == 0;
    }

    @Override
    public int hashCode() {
        return Double.hashCode(bounce) * 31 + Double.hashCode(initialVelocity);
    }

    @Override
    public String toString() {
        return "spring(" + bounce + (initialVelocity != 0 ? ", velocity " + initialVelocity : "") + ")";
    }
}
