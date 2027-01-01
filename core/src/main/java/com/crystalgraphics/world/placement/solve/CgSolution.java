package com.crystalgraphics.world.placement.solve;

import com.crystalgraphics.world.placement.CgPlacement;
import com.crystalgraphics.world.placement.CgSupport;
import com.crystalgraphics.world.placement.CgVerdict;

/**
 * Where an aim puts the thing. {@code snapU}, {@code snapV} and {@code snapTurn} are what it is holding onto, NaN for
 * nothing: hand the solution back as the next solve's {@code previous} and a snap holds until the aim leaves it.
 */
public record CgSolution(CgPlacement placement, CgSupport support, CgVerdict verdict, double snapU, double snapV,
                         float snapTurn) {

    public boolean ok() {
        return verdict == CgVerdict.OK;
    }
}
