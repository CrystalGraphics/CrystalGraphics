package com.crystalgraphics.world.placement;

import lombok.Setter;
import lombok.experimental.Accessors;

/**
 * The numbers that decide how placing feels. One instance is shared by a session and may be changed while it runs.
 *
 * <pre>{@code
 * CgPlacementFeel feel = new CgPlacementFeel().snap(0.3f).followSpeed(12);
 * CgPlacementSession.pick(rules).feel(feel)...
 * }</pre>
 */
@Setter
@Accessors(chain = true, fluent = true)
public final class CgPlacementFeel {
    /** How near, in blocks, an edge takes a grid line or a neighbour. */
    private float snap = 0.2f;
    /** How far the aim goes before a snap lets go; at {@link #snap} it is Unreal's one distance. */
    private float release = 0.2f;
    /** Degrees between turn snaps on a floor or ceiling, and how near one takes. */
    private float turnStep = 15, turnSnap = 4;
    /** How far out it floats when nothing is aimed at. */
    private float airDistance = 5;
    /** Off a surface, so the two do not fight for depth. */
    private float lift = 0.03f;
    /** How fast the shown ghost catches its spot, per second: Unreal's interp speed. */
    private float ease = 20;
    /** How much one scroll step grows or shrinks it. */
    private float sizeStep = 1.08f;

    public float snap() { return snap; }
    public float release() { return Math.max(release, snap); }
    public float turnStep() { return turnStep; }
    public float turnSnap() { return turnSnap; }
    public float airDistance() { return airDistance; }
    public float lift() { return lift; }
    public float ease() { return ease; }
    public float sizeStep() { return sizeStep; }
}
