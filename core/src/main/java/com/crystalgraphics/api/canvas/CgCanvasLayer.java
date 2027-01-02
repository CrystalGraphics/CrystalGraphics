package com.crystalgraphics.api.canvas;

import org.joml.Matrix3f;
import java.util.Arrays;
import java.util.Objects;

import javax.annotation.Nullable;

import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.material.CgMaterialInterface;
import com.crystalgraphics.api.paint.CgPaint;
import com.crystalgraphics.api.paint.effect.CgFilter;
import com.crystalgraphics.api.vector.CgStroke;
import com.crystalgraphics.api.vector.CgVectorPath;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.ui.path.CgPathCache;

/**
 * A group drawn into a picture of its own, then composited as one: faded as a whole, filtered, masked. CSS's
 * isolation ({@code opacity} below 1, {@code filter}, {@code mask}); Slate's retainer without the keeping. A scope:
 * set it up, draw, close it.
 *
 * <pre>{@code
 * try (CgCanvasLayer layer = canvas.layer().opacity(0.5f)) {          // a card fading as one picture
 *     drawCard(canvas);                                                // overlaps inside do not show through
 * }
 * try (CgCanvasLayer layer = canvas.layer(0, 0, 200, 120).filter(CgFilter.blur(6f))) {
 *     drawPanel(canvas);                                               // blurred as one, its reach included
 * }
 * try (CgCanvasLayer layer = canvas.layer().mask(CgVectorPath.circle(32, 32, 32))) {
 *     canvas.image(avatar, 0, 0, 64, 64);                              // cut to the circle, antialiased
 * }
 * try (CgCanvasLayer card = canvas.layer(0, 0, 200, 120)) {            // masked by anything drawn: text, an SVG
 *     drawCard(canvas);
 *     try (CgCanvasLayer alpha = canvas.layer(0, 0, 200, 120).blend(CgBlendMode.MASK)) {
 *         canvas.image(stencil, 0, 0, 200, 120);                       // the card is kept where this is opaque
 *     }
 * }
 * try (CgCanvasLayer change = canvas.layer(0, 0, 200, 120).transition(burn, progress)) {
 *     drawFront(canvas);                                             // a material mixes two pictures
 *     change.next();
 *     drawBack(canvas);
 * }
 * }</pre>
 *
 * <ul>
 *   <li>Set it up before drawing in it: its picture is placed at the first draw, sized by its bounds (or the clip) and
 *       its filter's reach. A setting after that throws.</li>
 *   <li>Close layers in the reverse of their opening; a {@code try} does. What the layer saved and transformed inside
 *       is restored at its close.</li>
 *   <li>Its picture is premultiplied RGBA16F and lives for the frame: nothing is kept (kept layers are another thing).</li>
 *   <li>Drawn nothing, it composites nothing; a {@code MASK}, {@code SOURCE_IN} or {@code SOURCE_OUT} one then
 *       clears all it covers.</li>
 * </ul>
 */
public final class CgCanvasLayer implements AutoCloseable {

    final CgCanvas canvas;

    float opacity;
    CgFilter filter;
    CgBlendMode blend;
    @Nullable CgVectorPath maskPath;
    /** The transform {@link #maskPath} was given under: it is drawn as the layer closes, whatever was set since. */
    float ma, mb, mc, md, mtx, mty;
    @Nullable CgPaint maskPaint;
    /** A stroked path's mask: the outline, not the fill. */
    @Nullable CgStroke maskStroke;
    /** Opened by {@code clip(path)}: the {@code restore()} of the level it was made at closes it. */
    boolean clips;

    /** The rect it was opened with, in the units and under the transform then: where a mask paint lies. NaN with none. */
    float rectX, rectY, rectW, rectH;
    float ta, tb, tc, td, tx, ty;
    /** The bounds asked for, device pixels in the outer base's space; NaN when none: the clip's. */
    float boundX0, boundY0, boundX1, boundY1;
    /** The clip outside it, device pixels in the same space: what bounds a layer with none, and culls. */
    float clipX0, clipY0, clipX1, clipY1;
    /** What its opening found of the cull rect: what can show of it. */
    float cullX0, cullY0, cullX1, cullY1;
    /** The transform its filter was given under: {@code x' = fa x + fc y + fx}, {@code y' = fb x + fd y + fy}. */
    float fa, fb, fc, fd, fx, fy;
    /** How far its filter draws past its picture, device pixels: left, top, right, bottom. */
    final float[] reach = new float[4];
    /** The canvas's save depth after its opening. */
    int saveDepth;
    /** The node its items draw under, and the outer base its picture composites at. */
    int node, outerBase;
    /** The outer base's recorded translation in the root: where the region sits there. */
    float ownerX, ownerY;

    boolean opened, live, evenIfEmpty;
    /* Its entry in the portable chunk that keeps it, or null */
    @Nullable CgChunkParts.Open listed;
    /** Opened under {@link CgCanvas#uncull}: its picture is not cut to what shows. */
    boolean whole;
    /** Its picture's region in the outer base's space, whole pixels. */
    int x0, y0, w, h;
    @Nullable CgGraphTexture texture;
    CgLoad load = CgLoad.CLEAR;
    final CgCamera lens = new CgCamera();
    /** The kept layer's walk it draws, or null for a layer of the frame. */
    @Nullable CgKeptLayer.Walk kept;
    /** The path-cache cell its filtered picture is copied into, or null for a layer composited where it is. */
    @Nullable CgPathCache.Entry cell;
    /** The recording's pass count at its opening: its passes are those after. */
    int passMark;

    /** The material of its {@link #transition}, null for none; how far it is; and the first picture, once switched. */
    @Nullable CgMaterialInterface change;
    float progress;
    @Nullable CgGraphTexture from;
    boolean switched;

    CgCanvasLayer(CgCanvas canvas) {
        this.canvas = canvas;
    }

    /** A {@link CgCanvas#flatLayer} under a turn: the affine its flat picture composites by. */
    boolean flat;
    float placeA, placeB, placeC, placeD, placeX, placeY;
    /** A {@link CgCanvas#projectedLayer}: its flat picture, {@code density} texels a unit, shown on the device by {@code placement}. */
    boolean projected;
    /** Opened on a plane: its picture is flat, in the plane's units, and its composite lands on the plane. */
    boolean planar;
    float density;
    final Matrix3f placement = new Matrix3f();

    void reset() {
        flat = false;
        projected = false;
        planar = false;
        opacity = 1f;
        filter = CgFilter.NONE;
        Arrays.fill(reach, 0f);
        blend = CgBlendMode.PREMULTIPLIED;
        maskPath = null;
        maskPaint = null;
        maskStroke = null;
        clips = false;
        boundX0 = boundY0 = boundX1 = boundY1 = Float.NaN;
        opened = false;
        evenIfEmpty = false;
        live = true;
        texture = null;
        load = CgLoad.CLEAR;
        kept = null;
        cell = null;
        change = null;
        from = null;
        switched = false;
        listed = null;
    }

    /* The settings of {@code s}, a layer a portable chunk kept */
    void take(CgCanvasLayer s) {
        if (!s.filter.isNone()) filter(s.filter);
        opacity = s.opacity;
        blend = s.blend;
        maskPath = s.maskPath;
        maskPaint = s.maskPaint;
        maskStroke = s.maskStroke;
        ma = s.ma;
        mb = s.mb;
        mc = s.mc;
        md = s.md;
        mtx = s.mtx;
        mty = s.mty;
        clips = s.clips;
        change = s.change;
        progress = s.progress;
        evenIfEmpty = s.evenIfEmpty;
        if (change != null) canvas.layers.changing(this);
    }

    /* This layer's settings, kept apart from it: its slot is used again */
    CgCanvasLayer settings() {
        CgCanvasLayer s = new CgCanvasLayer(canvas);
        s.reset();
        s.rectX = rectX;
        s.rectY = rectY;
        s.rectW = rectW;
        s.rectH = rectH;
        s.opacity = opacity;
        s.filter = filter;
        s.blend = blend;
        s.maskPath = maskPath;
        s.maskPaint = maskPaint;
        s.maskStroke = maskStroke;
        s.ma = ma;
        s.mb = mb;
        s.mc = mc;
        s.md = md;
        s.mtx = mtx;
        s.mty = mty;
        s.clips = clips;
        s.change = change;
        s.progress = progress;
        s.evenIfEmpty = evenIfEmpty;
        return s;
    }

    /** Fades the picture as a whole by {@code f}, 0..1: what CSS's {@code opacity} on a group is. */
    public CgCanvasLayer opacity(float f) {
        settable();
        opacity = Math.max(0f, Math.min(1f, f));
        return this;
    }

    /**
     * Runs the picture through {@code filter} before it is composited, its lengths in the canvas's units as they are
     * now: a shadow turns with the transform, a blur scales and skews with it. The region grows by its reach, and what
     * lies just out of sight is drawn, since a filter may bring it in.
     *
     * <pre>{@code
     * canvas.save().rotate(90f);
     * try (CgCanvasLayer layer = canvas.layer().filter(CgFilter.dropShadow(10, 0, 4, 0xFF000000))) {
     *     drawCard(canvas);                                             // its shadow falls below it
     * }
     * canvas.restore();
     * }</pre>
     *
     * <p>A glass pane inside sees what this layer holds and nothing behind it: CSS's backdrop root.</p>
     */
    public CgCanvasLayer filter(CgFilter filter) {
        settable();
        alone(change == null);
        this.filter = Objects.requireNonNull(filter, "filter");
        canvas.layers.filtered(this, filter);
        return this;
    }

    /**
     * Composites even with nothing drawn in it, for a filter that makes its own picture, as a flood does. Give the
     * layer {@linkplain CgCanvas#layer(float, float, float, float) bounds}, which is then all it covers.
     *
     * <pre>{@code
     * canvas.layer(0, 0, 64, 64).filter(flood).evenIfEmpty().close();   // the flood alone, 64 square
     * }</pre>
     */
    public CgCanvasLayer evenIfEmpty() {
        settable();
        evenIfEmpty = true;
        return this;
    }

    /**
     * Keeps the picture only inside {@code path} (in the canvas's units as they are now), antialiased: an avatar's
     * circle, a clip by any shape.
     */
    public CgCanvasLayer mask(CgVectorPath path) {
        settable();
        alone(change == null);
        maskPath = Objects.requireNonNull(path, "path");
        ma = canvas.a;
        mb = canvas.b;
        mc = canvas.c;
        md = canvas.d;
        mtx = canvas.tx;
        mty = canvas.ty;
        maskPaint = null;
        return this;
    }

    /**
     * Keeps the picture by {@code paint}'s alpha over the rect the layer was opened with (all of the picture for one
     * opened with none): a gradient fading it out, an image's silhouette. CSS's {@code mask-image}. The paint stays on
     * its rect where only part of that shows.
     */
    public CgCanvasLayer mask(CgPaint paint) {
        settable();
        alone(change == null);
        maskPaint = Objects.requireNonNull(paint, "paint");
        maskPath = null;
        return this;
    }

    /**
     * How the picture lands on what is under it: {@link CgBlendMode#PREMULTIPLIED} (over) by default, {@code ADDITIVE}
     * for a glow, its light added and nothing covered, {@code PLUS} for its colour and coverage both added, as two
     * pictures cross-fading are, {@code MASK} to keep what is under only by this picture's alpha. {@code SOURCE_IN},
     * {@code SOURCE_OUT} and {@code XOR} are Porter-Duff's, over what is under it within the layer's bounds.
     * {@code SCREEN} and every mode that reads what is behind blend the picture, as one, with what the target holds
     * under it: CSS's {@code mix-blend-mode}.
     *
     * <pre>{@code
     * try (CgCanvasLayer hole = canvas.layer(0, 0, 64, 64)) {
     *     canvas.fill(0, 0, 64, 64, 0xFFFFFFFF);
     *     try (CgCanvasLayer cut = canvas.layer(0, 0, 64, 64).blend(CgBlendMode.XOR)) {
     *         canvas.image(stencil, 0, 0, 64, 64);                  // the square with the stencil cut out of it
     *     }
     * }
     * }</pre>
     */
    public CgCanvasLayer blend(CgBlendMode blend) {
        settable();
        if (blend != CgBlendMode.PREMULTIPLIED && blend != CgBlendMode.ADDITIVE && blend != CgBlendMode.PLUS
                && blend != CgBlendMode.MASK && blend != CgBlendMode.SOURCE_IN && blend != CgBlendMode.SOURCE_OUT
                && blend != CgBlendMode.XOR && blend != CgBlendMode.SCREEN && !blend.readsBehind()) {
            throw new IllegalArgumentException(
                    "a layer composites PREMULTIPLIED, ADDITIVE, PLUS, MASK, SOURCE_IN, SOURCE_OUT, XOR, SCREEN or a mode reading"
                            + " what is behind, not " + blend);
        }
        this.blend = blend;
        return this;
    }

    /**
     * Makes the layer two pictures that {@code material} mixes: draw the first, call {@link #next}, draw the second.
     * The material is a {@code #domain ui} one of {@code Primitive Element}, run once over the layer's rect:
     *
     * <pre>{@code
     * #domain ui
     * Properties { _To ("To", sampler2D) = "black"  _Progress ("Progress", float) = 0 }
     *
     * void surface(in CgUiInput i, inout CgUiSurface s) {
     *     // s.color is the first picture here, premultiplied like the second
     *     s.color = mix(s.color, texture(_To, i.uv), _Progress);
     * }
     * }</pre>
     *
     * <ul>
     *   <li>{@code _MainTex} is the first picture, {@code _To} the second, {@code _Progress} {@code progress} as given;
     *       {@code i.uv} runs 0 to 1 over the rect, {@code i.size} and {@code i.local} are in the canvas's units.</li>
     *   <li>It needs the rect {@code canvas.layer(x, y, w, h)} was opened with, and takes no filter or mask of its
     *       own: put those on a layer around it. Under a rotation the rect is the upright one around it.</li>
     *   <li>While the material compiles, or where it cannot draw, the two cross-fade instead.</li>
     *   <li>Give a {@code CgMaterial}: an instance is written to, so it can serve only one layer a frame.</li>
     * </ul>
     */
    public CgCanvasLayer transition(CgMaterialInterface material, float progress) {
        settable();
        if (Float.isNaN(rectX)) throw new IllegalStateException("a transition needs the layer's rect");
        alone(filter.isNone() && maskPath == null && maskPaint == null);
        change = Objects.requireNonNull(material, "material");
        this.progress = progress;
        canvas.layers.changing(this);
        return this;
    }

    /** Ends the first picture of a {@link #transition}: what is drawn from here on is the second. */
    public void next() {
        canvas.layers.next(this);
    }

    private static void alone(boolean alone) {
        if (!alone) throw new IllegalStateException("a layer with a transition takes no filter or mask");
    }

    /** Filters, masks and composites what was drawn in it, and restores the state its opening saved. */
    @Override
    public void close() {
        canvas.layers.close(this);
    }

    private void settable() {
        if (!live) throw new IllegalStateException("a closed layer");
        if (opened) throw new IllegalStateException("a layer is set up before anything is drawn in it");
    }
}
