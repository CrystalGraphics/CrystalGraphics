package com.crystalgraphics.svg.paint;

import com.crystalgraphics.svg.SvgNode;


/**
 * {@code <clippath>}: shapes whose union is a clip, named by {@code clip-path: url(#id)} on a shape or a group.
 *
 * <pre>{@code
 * SvgClipPath hole = new SvgClipPath().setId("round");
 * hole.append(SvgShape.circle(50, 50, 40));
 * defs.append(hole);
 * // .photo { clip-path: url(#round); }
 * }</pre>
 *
 * <ul>
 *   <li>The shapes are in the user space of what they clip; {@link #boundingBox} makes it fractions of that shape's
 *       bounds instead.</li>
 *   <li>Only shapes inside count: a {@code use} or a group in a clip is not read. A shape with {@code display: none}
 *       adds nothing. Overlaps are unioned by the non-zero rule whatever {@code clip-rule} says.</li>
 *   <li>The tag is {@code clippath}: a name here is lowercase.</li>
 * </ul>
 */
public final class SvgClipPath extends SvgNode {

    public static final String NAME = "clippath";

    private boolean boundingBox;

    public SvgClipPath() {
        super(NAME);
    }

    /** Whether the shapes' coordinates are fractions of the clipped shape's bounds ({@code objectBoundingBox}). */
    public SvgClipPath boundingBox(boolean on) {
        boundingBox = on;
        repaint();
        return this;
    }

    public boolean boundingBox() {
        return boundingBox;
    }
}
