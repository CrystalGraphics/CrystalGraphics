package com.crystalgraphics.world.placement.session;

import com.crystalgraphics.collision.CgCollisionWorld;
import com.crystalgraphics.job.reply.CgReply;
import com.crystalgraphics.world.placement.CgPlacement;
import com.crystalgraphics.world.placement.CgPlacementFeel;
import com.crystalgraphics.world.placement.CgPlacementRules;
import com.crystalgraphics.world.placement.CgVerdict;
import com.crystalgraphics.world.placement.solve.CgAim;
import com.crystalgraphics.world.placement.solve.CgPlacements;
import com.crystalgraphics.world.placement.solve.CgSolution;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

import lombok.extern.log4j.Log4j2;

import javax.annotation.Nullable;

/**
 * Holding a thing and putting it down. It takes aims and intentions, knows nothing of keys or drawing, and says where
 * the ghost is.
 *
 * <pre>{@code
 * CgPlacementSession held = CgPlacementSession.pick(CgPlacementRules.of(16f / 9f))
 *         .target(target)
 *         .width(6)
 *         .onEnd(session -> hud.hide())
 *         .start();
 * // each frame
 * held.update(dt, world, eyeX, eyeY, eyeZ, yaw, pitch);
 * draw(held.shown(), held.solution().ok());
 * // from input
 * held.scroll(1);
 * held.confirm();                  // asks the target; a refusal leaves it HELD, with refusal()
 * held.cancel();                   // from anywhere, and again is harmless
 * }</pre>
 *
 * <ul>
 *   <li>Render thread, as the replies it waits on are delivered there.</li>
 *   <li>Cancelled while the target is still answering, whatever it then places is removed at once.</li>
 * </ul>
 */
@Log4j2
public final class CgPlacementSession {

    public enum State { HELD, COMMITTING, PLACED, CANCELLED }

    /* The ease's substep: the same motion at any frame rate, as Unreal's camera lag substeps */
    private static final float SUBSTEP = 1f / 240;

    private final CgPlacementRules rules;
    private final CgPlacementFeel feel;
    private final CgPlacementTarget target;
    private final Supplier<List<CgPlacement>> neighbours;
    private final Consumer<CgPlacementSession> ended;

    private State state = State.HELD;
    private float width;
    private double hold = Double.NaN;
    private float turn;
    private boolean following;
    private boolean free;
    @Nullable
    private CgSolution solution;
    @Nullable
    private CgPlacement shown;
    private float carried;
    private final double[] lastEye = new double[3];
    @Nullable
    private CgPlaced placed;
    @Nullable
    private String refusal;

    private CgPlacementSession(Builder b) {
        rules = b.rules;
        feel = b.feel;
        target = b.target;
        neighbours = b.neighbours;
        ended = b.ended;
        width = rules.clampWidth(b.width);
        if (b.from != null) {
            width = rules.clampWidth(b.from.width());
            shown = b.from;
        }
    }

    public static Builder pick(CgPlacementRules rules) {
        return new Builder(Objects.requireNonNull(rules, "rules"));
    }

    /** Solves this frame's aim and eases the ghost toward it. Does nothing once placed or cancelled. */
    public void update(float dt, CgCollisionWorld world, double x, double y, double z, float yaw, float pitch) {
        if (state != State.HELD) return;
        lastEye[0] = x;
        lastEye[1] = y;
        lastEye[2] = z;
        CgAim aim = new CgAim(x, y, z, yaw, pitch, width, hold, turn, free);
        solution = CgPlacements.solve(aim, world, rules, feel, neighbours.get(), solution);
        ease(Math.max(0, Math.min(dt, 0.1f)), solution.placement());
    }

    private void ease(float dt, CgPlacement to) {
        if (shown == null) {
            shown = to;
            return;
        }
        carried += dt;
        CgPlacement at = shown;
        float alpha = Math.min(SUBSTEP * feel.ease(), 1);
        while (carried >= SUBSTEP) {
            carried -= SUBSTEP;
            at = new CgPlacement(mix(at.x(), to.x(), alpha), mix(at.y(), to.y(), alpha), mix(at.z(), to.z(), alpha),
                    turnToward(at.yaw(), to.yaw(), alpha), turnToward(at.pitch(), to.pitch(), alpha),
                    (float) mix(at.width(), to.width(), alpha), (float) mix(at.height(), to.height(), alpha));
        }
        shown = at;
    }

    private static double mix(double from, double to, float alpha) {
        return from + (to - from) * alpha;
    }

    private static float turnToward(float from, float to, float alpha) {
        float apart = (to - from) % 360;
        if (apart > 180) apart -= 360;
        if (apart < -180) apart += 360;
        return from + apart * alpha;
    }

    /** Where the ghost is drawn, easing after {@link #solution}; null before the first update. */
    @Nullable
    public CgPlacement shown() {
        return shown;
    }

    /** Where it would go now, and whether it may; null before the first update. */
    @Nullable
    public CgSolution solution() {
        return solution;
    }

    public State state() {
        return state;
    }

    /** Why the last {@link #confirm} failed, until the next; null for nothing. */
    @Nullable
    public String refusal() {
        return refusal;
    }

    /** What was placed, once {@link State#PLACED}: for undo. */
    @Nullable
    public CgPlaced placed() {
        return placed;
    }

    /** {@code steps} sizes larger, or smaller for negative ones. */
    public void scroll(int steps) {
        width = rules.clampWidth((float) (width * Math.pow(feel.sizeStep(), steps)));
    }

    /** Holds it {@code blocks} further out, or nearer: a surface beyond is passed by and it floats. */
    public void push(double blocks) {
        double from = !Double.isNaN(hold) ? hold : solution == null ? feel.airDistance() : distance();
        hold = Math.max(1, Math.min(rules.reach(), from + blocks));
        if (hold >= rules.reach()) hold = Double.NaN;
    }

    /* How far its middle is from the last eye: where a first push starts from */
    private double distance() {
        CgPlacement at = solution.placement();
        double dx = at.x() - lastEye[0], dy = at.y() - lastEye[1], dz = at.z() - lastEye[2];
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Asks for the thing to follow its holder once placed, or no longer: what the target does with it is its own. */
    public void toggleFollow() {
        following = !following;
    }

    public boolean following() {
        return following;
    }

    public void turn(float degrees) {
        turn = (turn + degrees) % 360;
    }

    /** No snapping while held down. */
    public void free(boolean unsnapped) {
        free = unsnapped;
    }

    /** Asks the target to place it where the aim is, if that is allowed and nothing is being asked already. */
    public boolean confirm() {
        if (state != State.HELD || solution == null || !solution.ok()) return false;
        state = State.COMMITTING;
        refusal = null;
        CgReply<CgPlaced> reply;
        try {
            reply = target.place(solution.placement());
        } catch (RuntimeException failed) {
            log.error("Placing failed", failed);
            refused(String.valueOf(failed.getMessage()));
            return false;
        }
        reply.then(made -> {
            if (state == State.COMMITTING) {
                placed = made;
                shown = solution.placement();
                state = State.PLACED;
                ended.accept(this);
            } else {
                made.remove();
            }
        }).onError(error -> {
            if (state == State.COMMITTING) refused(error.code());
        });
        return true;
    }

    private void refused(String why) {
        state = State.HELD;
        refusal = why;
    }

    /** Puts it back: nothing is placed. Harmless once it has ended. */
    public void cancel() {
        if (state == State.PLACED || state == State.CANCELLED) return;
        state = State.CANCELLED;
        ended.accept(this);
    }

    public static final class Builder {
        private final CgPlacementRules rules;
        private CgPlacementFeel feel = new CgPlacementFeel();
        private CgPlacementTarget target;
        private Supplier<List<CgPlacement>> neighbours = Collections::emptyList;
        private Consumer<CgPlacementSession> ended = session -> { };
        private float width = 4;
        @Nullable
        private CgPlacement from;

        private Builder(CgPlacementRules rules) {
            this.rules = rules;
        }

        public Builder target(CgPlacementTarget places) {
            target = places;
            return this;
        }

        public Builder feel(CgPlacementFeel numbers) {
            feel = Objects.requireNonNull(numbers, "feel");
            return this;
        }

        /** The size it starts at: the last one used, say. */
        public Builder width(float blocks) {
            width = blocks;
            return this;
        }

        /** Moving one that exists: the ghost starts there, at its size. */
        public Builder from(@Nullable CgPlacement current) {
            from = current;
            return this;
        }

        /** What is already up nearby, to line up with. */
        public Builder neighbours(Supplier<List<CgPlacement>> near) {
            neighbours = Objects.requireNonNull(near, "neighbours");
            return this;
        }

        /** Told once, when it is placed or cancelled. */
        public Builder onEnd(Consumer<CgPlacementSession> then) {
            ended = Objects.requireNonNull(then, "then");
            return this;
        }

        public CgPlacementSession start() {
            Objects.requireNonNull(target, "target");
            return new CgPlacementSession(this);
        }
    }
}
