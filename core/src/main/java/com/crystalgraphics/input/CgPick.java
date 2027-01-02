package com.crystalgraphics.input;

import javax.annotation.Nullable;

/** A surface's answer to {@link CgInputSurface#pick}: one of {@link #here}, {@link #child}, {@link #block} or nothing. */
public final class CgPick {

    enum Kind { NONE, HERE, CHILD, BLOCK }

    Kind kind = Kind.NONE;
    @Nullable
    CgInputSurface child;
    CgSurfaceMapping into = CgSurfaceMapping.SAME;

    CgPick() {
    }

    /** Whether anything has answered. */
    public boolean found() {
        return kind != Kind.NONE;
    }

    /** The point is this surface's own. */
    public void here() {
        kind = Kind.HERE;
    }

    /** A surface inside this one has the point; {@code into} maps this surface's pixels to its. */
    public void child(CgInputSurface surface, CgSurfaceMapping into) {
        kind = Kind.CHILD;
        child = surface;
        this.into = into;
    }

    /** Something that is not the router's is there, such as the game's inventory: nothing behind it takes the point. */
    public void block() {
        kind = Kind.BLOCK;
    }

    void clear() {
        kind = Kind.NONE;
        child = null;
        into = CgSurfaceMapping.SAME;
    }
}
