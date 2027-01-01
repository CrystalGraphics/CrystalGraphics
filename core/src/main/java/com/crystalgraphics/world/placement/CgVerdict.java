package com.crystalgraphics.world.placement;

/** Whether a placement may be made, and if not why. */
public enum CgVerdict {
    OK,
    /** Blocks are where it would be. */
    BLOCKED,
    TOO_FAR,
    BAD_SIZE,
    /** Its rules do not allow this support. */
    UNSUPPORTED,
    /** A permission, a claim or a limit says no. */
    FORBIDDEN
}
