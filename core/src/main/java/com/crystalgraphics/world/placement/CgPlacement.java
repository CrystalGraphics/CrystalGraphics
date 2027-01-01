package com.crystalgraphics.world.placement;

import com.crystalgraphics.serialization.CgCodec;
import com.crystalgraphics.serialization.CgCodecs;
import org.joml.Quaternionf;
import org.joml.Vector3d;

/**
 * Where a flat thing stands: the middle of it, the way it faces, and its size in blocks. It faces its local +Z, its
 * width runs along X and its height along Y, as a {@code CgQuadComponent} does.
 *
 * <pre>{@code
 * CgPlacement wall = new CgPlacement(10, 66, 4.03, 0, 0, 6.4f, 3.6f);   // upright, facing south
 * scene.quad(wall.width(), wall.height(), look)
 *         .at(wall.x(), wall.y(), wall.z()).rotation(wall.rotation(new Quaternionf())).spawn();
 * Vector3d corner = wall.point(-0.5, 0.5, new Vector3d());              // its top left, in the world
 * }</pre>
 *
 * @param yaw   degrees it is turned from facing south, toward east
 * @param pitch degrees it is tipped back; 90 faces up
 */
public record CgPlacement(double x, double y, double z, float yaw, float pitch, float width, float height) {

    public static final CgCodec<CgPlacement> CODEC = CgCodecs.record(
            CgCodecs.field("x", CgCodecs.DOUBLE, CgPlacement::x),
            CgCodecs.field("y", CgCodecs.DOUBLE, CgPlacement::y),
            CgCodecs.field("z", CgCodecs.DOUBLE, CgPlacement::z),
            CgCodecs.field("r", CgCodecs.FLOAT, CgPlacement::yaw),
            CgCodecs.field("p", CgCodecs.FLOAT, CgPlacement::pitch),
            CgCodecs.field("w", CgCodecs.FLOAT, CgPlacement::width),
            CgCodecs.field("h", CgCodecs.FLOAT, CgPlacement::height),
            CgPlacement::new);

    public Quaternionf rotation(Quaternionf out) {
        return out.rotationY((float) Math.toRadians(yaw)).rotateX((float) Math.toRadians(-pitch));
    }

    /** The point {@code u} widths right of the middle and {@code v} heights above it, as seen from its front. */
    public Vector3d point(double u, double v, Vector3d out) {
        double r = Math.toRadians(yaw), p = Math.toRadians(pitch);
        double sy = Math.sin(r), cy = Math.cos(r), sp = Math.sin(p), cp = Math.cos(p);
        double along = u * width, up = v * height;
        return out.set(x + cy * along - sy * sp * up, y + cp * up, z - sy * along - cy * sp * up);
    }

    /** The way its front faces. */
    public Vector3d normal(Vector3d out) {
        double r = Math.toRadians(yaw), p = Math.toRadians(pitch);
        return out.set(Math.sin(r) * Math.cos(p), Math.sin(p), Math.cos(r) * Math.cos(p));
    }

    public CgPlacement moved(double nx, double ny, double nz) {
        return new CgPlacement(nx, ny, nz, yaw, pitch, width, height);
    }

    public boolean finite() {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z) && Float.isFinite(yaw)
                && Float.isFinite(pitch) && Float.isFinite(width) && Float.isFinite(height);
    }
}
