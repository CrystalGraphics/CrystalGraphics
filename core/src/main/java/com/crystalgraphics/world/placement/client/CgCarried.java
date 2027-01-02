package com.crystalgraphics.world.placement.client;

import com.crystalgraphics.render.CgFrameClock;
import com.crystalgraphics.world.placement.CgPlacement;
import com.crystalgraphics.world.placement.follow.CgFollow;

import javax.annotation.Nullable;

/**
 * A placement that goes with its viewer: floating beside them ({@link CgFollow}), or held in the view.
 *
 * <pre>{@code
 * CgCarried carried = new CgCarried();
 * carried.following(true);
 * // each frame of the main view
 * at = carried.frame(at, CgEye.of(stage.camera()));
 * }</pre>
 *
 * <pre>{@code
 * carried.hold(at);            // picked up
 * at = carried.putBack(at);    // back where it stood
 * }</pre>
 *
 * <p>{@link #reset} when someone else places the thing, so it is kept from there. Client, render thread.
 */
public final class CgCarried {

    private static final double HELD_AHEAD = 0.7, HELD_RIGHT = 0.36, HELD_UP = -0.2;
    private static final float HELD_WIDTH = 0.42f;

    private boolean following;
    @Nullable
    private CgFollow follower;
    private double lastFrame;
    /* Where it stood before being picked up to hold */
    @Nullable
    private CgPlacement stood;

    /** Floats beside the viewer from now on, keeping where it is relative to them; or stays where it is. */
    public void following(boolean follows) {
        following = follows;
        follower = null;
    }

    public boolean following() {
        return following;
    }

    /** Held small at the lower right of the view, from {@code at}. Nothing if already held. */
    public void hold(CgPlacement at) {
        if (stood != null) return;
        following(false);
        stood = at;
    }

    /** Where it stood before it was held; {@code at} if it is not. */
    public CgPlacement putBack(CgPlacement at) {
        CgPlacement back = stood == null ? at : stood;
        stood = null;
        return back;
    }

    public boolean held() {
        return stood != null;
    }

    /** It was placed by someone: kept anew from there, and no longer held. */
    public void reset() {
        follower = null;
        stood = null;
    }

    /** Where it is this frame: {@code at} itself when it goes nowhere. */
    public CgPlacement frame(CgPlacement at, CgEye eye) {
        if (stood != null) return inView(eye, stood);
        if (!following) return at;
        double now = CgFrameClock.seconds();
        if (follower == null) {
            follower = CgFollow.keep(at, eye.x(), eye.y(), eye.z(), eye.yaw());
            lastFrame = now;
        }
        float dt = (float) (now - lastFrame);
        lastFrame = now;
        return follower.update(dt, CgPlacing.world(), eye.x(), eye.y(), eye.z(), eye.yaw());
    }

    /* Rigid with the view, as a thing in the hand is: no ease, so it never swims */
    private static CgPlacement inView(CgEye eye, CgPlacement shape) {
        double yaw = Math.toRadians(eye.yaw()), pitch = Math.toRadians(eye.pitch());
        double sy = Math.sin(yaw), cy = Math.cos(yaw), sp = Math.sin(pitch), cp = Math.cos(pitch);
        double x = eye.x() + sy * cp * HELD_AHEAD - cy * HELD_RIGHT + sy * sp * HELD_UP;
        double y = eye.y() - sp * HELD_AHEAD + cp * HELD_UP;
        double z = eye.z() + cy * cp * HELD_AHEAD + sy * HELD_RIGHT + cy * sp * HELD_UP;
        return new CgPlacement(x, y, z, eye.yaw() + 180, eye.pitch(), HELD_WIDTH,
                HELD_WIDTH * shape.height() / shape.width());
    }
}
