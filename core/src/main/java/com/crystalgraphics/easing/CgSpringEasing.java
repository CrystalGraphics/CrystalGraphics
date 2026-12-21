package com.crystalgraphics.easing;

import lombok.Getter;

/**
 * A spring as an easing over a whole duration: it settles by the end and lands exactly on 1 there, so it times like any
 * other curve. Its shape comes from its bounce alone, whatever the duration. Made through {@link CgEasings#spring}, or
 * from a spring's physics, which also gives the duration it settles in.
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
 * A spring described by its physics, or by a bounce and how long it seems to take, settles in a time of its own:
 *
 * <pre>{@code
 * CgSpringEasing drawer = CgSpringEasing.physics(1, 170, 26, 0);     // mass, stiffness, damping, starting speed
 * double seconds = drawer.seconds();                                  // how long it takes to settle: its duration
 * CgSpringEasing snappy = CgSpringEasing.visual(0.15, 0.3, 0);        // bounce 0.15, seems to take 0.3 s
 * }</pre>
 *
 * A velocity that another motion leaves behind is carried by the spring's own response to it, added on top: springs
 * are linear, so the sum is exactly the spring started with that velocity.
 *
 * <pre>{@code
 * CgSpringEasing next = CgEasings.spring(0.2).withCarry(maxCarried);   // settles the carried speeds too
 * double offset = next.response(p, carried);                           // in units of the carried line
 * }</pre>
 *
 * <ul>
 *   <li>A starting velocity is in progress per whole duration: {@code pxPerSecond · seconds / distance}; for
 *       {@link #physics} and {@link #visual}, in progress per second.</li>
 *   <li>It settles to within a thousandth of the distance before the end; the end snaps the rest.</li>
 *   <li>Evaluating allocates nothing; making one solves its settle time, so make it once per motion.</li>
 * </ul>
 */
public final class CgSpringEasing implements CgEasing {

    /** Within a thousandth of the distance, and of unit speed, counts as settled. */
    private static final double REST = 1e-3;

    @Getter
    private final double bounce;
    private final double ratio;
    /** The unit spring: mass 1, stiffness 1. */
    private final double damping;
    /** The spring's own time one duration spans, and its starting velocity in that time. */
    private final double span, start;
    /** The largest carried velocity the span settles, per whole duration; 0 for none. */
    private final double carry;
    /** The spring's angular frequency, radians a second, for one with physics; NaN for one timed by its item. */
    private final double omega;

    CgSpringEasing(double bounce, double velocity) {
        this(bounce, CgEasings.dampingRatio(bounce), velocity, 0, Double.NaN);
    }

    /**
     * @param velocity per whole duration, or per second where {@code omega} is a number
     * @param carry    per whole duration
     */
    private CgSpringEasing(double bounce, double ratio, double velocity, double carry, double omega) {
        this.bounce = bounce;
        this.ratio = ratio;
        this.damping = 2 * ratio;
        this.carry = Math.abs(carry);
        this.omega = omega;
        if (Double.isNaN(omega)) {
            // Speeds per duration are, in the spring's own time, over the span they are stretched across
            double span = Math.max(settle(0, 0), 1e-6), last = -1;
            for (int i = 0; i < 16 && Math.abs(span - last) > 1e-9 * span; i++) {
                last = span;
                span = Math.max(Math.max(settle(velocity / span, 0), settle(0, this.carry / span)), 1e-6);
            }
            this.span = span;
            this.start = velocity / span;
        } else {
            this.start = velocity / omega;
            double span = settle(start, 0);
            this.span = Math.max(span, 1e-6);
        }
    }

    /** When the unit spring from -1 at {@code velocity}, and a response to {@code carried} from rest, have both settled. */
    private double settle(double velocity, double carried) {
        double main = CgSmoothing.springSettleTime(1, 1, damping, -1, velocity, REST, REST);
        return carried == 0 ? main : Math.max(main, CgSmoothing.springSettleTime(1, 1, damping, 0, carried, REST, REST));
    }

    /**
     * A spring of mass, stiffness and damping, starting at {@code velocity} (progress a second): its easing over the
     * time it settles in, {@link #seconds()}. UIKit's {@code settlingDuration}, worked out up front.
     *
     * <pre>{@code
     * CgSpringEasing spring = CgSpringEasing.physics(1, 170, 26, 0);
     * element.animate(frames, new EffectTiming().duration(spring.seconds() * 1000).easing(spring));
     * }</pre>
     *
     * @throws IllegalArgumentException if mass or stiffness is not positive, or damping is negative
     */
    public static CgSpringEasing physics(double mass, double stiffness, double damping, double velocity) {
        if (!(mass > 0) || !(stiffness > 0) || !(damping >= 0)) {
            throw new IllegalArgumentException("a spring needs mass and stiffness above 0, damping at least 0");
        }
        double ratio = Math.max(damping / (2 * Math.sqrt(mass * stiffness)), 0.05);
        return new CgSpringEasing(bounceOf(ratio), ratio, velocity, 0, Math.sqrt(stiffness / mass));
    }

    /**
     * A spring with {@code bounce} that seems to take {@code seconds}: the time to reach its end and first overshoot, as
     * Motion's {@code visualDuration}. It settles a little later, at {@link #seconds()}.
     *
     * <pre>{@code
     * CgSpringEasing snappy = CgSpringEasing.visual(0.15, 0.3, 0);
     * }</pre>
     *
     * Motion's {@code visualDuration} and {@code overdampedFreqScale} (MIT, {@code THIRD-PARTY.md}): an overdamped
     * spring's frequency is raised so it arrives when the critically damped one would.
     */
    public static CgSpringEasing visual(double bounce, double seconds, double velocity) {
        if (!(seconds > 0)) throw new IllegalArgumentException("a spring's visual duration is above 0: " + seconds);
        double ratio = CgEasings.dampingRatio(bounce);
        double criticalFreqTime = 2 * Math.PI / 1.2;
        double omega = 2 * Math.PI / (seconds * 1.2) * overdampedFreqScale(ratio, criticalFreqTime);
        return new CgSpringEasing(bounce, ratio, velocity, 0, omega);
    }

    /** Motion's {@code overdampedFreqScale}: 1 up to critical; above it, Newton's method on the distance left. */
    private static double overdampedFreqScale(double ratio, double criticalFreqTime) {
        if (!(ratio > 1)) return 1;
        double root = Math.sqrt(ratio * ratio - 1), slow = ratio - root, fast = ratio + root;
        double target = 2 * root * Math.exp(-criticalFreqTime) * (1 + criticalFreqTime);
        double result = criticalFreqTime;
        for (int i = 1; i < 12; i++) {
            double envelope = fast * Math.exp(-slow * result) - slow * Math.exp(-fast * result) - target;
            double derivative = Math.exp(-fast * result) - Math.exp(-slow * result);
            result -= envelope / derivative;
        }
        return result / criticalFreqTime;
    }

    private static double bounceOf(double ratio) {
        return ratio <= 1 ? 1 - ratio : 1 / ratio - 1;
    }

    /** The same spring, its span widened so a carried velocity up to {@code velocity} (per whole duration) settles too. */
    public CgSpringEasing withCarry(double velocity) {
        if (!Double.isNaN(omega)) throw new IllegalStateException("a spring with its own time has no carry: " + this);
        if (Math.abs(velocity) <= carry) return this;
        return new CgSpringEasing(bounce, ratio, initialVelocity(), velocity, Double.NaN);
    }

    /** Its starting velocity, in progress per whole duration. */
    public double initialVelocity() {
        return start * span;
    }

    /** How long it takes to settle, in seconds, for {@link #physics} and {@link #visual}; NaN for one timed by its item. */
    public double seconds() {
        return span / omega;
    }

    /** Its damping ratio: 1 settles without overshooting, below 1 bounces, above 1 creeps. */
    public double dampingRatio() {
        return ratio;
    }

    /**
     * Its natural frequency in radians a second, for running it in time rather than over a progress: a spring of mass
     * 1 with stiffness {@code ω²} and damping {@code 2·ratio·ω}.
     *
     * <pre>{@code
     * double w = spring.angularFrequency(0.4);
     * double x = CgSmoothing.springPosition(1, w * w, 2 * spring.dampingRatio() * w, from - to, velocity, t);
     * }</pre>
     *
     * {@link #physics} and {@link #visual} have their own and ignore {@code seconds}; a spring timed by its item,
     * {@link CgEasings#spring}, takes the one that settles it in {@code seconds}.
     */
    public double angularFrequency(double seconds) {
        return Double.isNaN(omega) ? span / seconds : omega;
    }

    @Override
    public double ease(double progress) {
        if (progress <= 0) return 0;
        if (progress >= 1) return 1;
        return 1 + CgSmoothing.springPosition(1, 1, damping, -1, start, progress * span);
    }

    @Override
    public double velocity(double progress) {
        if (progress < 0 || progress >= 1) return 0;   // snapped at the end, as ease is
        return CgSmoothing.springVelocity(1, 1, damping, -1, start, progress * span) * span;
    }

    /**
     * This spring's response, from rest, to {@code velocity} (per whole duration): how far a carried speed takes it at
     * {@code progress}, in the units the velocity was given in. 0 from the end on.
     */
    public double response(double progress, double velocity) {
        if (progress <= 0 || progress >= 1 || velocity == 0) return 0;
        return CgSmoothing.springPosition(1, 1, damping, 0, velocity / span, progress * span);
    }

    /** {@link #response}'s slope at {@code progress}, per whole duration. */
    public double responseVelocity(double progress, double velocity) {
        if (progress < 0 || progress >= 1 || velocity == 0) return 0;
        return CgSmoothing.springVelocity(1, 1, damping, 0, velocity / span, progress * span) * span;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CgSpringEasing other && Double.compare(ratio, other.ratio) == 0
                && Double.compare(start, other.start) == 0 && Double.compare(span, other.span) == 0
                && Double.compare(omega, other.omega) == 0;
    }

    @Override
    public int hashCode() {
        return (Double.hashCode(ratio) * 31 + Double.hashCode(start)) * 31 + Double.hashCode(span);
    }

    @Override
    public String toString() {
        double v = initialVelocity();
        return "spring(" + bounce + (v != 0 ? ", velocity " + v : "") + ")";
    }
}
