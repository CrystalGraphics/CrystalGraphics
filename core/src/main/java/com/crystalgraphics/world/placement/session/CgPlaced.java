package com.crystalgraphics.world.placement.session;

import com.crystalgraphics.world.placement.CgPlacement;

/** Something that was placed: what undo, moving it again and taking it down act on. */
public interface CgPlaced {
    void move(CgPlacement to);

    void remove();
}
