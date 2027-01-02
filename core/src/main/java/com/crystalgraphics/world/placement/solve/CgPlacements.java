package com.crystalgraphics.world.placement.solve;

import com.crystalgraphics.collision.CgCollisionWorld;
import com.crystalgraphics.collision.hit.CgHit;
import com.crystalgraphics.shape.primitive.CgBox;
import com.crystalgraphics.world.placement.CgPlacement;
import com.crystalgraphics.world.placement.CgPlacementFeel;
import com.crystalgraphics.world.placement.CgPlacementRules;
import com.crystalgraphics.world.placement.CgSupport;
import com.crystalgraphics.world.placement.CgVerdict;
import org.joml.Quaternionf;
import org.joml.Vector3d;

import java.util.List;

import javax.annotation.Nullable;

/**
 * The geometry of placing, as pure functions both sides share: a client's ghost and a server's check cannot disagree.
 *
 * <pre>{@code
 * CgSolution last = null;
 * // each frame
 * last = CgPlacements.solve(aim, CgCollisionWorld.of(level), rules, feel, nearby, last);
 * draw(last.placement(), last.ok());
 * // on the server, of what a client sent
 * CgVerdict verdict = CgPlacements.check(sent, CgCollisionWorld.of(level), rules, eyeX, eyeY, eyeZ);
 * }</pre>
 *
 * <ul>
 *   <li>A wall is met flat, its edges on the block grid or a neighbour's; where it would cut into blocks it slides up or
 *       down to clear them.</li>
 *   <li>On a floor or from a ceiling it stands upright, turned to the player, in steps.</li>
 *   <li>With nothing aimed at it floats, tipped toward the eye.</li>
 * </ul>
 */
public final class CgPlacements {

    /* Half the thickness the fit check gives a panel, and how much it may overlap at an edge */
    private static final double THIN = 0.01, EDGE = 0.01;
    private static final float TIP = 30;

    private CgPlacements() {
    }

    public static CgSolution solve(CgAim aim, CgCollisionWorld world, CgPlacementRules rules, CgPlacementFeel feel,
                                   List<CgPlacement> neighbours, @Nullable CgSolution previous) {
        float width = rules.clampWidth(aim.width()), height = rules.height(width);
        double yaw = Math.toRadians(aim.yaw()), pitch = Math.toRadians(aim.pitch());
        double dx = Math.sin(yaw) * Math.cos(pitch), dy = -Math.sin(pitch), dz = Math.cos(yaw) * Math.cos(pitch);
        double reach = Double.isNaN(aim.hold()) ? rules.reach() : Math.min(aim.hold(), rules.reach());

        CgHit hit = new CgHit();
        CgSolution solved;
        if (world.ray().at(aim.x(), aim.y(), aim.z()).along(dx, dy, dz, reach).blocksOnly().first(hit)) {
            // A hit's normal runs into what was hit
            double ny = -hit.normalY();
            if (ny > 0.5) solved = level(aim, feel, previous, hit, width, height, CgSupport.FLOOR);
            else if (ny < -0.5) solved = level(aim, feel, previous, hit, width, height, CgSupport.CEILING);
            else solved = wall(aim, world, feel, neighbours, previous, hit, width, height);
        } else {
            double away = Double.isNaN(aim.hold()) ? Math.min(feel.airDistance(), reach) : reach;
            float tip = Math.max(-TIP, Math.min(TIP, aim.pitch()));
            CgPlacement floating = new CgPlacement(aim.x() + dx * away, aim.y() + dy * away, aim.z() + dz * away,
                    wrap(aim.yaw() + 180 + aim.turn()), tip, width, height);
            solved = new CgSolution(floating, CgSupport.AIR, CgVerdict.OK, Double.NaN, Double.NaN, Float.NaN);
        }
        CgVerdict verdict = !rules.allowed().contains(solved.support()) ? CgVerdict.UNSUPPORTED
                : judge(solved.placement(), world, rules, aim.x(), aim.y(), aim.z());
        if (verdict == CgVerdict.OK && covers(neighbours, solved.placement())) verdict = CgVerdict.BLOCKED;
        return new CgSolution(solved.placement(), solved.support(), verdict, solved.snapU(), solved.snapV(),
                solved.snapTurn());
    }

    /** Whether {@code placement} may be made by an eye at {@code (x, y, z)}: what a server asks of a client's. */
    public static CgVerdict check(CgPlacement placement, CgCollisionWorld world, CgPlacementRules rules,
                                  double x, double y, double z) {
        if (!placement.finite()) return CgVerdict.BAD_SIZE;
        float width = placement.width();
        if (width < rules.smallest() - 1e-3f || width > rules.largest() + 1e-3f
                || Math.abs(placement.height() - rules.height(width)) > rules.height(width) * 0.01f) {
            return CgVerdict.BAD_SIZE;
        }
        return judge(placement, world, rules, x, y, z);
    }

    /**
     * How far along a ray from {@code (x, y, z)} toward the unit {@code (dx, dy, dz)} it meets {@code placement}'s
     * front, or NaN: which placed thing an eye is on.
     */
    public static double strikes(CgPlacement placement, double x, double y, double z, double dx, double dy, double dz) {
        Vector3d normal = placement.normal(new Vector3d());
        double into = dx * normal.x + dy * normal.y + dz * normal.z;
        if (into > -1e-6) return Double.NaN;
        double away = ((placement.x() - x) * normal.x + (placement.y() - y) * normal.y
                + (placement.z() - z) * normal.z) / into;
        if (away < 0) return Double.NaN;
        Vector3d right = placement.point(1, 0, new Vector3d()).sub(placement.x(), placement.y(), placement.z());
        Vector3d up = placement.point(0, 1, new Vector3d()).sub(placement.x(), placement.y(), placement.z());
        Vector3d on = new Vector3d(x + dx * away - placement.x(), y + dy * away - placement.y(),
                z + dz * away - placement.z());
        boolean inside = Math.abs(on.dot(right)) <= right.lengthSquared() / 2
                && Math.abs(on.dot(up)) <= up.lengthSquared() / 2;
        return inside ? away : Double.NaN;
    }

    /* Whether it lies over any of them: the same way round, in the same plane, their faces sharing area */
    private static boolean covers(List<CgPlacement> others, CgPlacement at) {
        Vector3d normal = at.normal(new Vector3d()), right = new Vector3d(), up = new Vector3d(), apart = new Vector3d();
        at.point(1, 0, right).sub(at.x(), at.y(), at.z()).normalize();
        at.point(0, 1, up).sub(at.x(), at.y(), at.z()).normalize();
        for (CgPlacement other : others) {
            if (Math.abs(wrap(other.yaw() - at.yaw())) > 1 || Math.abs(other.pitch() - at.pitch()) > 1) continue;
            apart.set(other.x() - at.x(), other.y() - at.y(), other.z() - at.z());
            if (Math.abs(apart.dot(normal)) < 0.1
                    && Math.abs(apart.dot(right)) < (other.width() + at.width()) / 2 - EDGE
                    && Math.abs(apart.dot(up)) < (other.height() + at.height()) / 2 - EDGE) {
                return true;
            }
        }
        return false;
    }

    private static CgVerdict judge(CgPlacement at, CgCollisionWorld world, CgPlacementRules rules,
                                   double x, double y, double z) {
        double dx = at.x() - x, dy = at.y() - y, dz = at.z() - z;
        // A floor's or a wall's middle is half a screen from the point aimed at
        double reach = rules.reach() + Math.max(at.width(), at.height()) / 2;
        if (dx * dx + dy * dy + dz * dz > reach * reach) return CgVerdict.TOO_FAR;
        return blocked(world, at) ? CgVerdict.BLOCKED : CgVerdict.OK;
    }

    private static boolean blocked(CgCollisionWorld world, CgPlacement at) {
        CgBox box = CgBox.of(Math.max(at.width() / 2 - EDGE, EDGE), Math.max(at.height() / 2 - EDGE, EDGE), THIN);
        return world.overlap(box).at(at.x(), at.y(), at.z()).rotation(at.rotation(new Quaternionf())).blocksOnly().any();
    }

    private static CgSolution wall(CgAim aim, CgCollisionWorld world, CgPlacementFeel feel,
                                   List<CgPlacement> neighbours, @Nullable CgSolution previous, CgHit hit,
                                   float width, float height) {
        double length = Math.hypot(hit.normalX(), hit.normalZ());
        double nx = -hit.normalX() / length, nz = -hit.normalZ() / length;
        float yaw = (float) Math.toDegrees(Math.atan2(nx, nz));
        // Along the wall to the right, and out from it
        double rx = nz, rz = -nx;
        double out = hit.x() * nx + hit.z() * nz + feel.lift();
        double u = hit.x() * rx + hit.z() * rz, v = hit.y();

        double snapU = Double.NaN, snapV = Double.NaN;
        if (!aim.free()) {
            boolean same = previous != null && previous.support() == CgSupport.WALL
                    && Math.abs(wrap(previous.placement().yaw() - yaw)) < 1;
            Snap across = new Snap(u, feel, same ? previous.snapU() : Double.NaN);
            Snap up = new Snap(v, feel, same ? previous.snapV() : Double.NaN);
            across.grid(width);
            up.grid(height);
            for (CgPlacement other : neighbours) {
                if (Math.abs(wrap(other.yaw() - yaw)) > 1 || Math.abs(other.pitch()) > 1
                        || Math.abs(other.x() * nx + other.z() * nz - out) > 0.1) {
                    continue;
                }
                across.beside(other.x() * rx + other.z() * rz, other.width(), width);
                up.beside(other.y(), other.height(), height);
            }
            snapU = across.taken();
            snapV = up.taken();
            if (!Double.isNaN(snapU)) u = snapU;
            if (!Double.isNaN(snapV)) v = snapV;
        }

        CgPlacement at = new CgPlacement(nx * out + rx * u, v, nz * out + rz * u, yaw, 0, width, height);
        if (covers(neighbours, at)) {
            CgPlacement beside = pushed(at, neighbours, rx, rz);
            if (beside != at) {
                snapU = Math.abs(beside.y() - at.y()) < 1e-9 ? beside.x() * rx + beside.z() * rz : snapU;
                snapV = Math.abs(beside.y() - at.y()) < 1e-9 ? snapV : beside.y();
                at = beside;
            }
        }
        if (blocked(world, at)) {
            CgPlacement clear = slid(world, at);
            if (clear != at) snapV = Double.NaN;
            at = clear;
        }
        return new CgSolution(at, CgSupport.WALL, CgVerdict.OK, snapU, snapV, Float.NaN);
    }

    /* Flush against whichever side of a neighbour is nearest and free, if that is within half its own size */
    private static CgPlacement pushed(CgPlacement at, List<CgPlacement> others, double rx, double rz) {
        CgPlacement best = at;
        double nearest = Double.MAX_VALUE;
        double u = at.x() * rx + at.z() * rz;
        for (CgPlacement other : others) {
            double theirs = other.x() * rx + other.z() * rz;
            double across = (other.width() + at.width()) / 2, over = (other.height() + at.height()) / 2;
            for (int side = 0; side < 4; side++) {
                double du = side == 0 ? theirs - across - u : side == 1 ? theirs + across - u : 0;
                double dv = side == 2 ? other.y() - over - at.y() : side == 3 ? other.y() + over - at.y() : 0;
                double far = Math.abs(du) + Math.abs(dv);
                if (far >= nearest || Math.abs(du) > at.width() / 2 || Math.abs(dv) > at.height() / 2) continue;
                CgPlacement moved = at.moved(at.x() + rx * du, at.y() + dv, at.z() + rz * du);
                if (covers(others, moved)) continue;
                best = moved;
                nearest = far;
            }
        }
        return best;
    }

    /* The nearest height, up to half its own away, where its top or bottom meets a half block and nothing is in it */
    private static CgPlacement slid(CgCollisionWorld world, CgPlacement at) {
        double half = at.height() / 2, bottom = at.y() - half, top = at.y() + half;
        double upFirst = Math.ceil(bottom * 2) / 2 - bottom, downFirst = top - Math.floor(top * 2) / 2;
        for (int step = 0; step * 0.5 <= half; step++) {
            double up = upFirst + step * 0.5, down = downFirst + step * 0.5;
            CgPlacement first = at.moved(at.x(), at.y() + (up <= down ? up : -down), at.z());
            CgPlacement second = at.moved(at.x(), at.y() + (up <= down ? -down : up), at.z());
            if (Math.min(up, down) <= half && !blocked(world, first)) return first;
            if (Math.max(up, down) <= half && !blocked(world, second)) return second;
        }
        return at;
    }

    private static CgSolution level(CgAim aim, CgPlacementFeel feel, @Nullable CgSolution previous, CgHit hit,
                                    float width, float height, CgSupport support) {
        double x = hit.x(), z = hit.z();
        double y = support == CgSupport.FLOOR ? hit.y() + height / 2 + 0.001 : hit.y() - height / 2 - feel.lift();
        double snapU = Double.NaN, snapV = Double.NaN;
        boolean same = previous != null && previous.support() == support;
        if (!aim.free()) {
            Snap across = new Snap(x, feel, same ? previous.snapU() : Double.NaN);
            Snap along = new Snap(z, feel, same ? previous.snapV() : Double.NaN);
            across.offer(Math.round(x * 2) / 2.0);
            along.offer(Math.round(z * 2) / 2.0);
            snapU = across.taken();
            snapV = along.taken();
            if (!Double.isNaN(snapU)) x = snapU;
            if (!Double.isNaN(snapV)) z = snapV;
        }
        float facing = wrap((float) Math.toDegrees(Math.atan2(aim.x() - x, aim.z() - z)) + aim.turn());
        float snapTurn = Float.NaN;
        if (!aim.free()) {
            float step = Math.round(facing / feel.turnStep()) * feel.turnStep();
            float loose = feel.turnSnap() * feel.release() / feel.snap();
            if (same && !Float.isNaN(previous.snapTurn()) && Math.abs(wrap(facing - previous.snapTurn())) <= loose) {
                snapTurn = previous.snapTurn();
            } else if (Math.abs(wrap(facing - step)) <= feel.turnSnap()) {
                snapTurn = wrap(step);
            }
            if (!Float.isNaN(snapTurn)) facing = snapTurn;
        }
        CgPlacement at = new CgPlacement(x, y, z, facing, 0, width, height);
        return new CgSolution(at, support, CgVerdict.OK, snapU, snapV, snapTurn);
    }

    static float wrap(float degrees) {
        float turned = degrees % 360;
        return turned > 180 ? turned - 360 : turned <= -180 ? turned + 360 : turned;
    }

    /* One axis: the nearest offered target within reach of the raw value, the held one kept until left behind */
    private static final class Snap {
        private final double raw, snap, release, held;
        private double best = Double.NaN;
        private boolean holding, byNeighbour;

        Snap(double raw, CgPlacementFeel feel, double held) {
            this.raw = raw;
            this.snap = feel.snap();
            this.release = feel.release();
            this.held = held;
        }

        void offer(double target) {
            if (!Double.isNaN(held) && Math.abs(target - held) < 1e-6 && Math.abs(raw - held) <= release) holding = true;
            if (!byNeighbour && nearer(target)) best = target;
        }

        /* A neighbour's line beats the grid's, however near the grid's is */
        private void neighbour(double target) {
            if (!Double.isNaN(held) && Math.abs(target - held) < 1e-6 && Math.abs(raw - held) <= release) holding = true;
            if (Math.abs(raw - target) <= snap && (!byNeighbour || nearer(target))) {
                best = target;
                byNeighbour = true;
            }
        }

        private boolean nearer(double target) {
            return Math.abs(raw - target) <= snap && (Double.isNaN(best) || Math.abs(raw - target) < Math.abs(raw - best));
        }

        /* Either edge of something {@code size} long on a block line */
        void grid(double size) {
            double low = raw - size / 2, high = raw + size / 2;
            offer(Math.round(low) + size / 2);
            offer(Math.round(high) - size / 2);
            // The held target is a line the raw value may have rounded away from
            if (!Double.isNaN(held)) {
                double edge = held - size / 2, other = held + size / 2;
                if (Math.abs(edge - Math.round(edge)) < 1e-6 || Math.abs(other - Math.round(other)) < 1e-6) offer(held);
            }
        }

        /* Level with a neighbour's middle or edges, or flush against either side of it */
        void beside(double middle, double theirs, double mine) {
            double apart = (theirs + mine) / 2, level = (theirs - mine) / 2;
            neighbour(middle);
            neighbour(middle - level);
            neighbour(middle + level);
            neighbour(middle - apart);
            neighbour(middle + apart);
        }

        double taken() {
            return holding ? held : best;
        }
    }
}
