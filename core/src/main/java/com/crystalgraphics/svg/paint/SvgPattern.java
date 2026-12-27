package com.crystalgraphics.svg.paint;

import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.svg.SvgDocument;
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
public final class SvgPattern extends SvgTypedNode<SvgPattern> {

    public static final String NAME = "pattern";

    private float x = Float.NaN, y = Float.NaN, width = Float.NaN, height = Float.NaN;
    @Nullable
    private Boolean userSpace, contentBoundingBox;
    @Nullable
    private float[] viewBox;
    @Nullable
    private String aspect;
    private String transformText = "";
    private String href = "";

    public SvgPattern() {
        super(NAME);
    }

    /** The tile's grid: {@code x, y} and its size; NaN leaves one to the pattern {@link #href} names, else 0. */
    public SvgPattern tile(float x, float y, float width, float height) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        repaint();
        return this;
    }

    /** {@code patternUnits="userSpaceOnUse"}: the tile is in the {@code svg}'s units, not fractions of the shape. */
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

    /** {@code viewBox="x y w h"}: the content's coordinates fitted into a tile; a zero size draws nothing. */
    public SvgPattern viewBox(float x, float y, float w, float h) {
        viewBox = w >= 0f && h >= 0f ? new float[] {x, y, w, h} : null;
        repaint();
        return this;
    }

    /** {@code preserveAspectRatio}: {@code none}, or an alignment and {@code meet} or {@code slice}. */
    public SvgPattern preserveAspectRatio(String value) {
        aspect = value == null || value.isBlank() ? null : value.trim();
        repaint();
        return this;
    }

    /** {@code patternTransform}: an SVG transform list the whole tile grid goes through. */
    public SvgPattern patternTransform(String list) {
        transformText = list == null ? "" : list.trim();
        repaint();
        return this;
    }

    /**
     * {@code href="#id"}: another pattern, which gives what this one does not say: any attribute, and its content where
     * this has none.
     *
     * <pre>{@code
     * new SvgPattern().href("dots").patternTransform("rotate(45)");
     * }</pre>
     */
    public SvgPattern href(String id) {
        href = id == null ? "" : id.startsWith("#") ? id.substring(1) : id;
        repaint();
        return this;
    }

    /** The id of the pattern this one takes what it does not say from, or empty. */
    public String href() {
        return href;
    }

    /** A pattern as it draws: this one's attributes, the rest from what it refers to; {@code content} holds the nodes. */
    public record Tile(float x, float y, float width, float height, boolean userSpace, boolean contentBoundingBox,
                       @Nullable float[] viewBox, String aspect, @Nullable Matrix4f matrix, SvgPattern content) {
    }

    /** This pattern resolved along its {@code href}s, looked up in {@code svg}. */
    public Tile resolve(SvgDocument svg) {
        float x = Float.NaN, y = Float.NaN, width = Float.NaN, height = Float.NaN;
        Boolean user = null, box = null;
        float[] view = null;
        String fit = null, turn = "";
        SvgPattern content = null;
        SvgPattern from = this;
        for (int depth = 0; from != null && depth < 8; depth++) {
            if (Float.isNaN(x)) x = from.x;
            if (Float.isNaN(y)) y = from.y;
            if (Float.isNaN(width)) width = from.width;
            if (Float.isNaN(height)) height = from.height;
            if (user == null) user = from.userSpace;
            if (box == null) box = from.contentBoundingBox;
            if (view == null) view = from.viewBox;
            if (fit == null) fit = from.aspect;
            if (turn.isEmpty()) turn = from.transformText;
            if (content == null && hasContent(from)) content = from;
            // Each href is looked up in the document of the pattern writing it
            SvgDocument in = from.document() != null ? from.document() : svg;
            from = !from.href.isEmpty() && in.find(from.href) instanceof SvgPattern next && next != from ? next : null;
        }
        return new Tile(Float.isNaN(x) ? 0f : x, Float.isNaN(y) ? 0f : y, Float.isNaN(width) ? 0f : width,
                Float.isNaN(height) ? 0f : height, user != null && user, box != null && box, view,
                fit == null ? "xMidYMid meet" : fit, turn.isEmpty() ? null : SvgTransforms.parse(turn),
                content == null ? this : content);
    }

    /** The {@code x y width height} written here, NaN for one left to {@link #href}. */
    public float[] tileAttributes() {
        return new float[] {x, y, width, height};
    }

    /** {@code patternUnits} as written here: true for {@code userSpaceOnUse}, null where it is left unsaid. */
    @Nullable
    public Boolean writtenUserSpace() {
        return userSpace;
    }

    /** {@code patternContentUnits} as written here: true for {@code objectBoundingBox}, null where unsaid. */
    @Nullable
    public Boolean writtenContentBoundingBox() {
        return contentBoundingBox;
    }

    /** Takes back {@code patternUnits} or {@code patternContentUnits}. */
    public SvgPattern unset(String attribute) {
        if (attribute.equals("patternUnits")) userSpace = null;
        else if (attribute.equals("patternContentUnits")) contentBoundingBox = null;
        repaint();
        return this;
    }

    @Nullable
    public float[] viewBox() {
        return viewBox;
    }

    /** {@code preserveAspectRatio} as written here, or null. */
    @Nullable
    public String aspect() {
        return aspect;
    }

    /** The {@code patternTransform} as written, or empty. */
    public String patternTransform() {
        return transformText;
    }

    /** Whether it has something to tile, which an animation or a description alone is not. */
    private static boolean hasContent(SvgPattern pattern) {
        for (SvgNode child : pattern.children()) if (child.drawn()) return true;
        return false;
    }

    @Override
    public boolean drawn() {
        return false;
    }
}
