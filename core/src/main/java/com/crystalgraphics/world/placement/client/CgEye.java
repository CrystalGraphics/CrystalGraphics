package com.crystalgraphics.world.placement.client;

import com.crystalgraphics.camera.CgCamera;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Where the world is seen from, out of the camera's own matrix, so that no host's yaw convention is involved.
 *
 * <pre>{@code
 * CgEye eye = CgEye.of(frame.camera());
 * }</pre>
 *
 * @param yaw   degrees from south toward east
 * @param pitch degrees down
 */
public record CgEye(double x, double y, double z, float yaw, float pitch) {

    public static CgEye of(CgCamera camera) {
        Vector3f at = camera.view().invert(new Matrix4f()).getTranslation(new Vector3f());
        Vector3f behind = camera.view().positiveZ(new Vector3f());
        return new CgEye(camera.x() + at.x, camera.y() + at.y, camera.z() + at.z,
                (float) Math.toDegrees(Math.atan2(-behind.x, -behind.z)),
                (float) Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, behind.y)))));
    }
}
