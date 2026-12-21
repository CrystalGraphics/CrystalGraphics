package com.crystalgraphics.easing;

import java.util.Arrays;

/**
 * Smooths a jump in some values away over time: when what drives them switches at once, each value's offset from where
 * it was, and the speed it was moving at, decay to nothing along a curve that never overshoots. Unreal's
 * inertialization ({@code FAnimNode_Inertialization}), for any number of values: bones, curves, the components of a
 * colour or a position.
 *
 * <pre>{@code
 * CgInertialization smooth = new CgInertialization(2);      // two values: x and y
 * smooth.request(0.3f);                                     // whatever drives them is about to switch
 *
 * // once a frame, after the new values are known:
 * if (smooth.update(dt, true)) {                            // it starts this frame: take each value's jump
 *     smooth.start(0, oldX - newX, oldSpeedX);             // offset and its speed, from where the new value is
 *     smooth.start(1, oldY - newY, oldSpeedY);
 * }
 * x = newX + smooth.offset(0);                              // 0 once it has decayed
 * y = newY + smooth.offset(1);
 * }</pre>
 *
 * A vector that should decay along one line (a bone's move) is one slot for its length, its direction kept beside it:
 *
 * <pre>{@code
 * smooth.start(bone, length, speedAlongIt);                 // direction kept by the caller
 * position.add(direction.mul(smooth.offset(bone)));
 * }</pre>
 *
 * <ul>
 *   <li>Requests in one frame merge to the shortest; one interrupting another runs shorter by the time the other
 *       lost, while interruptions keep coming (Unreal's deficit).</li>
 *   <li>The speed is how fast the offset was changing, in its units a second: negative while it was shrinking.</li>
 *   <li>{@link #update} once a frame, before {@link #offset}; {@link #start} only in the frame it answers true.</li>
 *   <li>Allocates nothing a frame; a frame with more requests than ever before grows the queue once.</li>
 * </ul>
 *
 * Mirrors Unreal's {@code AnimNode_Inertialization.cpp}: its request queue and deficit, and {@code CalcInertialFloat}.
 */
public final class CgInertialization {

    /** {@code UE_KINDA_SMALL_NUMBER}. */
    private static final float SMALL = 1e-4f;
    private static final float TIME_EPSILON = 1e-7f;

    private enum State { INACTIVE, PENDING, ACTIVE }

    private final float[] offsets, speeds;
    private float[] requests = new float[2];
    private int requestCount;
    private State state = State.INACTIVE;
    private float elapsed, duration, deficit;

    /** {@code slots} values, each with its own offset and speed. */
    public CgInertialization(int slots) {
        offsets = new float[slots];
        speeds = new float[slots];
    }

    /** Asks for an inertialization over {@code duration} seconds, taken at the next {@link #update}. */
    public void request(float duration) {
        if (duration < 0f) return;
        for (int i = 0; i < requestCount; i++) if (requests[i] == duration) return;   // AddUnique
        if (requestCount == requests.length) requests = Arrays.copyOf(requests, requestCount * 2);
        requests[requestCount++] = duration;
    }

    /**
     * Steps the clock by {@code deltaTime}: takes this frame's requests if {@code ready} (there is a last frame to take
     * the jump from), advances, and ends what has run its time. Whether one starts this frame, when the caller gives
     * each slot its jump with {@link #start}.
     */
    public boolean update(float deltaTime, boolean ready) {
        if (requestCount > 0 && ready) {
            float applied = 0f;
            if (state == State.ACTIVE) {
                boolean applyDeficit = deficit > 0f;
                deficit = duration - elapsed;
                applied = applyDeficit ? deficit : 0f;
            }
            state = State.PENDING;
            elapsed = 0f;
            duration = Math.max(requests[0] - applied, 0f);
            for (int i = 1; i < requestCount; i++) duration = Math.min(duration, Math.max(requests[i] - applied, 0f));
        }
        requestCount = 0;
        if (state != State.INACTIVE) {
            elapsed += deltaTime;
            if (elapsed >= duration) deficit = 0f;
            else deficit -= Math.min(deficit, deltaTime);
            if (elapsed >= duration) reset();
        }
        if (state == State.PENDING) {
            state = State.ACTIVE;
            return true;
        }
        return false;
    }

    /** Slot {@code slot}'s jump: its offset from the new value, and how fast that offset was changing a second. */
    public void start(int slot, float offset, float speed) {
        offsets[slot] = offset;
        speeds[slot] = speed;
    }

    /** What to add to slot {@code slot}'s new value now: its offset, decayed; 0 when nothing is active. */
    public float offset(int slot) {
        return state == State.ACTIVE ? inertialFloat(offsets[slot], speeds[slot], elapsed, duration) : 0f;
    }

    /** Whether an inertialization is running: {@link #offset} is not 0. */
    public boolean active() {
        return state == State.ACTIVE;
    }

    /** Seconds into the running one. */
    public float elapsed() {
        return elapsed;
    }

    /** Seconds the running one lasts. */
    public float duration() {
        return duration;
    }

    /** Ends any running inertialization; requests already made still count at the next {@link #update}. */
    public void reset() {
        state = State.INACTIVE;
        elapsed = duration = deficit = 0f;
    }

    /** Drops pending requests and ends any running one: a fresh start. */
    public void clear() {
        requestCount = 0;
        reset();
    }

    /**
     * {@code CalcInertialFloat} (AnimNode_Inertialization.cpp:109-224): a quintic from {@code x0} with velocity
     * {@code v0} reaching zero, with zero velocity and acceleration, at {@code t1}, its start acceleration as near zero as
     * avoids overshoot, {@code t1} shortened for a fast start.
     *
     * <pre>{@code
     * float left = CgInertialization.inertialFloat(12f, -40f, 0.1f, 0.3f);   // 12 units off, closing at 40 a second
     * }</pre>
     */
    public static float inertialFloat(float x0, float v0, float t, float t1) {
        if (t < 0f) t = 0f;
        if (t >= t1 - TIME_EPSILON) return 0f;
        float sign = 1f;
        if (x0 < 0f) {
            x0 = -x0;
            v0 = -v0;
            sign = -1f;
        }
        if (v0 > 0f) v0 = 0f;
        if (!(x0 >= 0f && v0 <= 0f && t >= 0f && t1 >= 0f)) return 0f;   // NaN in: Unreal zeroes every input
        if (v0 < -SMALL) t1 = Math.min(t1, -5f * x0 / v0);
        if (t >= t1 - TIME_EPSILON) return 0f;
        float t12 = t1 * t1, t13 = t1 * t12, t14 = t1 * t13, t15 = t1 * t14;
        float a0 = Math.max(0f, (-8f * t1 * v0 - 20f * x0) / t12);
        float a = -0.5f * (a0 * t12 + 6f * t1 * v0 + 12f * x0) / t15;
        float b = 0.5f * (3f * a0 * t12 + 16f * t1 * v0 + 30f * x0) / t14;
        float c = -0.5f * (3f * a0 * t12 + 12f * t1 * v0 + 20f * x0) / t13;
        float d = 0.5f * a0;
        return ((((a * t + b) * t + c) * t + d) * t + v0) * t * sign + x0 * sign;
    }
}
