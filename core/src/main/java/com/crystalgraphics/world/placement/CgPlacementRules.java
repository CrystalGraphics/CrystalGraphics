package com.crystalgraphics.world.placement;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * What may be placed: its shape, its sizes, how far off, and onto what.
 *
 * <pre>{@code
 * CgPlacementRules screen = CgPlacementRules.of(16f / 9f).width(2, 24).reach(48);
 * CgPlacementRules sign = CgPlacementRules.of(2).width(0.5f, 4).only(CgSupport.WALL);
 * }</pre>
 *
 * @param aspect   width over height, held at every size
 * @param smallest the narrowest, in blocks; {@code largest} the widest
 * @param reach    how far from the eye its middle may be
 */
public record CgPlacementRules(float aspect, float smallest, float largest, float reach, Set<CgSupport> allowed) {

    public CgPlacementRules {
        if (!(aspect > 0 && smallest > 0 && largest >= smallest && reach > 0) || allowed.isEmpty()) {
            throw new IllegalArgumentException("no placement could meet these rules: aspect " + aspect + ", width "
                    + smallest + " to " + largest + ", reach " + reach + ", on " + allowed);
        }
        allowed = Collections.unmodifiableSet(EnumSet.copyOf(allowed));
    }

    /** One to 32 blocks wide, within 48, on anything. */
    public static CgPlacementRules of(float aspect) {
        return new CgPlacementRules(aspect, 1, 32, 48, EnumSet.allOf(CgSupport.class));
    }

    public CgPlacementRules width(float from, float to) {
        return new CgPlacementRules(aspect, from, to, reach, allowed);
    }

    public CgPlacementRules reach(float blocks) {
        return new CgPlacementRules(aspect, smallest, largest, blocks, allowed);
    }

    public CgPlacementRules only(CgSupport first, CgSupport... rest) {
        return new CgPlacementRules(aspect, smallest, largest, reach, EnumSet.of(first, rest));
    }

    public float clampWidth(float width) {
        return Math.max(smallest, Math.min(largest, width));
    }

    public float height(float width) {
        return width / aspect;
    }
}
