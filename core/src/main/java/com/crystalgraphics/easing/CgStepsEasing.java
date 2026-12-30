package com.crystalgraphics.easing;

import lombok.Getter;

/**
 * CSS's {@code steps(count, position)}: the value jumps in equal steps instead of moving, as a sprite sheet's frames or
 * a ticking clock do. Made through {@link CgEasings#steps}.
 *
 * <pre>{@code
 * CgEasing frames = CgEasings.steps(4, CgStepsEasing.Jump.END);      // steps(4): 0, .25, .5, .75, then 1 at the end
 * CgEasing both = CgEasings.steps(4, CgStepsEasing.Jump.BOTH);       // steps(4, jump-both): 0.2 at once, 1 before the end
 * }</pre>
 *
 * <ul>
 *   <li>{@code count} is at least 1, and at least 2 for {@link Jump#NONE}: it would never move.</li>
 *   <li>Its {@link #velocity} is 0 everywhere: a jump has no speed to carry into the next motion.</li>
 * </ul>
 *
 * The step easing function of CSS Easing Level 2.
 */
public final class CgStepsEasing implements CgEasing {

    /** Where the jumps go: CSS's {@code jump-start}, {@code jump-end}, {@code jump-none} and {@code jump-both}. */
    public enum Jump {
        /** {@code jump-start}, or {@code start}: the first jump at once, none at the end. */
        START,
        /** {@code jump-end}, or {@code end}, the default: none at the start, the last jump at the end. */
        END,
        /** {@code jump-none}: holding 0 and 1 each for a step, with no jump at either end. */
        NONE,
        /** {@code jump-both}: a jump at each end too. */
        BOTH
    }

    @Getter
    private final int count;
    @Getter
    private final Jump jump;
    private final int before, jumps;

    CgStepsEasing(int count, Jump jump) {
        if (count < (jump == Jump.NONE ? 2 : 1)) {
            throw new IllegalArgumentException("steps(" + count + ", " + jump + ") never moves");
        }
        this.count = count;
        this.jump = jump;
        this.before = jump == Jump.START || jump == Jump.BOTH ? 1 : 0;
        this.jumps = count + (jump == Jump.BOTH ? 1 : jump == Jump.NONE ? -1 : 0);
    }

    @Override
    public double ease(double t) {
        return ease(t, false);
    }

    /**
     * As {@link #ease(double)}, saying whether this is asked from before the motion's start: exactly on a jump, the value
     * before the jump is given. An effect that fills backwards with {@code steps(2, start)} shows 0, not 0.5.
     *
     * <pre>{@code
     * CgStepsEasing start = CgEasings.steps(2, CgStepsEasing.Jump.START);
     * start.ease(0);            // 0.5: the motion has begun
     * start.ease(0, true);      // 0: it has not
     * }</pre>
     */
    public double ease(double t, boolean beforeStart) {
        double step = Math.floor(t * count) + before;
        if (beforeStart && t * count == Math.floor(t * count)) step--;
        if (t >= 0 && step < 0) step = 0;
        if (t <= 1 && step > jumps) step = jumps;
        return step / jumps;
    }

    @Override
    public double velocity(double progress) {
        return 0;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CgStepsEasing other && count == other.count && jump == other.jump;
    }

    @Override
    public int hashCode() {
        return count * 31 + jump.hashCode();
    }
}
