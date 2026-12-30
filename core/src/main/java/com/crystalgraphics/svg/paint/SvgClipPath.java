package com.crystalgraphics.svg.paint;

import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.svg.style.SvgStyle;
import com.crystalgraphics.svg.element.SvgUse;
import com.crystalgraphics.svg.element.SvgShape;
import com.crystalgraphics.svg.SvgGeometry;
import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.api.vector.CgVectorPath;
import org.joml.Matrix4f;
import javax.annotation.Nullable;
import java.util.List;
import java.util.ArrayList;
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
 *   <li>Shapes, text and a {@code use} of a shape count; a group does not. A shape with {@code display: none} adds
 *       nothing. Each fills by its {@code clip-rule}.</li>
 *   <li>The tag is {@code clippath}: a name here is lowercase.</li>
 * </ul>
 */
public final class SvgClipPath extends SvgTypedNode<SvgClipPath> {

    public static final String NAME = "clippath";

    private boolean boundingBox;

    /** A {@code <clipPath>}: the shapes appended to it are the area kept, named by {@code clip-path: url(#id)}. */
    public SvgClipPath() {
        super(NAME);
    }

    /** Whether the shapes' coordinates are fractions of the clipped shape's bounds ({@code objectBoundingBox}). */
    public SvgClipPath boundingBox(boolean on) {
        boundingBox = on;
        repaint();
        return this;
    }

    /** {@code clipPathUnits="objectBoundingBox"}: the shapes are in fractions of what is clipped. */
    public boolean boundingBox() {
        return boundingBox;
    }

    @Override
    public boolean drawn() {
        return false;
    }

    /**
     * One shape of a clip: its path, the matrix into the clipped thing's units, whether it fills even-odd, and the id
     * of the {@code clipPath} that cuts this shape alone, or null.
     */
    public record Part(CgVectorPath path, Matrix4f toClipped, boolean evenOdd, @Nullable String clipPath) {
    }

    /**
     * The shapes this clips to, for something whose bounds are {@code bounds} (what {@code objectBoundingBox} units are
     * fractions of) in a viewport {@code vw} by {@code vh}; a {@code use} is looked up in {@code svg}. Null where it cannot
     * be told (bounding-box units with no bounds); empty where it clips everything away.
     *
     * <pre>{@code
     * List<SvgClipPath.Part> parts = clip.parts(document, shape.geometry(style, vw, vh), vw, vh);
     * }</pre>
     */
    @Nullable
    public List<Part> parts(SvgDocument svg, @Nullable CgVectorPath bounds, float vw, float vh) {
        Matrix4f toBox = null;
        if (boundingBox) {
            if (bounds == null || bounds.isEmpty()) return null;
            toBox = new Matrix4f().translate(bounds.minX(), bounds.minY(), 0f)
                    .scale(bounds.maxX() - bounds.minX(), bounds.maxY() - bounds.minY(), 1f);
        }
        List<Part> parts = new ArrayList<>(children().size());
        for (SvgNode child : children()) {
            SvgShape shape;
            Matrix4f m = toBox == null ? new Matrix4f() : new Matrix4f(toBox);
            SvgStyle ruled;
            if (child instanceof SvgShape own) {
                shape = own;
                ruled = own.svgStyle();
            } else if (child instanceof SvgUse use && svg.find(use.href()) instanceof SvgShape named) {
                // A use in a clip is the shape it names, moved by the use's x and y and its own transform
                SvgStyle by = use.svgStyle();
                if (by.hidden()) continue;
                Matrix4f turn = SvgGeometry.transform(use, by, null, vw, vh);
                if (turn != null) m.mul(turn);
                m.translate(by.x(vw), by.y(vh), 0f);
                shape = named;
                // Its clip-rule is its own, or what it inherits from the use
                SvgStyle copy = by.instance(named);
                ruled = copy != null ? copy : named.svgStyle().clipEvenOdd() ? named.svgStyle() : by;
            } else {
                continue;
            }
            SvgStyle style = shape.svgStyle();
            if (style.hidden() || !ruled.visible()) continue;
            CgVectorPath path = shape.geometry(style, vw, vh);
            if (path.isEmpty()) continue;
            Matrix4f own = style.transform(path, vw, vh);
            if (own != null) m.mul(own);
            parts.add(new Part(path, m, ruled.clipEvenOdd(), child.svgStyle().clipPathId()));
        }
        return parts;
    }
}
