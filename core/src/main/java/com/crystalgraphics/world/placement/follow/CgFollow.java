package com.crystalgraphics.world.placement.follow;

import com.crystalgraphics.collision.CgCollisionWorld;
import com.crystalgraphics.collision.hit.CgHit;
import com.crystalgraphics.world.placement.CgPlacement;

/**
 * Keeps a thing floating beside its viewer, as it was placed relative to them: Unreal's {@code USpringArmComponent}, the
 * same ease toward the target, maximum lag and sweep from the origin.
 *
 * <pre>{@code
 * CgFollow follow = CgFollow.keep(placement, eyeX, eyeY, eyeZ, yaw);
 * // each frame
 * placement = follow.update(dt, world, eyeX, eyeY, eyeZ, yaw);
 * }</pre>
 *
 * <ul>
 *   <li>Looking around within {@link #SLACK} degrees leaves it where it is; further, it is brought round.</li>
 *   <li>A teleport never trails it: it stays within {@link #MOST_BEHIND} blocks of where it belongs.</li>
 *   <li>Angles are degrees from south toward east, as a {@link CgPlacement}'s.</li>
 * </ul>
 */
public final class CgFollow {

    /** How far the viewer may turn from it before it comes round. */
    public static final float SLACK = 60;
    /** The most it trails its place, in blocks. */
    public static final double MOST_BEHIND = 3;

    private static final double EASE = 6, SUBSTEP = 1.0 / 120, CLEAR = 0.1;

    private final double right, up, forward;
    private final float width, height;
    private float heading;
    private double x, y, z;
    private final CgHit hit = new CgHit();

    private CgFollow(CgPlacement at, double ex, double ey, double ez, float yaw) {
        double sin = Math.sin(Math.toRadians(yaw)), cos = Math.cos(Math.toRadians(yaw));
        double dx = at.x() - ex, dz = at.z() - ez;
        forward = dx * sin + dz * cos;
        right = -dx * cos + dz * sin;
        up = at.y() - ey;
        width = at.width();
        height = at.height();
        heading = yaw;
        x = at.x();
        y = at.y();
        z = at.z();
    }

    /** Keeps {@code at} where it is now, seen from this eye. */
    public static CgFollow keep(CgPlacement at, double eyeX, double eyeY, double eyeZ, float eyeYaw) {
        return new CgFollow(at, eyeX, eyeY, eyeZ, eyeYaw);
    }

    /** Where it is after {@code dt} seconds, turned to face the viewer. */
    public CgPlacement update(float dt, CgCollisionWorld world, double eyeX, double eyeY, double eyeZ, float eyeYaw) {
        float apart = ((eyeYaw - heading) % 360 + 540) % 360 - 180;
        if (apart > SLACK) heading += apart - SLACK;
        else if (apart < -SLACK) heading += apart + SLACK;
        double sin = Math.sin(Math.toRadians(heading)), cos = Math.cos(Math.toRadians(heading));
        double tx = eyeX + forward * sin - right * cos;
        double ty = eyeY + up;
        double tz = eyeZ + forward * cos + right * sin;
        for (double left = dt; left > 0; left -= SUBSTEP) {
            double by = Math.min(1, Math.min(left, SUBSTEP) * EASE);
            x += (tx - x) * by;
            y += (ty - y) * by;
            z += (tz - z) * by;
        }
        double bx = x - tx, by = y - ty, bz = z - tz;
        double behind = Math.sqrt(bx * bx + by * by + bz * bz);
        if (behind > MOST_BEHIND) {
            double keep = MOST_BEHIND / behind;
            x = tx + bx * keep;
            y = ty + by * keep;
            z = tz + bz * keep;
        }
        // Cut short by what stands between, without losing where it is trying to be
        double ax = x - eyeX, ay = y - eyeY, az = z - eyeZ;
        double length = Math.sqrt(ax * ax + ay * ay + az * az), shown = 1;
        if (length > 1e-6 && world.ray().at(eyeX, eyeY, eyeZ).along(ax, ay, az, length).blocksOnly().first(hit)) {
            shown = Math.max(0, hit.distance() - CLEAR) / length;
        }
        double px = eyeX + ax * shown, py = eyeY + ay * shown, pz = eyeZ + az * shown;
        float facing = (float) Math.toDegrees(Math.atan2(eyeX - px, eyeZ - pz));
        return new CgPlacement(px, py, pz, facing, 0, width, height);
    }
}
