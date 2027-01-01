package com.crystalgraphics.world.placement.solve;

/**
 * What a player is asking for this frame.
 *
 * <pre>{@code
 * CgAim aim = CgAim.of(eyeX, eyeY, eyeZ, yaw, pitch, 6.4f);   // what they look at, 6.4 blocks wide
 * aim = aim.holding(3);                                       // pulled in: a surface further than this is passed by
 * }</pre>
 *
 * @param x     the eye; {@code y}, {@code z}
 * @param yaw   where they look, degrees from south toward east (Minecraft's yaw, negated); {@code pitch} down from level
 * @param width asked for, in blocks
 * @param hold  how far out they hold it: a surface nearer than this takes it, else it floats there. NaN for reach
 * @param turn  degrees turned beyond facing them; walls ignore it
 * @param free  no snapping
 */
public record CgAim(double x, double y, double z, float yaw, float pitch, float width, double hold, float turn,
                    boolean free) {

    public static CgAim of(double x, double y, double z, float yaw, float pitch, float width) {
        return new CgAim(x, y, z, yaw, pitch, width, Double.NaN, 0, false);
    }

    public CgAim holding(double distance) {
        return new CgAim(x, y, z, yaw, pitch, width, distance, turn, free);
    }

    public CgAim turned(float degrees) {
        return new CgAim(x, y, z, yaw, pitch, width, hold, degrees, free);
    }

    public CgAim unsnapped() {
        return new CgAim(x, y, z, yaw, pitch, width, hold, turn, true);
    }
}
