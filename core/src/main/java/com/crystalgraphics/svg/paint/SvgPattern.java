package com.crystalgraphics.svg.paint;

import org.joml.Matrix4f;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.parse.SvgTransforms;
import javax.annotation.Nullable;

/**
 * {@code <pattern>}: a tile of shapes repeated over whatever names it as its fill, {@code fill: url(#id)}.
 *
 * <pre>{@code
 * SvgPattern dots = new SvgPattern().tile(0, 0, 10, 10).setId("dots");
 * dots.append(SvgShape.circle(5, 5, 3));
 * defs.append(dots);
 * // .field { fill: url(#dots); }
 * }</pre>
 *
 * <ul>
 *   <li>The tile is {@code x y width height}, fractions of the shape's bounds unless {@link #userSpace} makes them the
 *       {@code svg}'s own units; a {@link #viewBox} fits the content into it.</li>
 *   <li>A fill is the tiles clipped to the shape; a stroke is the tiles kept where the stroke is. {@code patternTransform}
 *       turns, scales or moves the grid.</li>
 *   <li>A shape that needs more than 4096 tiles draws none, and says so once.</li>
 * </ul>
 */
public final class SvgPattern extends SvgNode {

    public static final String NAME = "pattern";

    private float x, y, width, height;
    private boolean userSpace, contentBoundingBox;
    @Nullable
    private float[] viewBox;
    private String aspect = "xMidYMid meet";

    /** A {@code <pattern>}: its content repeated as a paint, named by {@code fill: url(#id)}. */
    public SvgPattern() {
        super(NAME);
    }

    /** The tile's corner and size. */
    public SvgPattern tile(float x, float y, float width, float height) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        repaint();
        return this;
    }

    /** {@code patternUnits="userSpaceOnUse"}: the tile is in the {@code svg}'s units rather than fractions of the shape. */
    public SvgPattern userSpace(boolean on) {
        userSpace = on;
        repaint();
        return this;
    }

    /** {@code patternContentUnits="objectBoundingBox"}: the content is in fractions of the shape. */
    public SvgPattern contentBoundingBox(boolean on) {
        contentBoundingBox = on;
        repaint();
        return this;
    }

    /** {@code viewBox="x y w h"}: the part of the coordinates shown; nothing for a zero size. */
    public SvgPattern viewBox(float x, float y, float w, float h) {
        viewBox = w > 0f && h > 0f ? new float[] {x, y, w, h} : null;
        repaint();
        return this;
    }

    /** {@code preserveAspectRatio}: {@code none}, or an alignment and {@code meet} or {@code slice}. */
    public SvgPattern preserveAspectRatio(String value) {
        aspect = value == null || value.isBlank() ? "xMidYMid meet" : value.trim();
        repaint();
        return this;
    }

    private String transformText = "";

    /** {@code patternTransform}, as the attribute writes it: {@code rotate(30)}. */
    public SvgPattern patternTransform(String list) {
        transformText = list == null ? "" : list.trim();
        repaint();
        return this;
    }

    /** The tile grid's transform, or null for none. */
    @Nullable
    public Matrix4f matrix() {
        return transformText.isEmpty() ? null : SvgTransforms.parse(transformText);
    }

    /** The tile grid's x. */
    public float x() {
        return x;
    }

    /** The tile grid's y. */
    public float y() {
        return y;
    }

    /** A tile's width. */
    public float width() {
        return width;
    }

    /** A tile's height. */
    public float height() {
        return height;
    }

    /** Whether the tile is in the {@code svg}'s units rather than fractions of the shape. */
    public boolean userSpace() {
        return userSpace;
    }

    /** Whether the content is in fractions of the shape. */
    public boolean contentBoundingBox() {
        return contentBoundingBox;
    }

    /** The {@code viewBox} as {@code x, y, w, h}, or null for none. */
    @Nullable
    public float[] viewBox() {
        return viewBox;
    }

    /** The {@code preserveAspectRatio} as written. */
    public String aspect() {
        return aspect;
    }

    @Override
    public boolean drawn() {
        return false;
    }
}
