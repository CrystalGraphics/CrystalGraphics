package com.crystalgraphics.svg.style;

import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.material.CgBlendMode;
import java.util.List;
import java.util.function.Function;

import javax.annotation.Nullable;

import org.joml.Matrix4f;

import com.crystalgraphics.api.paint.effect.CgFilter;
import com.crystalgraphics.text.render.CgTextDraw;
import com.crystalgraphics.api.vector.CgStrokeCap;
import com.crystalgraphics.api.vector.CgStrokeJoin;
import com.crystalgraphics.api.vector.CgVectorPath;

/**
 * What the SVG painter, hit tester and filter compiler read of one node's style, resolved: lengths against a stated
 * viewport, colours with {@code currentcolor} taken, references as ids. The painter reads nothing else of a cascade, so
 * whatever answers this (CrystalGUI's cascade, or a smaller source of presentation attributes) can style an SVG.
 *
 * <pre>{@code
 * SvgStyle style = node.svgStyle();
 * if (style.hidden() || !style.visible()) return;
 * float w = style.strokeWidth(diagonal);                       // 0 for no stroke
 * if (style.fill().server() != null) paintServer(style.fill().server());
 * Matrix4f turn = style.transform(geometry, vw, vh);           // null for none
 * }</pre>
 *
 * <ul>
 *   <li>It reads the cascade on each call and keeps no value; the one exception is the font and the text style of a text
 *       node, which follow the font cache's generation.</li>
 *   <li>One stroke colour: the first layer of {@code stroke-color}, with {@code currentcolor} taken; stroke breaks are
 *       not read.</li>
 *   <li>{@link #width} and {@link #height} are a length, a percentage or {@code auto}; a {@code calc()}, {@code fit-content}
 *       and {@code max-content} read as {@code auto}.</li>
 *   <li>{@code display: none} is read from the node's style and its ancestors', not {@code content-visibility}.</li>
 *   <li>A length that does not apply, such as {@code rx} left at {@code auto}, is {@link Float#NaN}.</li>
 *   <li>An id is the text after {@code #} in a {@code url(#id)}, or null.</li>
 *   <li>Percentages resolve against the width, the height or the normalised diagonal the method names.</li>
 * </ul>
 */
public interface SvgStyle {

    /**
     * Whether this style never changes until its document restyles: what a shape builds from it (a path, a stroke) may be
     * kept. False for a cascade's, which animates.
     */
    default boolean stable() {
        return false;
    }

    /** The properties an SVG passes down to what is inside a node, which a {@code use} hands its copy. */
    enum Inherited {
        COLOR, FILL, STROKE, FILL_OPACITY, STROKE_OPACITY, FILL_RULE, CLIP_RULE, STROKE_WIDTH, LINE_CAP, LINE_JOIN,
        MITER_LIMIT, DASHES, DASH_OFFSET, PAINT_ORDER, VISIBILITY, POINTER_EVENTS, MARKER_START, MARKER_MID, MARKER_END,
        TEXT_ANCHOR, LETTER_SPACING, WORD_SPACING, DOMINANT_BASELINE, FONT, SHAPE_RENDERING, IMAGE_RENDERING, COLOR_INTERPOLATION
    }

    /** Whether the node says {@code property} itself, by a rule or an attribute, instead of taking its parent's. */
    boolean declares(Inherited property);

    // -- the node

    /** {@code display: none}, on the node or what it is inside. */
    boolean hidden();

    /** {@code visibility: visible}. */
    boolean visible();

    float opacity();

    /** The node's {@code transform} about its origin in the box {@code transform-box} names, or null for none. */
    @Nullable
    Matrix4f transform(@Nullable CgVectorPath geometry, float vw, float vh);

    /** Whether {@link #transform} is measured in the node's own box, so a node that is no shape has to be measured. */
    boolean ownBox();

    SvgPointerEvents pointerEvents();

    /** The inherited {@code color}, as 0xAARRGGBB: what {@code currentcolor} is. */
    int currentColor();

    /** {@code clip-rule: evenodd}: how a shape inside a {@code clipPath} is filled. */
    boolean clipEvenOdd();

    /** {@code mix-blend-mode} as a blend mode, null for {@code normal}. */
    @Nullable
    CgBlendMode blendMode();

    /** {@code isolation: isolate}. */
    boolean isolated();

    /** {@code overflow: visible} (or {@code auto}): what a viewport draws outside itself stays. */
    boolean overflowVisible();

    // -- geometry

    float x(float vw);

    float y(float vh);

    float cx(float vw);

    float cy(float vh);

    /** {@code r}: a percentage is of the normalised diagonal. */
    float r(float diagonal);

    /** {@code rx}, NaN for {@code auto}. */
    float rx(float vw);

    /** {@code ry}, NaN for {@code auto}. */
    float ry(float vh);

    /** {@code width}: a length, a percentage or {@code auto}. */
    Size width();

    Size height();

    /** {@code d}. */
    CgVectorPath path();

    /** {@code path-length}, NaN where none. */
    float pathLength();

    // -- paint

    Paint fill();

    Paint stroke();

    float fillOpacity();

    float strokeOpacity();

    /** {@code fill-rule: evenodd}. */
    boolean evenOdd();

    /** {@code stroke-width} resolved against {@code diagonal}; 0 or less for no stroke. */
    float strokeWidth(float diagonal);

    CgStrokeCap lineCap();

    CgStrokeJoin lineJoin();

    float miterLimit();

    /** {@code stroke-dasharray} in units, empty for {@code none}. */
    float[] dashes(float diagonal);

    float dashOffset(float diagonal);

    /** {@code paint-order} puts the stroke under the fill. */
    boolean strokeFirst();

    /** {@code vector-effect: non-scaling-stroke}. */
    boolean nonScalingStroke();

    // -- references

    @Nullable
    String clipPathId();

    @Nullable
    String maskId();

    @Nullable
    String markerStart();

    @Nullable
    String markerMid();

    @Nullable
    String markerEnd();

    /** {@code filter}: functions and {@code url(#id)} references, in order. */
    Filters filter();

    // -- text

    TextAnchor textAnchor();

    /** {@code letter-spacing}: what follows each character of a text, in the text's units; 0 is {@code normal}. */
    default float letterSpacing() {
        return 0f;
    }

    /** {@code word-spacing}: what follows each space of a text, on top of {@link #letterSpacing}. */
    default float wordSpacing() {
        return 0f;
    }

    /** {@code alignment-baseline} as a sheet or an attribute gives it, or null. Not inherited. */
    @Nullable
    String alignmentBaseline();

    /** {@code baseline-shift} as written: a length, a percentage, {@code sub}, {@code super}, or null. Not inherited. */
    @Nullable
    String baselineShift();

    Baseline dominantBaseline();

    /** Draws {@code draw}'s text as this element's CSS text style says: fill, stroke, shadows. */
    void applyText(CgTextDraw draw, CgFontFamily face);

    /** The font the element's text is set in. */
    CgFontFamily font();

    /** Whether its web font is still loading in its block period: the text is not drawn yet, its space kept. */
    boolean textHidden();

    /** The lines of {@link #decorations()}. */
    int UNDERLINE = 1, OVERLINE = 2, LINE_THROUGH = 4;

    /**
     * The lines drawn with this node's text, {@code text-decoration}'s own and its ancestors', as bits; 0 for none.
     *
     * <pre>{@code
     * boolean underlined = (style.decorations() & SvgStyle.UNDERLINE) != 0;
     * }</pre>
     */
    default int decorations() {
        return 0;
    }

    /**
     * The lines this node declares itself, as bits. A line is painted as the node declaring it is, across the text
     * inside it.
     *
     * <pre>{@code
     * // <text text-decoration="underline" fill="blue"><tspan fill="red">a</tspan></text>
     * textStyle.ownDecorations();  // UNDERLINE: a blue line
     * spanStyle.ownDecorations();  // 0
     * }</pre>
     */
    default int ownDecorations() {
        return 0;
    }

    // -- paint servers, filters and masks

    int stopColor();

    float stopOpacity();

    int floodColor();

    float floodOpacity();

    int lightingColor();

    /** {@code color-interpolation-filters: linearRGB} (not {@code sRGB}). */
    boolean linearRgb();

    /** {@code mask-type: alpha}. */
    boolean alphaMask();

    /** {@code shape-rendering: crispEdges} or {@code optimizeSpeed}: a shape's edges are not smoothed. */
    boolean crispEdges();

    /** {@code direction: rtl}: {@code text-anchor}'s start is the right edge. */
    boolean rtl();

    /** {@code unicode-bidi: bidi-override}: characters are set in {@code direction}'s order whatever their script. */
    boolean bidiOverride();

    /** Whether spaces and line ends are kept: {@code white-space: pre} and its kin, or {@code xml:space="preserve"}. */
    boolean preservesSpace();

    /** {@code image-rendering: pixelated} or {@code crisp-edges}: an {@code image} is drawn texel for texel. */
    boolean pixelated();

    /** {@code color-interpolation: linearRGB}: a gradient's colours mix in linear light. */
    boolean linearColor();

    /** {@code mask-mode} on the masked node: true by alpha, false by luminance, null as the {@code mask} says. */
    @Nullable
    Boolean maskAlpha();

    /**
     * {@code mask-image} that is a gradient or a picture, not a {@code url(#id)}: its layers, topmost first, laid by
     * {@code mask-size}, {@code -position}, {@code -repeat} and {@code -origin} over a node whose boxes are
     * {@code {x, y, width, height}}. Empty for no mask. {@code stroke} is {@code fill} grown by the stroke.
     */
    List<SvgMaskLayer> maskLayers(float[] fill, float[] stroke);

    /**
     * On a {@code use}'s style: the style of this {@code use}'s own copy of {@code node}, where selectors see only the
     * copied subtree, as in a browser. Null where the source keeps no copies, and the node's own style stands.
     */
    @Nullable
    default SvgStyle instance(SvgNode node) {
        return null;
    }

    // -- value types

    /**
     * A fill or a stroke: a colour (0xAARRGGBB, {@code currentcolor} taken), or a paint server's id; {@code current} is
     * true where it was written {@code currentcolor}, which a picture drawn in a colour of its own paints in that colour.
     */
    record Paint(int argb, @Nullable String server, boolean current) {

        /** A fill or stroke: a colour, or the id of a paint server; {@code current} where it came from {@code currentcolor}. */
        public Paint(int argb, @Nullable String server) {
            this(argb, server, false);
        }
    }

    /** A length that is a pixel count, a percentage of the viewport (as a fraction), or {@code auto}. */
    record Size(Kind kind, float value, float offset) {
        /** A size of one kind alone: {@code offset} is the pixels a {@code calc()} adds to a percentage. */
        public Size(Kind kind, float value) {
            this(kind, value, 0f);
        }

        /** Whether a size is a length, a percentage or {@code auto}. */
        public enum Kind { LENGTH, PERCENT, AUTO }

        /** Whether it is {@code auto}. */
        public boolean isAuto() {
            return kind == Kind.AUTO;
        }

        /** As {@link #resolve}, and {@code auto} for {@code auto}: what a viewport's width falls back to. */
        public float or(float reference, float auto) {
            return isAuto() ? auto : resolve(reference);
        }

        /** In units, against {@code reference} for a percentage; NaN for {@code auto}. */
        public float resolve(float reference) {
            return switch (kind) {
                case LENGTH -> value;
                case PERCENT -> value * reference + offset;
                default -> Float.NaN;
            };
        }
    }

    /** A {@code filter} list, as the painter asks of it. */
    interface Filters {
        boolean isNone();

        /** The filter as CrystalGraphics', each {@code url(#id)} compiled by {@code byId}. */
        CgFilter toCg(int currentColor, Function<String, CgFilter> byId);

        /** The ids of the {@code url(#id)} references, in order. */
        List<String> references();
    }

    enum TextAnchor { START, MIDDLE, END }

    enum Baseline { AUTO, TEXT_BOTTOM, ALPHABETIC, IDEOGRAPHIC, MIDDLE, CENTRAL, MATHEMATICAL, HANGING, TEXT_TOP }

    /** {@code pointer-events}, SVG's values. */
    enum SvgPointerEvents { AUTO, NONE, VISIBLEPAINTED, VISIBLEFILL, VISIBLESTROKE, VISIBLE, PAINTED, FILL, STROKE, ALL, BOUNDING_BOX }
}
