package com.crystalgraphics.svg.element;

import com.crystalgraphics.svg.SvgTypedNode;
import javax.annotation.Nullable;

import com.crystalgraphics.svg.SvgNode;

/**
 * {@code <view>}: a named part of the picture, shown by asking for it. It draws nothing.
 *
 * <pre>{@code
 * // <view id="left" viewBox="0 0 50 100"/>
 * SvgPicture half = SvgPicture.of("mymod:ui/map.svg#left");
 * document.showView("left");                                  // or on a document of your own
 * }</pre>
 */
public final class SvgView extends SvgTypedNode<SvgView> {

    public static final String NAME = "view";

    @Nullable
    private float[] viewBox;
    @Nullable
    private String preserveAspectRatio;

    /** A {@code <view>}: a part of the picture a URL's fragment shows. */
    public SvgView() {
        super(NAME);
    }

    /** {@code viewBox="x y w h"}: the part of the coordinates shown; nothing for a zero size. */
    public SvgView viewBox(float x, float y, float width, float height) {
        viewBox = width > 0f && height > 0f ? new float[] {x, y, width, height} : null;
        return this;
    }

    /** {@code preserveAspectRatio}: {@code none}, or an alignment and {@code meet} or {@code slice}. */
    public SvgView preserveAspectRatio(String value) {
        preserveAspectRatio = value == null || value.isBlank() ? null : value.trim();
        return this;
    }

    /** The part it shows, or null where it names none and the document's own is kept. */
    @Nullable
    public float[] viewBox() {
        return viewBox;
    }

    /** Its {@code preserveAspectRatio}, or null for the document's own. */
    @Nullable
    public String aspect() {
        return preserveAspectRatio;
    }

    @Override
    public boolean drawn() {
        return false;
    }
}
