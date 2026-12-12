package com.crystalgraphics.svg.paint;

import com.crystalgraphics.svg.SvgNode;
import javax.annotation.Nullable;


/**
 * {@code <marker>}: a small picture drawn at the vertices of a {@code path}, {@code line}, {@code polyline} or
 * {@code polygon} that names it in {@code marker-start}, {@code marker-mid} or {@code marker-end}.
 *
 * <pre>{@code
 * SvgMarker arrow = new SvgMarker().viewBox(0, 0, 10, 10).ref(5, 5).size(6, 6).setId("arrow");
 * arrow.append(SvgShape.path("M0 0 L10 5 L0 10 z"));
 * defs.append(arrow);
 * // .line { marker-end: url(#arrow); }
 * }</pre>
 *
 * <ul>
 *   <li>It is scaled by the shape's {@code stroke-width} ({@code markerUnits="strokeWidth"}) unless
 *       {@link #userSpaceUnits} says otherwise, and turned along the path when {@link #orient} is {@code auto}.</li>
 *   <li>Its viewport is {@code markerWidth} by {@code markerHeight} (3 by 3) and clips to it.</li>
 *   <li>A marker on a shape inside a marker is not drawn.</li>
 * </ul>
 */
public final class SvgMarker extends SvgNode {

    public static final String NAME = "marker";

    @Nullable
    private float[] viewBox;
    private float refX, refY, width = 3f, height = 3f;
    private boolean userSpace;
    private String orient = "0";
    private String aspect = "xMidYMid meet";

    public SvgMarker() {
        super(NAME);
    }

    public SvgMarker viewBox(float x, float y, float w, float h) {
        viewBox = w > 0f && h > 0f ? new float[] {x, y, w, h} : null;
        repaint();
        return this;
    }

    /** The point of the marker's picture that sits on the vertex, in its own units. */
    public SvgMarker ref(float x, float y) {
        refX = x;
        refY = y;
        repaint();
        return this;
    }

    /** {@code markerWidth} and {@code markerHeight}. */
    public SvgMarker size(float w, float h) {
        width = w;
        height = h;
        repaint();
        return this;
    }

    /** {@code markerUnits="userSpaceOnUse"}: not scaled by the stroke width. */
    public SvgMarker userSpaceUnits(boolean on) {
        userSpace = on;
        repaint();
        return this;
    }

    /** {@code auto}, {@code auto-start-reverse}, or an angle in degrees. */
    public SvgMarker orient(String value) {
        orient = value == null || value.isBlank() ? "0" : value.trim();
        repaint();
        return this;
    }

    public SvgMarker preserveAspectRatio(String value) {
        aspect = value == null || value.isBlank() ? "xMidYMid meet" : value.trim();
        repaint();
        return this;
    }

    @Nullable
    public float[] viewBox() {
        return viewBox;
    }

    public float refX() {
        return refX;
    }

    public float refY() {
        return refY;
    }

    public float width() {
        return width;
    }

    public float height() {
        return height;
    }

    public boolean userSpace() {
        return userSpace;
    }

    public String orient() {
        return orient;
    }

    public String aspect() {
        return aspect;
    }
}
