package com.crystalgraphics.svg.element;

import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.svg.SvgNode;

/**
 * {@code <g>}: shapes that share a transform, an opacity and the styles they inherit.
 *
 * <pre>{@code
 * SvgGroup eyes = new SvgGroup();
 * eyes.append(SvgShape.circle(20, 20, 6));
 * eyes.append(SvgShape.circle(40, 20, 6));
 * eyes.addClass("eyes");           // .eyes { fill-color: white; transform: translate(0, 4px) }
 * }</pre>
 *
 * A group with an {@code opacity} below 1 draws its shapes into a layer and fades that, so overlapping shapes do not
 * show through each other.
 */
public final class SvgGroup extends SvgTypedNode<SvgGroup> {

    public static final String NAME = "g";

    private final boolean firstOnly;

    /** A {@code <g>}. */
    public SvgGroup() {
        super(NAME);
        firstOnly = false;
    }

    private String target = "", rel = "", download = "";

    /** An {@code <a>}'s {@code target}, or empty. */
    public String target() {
        return target;
    }

    /** An {@code <a>}'s {@code rel}, or empty. */
    public String rel() {
        return rel;
    }

    /** The file name an {@code <a>} with {@code download} suggests, or empty. */
    public String download() {
        return download;
    }

    /** Sets what else an {@code <a>} says about where it points. */
    public SvgGroup link(String name, String value) {
        if (name.equals("target")) target = value;
        else if (name.equals("rel")) rel = value;
        else if (name.equals("download")) download = value;
        return this;
    }

    private SvgGroup(String name, boolean firstOnly) {
        super(name);
        this.firstOnly = firstOnly;
    }

    /** {@code <a>}: a group that is a link; it draws as a group. */
    public static SvgGroup link() {
        return new SvgGroup("a", false);
    }

    /** {@code <switch>}: a group that draws its first child alone, there being no language or feature to choose by. */
    public static SvgGroup switching() {
        return new SvgGroup("switch", true);
    }

    private String href = "";

    /** Where an {@code <a>} goes when activated: its {@code href} as written. */
    public SvgGroup href(String target) {
        href = target == null ? "" : target;
        return this;
    }

    /** Where an {@code <a>} points; empty for a group. */
    public String href() {
        return href;
    }

    /** Whether only its first child that applies is drawn, as a {@code <switch>}. */
    public boolean firstOnly() {
        return firstOnly;
    }
}
