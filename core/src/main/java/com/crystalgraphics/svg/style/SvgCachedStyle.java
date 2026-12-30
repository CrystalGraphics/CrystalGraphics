package com.crystalgraphics.svg.style;

import com.crystalgraphics.svg.SvgNode;
import java.util.List;
import com.crystalgraphics.api.material.CgBlendMode;
import javax.annotation.Nullable;

import org.joml.Matrix4f;

import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.vector.CgStrokeCap;
import com.crystalgraphics.api.vector.CgStrokeJoin;
import com.crystalgraphics.api.vector.CgVectorPath;
import com.crystalgraphics.text.render.CgTextDraw;

/**
 * A style that answers each question once: what a document that never changes draws a thousand frames from. It wraps
 * another {@link SvgStyle}, keeps what it said until the document restyles (a restyle drops the node's style), and says
 * so through {@link #stable}, which lets the painter and shapes keep what they build from it.
 *
 * <pre>{@code
 * SvgStyle once = new SvgCachedStyle(new SvgBasicStyle(node, source));
 * }</pre>
 *
 * <ul>
 *   <li>A length that depends on a viewport is kept for the last viewport asked.</li>
 *   <li>Not for a style that animates: a cascade's changes with each frame.</li>
 * </ul>
 */
final class SvgCachedStyle implements SvgStyle {

    private final SvgStyle in;
    private long done;

    SvgCachedStyle(SvgStyle in) {
        this.in = in;
    }

    /** The style wrapped. */
    SvgStyle inner() {
        return in;
    }

    @Override
    public boolean stable() {
        return true;
    }

    @Override
    public boolean declares(Inherited property) {
        return in.declares(property);
    }

    private boolean v_hidden;
    @Override
    public boolean hidden() {
        if ((done & (1L << 0)) == 0) {
            v_hidden = in.hidden();
            done |= 1L << 0;
        }
        return v_hidden;
    }

    private boolean v_visible;
    @Override
    public boolean visible() {
        if ((done & (1L << 1)) == 0) {
            v_visible = in.visible();
            done |= 1L << 1;
        }
        return v_visible;
    }

    private float v_opacity;
    @Override
    public float opacity() {
        if ((done & (1L << 2)) == 0) {
            v_opacity = in.opacity();
            done |= 1L << 2;
        }
        return v_opacity;
    }

    private Matrix4f v_transform;
    private CgVectorPath t_geometry;
    private float t_vw, t_vh;
    @Override
    @Nullable
    public Matrix4f transform(@Nullable CgVectorPath geometry, float vw, float vh) {
        if ((done & (1L << 3)) == 0 || geometry != t_geometry || vw != t_vw || vh != t_vh) {
            v_transform = in.transform(geometry, vw, vh);
            t_geometry = geometry;
            t_vw = vw;
            t_vh = vh;
            done |= 1L << 3;
        }
        return v_transform;
    }

    @Override
    public boolean ownBox() {
        return in.ownBox();
    }

    private SvgPointerEvents v_pointerEvents;
    @Override
    public SvgPointerEvents pointerEvents() {
        if ((done & (1L << 4)) == 0) {
            v_pointerEvents = in.pointerEvents();
            done |= 1L << 4;
        }
        return v_pointerEvents;
    }

    private int v_currentColor;
    @Override
    public int currentColor() {
        if ((done & (1L << 5)) == 0) {
            v_currentColor = in.currentColor();
            done |= 1L << 5;
        }
        return v_currentColor;
    }

    private float v_x;
    private float a_x;
    @Override
    public float x(float vw) {
        if ((done & (1L << 6)) == 0 || Float.floatToIntBits(vw) != Float.floatToIntBits(a_x)) {
            v_x = in.x(vw);
            a_x = vw;
            done |= 1L << 6;
        }
        return v_x;
    }

    private float v_y;
    private float a_y;
    @Override
    public float y(float vh) {
        if ((done & (1L << 7)) == 0 || Float.floatToIntBits(vh) != Float.floatToIntBits(a_y)) {
            v_y = in.y(vh);
            a_y = vh;
            done |= 1L << 7;
        }
        return v_y;
    }

    private float v_cx;
    private float a_cx;
    @Override
    public float cx(float vw) {
        if ((done & (1L << 8)) == 0 || Float.floatToIntBits(vw) != Float.floatToIntBits(a_cx)) {
            v_cx = in.cx(vw);
            a_cx = vw;
            done |= 1L << 8;
        }
        return v_cx;
    }

    private float v_cy;
    private float a_cy;
    @Override
    public float cy(float vh) {
        if ((done & (1L << 9)) == 0 || Float.floatToIntBits(vh) != Float.floatToIntBits(a_cy)) {
            v_cy = in.cy(vh);
            a_cy = vh;
            done |= 1L << 9;
        }
        return v_cy;
    }

    private float v_r;
    private float a_r;
    @Override
    public float r(float diagonal) {
        if ((done & (1L << 10)) == 0 || Float.floatToIntBits(diagonal) != Float.floatToIntBits(a_r)) {
            v_r = in.r(diagonal);
            a_r = diagonal;
            done |= 1L << 10;
        }
        return v_r;
    }

    private float v_rx;
    private float a_rx;
    @Override
    public float rx(float vw) {
        if ((done & (1L << 11)) == 0 || Float.floatToIntBits(vw) != Float.floatToIntBits(a_rx)) {
            v_rx = in.rx(vw);
            a_rx = vw;
            done |= 1L << 11;
        }
        return v_rx;
    }

    private float v_ry;
    private float a_ry;
    @Override
    public float ry(float vh) {
        if ((done & (1L << 12)) == 0 || Float.floatToIntBits(vh) != Float.floatToIntBits(a_ry)) {
            v_ry = in.ry(vh);
            a_ry = vh;
            done |= 1L << 12;
        }
        return v_ry;
    }

    private Size v_width;
    @Override
    public Size width() {
        if ((done & (1L << 13)) == 0) {
            v_width = in.width();
            done |= 1L << 13;
        }
        return v_width;
    }

    private Size v_height;
    @Override
    public Size height() {
        if ((done & (1L << 14)) == 0) {
            v_height = in.height();
            done |= 1L << 14;
        }
        return v_height;
    }

    private CgVectorPath v_path;
    @Override
    public CgVectorPath path() {
        if ((done & (1L << 15)) == 0) {
            v_path = in.path();
            done |= 1L << 15;
        }
        return v_path;
    }

    private float v_pathLength;
    @Override
    public float pathLength() {
        if ((done & (1L << 16)) == 0) {
            v_pathLength = in.pathLength();
            done |= 1L << 16;
        }
        return v_pathLength;
    }

    private Paint v_fill;
    @Override
    public Paint fill() {
        if ((done & (1L << 17)) == 0) {
            v_fill = in.fill();
            done |= 1L << 17;
        }
        return v_fill;
    }

    private Paint v_stroke;
    @Override
    public Paint stroke() {
        if ((done & (1L << 18)) == 0) {
            v_stroke = in.stroke();
            done |= 1L << 18;
        }
        return v_stroke;
    }

    private float v_fillOpacity;
    @Override
    public float fillOpacity() {
        if ((done & (1L << 19)) == 0) {
            v_fillOpacity = in.fillOpacity();
            done |= 1L << 19;
        }
        return v_fillOpacity;
    }

    private float v_strokeOpacity;
    @Override
    public float strokeOpacity() {
        if ((done & (1L << 20)) == 0) {
            v_strokeOpacity = in.strokeOpacity();
            done |= 1L << 20;
        }
        return v_strokeOpacity;
    }

    private boolean v_evenOdd;
    @Override
    public boolean evenOdd() {
        if ((done & (1L << 21)) == 0) {
            v_evenOdd = in.evenOdd();
            done |= 1L << 21;
        }
        return v_evenOdd;
    }

    private float v_strokeWidth;
    private float a_strokeWidth;
    @Override
    public float strokeWidth(float diagonal) {
        if ((done & (1L << 22)) == 0 || Float.floatToIntBits(diagonal) != Float.floatToIntBits(a_strokeWidth)) {
            v_strokeWidth = in.strokeWidth(diagonal);
            a_strokeWidth = diagonal;
            done |= 1L << 22;
        }
        return v_strokeWidth;
    }

    private CgStrokeCap v_lineCap;
    @Override
    public CgStrokeCap lineCap() {
        if ((done & (1L << 23)) == 0) {
            v_lineCap = in.lineCap();
            done |= 1L << 23;
        }
        return v_lineCap;
    }

    private CgStrokeJoin v_lineJoin;
    @Override
    public CgStrokeJoin lineJoin() {
        if ((done & (1L << 24)) == 0) {
            v_lineJoin = in.lineJoin();
            done |= 1L << 24;
        }
        return v_lineJoin;
    }

    private float v_miterLimit;
    @Override
    public float miterLimit() {
        if ((done & (1L << 25)) == 0) {
            v_miterLimit = in.miterLimit();
            done |= 1L << 25;
        }
        return v_miterLimit;
    }

    private float[] v_dashes;
    private float a_dashes;
    @Override
    public float[] dashes(float diagonal) {
        if ((done & (1L << 26)) == 0 || Float.floatToIntBits(diagonal) != Float.floatToIntBits(a_dashes)) {
            v_dashes = in.dashes(diagonal);
            a_dashes = diagonal;
            done |= 1L << 26;
        }
        return v_dashes;
    }

    private float v_dashOffset;
    private float a_dashOffset;
    @Override
    public float dashOffset(float diagonal) {
        if ((done & (1L << 27)) == 0 || Float.floatToIntBits(diagonal) != Float.floatToIntBits(a_dashOffset)) {
            v_dashOffset = in.dashOffset(diagonal);
            a_dashOffset = diagonal;
            done |= 1L << 27;
        }
        return v_dashOffset;
    }

    private boolean v_strokeFirst;
    @Override
    public boolean strokeFirst() {
        if ((done & (1L << 28)) == 0) {
            v_strokeFirst = in.strokeFirst();
            done |= 1L << 28;
        }
        return v_strokeFirst;
    }

    private boolean v_nonScalingStroke;
    @Override
    public boolean nonScalingStroke() {
        if ((done & (1L << 29)) == 0) {
            v_nonScalingStroke = in.nonScalingStroke();
            done |= 1L << 29;
        }
        return v_nonScalingStroke;
    }

    private String v_clipPathId;
    @Override
    public String clipPathId() {
        if ((done & (1L << 30)) == 0) {
            v_clipPathId = in.clipPathId();
            done |= 1L << 30;
        }
        return v_clipPathId;
    }

    private String v_maskId;
    @Override
    public String maskId() {
        if ((done & (1L << 31)) == 0) {
            v_maskId = in.maskId();
            done |= 1L << 31;
        }
        return v_maskId;
    }

    private String v_markerStart;
    @Override
    public String markerStart() {
        if ((done & (1L << 32)) == 0) {
            v_markerStart = in.markerStart();
            done |= 1L << 32;
        }
        return v_markerStart;
    }

    private String v_markerMid;
    @Override
    public String markerMid() {
        if ((done & (1L << 33)) == 0) {
            v_markerMid = in.markerMid();
            done |= 1L << 33;
        }
        return v_markerMid;
    }

    private String v_markerEnd;
    @Override
    public String markerEnd() {
        if ((done & (1L << 34)) == 0) {
            v_markerEnd = in.markerEnd();
            done |= 1L << 34;
        }
        return v_markerEnd;
    }

    private Filters v_filter;
    @Override
    public Filters filter() {
        if ((done & (1L << 35)) == 0) {
            v_filter = in.filter();
            done |= 1L << 35;
        }
        return v_filter;
    }

    private TextAnchor v_textAnchor;
    @Override
    public TextAnchor textAnchor() {
        if ((done & (1L << 36)) == 0) {
            v_textAnchor = in.textAnchor();
            done |= 1L << 36;
        }
        return v_textAnchor;
    }

    private float v_letterSpacing;
    @Override
    public float letterSpacing() {
        if ((done & (1L << 51)) == 0) {
            v_letterSpacing = in.letterSpacing();
            done |= 1L << 51;
        }
        return v_letterSpacing;
    }

    private float v_wordSpacing;
    @Override
    public float wordSpacing() {
        if ((done & (1L << 52)) == 0) {
            v_wordSpacing = in.wordSpacing();
            done |= 1L << 52;
        }
        return v_wordSpacing;
    }

    private int v_decorations;
    @Override
    public int decorations() {
        if ((done & (1L << 53)) == 0) {
            v_decorations = in.decorations();
            done |= 1L << 53;
        }
        return v_decorations;
    }

    @Override
    public int ownDecorations() {
        return in.ownDecorations();
    }

    @Override
    @Nullable
    public String alignmentBaseline() {
        return in.alignmentBaseline();
    }

    @Override
    @Nullable
    public String baselineShift() {
        return in.baselineShift();
    }

    private Baseline v_dominantBaseline;
    @Override
    public Baseline dominantBaseline() {
        if ((done & (1L << 37)) == 0) {
            v_dominantBaseline = in.dominantBaseline();
            done |= 1L << 37;
        }
        return v_dominantBaseline;
    }

    private CgFontFamily v_font;
    @Override
    public CgFontFamily font() {
        if ((done & (1L << 38)) == 0) {
            v_font = in.font();
            done |= 1L << 38;
        }
        return v_font;
    }

    private boolean v_textHidden;
    @Override
    public boolean textHidden() {
        if ((done & (1L << 39)) == 0) {
            v_textHidden = in.textHidden();
            done |= 1L << 39;
        }
        return v_textHidden;
    }

    private int v_stopColor;
    @Override
    public int stopColor() {
        if ((done & (1L << 40)) == 0) {
            v_stopColor = in.stopColor();
            done |= 1L << 40;
        }
        return v_stopColor;
    }

    private float v_stopOpacity;
    @Override
    public float stopOpacity() {
        if ((done & (1L << 41)) == 0) {
            v_stopOpacity = in.stopOpacity();
            done |= 1L << 41;
        }
        return v_stopOpacity;
    }

    private int v_floodColor;
    @Override
    public int floodColor() {
        if ((done & (1L << 42)) == 0) {
            v_floodColor = in.floodColor();
            done |= 1L << 42;
        }
        return v_floodColor;
    }

    private float v_floodOpacity;
    @Override
    public float floodOpacity() {
        if ((done & (1L << 43)) == 0) {
            v_floodOpacity = in.floodOpacity();
            done |= 1L << 43;
        }
        return v_floodOpacity;
    }

    private int v_lightingColor;
    @Override
    public int lightingColor() {
        if ((done & (1L << 44)) == 0) {
            v_lightingColor = in.lightingColor();
            done |= 1L << 44;
        }
        return v_lightingColor;
    }

    private boolean v_linearRgb;
    @Override
    public boolean linearRgb() {
        if ((done & (1L << 45)) == 0) {
            v_linearRgb = in.linearRgb();
            done |= 1L << 45;
        }
        return v_linearRgb;
    }

    private CgBlendMode v_blendMode;
    @Override
    public CgBlendMode blendMode() {
        if ((done & (1L << 48)) == 0) {
            v_blendMode = in.blendMode();
            done |= 1L << 48;
        }
        return v_blendMode;
    }

    private boolean v_clipEvenOdd;
    @Override
    public boolean clipEvenOdd() {
        if ((done & (1L << 50)) == 0) {
            v_clipEvenOdd = in.clipEvenOdd();
            done |= 1L << 50;
        }
        return v_clipEvenOdd;
    }

    private boolean v_isolated;
    @Override
    public boolean isolated() {
        if ((done & (1L << 49)) == 0) {
            v_isolated = in.isolated();
            done |= 1L << 49;
        }
        return v_isolated;
    }

    private boolean v_overflowVisible;
    @Override
    public boolean overflowVisible() {
        if ((done & (1L << 47)) == 0) {
            v_overflowVisible = in.overflowVisible();
            done |= 1L << 47;
        }
        return v_overflowVisible;
    }

    private boolean v_alphaMask;
    @Override
    public boolean alphaMask() {
        if ((done & (1L << 46)) == 0) {
            v_alphaMask = in.alphaMask();
            done |= 1L << 46;
        }
        return v_alphaMask;
    }

    @Override
    public void applyText(CgTextDraw draw, CgFontFamily face) {
        in.applyText(draw, face);
    }

    @Override
    public boolean crispEdges() {
        return in.crispEdges();
    }

    @Override
    public boolean pixelated() {
        return in.pixelated();
    }

    @Override
    public boolean linearColor() {
        return in.linearColor();
    }

    @Override
    @Nullable
    public Boolean maskAlpha() {
        return in.maskAlpha();
    }

    @Override
    @Nullable
    public List<SvgMaskLayer> maskLayers(float[] fill, float[] stroke) {
        return in.maskLayers(fill, stroke);
    }

    @Override
    public boolean rtl() {
        return in.rtl();
    }

    @Override
    public boolean bidiOverride() {
        return in.bidiOverride();
    }

    @Override
    public boolean preservesSpace() {
        return in.preservesSpace();
    }

    @Override
    @Nullable
    public SvgStyle instance(SvgNode node) {
        return in.instance(node);
    }
}
