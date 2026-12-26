package com.crystalgraphics.svg.paint;

import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.svg.SvgNode;

/**
 * {@code <mask>}: what an element shows through, by the {@code mask-type} of what is drawn inside it: its luminance
 * (white shows, black hides) or its alpha. Named by {@code mask: url(#id)} on a shape or a group.
 *
 * <pre>{@code
 * SvgMask fade = new SvgMask().setId("fade");
 * fade.append(cls(SvgShape.rect(0, 0, 100, 100), "ramp"));      // .ramp { fill: url(#whiteToBlack) }
 * defs.append(fade);
 * // .picture { mask: url(#fade); }
 * }</pre>
 *
 * <ul>
 *   <li>It reaches a tenth past the masked element's bounds each way; {@link #region} sets another area. What is outside
 *       it is hidden.</li>
 *   <li>The content is in the user space of the masked element, or in fractions of its bounds with
 *       {@link #contentBoundingBox}.</li>
 *   <li>The tag is {@code mask}: a type selector {@code mask} chooses it.</li>
 * </ul>
 */
public final class SvgMask extends SvgTypedNode<SvgMask> {

    public static final String NAME = "mask";

    private float x = -0.1f, y = -0.1f, width = 1.2f, height = 1.2f;
    private boolean userSpace, contentBoundingBox;

    /** A {@code <mask>}: what is drawn in it says how much of the masked picture shows. */
    public SvgMask() {
        super(NAME);
    }

    /**
     * The region the mask covers: fractions of the masked shape's bounds, or the {@code svg}'s units where
     * {@code userSpace}. Outside it the masked picture is gone.
     */
    public SvgMask region(float x, float y, float width, float height, boolean userSpace) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.userSpace = userSpace;
        repaint();
        return this;
    }

    /** {@code maskContentUnits="objectBoundingBox"}: the content is in fractions of the masked shape's bounds. */
    public SvgMask contentBoundingBox(boolean on) {
        contentBoundingBox = on;
        repaint();
        return this;
    }

    /** Whether the region is in the {@code svg}'s units. */
    public boolean userSpace() {
        return userSpace;
    }

    /** Whether its content is in fractions of the masked bounds. */
    public boolean contentBoundingBox() {
        return contentBoundingBox;
    }

    /** The region as {@code x, y, width, height} in the masked shape's units, for bounds {@code (bx, by, bw, bh)}. */
    public float[] regionFor(float bx, float by, float bw, float bh) {
        return userSpace ? new float[] {x, y, width, height}
                : new float[] {bx + x * bw, by + y * bh, width * bw, height * bh};
    }

    /** The region as written, {@code x y width height}: fractions of the bounds, or units where {@link #userSpace}. */
    public float[] region() {
        return new float[] {x, y, width, height};
    }

    @Override
    public boolean drawn() {
        return false;
    }
}
