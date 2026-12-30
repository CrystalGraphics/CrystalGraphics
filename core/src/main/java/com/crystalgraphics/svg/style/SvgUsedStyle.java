package com.crystalgraphics.svg.style;

import java.util.List;
import javax.annotation.Nullable;

import org.joml.Matrix4f;

import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.vector.CgStrokeCap;
import com.crystalgraphics.api.vector.CgStrokeJoin;
import com.crystalgraphics.api.vector.CgVectorPath;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.text.render.CgTextDraw;

/**
 * The style of a node drawn by a {@code use}: what SVG passes down comes from the {@code use}, unless something between
 * the node and the element the {@code use} names says otherwise. Everything else is the node's own.
 *
 * <pre>{@code
 * // <rect id="r" width="10" height="10"/> <use href="#r" fill="gold"/>   draws a gold rect
 * SvgStyle drawn = new SvgUsedStyle(rect, rect, use.svgStyle());
 * }</pre>
 *
 * <ul>
 *   <li>Rules match the {@code use}'s own copy ({@link SvgStyle#instance}) where the source keeps one.</li>
 *   <li>Never {@link #stable}: the same node is drawn with a different style by each {@code use}.</li>
 * </ul>
 */
public final class SvgUsedStyle implements SvgStyle {

    private final SvgStyle own;
    private final SvgStyle from;
    private final SvgNode node;
    private final SvgNode target;

    /** {@code node}, inside {@code target} or itself the target, drawn by a {@code use} whose style is {@code from}. */
    public SvgUsedStyle(SvgNode node, SvgNode target, SvgStyle from) {
        this.node = node;
        this.target = target;
        this.own = copied(node, from);
        this.from = from;
    }

    private static SvgStyle copied(SvgNode node, SvgStyle from) {
        SvgStyle copy = from.instance(node);
        return copy != null ? copy : node.svgStyle();
    }

    @Override
    @Nullable
    public SvgStyle instance(SvgNode inside) {
        return own.instance(inside);
    }

    @Override
    public boolean declares(Inherited property) {
        for (SvgNode n = node; n != null; n = n.parent()) {
            if (copied(n, from).declares(property)) return true;
            if (n == target) break;
        }
        return false;
    }

    /** The node's own style where the instance declares {@code property}, else the {@code use}'s. */
    private SvgStyle of(Inherited property) {
        return declares(property) ? own : from;
    }

    /** {@code currentcolor} is the instance's colour, which may be the {@code use}'s. */
    private Paint painted(Inherited property, Paint paint) {
        return paint.current() ? new Paint(currentColor(), null, true) : paint;
    }

    @Override
    public boolean hidden() {
        return own.hidden();
    }

    @Override
    public boolean visible() {
        return of(Inherited.VISIBILITY).visible();
    }

    @Override
    public float opacity() {
        return own.opacity();
    }

    @Override
    @Nullable
    public Matrix4f transform(@Nullable CgVectorPath geometry, float vw, float vh) {
        return own.transform(geometry, vw, vh);
    }

    @Override
    public boolean ownBox() {
        return own.ownBox();
    }

    @Override
    public SvgPointerEvents pointerEvents() {
        return of(Inherited.POINTER_EVENTS).pointerEvents();
    }

    @Override
    public int currentColor() {
        return of(Inherited.COLOR).currentColor();
    }

    @Override
    public boolean clipEvenOdd() {
        return of(Inherited.CLIP_RULE).clipEvenOdd();
    }

    @Override
    @Nullable
    public CgBlendMode blendMode() {
        return own.blendMode();
    }

    @Override
    public boolean isolated() {
        return own.isolated();
    }

    @Override
    public boolean overflowVisible() {
        return own.overflowVisible();
    }

    @Override
    public float x(float vw) {
        return own.x(vw);
    }

    @Override
    public float y(float vh) {
        return own.y(vh);
    }

    @Override
    public float cx(float vw) {
        return own.cx(vw);
    }

    @Override
    public float cy(float vh) {
        return own.cy(vh);
    }

    @Override
    public float r(float diagonal) {
        return own.r(diagonal);
    }

    @Override
    public float rx(float vw) {
        return own.rx(vw);
    }

    @Override
    public float ry(float vh) {
        return own.ry(vh);
    }

    @Override
    public Size width() {
        return own.width();
    }

    @Override
    public Size height() {
        return own.height();
    }

    @Override
    public CgVectorPath path() {
        return own.path();
    }

    @Override
    public float pathLength() {
        return own.pathLength();
    }

    @Override
    public Paint fill() {
        return painted(Inherited.FILL, of(Inherited.FILL).fill());
    }

    @Override
    public Paint stroke() {
        return painted(Inherited.STROKE, of(Inherited.STROKE).stroke());
    }

    @Override
    public float fillOpacity() {
        return of(Inherited.FILL_OPACITY).fillOpacity();
    }

    @Override
    public float strokeOpacity() {
        return of(Inherited.STROKE_OPACITY).strokeOpacity();
    }

    @Override
    public boolean evenOdd() {
        return of(Inherited.FILL_RULE).evenOdd();
    }

    @Override
    public float strokeWidth(float diagonal) {
        return of(Inherited.STROKE_WIDTH).strokeWidth(diagonal);
    }

    @Override
    public CgStrokeCap lineCap() {
        return of(Inherited.LINE_CAP).lineCap();
    }

    @Override
    public CgStrokeJoin lineJoin() {
        return of(Inherited.LINE_JOIN).lineJoin();
    }

    @Override
    public float miterLimit() {
        return of(Inherited.MITER_LIMIT).miterLimit();
    }

    @Override
    public float[] dashes(float diagonal) {
        return of(Inherited.DASHES).dashes(diagonal);
    }

    @Override
    public float dashOffset(float diagonal) {
        return of(Inherited.DASH_OFFSET).dashOffset(diagonal);
    }

    @Override
    public boolean strokeFirst() {
        return of(Inherited.PAINT_ORDER).strokeFirst();
    }

    @Override
    public boolean nonScalingStroke() {
        return own.nonScalingStroke();
    }

    @Override
    @Nullable
    public String clipPathId() {
        return own.clipPathId();
    }

    @Override
    @Nullable
    public String maskId() {
        return own.maskId();
    }

    @Override
    @Nullable
    public String markerStart() {
        return of(Inherited.MARKER_START).markerStart();
    }

    @Override
    @Nullable
    public String markerMid() {
        return of(Inherited.MARKER_MID).markerMid();
    }

    @Override
    @Nullable
    public String markerEnd() {
        return of(Inherited.MARKER_END).markerEnd();
    }

    @Override
    public Filters filter() {
        return own.filter();
    }

    @Override
    public TextAnchor textAnchor() {
        return of(Inherited.TEXT_ANCHOR).textAnchor();
    }

    @Override
    public float letterSpacing() {
        return of(Inherited.LETTER_SPACING).letterSpacing();
    }

    @Override
    public float wordSpacing() {
        return of(Inherited.WORD_SPACING).wordSpacing();
    }

    @Override
    @Nullable
    public String alignmentBaseline() {
        return own.alignmentBaseline();
    }

    @Override
    @Nullable
    public String baselineShift() {
        return own.baselineShift();
    }

    @Override
    public Baseline dominantBaseline() {
        return of(Inherited.DOMINANT_BASELINE).dominantBaseline();
    }

    /** A text's paint and font travel together: its own where it declares either. */
    private SvgStyle text() {
        return declares(Inherited.FONT) || declares(Inherited.FILL) || declares(Inherited.STROKE) ? own : from;
    }

    @Override
    public void applyText(CgTextDraw draw, CgFontFamily face) {
        text().applyText(draw, face);
    }

    @Override
    public CgFontFamily font() {
        return of(Inherited.FONT).font();
    }

    @Override
    public int decorations() {
        return own.decorations();
    }

    @Override
    public int ownDecorations() {
        return own.ownDecorations();
    }

    @Override
    public boolean textHidden() {
        return of(Inherited.FONT).textHidden();
    }

    @Override
    public int stopColor() {
        return own.stopColor();
    }

    @Override
    public float stopOpacity() {
        return own.stopOpacity();
    }

    @Override
    public int floodColor() {
        return own.floodColor();
    }

    @Override
    public float floodOpacity() {
        return own.floodOpacity();
    }

    @Override
    public int lightingColor() {
        return own.lightingColor();
    }

    @Override
    public boolean linearRgb() {
        return own.linearRgb();
    }

    @Override
    public boolean alphaMask() {
        return own.alphaMask();
    }

    @Override
    public boolean crispEdges() {
        return of(Inherited.SHAPE_RENDERING).crispEdges();
    }

    @Override
    public boolean pixelated() {
        return of(Inherited.IMAGE_RENDERING).pixelated();
    }

    @Override
    public boolean linearColor() {
        return of(Inherited.COLOR_INTERPOLATION).linearColor();
    }

    @Override
    @Nullable
    public Boolean maskAlpha() {
        return own.maskAlpha();
    }

    @Override
    @Nullable
    public List<SvgMaskLayer> maskLayers(float[] fill, float[] stroke) {
        return own.maskLayers(fill, stroke);
    }

    @Override
    public boolean rtl() {
        return own.rtl();
    }

    @Override
    public boolean bidiOverride() {
        return own.bidiOverride();
    }

    @Override
    public boolean preservesSpace() {
        return own.preservesSpace();
    }
}
