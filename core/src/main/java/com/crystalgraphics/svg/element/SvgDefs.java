package com.crystalgraphics.svg.element;

import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.svg.SvgNode;

/**
 * {@code <defs>}: things an {@code svg} keeps to use, and never draws where they are. A {@link SvgUse} or a painting
 * server finds them by id.
 *
 * <pre>{@code
 * SvgDefs defs = new SvgDefs();
 * defs.append(SvgShape.circle(0, 0, 5).setId("dot"));
 * svg.append(defs);
 * svg.append(new SvgUse("dot").at(20, 20));
 * }</pre>
 */
public final class SvgDefs extends SvgTypedNode<SvgDefs> {

    public static final String NAME = "defs";

    /** A {@code <defs>}: what is in it is kept to be named, never drawn where it is. */
    public SvgDefs() {
        super(NAME);
    }

    @Override
    public boolean drawn() {
        return false;
    }
}
