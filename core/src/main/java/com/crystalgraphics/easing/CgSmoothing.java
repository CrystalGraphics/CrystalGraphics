package com.crystalgraphics.easing;

/**
 * A value chasing a target over time: Unreal's {@code FMath} interpolation and smoothing (UnrealMathUtility.h), for a
 * blend space's weights and inputs, a camera's lag, anything eased toward a moving goal frame by frame.
 *
 * <pre>{@code
 * weight = CgSmoothing.interpConstantTo(weight, target, dt, 5f);        // 5 a second, then exactly there
 *
 * float[] state = { value, 0f };                                       // the value and its rate, kept between frames
 * CgSmoothing.criticallyDamped(state, target, 0f, dt, 0.2f);           // no overshoot, lagging 0.2 s
 * CgSmoothing.springDamper(state, target, 0f, dt, 0.2f, 0.5f);         // under-damped: it overshoots
 * }</pre>
 *
 * <ul>
 *   <li>The rate-carrying forms read and write {@code state[0]} (the value) and {@code state[1]} (its rate a second).</li>
 *   <li>The exponentials use Unreal's {@link #invExpApprox}, accurate while {@code dt} is under half the smoothing time:
 *       the same approximation, so results match Unreal's to the bit's neighbourhood, not {@code Math.exp}'s.</li>
 *   <li>Static, allocation free, any thread.</li>
 * </ul>
 */
public final class CgSmoothing {

    /** {@code UE_SMALL_NUMBER}. */
    public static final float SMALL_NUMBER = 1e-8f;
    /** {@code UE_KINDA_SMALL_NUMBER}. */
    public static final float KINDA_SMALL_NUMBER = 1e-4f;

    private CgSmoothing() {
    }

    /**
     * {@code current} moved toward {@code target} by at most {@code speed · dt}, landing on it when within reach:
     * {@code FInterpConstantTo}.
     */
    public static float interpConstantTo(float current, float target, float dt, float speed) {
        float distance = target - current;
        if (distance * distance < SMALL_NUMBER) return target;
        float step = speed * dt;
        return current + Math.max(-step, Math.min(step, distance));
    }

    /** {@code InvExpApprox}: {@code 1 / e^x} by a cubic fitted for {@code x} in 0..1. */
    public static float invExpApprox(float x) {
        final float a = 1.00746054f, b = 0.45053901f, c = 0.25724632f;
        return 1f / (1f + a * x + b * x * x + c * x * x * x);
    }

    /** {@code ExponentialSmoothingApprox}: {@code value} decayed toward {@code target} with time constant {@code smoothingTime}. */
    public static float exponential(float value, float target, float dt, float smoothingTime) {
        if (smoothingTime > KINDA_SMALL_NUMBER) return target + (value - target) * invExpApprox(dt / smoothingTime);
        return target;
    }

    /**
     * {@code CriticallyDampedSmoothing}: {@code state} ({@code {value, rate}}) toward {@code target} moving at
     * {@code targetRate}, lagging {@code smoothingTime} seconds behind a constant motion.
     */
    public static void criticallyDamped(float[] state, float target, float targetRate, float dt, float smoothingTime) {
        if (smoothingTime > KINDA_SMALL_NUMBER) {
            float adjusted = target + targetRate * smoothingTime;
            float w = 2f / smoothingTime, exp = invExpApprox(w * dt);
            float x0 = state[0] - adjusted, b = (state[1] + x0 * w) * dt;
            state[0] = adjusted + (x0 + b) * exp;
            state[1] = (state[1] - b * w) * exp;
        } else if (dt > 0f) {
            state[1] = (target - state[0]) / dt;
            state[0] = target;
        } else {
            state[0] = target;
            state[1] = 0f;
        }
    }

    /**
     * {@code SpringDamperSmoothing}: {@code state} ({@code {value, rate}}) on a spring toward {@code target}; a damping
     * ratio of 1 is critical, under 1 overshoots, over 1 creeps.
     */
    public static void springDamper(float[] state, float target, float targetRate, float dt, float smoothingTime, float dampingRatio) {
        if (smoothingTime < SMALL_NUMBER) {
            if (dt <= 0f) return;
            state[1] = (target - state[0]) / dt;
            state[0] = target;
            return;
        }
        springDamperFrequency(state, target, targetRate, dt, 1f / ((float) Math.PI * smoothingTime), dampingRatio);
    }

    // ---- a spring at any time

    /**
     * A damped spring's displacement from rest at {@code time} seconds after it starts, exact at any time: no steps, so
     * a motion on it can be sought, read back and run on another thread to the same value.
     *
     * <pre>{@code
     * // a drawer released 300 px from open, flung toward it at 1200 px/s; mass 1, stiffness 170, damping 26
     * double offset = CgSmoothing.springPosition(1, 170, 26, 300, -1200, t);    // px from open
     * double speed = CgSmoothing.springVelocity(1, 170, 26, 300, -1200, t);     // px/s
     * double done = CgSmoothing.springSettleTime(1, 170, 26, 300, -1200, 0.5, 0.5);   // seconds to within half a pixel
     * }</pre>
     *
     * <ul>
     *   <li>{@code displacement} is from rest (the target), so the value drawn is {@code target + springPosition(...)}.</li>
     *   <li>Damping {@code 2·sqrt(mass·stiffness)} is critical; below it overshoots, above it creeps.</li>
     *   <li>Mass and stiffness must be positive and damping not negative.</li>
     * </ul>
     *
     * The closed forms of Flutter's {@code SpringSimulation} (BSD-3-Clause, {@code THIRD-PARTY.md}).
     */
    public static double springPosition(double mass, double stiffness, double damping, double displacement,
                                        double velocity, double time) {
        double r = -damping / (2 * mass);
        double disc = damping * damping - 4 * mass * stiffness;
        if (critical(disc, mass, stiffness)) {
            double c2 = velocity - r * displacement;
            return (displacement + c2 * time) * Math.exp(r * time);
        }
        if (disc > 0) {
            double root = Math.sqrt(disc) / (2 * mass), r1 = r - root, r2 = r + root;
            double c2 = (velocity - r1 * displacement) / (r2 - r1), c1 = displacement - c2;
            return c1 * Math.exp(r1 * time) + c2 * Math.exp(r2 * time);
        }
        double w = Math.sqrt(-disc) / (2 * mass);
        double c2 = (velocity - r * displacement) / w;
        return Math.exp(r * time) * (displacement * Math.cos(w * time) + c2 * Math.sin(w * time));
    }

    /** The velocity of {@link #springPosition} at {@code time}, in its units a second. */
    public static double springVelocity(double mass, double stiffness, double damping, double displacement,
                                        double velocity, double time) {
        double r = -damping / (2 * mass);
        double disc = damping * damping - 4 * mass * stiffness;
        if (critical(disc, mass, stiffness)) {
            double c2 = velocity - r * displacement;
            double e = Math.exp(r * time);
            return r * (displacement + c2 * time) * e + c2 * e;
        }
        if (disc > 0) {
            double root = Math.sqrt(disc) / (2 * mass), r1 = r - root, r2 = r + root;
            double c2 = (velocity - r1 * displacement) / (r2 - r1), c1 = displacement - c2;
            return c1 * r1 * Math.exp(r1 * time) + c2 * r2 * Math.exp(r2 * time);
        }
        double w = Math.sqrt(-disc) / (2 * mass);
        double c2 = (velocity - r * displacement) / w;
        double e = Math.exp(r * time), cos = Math.cos(w * time), sin = Math.sin(w * time);
        return e * (c2 * w * cos - displacement * w * sin) + r * e * (c2 * sin + displacement * cos);
    }

    /**
     * The seconds after which the spring stays within {@code distance} of rest and below {@code speed}: when a motion on
     * it can end, worked out up front as UIKit's {@code settlingDuration} is. 0 for a spring already at rest; infinite
     * for one with no damping.
     */
    public static double springSettleTime(double mass, double stiffness, double damping, double displacement,
                                          double velocity, double distance, double speed) {
        if (Math.abs(displacement) <= distance && Math.abs(velocity) <= speed
                && envelope(mass, stiffness, damping, displacement, velocity, 0, distance, speed) <= 1) return 0;
        if (damping <= 0) return Double.POSITIVE_INFINITY;
        // Every bound but a critical spring's position falls from the start; that one peaks first. Past the peak the
        // envelope only falls, and before it the position's bound stays below its peak value: one crossing either way
        double low = 0, r = damping / (2 * mass);
        if (critical(damping * damping - 4 * mass * stiffness, mass, stiffness)) {
            double c2 = Math.abs(velocity + r * displacement);
            if (c2 > 0) low = Math.max(0, 1 / r - Math.abs(displacement) / c2);
        }
        double high = Math.max(low, 1 / r) * 2;
        while (envelope(mass, stiffness, damping, displacement, velocity, high, distance, speed) > 1) high *= 2;
        if (envelope(mass, stiffness, damping, displacement, velocity, low, distance, speed) <= 1) {
            high = low;
            low = 0;
        }
        for (int i = 0; i < 64 && high - low > 1e-9 * high; i++) {
            double mid = (low + high) * 0.5;
            if (envelope(mass, stiffness, damping, displacement, velocity, mid, distance, speed) > 1) low = mid;
            else high = mid;
        }
        return high;
    }

    /**
     * Bounds on |position| / distance and |velocity| / speed at {@code time}, the larger: each falls monotonically once
     * the motion's slower decay dominates, which the bisection relies on.
     */
    private static double envelope(double mass, double stiffness, double damping, double displacement,
                                   double velocity, double time, double distance, double speed) {
        double r = -damping / (2 * mass);
        double disc = damping * damping - 4 * mass * stiffness;
        double x, v;
        if (critical(disc, mass, stiffness)) {
            double c2 = velocity - r * displacement, e = Math.exp(r * time);
            x = (Math.abs(displacement) + Math.abs(c2) * time) * e;
            v = (Math.abs(r) * (Math.abs(displacement) + Math.abs(c2) * time) + Math.abs(c2)) * e;
        } else if (disc > 0) {
            double root = Math.sqrt(disc) / (2 * mass), r1 = r - root, r2 = r + root;
            double c2 = (velocity - r1 * displacement) / (r2 - r1), c1 = displacement - c2;
            double e1 = Math.exp(r1 * time), e2 = Math.exp(r2 * time);
            x = Math.abs(c1) * e1 + Math.abs(c2) * e2;
            v = Math.abs(c1 * r1) * e1 + Math.abs(c2 * r2) * e2;
        } else {
            double w = Math.sqrt(-disc) / (2 * mass);
            double c2 = (velocity - r * displacement) / w;
            double amplitude = Math.hypot(displacement, c2) * Math.exp(r * time);
            x = amplitude;
            v = amplitude * Math.hypot(r, w);
        }
        return Math.max(x / distance, v / speed);
    }

    /** Within rounding of critical: a ratio of 1 through a square root lands a hair either side of it. */
    private static boolean critical(double disc, double mass, double stiffness) {
        return Math.abs(disc) <= 1e-12 * 4 * mass * stiffness;
    }

    /** {@code SpringDamper}: by its undamped frequency, cycles a second; what {@link CgSpringInterp}'s springs step. */
    public static void springDamperFrequency(float[] state, float target, float targetRate, float dt, float frequency, float damping) {
        if (dt <= 0f) return;
        float w = frequency * 2f * (float) Math.PI;
        float value = state[0], rate = state[1];
        if (w < SMALL_NUMBER) {
            state[0] = value + rate * dt;
            return;
        }
        if (damping < SMALL_NUMBER) {
            float err = value - target, b = rate / w;
            float s = (float) Math.sin(w * dt), c = (float) Math.cos(w * dt);
            state[0] = target + err * c + b * s;
            state[1] = rate * c - err * (w * s);
            return;
        }
        float smoothingTime = 2f / w;
        float adjusted = target + targetRate * (damping * smoothingTime);
        float err = value - adjusted;
        if (damping > 1f) {
            float wd = w * (float) Math.sqrt(damping * damping - 1f);
            float c2 = -(rate + (w * damping - wd) * err) / (2f * wd), c1 = err - c2;
            float a1 = wd - damping * w, a2 = -(wd + damping * w);
            float e1 = invExpApprox(-a1 * dt), e2 = invExpApprox(-a2 * dt);
            state[0] = adjusted + e1 * c1 + e2 * c2;
            state[1] = e1 * c1 * a1 + e2 * c2 * a2;
        } else if (damping < 1f) {
            float wd = w * (float) Math.sqrt(1f - damping * damping);
            float a = err, b = (rate + err * (damping * w)) / wd;
            float s = (float) Math.sin(wd * dt), c = (float) Math.cos(wd * dt);
            float e = invExpApprox(damping * w * dt);
            float v = e * (a * c + b * s);
            state[1] = -v * damping * w + e * (b * (wd * c) - a * (wd * s));
            state[0] = v + adjusted;
        } else {
            float c1 = err, c2 = rate + err * w;
            float e = invExpApprox(w * dt);
            state[0] = adjusted + (c1 + c2 * dt) * e;
            state[1] = (c2 - c1 * w - c2 * (w * dt)) * e;
        }
    }
}
