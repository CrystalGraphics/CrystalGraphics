package com.crystalgraphics.api.canvas;

import org.joml.Matrix3f;
import org.joml.Matrix3fc;
import com.crystalgraphics.api.vector.CgCornerRadii;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import javax.annotation.Nullable;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.api.material.CgMaterialInterface;
import com.crystalgraphics.api.paint.CgPaint;
import com.crystalgraphics.api.paint.effect.CgFilter;
import com.crystalgraphics.api.paint.effect.CgFilterGraph;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.compute.ops.CgGpuOps;
import com.crystalgraphics.material.CgMaterialProxy;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.render.draw.CgInstanceKind;
import com.crystalgraphics.render.graph.CgComputePass;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.render.ui.CgCanvasTables;
import com.crystalgraphics.render.ui.CgUiRecorder;
import com.crystalgraphics.render.ui.element.CgUiElements;
import com.crystalgraphics.render.ui.path.CgPathCache;
import com.crystalgraphics.render.ui.property.CgPalette;
import com.crystalgraphics.render.ui.property.CgSpatialTree;

/**
 * A canvas's layers, Skia's {@code saveLayer}: the open ones innermost last, each a picture placed at its first draw,
 * then masked, filtered and composited as one element when it closes. It also draws the open layers over a backdrop's
 * capture: what a pane inside them sees.
 */
final class CgCanvasLayers {

    private static final Logger LOG = LogManager.getLogger(CgCanvasLayers.class);

    /** The most device pixels a side a filter's reach makes a picture: past it, what is furthest from showing is left out. */
    private static final int MAX_SIDE = 8192;
    /** A cropped plane's most texels for each pixel that can show, and what its rect is rounded out to, in texels. */
    private static final float PLANE_TEXELS = 2f, PLANE_STEP = 64f;
    /** The largest sigma a blur runs at, in texels: past it the picture is reduced first. Skia's is 4. */
    private static final float WORKING_SIGMA = 4f;
    /** The most a blur's own scale-then-blur reduces by ({@link CgGpuOps#blurScaled}); a wider one is shrunk first. */
    private static final int SCALED = 4;

    private final CgCanvas canvas;
    /** The open layers, innermost last, kept for reuse. */
    private CgCanvasLayer[] stack = new CgCanvasLayer[4];
    int count;
    /** Layers opened this turn: a capture taken before one opened no longer serves. */
    int opens;
    /** A layer's own restore is running: it must not close the layer again. */
    boolean closing;
    // The filter passes' recorder, lens and record
    private final CgUiRecorder filters = new CgUiRecorder();
    private final CgCamera filterLens = new CgCamera();
    private final float[] filterRecord = new float[CgUiElements.FLOATS];
    /** What can show of a layer, in the root's device pixels: x0, y0, x1, y1. */
    private final float[] shown = new float[4];
    /** Where a mask path's composite stops, in the outer base's units. */
    float maskX0, maskY0, maskX1, maskY1;
    /** Material filters' instances this turn, reused turn to turn: one a layer, since each holds its picture. */
    private final List<CgMaterialInstance> filterInstances = new ArrayList<>();
    private int filterInstancesUsed;
    /** Material filters left out, warned of once each. */
    private final Map<CgMaterial, Boolean> leftOut = new WeakHashMap<>();

    CgCanvasLayers(CgCanvas canvas) {
        this.canvas = canvas;
    }

    /** The innermost open layer. */
    CgCanvasLayer top() {
        return stack[count - 1];
    }

    /** Open layer {@code i}, outermost first. */
    CgCanvasLayer at(int i) {
        return stack[i];
    }

    /** A new turn: none open, material filters' instances free again. */
    void beginTurn() {
        drop();
        filterInstancesUsed = 0;
    }

    /** Drops what is drawn and not landed: its recording is being discarded. */
    void abandon() {
        drop();
        filters.abandon();
    }

    /** {@link CgCanvas#flatLayer}: the picture under the transform's scale alone, the turn left for the composite. */
    CgCanvasLayer openFlat(float x, float y, float w, float h) {
        CgCanvas cv = canvas;
        float sx = (float) Math.hypot(cv.a, cv.b), sy = (float) Math.hypot(cv.c, cv.d);
        if (cv.axisAligned() || !(sx > 1e-6f && sy > 1e-6f)) return open(x, y, w, h);
        cv.listRefuse();
        float a = cv.a, b = cv.b, c = cv.c, d = cv.d, tx = cv.tx, ty = cv.ty;
        cv.save();
        cv.setTransform(sx, 0f, 0f, sy, 0f, 0f);
        // The clip and cull outside are in the turned space: none of it holds in the picture's
        cv.clipX0 = cv.clipY0 = cv.cullX0 = cv.cullY0 = -Float.MAX_VALUE;
        cv.clipX1 = cv.clipY1 = cv.cullX1 = cv.cullY1 = Float.MAX_VALUE;
        CgCanvasLayer l = open(x, y, w, h);
        l.flat = true;
        l.placeA = a / sx;
        l.placeB = b / sx;
        l.placeC = c / sy;
        l.placeD = d / sy;
        l.placeX = tx;
        l.placeY = ty;
        return l;
    }

    private final CgPlaneClip planeClip = new CgPlaneClip();
    /** The plane last entered to the device: (X, Y, W) of a point of it. */
    final Matrix3f toDevice = new Matrix3f();

    /** {@link CgCanvas#projectedLayer}: the picture flat at one density, the transform and placement left for later. */
    CgCanvasLayer openProjected(float x, float y, float w, float h, Matrix3fc placement) {
        enterPlane(x, y, w, h, placement, MAX_SIDE);
        canvas.listRefuse();
        CgCanvasLayer l = open(planeX, planeY, planeW, planeH);
        l.flat = true;
        l.projected = true;
        l.density = planeDensity;
        l.placement.set(toDevice);
        return l;
    }

    /** What {@link #enterPlane} last entered: the part of a plane that can show, and its texels a unit. */
    float planeX, planeY, planeW, planeH, planeDensity;

    /**
     * Saves the state and enters the flat space of a plane {@code placement} shows, at the density its picture needs:
     * {@link #planeX} and the rest say what of it to draw, {@link #toDevice} where that shows. Nothing where the width
     * is 0. No side is past {@code maxSide} texels.
     */
    void enterPlane(float x, float y, float w, float h, Matrix3fc placement, int maxSide) {
        CgCanvas cv = canvas;
        float a = cv.a, b = cv.b, c = cv.c, d = cv.d, tx = cv.tx, ty = cv.ty;
        float scale = Math.max((float) Math.hypot(a, b), (float) Math.hypot(c, d));
        toDevice.set(a, b, 0f, c, d, 0f, tx, ty, 1f).mul(placement);
        float density = scale;
        if (!planeClip.cut(toDevice, x, y, w, h, cv.cullX0, cv.cullY0, cv.cullX1, cv.cullY1)) {
            w = h = 0f;
        } else {
            // In steps, so a turning plane keeps its picture and its texels where they were
            density = stepped(Math.max(scale, Math.min(4f * scale, planeClip.magnification())));
            if (planeClip.cropped) {
                float cw = planeClip.x1 - planeClip.x0, ch = planeClip.y1 - planeClip.y0;
                float shown = (cv.cullX1 - cv.cullX0) * (cv.cullY1 - cv.cullY0);
                density = Math.min(density, stepped((float) Math.sqrt(PLANE_TEXELS * shown / Math.max(1f, cw * ch))));
                float step = PLANE_STEP / density;
                float x1 = Math.min(x + w, (float) Math.ceil(planeClip.x1 / step) * step);
                float y1 = Math.min(y + h, (float) Math.ceil(planeClip.y1 / step) * step);
                x = Math.max(x, (float) Math.floor(planeClip.x0 / step) * step);
                y = Math.max(y, (float) Math.floor(planeClip.y0 / step) * step);
                w = x1 - x;
                h = y1 - y;
            }
        }
        // A picture past the largest side is drawn smaller
        density = Math.max(1e-3f, Math.min(density, maxSide / Math.max(1f, Math.max(w, h))));
        cv.save();
        cv.setTransform(density, 0f, 0f, density, 0f, 0f);
        cv.clipX0 = cv.clipY0 = cv.cullX0 = cv.cullY0 = -Float.MAX_VALUE;
        cv.clipX1 = cv.clipY1 = cv.cullX1 = cv.cullY1 = Float.MAX_VALUE;
        planeX = x;
        planeY = y;
        planeW = w;
        planeH = h;
        planeDensity = density;
    }

    private static float stepped(float density) {
        return (float) Math.ceil(density * 8f) / 8f;
    }

    CgCanvasLayer open(float x, float y, float w, float h) {
        CgCanvas cv = canvas;
        if (cv.recording == null) throw new IllegalStateException("a layer on a canvas that records nowhere: begin() first");
        CgChunkParts.Open listed = cv.listOpening();
        cv.recorder.end();
        opens++;
        if (count == stack.length) stack = Arrays.copyOf(stack, count * 2);
        CgCanvasLayer l = stack[count];
        if (l == null) stack[count] = l = new CgCanvasLayer(cv);
        l.reset();
        l.rectX = x;
        l.rectY = y;
        l.rectW = w;
        l.rectH = h;
        l.ta = cv.a;
        l.tb = cv.b;
        l.tc = cv.c;
        l.td = cv.d;
        l.tx = cv.tx;
        l.ty = cv.ty;
        l.planar = cv.onPlane();
        if (!Float.isNaN(x)) {
            float[] bounds = cv.affineBounds(x, y, x + w, y + h, cv.a, cv.b, cv.c, cv.d, cv.tx, cv.ty);
            l.boundX0 = bounds[0];
            l.boundY0 = bounds[1];
            l.boundX1 = bounds[2];
            l.boundY1 = bounds[3];
        } else if (l.planar) {
            // A plane has no target to bound a picture by
            if (cv.clipX0 == -Float.MAX_VALUE) throw new CgNotOnPlane("a layer with no bounds");
            l.boundX0 = cv.clipX0;
            l.boundY0 = cv.clipY0;
            l.boundX1 = cv.clipX1;
            l.boundY1 = cv.clipY1;
        }
        l.clipX0 = cv.clipX0;
        l.clipY0 = cv.clipY0;
        l.clipX1 = cv.clipX1;
        l.clipY1 = cv.clipY1;
        l.cullX0 = cv.cullX0;
        l.cullY0 = cv.cullY0;
        l.cullX1 = cv.cullX1;
        l.cullY1 = cv.cullY1;
        // Flat under the root on a plane: its contents are not tilted, only its composite
        l.outerBase = l.planar ? 0 : cv.base;
        l.whole = cv.unculled >= 0;
        owner(l);
        cv.save();
        l.saveDepth = cv.depth;
        if (!Float.isNaN(x)) cv.cull(l.boundX0, l.boundY0, l.boundX1, l.boundY1);
        // Its items under a node of their own: clips made inside evaluate through the palette, which the pass's view
        // origin moves to the picture's corner. The clip outside applies when it composites.
        l.node = CgCanvasTables.of(cv.recording).spatial().add(l.outerBase, 1f, 0f, 0f, 1f, 0f, 0f, false);
        cv.enterLayer(l.node);
        count++;
        if (listed != null) {
            l.listed = listed;
            cv.listOpened();
        }
        return l;
    }

    /**
     * {@code l}'s filter given: the transform it is under, its reach there, and the cull and the clip's rect opened by
     * that reach, as Chromium's pixel-moving filter clips expand. What shows at a point may come from as far as the
     * reach the other way. The clip itself applies when the layer composites.
     */
    void filtered(CgCanvasLayer l, CgFilter filter) {
        CgCanvas cv = canvas;
        l.fa = cv.a;
        l.fb = cv.b;
        l.fc = cv.c;
        l.fd = cv.d;
        l.fx = cv.tx;
        l.fy = cv.ty;
        float[] reach = l.reach;
        filter.reach(l.fa, l.fb, l.fc, l.fd, reach);
        List<CgFilter.Op> ops = filter.ops();
        for (int i = 0; i < ops.size(); i++) {
            CgFilter.Kind kind = ops.get(i).kind();
            if (kind == CgFilter.Kind.MATERIAL || kind == CgFilter.Kind.MIX) cv.live();
        }
        cv.cullX0 = l.cullX0 - reach[2];
        cv.cullY0 = l.cullY0 - reach[3];
        cv.cullX1 = l.cullX1 + reach[0];
        cv.cullY1 = l.cullY1 + reach[1];
        cv.clipX0 = l.clipX0 - reach[2];
        cv.clipY0 = l.clipY0 - reach[3];
        cv.clipX1 = l.clipX1 + reach[0];
        cv.clipY1 = l.clipY1 + reach[1];
        if (!Float.isNaN(l.boundX0)) cv.cull(l.boundX0, l.boundY0, l.boundX1, l.boundY1);
    }

    /** {@code l} given a transition: all of its rect is drawn, since the material may read any of it. */
    void changing(CgCanvasLayer l) {
        CgCanvas cv = canvas;
        cv.live();
        cv.cullX0 = cv.clipX0 = l.boundX0;
        cv.cullY0 = cv.clipY0 = l.boundY0;
        cv.cullX1 = cv.clipX1 = l.boundX1;
        cv.cullY1 = cv.clipY1 = l.boundY1;
    }

    /** The first picture of {@code l}'s transition ends; the second begins. */
    void next(CgCanvasLayer l) {
        if (!l.live || l.change == null || l.switched) {
            throw new IllegalStateException("next() is a transition layer's, once");
        }
        if (top() != l) throw new IllegalStateException("a layer inside it is still open");
        readable(l);
        if (l.listed != null) canvas.listClosing(new CgChunkParts.Next());
        canvas.recorder.end();
        l.from = l.texture;
        l.texture = layerTexture(l.w, l.h);
        l.load = CgLoad.CLEAR;
        l.switched = true;
        if (l.listed != null) canvas.listOpened();
    }

    /** Where the outer base sits in the root as recorded: a layer's picture is placed there. */
    private void owner(CgCanvasLayer l) {
        CgSpatialTree tree = CgCanvasTables.of(canvas.recording).spatial();
        float ox = 0f, oy = 0f;
        for (int n = l.outerBase; n != 0; n = tree.parent(n)) {
            if (tree.local(n, 0) != 1f || tree.local(n, 1) != 0f || tree.local(n, 2) != 0f || tree.local(n, 3) != 1f) {
                throw new IllegalStateException("a layer inside a turned or scaled movable node: open the layer outside it,"
                        + " or make the node by translation (movable() under an axis-aligned transform)");
            }
            ox += tree.local(n, 4);
            oy += tree.local(n, 5);
        }
        l.ownerX = ox;
        l.ownerY = oy;
    }

    /** Whether a layer may open here: no turned or scaled movable node above the current one ({@link #owner}). */
    boolean layerable() {
        CgSpatialTree tree = CgCanvasTables.of(canvas.recording).spatial();
        for (int n = canvas.base; n != 0; n = tree.parent(n)) {
            if (tree.local(n, 0) != 1f || tree.local(n, 1) != 0f || tree.local(n, 2) != 0f || tree.local(n, 3) != 1f) {
                return false;
            }
        }
        return true;
    }

    /**
     * What can show of open layer {@code l} into {@link #shown}: the target, or the picture of the layer around it, each
     * grown by what that layer's filter may bring in from past it.
     */
    private void shown(CgCanvasLayer l) {
        // Moved on screen with nothing drawn again, so its own bounds are what it holds
        if (l.whole && l.boundX1 + l.reach[0] + l.reach[2] - l.boundX0 <= MAX_SIDE
                && l.boundY1 + l.reach[1] + l.reach[3] - l.boundY0 <= MAX_SIDE) {
            shown[0] = shown[1] = -Float.MAX_VALUE;
            shown[2] = shown[3] = Float.MAX_VALUE;
            return;
        }
        shown[0] = shown[1] = 0f;
        shown[2] = canvas.camera.width();
        shown[3] = canvas.camera.height();
        for (int i = 0; i < count && stack[i] != l; i++) {
            CgCanvasLayer o = stack[i];
            if (o.opened) {
                // Its picture holds what its own reach wants
                shown[0] = o.ownerX + o.x0;
                shown[1] = o.ownerY + o.y0;
                shown[2] = shown[0] + o.w;
                shown[3] = shown[1] + o.h;
            } else if (o.flat || o.planar) {
                // Its picture's space is not the target's: all of its rect can show
                shown[0] = o.ownerX + o.boundX0 - o.reach[0];
                shown[1] = o.ownerY + o.boundY0 - o.reach[1];
                shown[2] = o.ownerX + o.boundX1 + o.reach[2];
                shown[3] = o.ownerY + o.boundY1 + o.reach[3];
            } else {
                shown[0] -= o.reach[2];
                shown[1] -= o.reach[3];
                shown[2] += o.reach[0];
                shown[3] += o.reach[1];
            }
        }
    }

    /**
     * A layer's picture placed at its first draw: what can show of it grown by what its filter brings in, inside its
     * bounds grown by how far the filter draws past them.
     */
    void place(CgCanvasLayer l) {
        if (l.cell != null) {
            l.texture = layerTexture(l.w, l.h);
            l.lens.screenLens(l.w, l.h).time(canvas.camera.time());
            l.load = CgLoad.CLEAR;
            l.opened = true;
            return;
        }
        if (l.flat || l.planar) {
            // The whole rect and its reach: what shows of it is only known turned or tilted
            l.x0 = (int) Math.floor(l.boundX0 - l.reach[0]);
            l.y0 = (int) Math.floor(l.boundY0 - l.reach[1]);
            int block = block(l.filter, l.fa, l.fb, l.fc, l.fd);
            int fw = Math.max(1, (int) Math.ceil(l.boundX1 + l.reach[2]) - l.x0);
            int fh = Math.max(1, (int) Math.ceil(l.boundY1 + l.reach[3]) - l.y0);
            l.w = Math.min(MAX_SIDE, (fw + block - 1) & -block);
            l.h = Math.min(MAX_SIDE, (fh + block - 1) & -block);
            l.texture = layerTexture(l.w, l.h);
            l.lens.screenLens(l.w, l.h).time(canvas.camera.time());
            l.load = CgLoad.CLEAR;
            l.opened = true;
            return;
        }
        if (l.change != null) {
            // The whole rect, shown or not: the material's uv runs over it
            l.x0 = (int) Math.floor(l.boundX0);
            l.y0 = (int) Math.floor(l.boundY0);
            l.w = Math.max(1, Math.min(MAX_SIDE, (int) Math.ceil(l.boundX1) - l.x0));
            l.h = Math.max(1, Math.min(MAX_SIDE, (int) Math.ceil(l.boundY1) - l.y0));
            l.texture = layerTexture(l.w, l.h);
            l.lens.screenLens(l.w, l.h).time(canvas.camera.time());
            l.load = CgLoad.CLEAR;
            l.opened = true;
            return;
        }
        // What shows, in the outer base's space, then what feeds it
        shown(l);
        float vx0 = Math.max(l.clipX0, shown[0] - l.ownerX), vy0 = Math.max(l.clipY0, shown[1] - l.ownerY);
        float vx1 = Math.min(l.clipX1, shown[2] - l.ownerX), vy1 = Math.min(l.clipY1, shown[3] - l.ownerY);
        float[] reach = l.reach;
        float x0 = vx0 - reach[2], y0 = vy0 - reach[3], x1 = vx1 + reach[0], y1 = vy1 + reach[1];
        if (!Float.isNaN(l.boundX0)) {
            x0 = Math.max(x0, l.boundX0 - reach[0]);
            y0 = Math.max(y0, l.boundY0 - reach[1]);
            x1 = Math.min(x1, l.boundX1 + reach[2]);
            y1 = Math.min(y1, l.boundY1 + reach[3]);
        }
        float spareX = Math.max(0f, MAX_SIDE - (vx1 - vx0)) * 0.5f, spareY = Math.max(0f, MAX_SIDE - (vy1 - vy0)) * 0.5f;
        if (x1 - x0 > MAX_SIDE) {
            x0 = Math.max(x0, vx0 - spareX);
            x1 = Math.min(x1, vx1 + spareX);
        }
        if (y1 - y0 > MAX_SIDE) {
            y0 = Math.max(y0, vy0 - spareY);
            y1 = Math.min(y1, vy1 + spareY);
        }
        int ix0 = (int) Math.floor(x0), iy0 = (int) Math.floor(y0);
        int w = Math.max(1, (int) Math.ceil(x1) - ix0), h = Math.max(1, (int) Math.ceil(y1) - iy0);
        // A wide blur works on a reduced picture: this one a whole number of its texels
        int block = block(l.filter, l.fa, l.fb, l.fc, l.fd);
        w = (w + block - 1) & -block;
        h = (h + block - 1) & -block;
        l.x0 = ix0;
        l.y0 = iy0;
        l.w = w;
        l.h = h;
        l.texture = layerTexture(w, h);
        l.lens.screenLens(w, h).time(canvas.camera.time());
        l.load = CgLoad.CLEAR;
        l.opened = true;
    }

    /**
     * What a picture's sides are whole multiples of to go through {@code filter} under a transform: the most any of its
     * blurs reduces it, at least 4 where one blurs, else 1.
     */
    static int block(CgFilter filter, float a, float b, float c, float d) {
        int most = 1;
        List<CgFilter.Op> ops = filter.ops();
        for (int i = 0; i < ops.size(); i++) {
            CgFilter.Op op = ops.get(i);
            if (op.kind() == CgFilter.Kind.MIX) {
                most = Math.max(most, Math.max(block(op.from(), a, b, c, d), block(op.to(), a, b, c, d)));
            }
            if (op.kind() == CgFilter.Kind.GRAPH) {
                for (CgFilterGraph.Node n : op.graph().nodes()) {
                    if (n.kind() != CgFilterGraph.Kind.BLUR && n.kind() != CgFilterGraph.Kind.DROP_SHADOW) continue;
                    int from = n.kind() == CgFilterGraph.Kind.BLUR ? 0 : 2;
                    float gx = n.values()[from], gy = n.values()[from + 1];
                    float widest = Math.max(hypot(a * gx, c * gy), hypot(b * gx, d * gy));
                    most = Math.max(most, Math.max(SCALED, reduction(Math.min(CgFilter.MAX_SIGMA, widest))));
                }
                continue;
            }
            if (op.kind() != CgFilter.Kind.BLUR && op.kind() != CgFilter.Kind.DROP_SHADOW) continue;
            int at = op.kind() == CgFilter.Kind.BLUR ? 0 : 2;
            float sx = op.values()[at], sy = op.values()[at + 1];
            float widest = Math.max(hypot(a * sx, c * sy), hypot(b * sx, d * sy));
            most = Math.max(most, Math.max(SCALED, reduction(Math.min(CgFilter.MAX_SIGMA, widest))));
        }
        return most;
    }

    /** How many times smaller a picture blurs by {@code sigma} of its texels at {@link #WORKING_SIGMA} or under. */
    private static int reduction(float sigma) {
        int by = 1;
        while (sigma / by > WORKING_SIGMA) by *= 2;
        return by;
    }

    private static float hypot(float x, float y) {
        return (float) Math.sqrt(x * x + y * y);
    }

    /** Masks, filters and composites {@code l}, restoring what its opening saved. */
    void close(CgCanvasLayer l) {
        if (!l.live) return;
        if (count == 0 || stack[count - 1] != l) {
            throw new IllegalStateException("layers close in the reverse of their opening");
        }
        CgCanvas cv = canvas;
        while (cv.depth > l.saveDepth) cv.restore();
        boolean listed = l.listed != null && cv.listing();
        if (listed) {
            l.listed.settings = l.settings();
            cv.listClosing(new CgChunkParts.Close());
        }
        try {
            composited(l, cv);
        } finally {
            if (listed) cv.listOpened();
        }
    }

    private void composited(CgCanvasLayer l, CgCanvas cv) {
        // Empty, these still keep nothing under them, so they need their picture
        if (l.evenIfEmpty || l.blend == CgBlendMode.MASK || l.blend == CgBlendMode.SOURCE_IN || l.blend == CgBlendMode.SOURCE_OUT) {
            readable(l);
        }
        if (l.opened && (l.maskPath != null || l.maskPaint != null)) mask(l);
        if (l.change != null) {
            if (!l.switched) throw new IllegalStateException("a transition layer closed before next()");
            // Nothing drawn in the second: it still has to be cleared
            if (l.load == CgLoad.CLEAR) {
                cv.recording.raster("canvas.layer.clear").color(l.texture, CgLoad.CLEAR).camera(l.lens).end();
            }
        }
        cv.recorder.end();
        count--;
        l.live = false;
        closing = true;
        try {
            cv.restore();
            // A flat layer's own save, under the turned transform it composites in
            if (l.flat) cv.restore();
        } finally {
            closing = false;
        }
        if (l.kept != null) {
            cv.keptLayers.finish(l);
            return;
        }
        CgRecording recording = cv.recording;
        if (l.cell != null) {
            CgPathCache.Entry cell = l.cell;
            if (l.opened) {
                recording.copy(filtered(l), 0, 0, l.w, l.h, cell.texture(), cell.x(), CgPathCache.SIZE - cell.y() - l.h,
                        l.w, l.h, false);
            }
            recording.callback("cg.path.ready", null, () -> CgPathCache.SHARED.ready(cell), cell.texture());
            return;
        }
        if (!l.opened || l.opacity <= 0f || cv.opacity <= 0f) return;
        if (l.projected) {
            float d = l.density;
            project(l.placement, filtered(l), l.x0 / d, l.y0 / d, l.w / d, l.h / d, 1f, 1f, l.opacity);
        }
        else composite(l, l.change != null ? changed(l) : filtered(l));
    }

    /** The mask drawn into the layer, keeping what it covers: a path's coverage, or a paint over the picture. */
    private void mask(CgCanvasLayer l) {
        CgCanvas cv = canvas;
        if (l.maskPath != null) {
            cv.save();
            cv.setTransform(l.ma, l.mb, l.mc, l.md, l.mtx, l.mty);
            cv.paths.draw(l.maskPath, l.maskStroke, CgPaint.color(0xFFFFFFFF), CgUiMaterials.element(CgBlendMode.MASK));
            // Outside the path's bounds nothing was masked: the composite stops there
            float r = CgCanvasPaths.reach(l.maskStroke);
            float[] bounds = cv.affineBounds(l.maskPath.minX() - r, l.maskPath.minY() - r, l.maskPath.maxX() + r,
                    l.maskPath.maxY() + r, cv.a, cv.b, cv.c, cv.d, cv.tx, cv.ty);
            maskX0 = bounds[0] - 1f;
            maskY0 = bounds[1] - 1f;
            maskX1 = bounds[2] + 1f;
            maskY1 = bounds[3] + 1f;
            cv.restore();
        } else {
            // On the rect asked for, not the picture's region: a partly clipped one would squash the paint into it
            boolean whole = Float.isNaN(l.rectX);
            cv.save();
            if (whole) cv.setTransform(1f, 0f, 0f, 1f, 0f, 0f);
            else cv.setTransform(l.ta, l.tb, l.tc, l.td, l.tx, l.ty);
            (whole ? cv.box(l.x0, l.y0, l.w, l.h) : cv.box(l.rectX, l.rectY, l.rectW, l.rectH)).fill(l.maskPaint)
                    // Never as its material, which would count as one that may change each frame: nothing masked is kept
                    .blend(CgBlendMode.MASK).draw();
            cv.restore();
            maskX0 = -Float.MAX_VALUE;
            maskY0 = -Float.MAX_VALUE;
            maskX1 = Float.MAX_VALUE;
            maskY1 = Float.MAX_VALUE;
        }
    }

    /** A transition's two pictures as one: through its material, or cross-faded where that cannot draw. */
    private CgGraphTexture changed(CgCanvasLayer l) {
        CgMaterialInterface material = drawable(l.change, "a transition", l.change);
        if (material == null) return faded(l.from, l.texture, Math.max(0f, Math.min(1f, l.progress)));
        CgGraphTexture out = layerTexture(l.w, l.h);
        filters.begin(canvas.recording, out, CgLoad.CLEAR, filterLens.screenLens(l.w, l.h).time(canvas.camera.time()));
        CgMaterialInstance instance = filterInstance(material);
        instance.sampler("_To", 0, l.texture);
        instance.set1f("_Progress", l.progress);
        filterElement(CgUiElements.FILL_TEXTURE, 0xFFFFFFFF, true, 0f, 0f, l.w, l.h);
        CgUiElements.unit(filterRecord, 0, (float) Math.sqrt(Math.abs(l.ta * l.td - l.tb * l.tc)));
        filters.draw(CgInstanceKind.ELEMENT, instance, null, l.from, null, 0, filterRecord, 0, 1, 0f, 0f, l.w, l.h);
        filters.end();
        return out;
    }

    /** {@code a} at {@code 1 - p} and {@code b} at {@code p} added, the size of the larger: one reduced by a blur is drawn up. */
    CgGraphTexture faded(CgGraphTexture a, CgGraphTexture b, float p) {
        int w = Math.max(a.getWidth(), b.getWidth()), h = Math.max(a.getHeight(), b.getHeight());
        CgGraphTexture out = layerTexture(w, h);
        filters.begin(canvas.recording, out, CgLoad.CLEAR, filterLens.screenLens(w, h).time(canvas.camera.time()));
        filterElement(CgUiElements.FILL_TEXTURE, Math.round(255f * (1f - p)) << 24 | 0xFFFFFF, true, 0f, 0f, w, h);
        filters.draw(CgInstanceKind.ELEMENT, CgUiMaterials.element(), null, a, null, 0, filterRecord, 0, 1, 0f, 0f, w, h);
        filterElement(CgUiElements.FILL_TEXTURE, Math.round(255f * p) << 24 | 0xFFFFFF, true, 0f, 0f, w, h);
        filters.draw(CgInstanceKind.ELEMENT, CgUiMaterials.element(CgBlendMode.PLUS), null, b, null, 0, filterRecord, 0, 1,
                0f, 0f, w, h);
        filters.end();
        return out;
    }

    /** The picture through the layer's filter chain, each step on the last one's result. */
    private CgGraphTexture filtered(CgCanvasLayer l) {
        return filtered(l, l.filter, l.texture);
    }

    private CgGraphTexture filtered(CgCanvasLayer l, CgFilter filter, CgGraphTexture picture) {
        for (CgFilter.Op op : filter.ops()) {
            // Lengths are the canvas's units: device pixels by the transform, then the picture's texels
            float kx = picture.getWidth() / (float) l.w, ky = picture.getHeight() / (float) l.h;
            float[] v = op.values();
            switch (op.kind()) {
                case BLUR -> picture = blurred(l, picture, v[0], v[1], kx, ky);
                case COLOR_MATRIX -> {
                    int pw = picture.getWidth(), ph = picture.getHeight();
                    CgGraphTexture out = layerTexture(pw, ph);
                    CgComputePass pass = canvas.recording.compute("canvas.layer.matrix");
                    CgGpuOps.colorMatrix(pass, picture, 0, 0, pw, ph, out, v);
                    pass.end();
                    picture = out;
                }
                case DROP_SHADOW -> {
                    CgGraphTexture shadow = blurred(l, spread(l, picture, v[5], kx, ky), v[2], v[3], kx, ky);
                    picture = composed(picture, shadow, (l.fa * v[0] + l.fc * v[1]) * kx, (l.fb * v[0] + l.fd * v[1]) * ky,
                            Float.floatToRawIntBits(v[4]), null, null, 1f);
                }
                case MATERIAL -> {
                    CgMaterialInterface through = drawing(op);
                    // Its units per texel: the transform's scale, in the picture's texels
                    if (through != null) {
                        float unit = (float) Math.sqrt(Math.abs(l.fa * l.fd - l.fb * l.fc)) * kx;
                        picture = composed(picture, null, 0f, 0f, 0, through, op.textureParameter(), unit);
                    }
                }
                case LUMINOSITY -> throw new IllegalArgumentException(
                        "luminosity is a backdrop filter's step; a layer's filter cannot take it");
                case MIX -> picture = faded(filtered(l, op.from(), picture), filtered(l, op.to(), picture), v[0]);
                case BEND -> picture = bent(l, picture, v);
                case GRAPH -> picture = graphed(l, op.graph(), picture, kx, ky);
            }
        }
        return picture;
    }

    /**
     * The graph run on {@code picture}: each node into a texture of its own, reading the picture, its alpha or an
     * earlier node's result, and the last node's result answers.
     */
    private CgGraphTexture graphed(CgCanvasLayer l, CgFilterGraph graph, CgGraphTexture picture, float kx, float ky) {
        int pw = picture.getWidth(), ph = picture.getHeight();
        List<CgFilterGraph.Node> nodes = graph.nodes();
        CgGraphTexture[] results = new CgGraphTexture[nodes.size()];
        CgGraphTexture alpha = null;
        for (int i = 0; i < nodes.size(); i++) {
            CgFilterGraph.Node n = nodes.get(i);
            float[] v = n.values();
            CgGraphTexture[] in = new CgGraphTexture[n.inputs().length];
            for (int k = 0; k < in.length; k++) {
                int from = n.inputs()[k];
                if (from == CgFilterGraph.SOURCE_ALPHA) {
                    if (alpha == null) alpha = alphaOf(picture);
                    in[k] = alpha;
                } else {
                    in[k] = from == CgFilterGraph.SOURCE_GRAPHIC ? picture : results[from];
                }
            }
            results[i] = switch (n.kind()) {
                case BLUR -> blurred(l, in[0], v[0], v[1], kx, ky);
                case OFFSET -> layered(pw, ph, new Layer(in[0], CgBlendMode.PREMULTIPLIED, (l.fa * v[0] + l.fc * v[1]) * kx,
                        (l.fb * v[0] + l.fd * v[1]) * ky));
                case FLOOD -> flooded(pw, ph, n.color());
                case MERGE -> {
                    Layer[] layers = new Layer[in.length];
                    for (int k = 0; k < in.length; k++) layers[k] = new Layer(in[k], CgBlendMode.PREMULTIPLIED, 0f, 0f);
                    yield layered(pw, ph, layers);
                }
                case BLEND -> layered(pw, ph, new Layer(in[1], CgBlendMode.PREMULTIPLIED, 0f, 0f), new Layer(in[0], n.blend(), 0f, 0f));
                case COMPOSITE -> composited(pw, ph, in[0], in[1], CgFilterGraph.Operator.values()[n.operator()]);
                case MORPHOLOGY -> {
                    // Each axis by itself, in the picture's texels; a negative radius erodes
                    float erode = v[0] < 0f || v[1] < 0f ? 1f : 0f;
                    float rx = Math.abs(v[0]) * hypot(l.fa, l.fc) * kx, ry = Math.abs(v[1]) * hypot(l.fb, l.fd) * ky;
                    float[] across = {rx, ry, erode}, down = {rx, ry, erode};
                    CgGraphTexture half = shaded(l, n, in[0], null, pw, ph, 11f, across);
                    yield shaded(l, n, half, null, pw, ph, 12f, down);
                }
                case MATRIX -> {
                    CgGraphTexture out = layerTexture(pw, ph);
                    CgComputePass pass = canvas.recording.compute("canvas.layer.matrix");
                    CgGpuOps.colorMatrix(pass, in[0], 0, 0, pw, ph, out, v);
                    pass.end();
                    yield out;
                }
                case TURBULENCE, CONVOLVE, DISPLACE, TRANSFER, ARITHMETIC, LIGHT, CONVERT, CROP, TILE, IMAGE ->
                        shaded(l, n, in.length > 0 ? in[0] : picture, in.length > 1 ? in[1] : null, pw, ph);
                case DROP_SHADOW -> {
                    CgGraphTexture shadow = blurred(l, spread(l, in[0], v[5], kx, ky), v[2], v[3], kx, ky);
                    yield composed(in[0], shadow, (l.fa * v[0] + l.fc * v[1]) * kx, (l.fb * v[0] + l.fd * v[1]) * ky,
                            n.color(), null, null, 1f);
                }
            };
        }
        return results[results.length - 1];
    }

    private final java.util.LinkedHashMap<CgFilterGraph.Node, com.crystalgraphics.gpu.resource.CgTexture2D> dataTextures =
            new java.util.LinkedHashMap<>(16, 0.75f, true);

    /** The node's long numbers as a texture, 256 a row, one in each texel's red: made once, the last 32 kept. */
    private com.crystalgraphics.gpu.resource.CgTexture2D dataOf(CgFilterGraph.Node n) {
        com.crystalgraphics.gpu.resource.CgTexture2D texture = dataTextures.get(n);
        if (texture != null) return texture;
        float[] d = n.data() == null ? new float[1] : n.data();
        int h = (d.length + 255) / 256;
        texture = com.crystalgraphics.api.texture.CgTextures.of("canvas.filter.data",
                CgTextureDesc.of(256, h, com.crystalgraphics.platform.rhi.format.CgFormat.RGBA32_FLOAT))
                .sampler(com.crystalgraphics.api.texture.CgSampler.NEAREST_CLAMP);
        java.nio.ByteBuffer bytes = java.nio.ByteBuffer.allocateDirect(256 * h * 16).order(java.nio.ByteOrder.nativeOrder());
        for (int i = 0; i < d.length; i++) bytes.putFloat(i * 16, d[i]);
        texture.write(0, 0, 0, 256, h, com.crystalgraphics.platform.rhi.format.CgFormat.RGBA32_FLOAT, bytes);
        dataTextures.put(n, texture);
        if (dataTextures.size() > 32) {
            var oldest = dataTextures.entrySet().iterator().next();
            oldest.getValue().release();
            dataTextures.remove(oldest.getKey());
        }
        return texture;
    }

    /**
     * A shader primitive on {@code picture}: {@code svg_filter.shader} with the node's numbers and the texel-to-unit map
     * {@link #bent} uses, so a frequency or a scale is in the filter's own units.
     */
    private CgGraphTexture shaded(CgCanvasLayer l, CgFilterGraph.Node n, CgGraphTexture picture,
                                  @Nullable CgGraphTexture second, int pw, int ph) {
        return shaded(l, n, picture, second, pw, ph, switch (n.kind()) {
            case TURBULENCE -> 0f;
            case CONVOLVE -> 1f;
            case DISPLACE -> 2f;
            case TRANSFER -> 3f;
            case ARITHMETIC -> 4f;
            case CONVERT -> 7f;
            case CROP -> 8f;
            case TILE -> 9f;
            case IMAGE -> 10f;
            default -> n.values()[0] > 0.5f ? 6f : 5f;
        }, n.values());
    }

    private CgGraphTexture shaded(CgCanvasLayer l, CgFilterGraph.Node n, CgGraphTexture picture,
                                  @Nullable CgGraphTexture second, int pw, int ph, float mode, float[] v) {
        // The filter's space, not the layer's: a box opens its layer in the page's
        float det = l.fa * l.fd - l.fb * l.fc;
        if (Math.abs(det) < 1e-9f) return picture;
        float ia = l.fd / det, ib = -l.fb / det, ic = -l.fc / det, id = l.fa / det;
        float sx = l.w / (float) pw, sy = l.h / (float) ph;
        float dx = l.x0 - l.fx, dy = l.y0 - l.fy;
        if (n.kind() == CgFilterGraph.Kind.TILE && l.fb == 0f && l.fc == 0f) v = wholePixelTile(v, l.fa / sx, l.fd / sy);
        CgGraphTexture out = layerTexture(pw, ph);
        filters.begin(canvas.recording, out, CgLoad.CLEAR, filterLens.screenLens(pw, ph).time(canvas.camera.time()));
        CgMaterialInstance instance = filterInstance(CgUiMaterials.svgFilter());
        instance.set1f("_Mode", mode);
        instance.vec4("_Units", ia * sx, ib * sx, ic * sy, id * sy);
        instance.vec4("_Origin", ia * dx + ic * dy, ib * dx + id * dy, pw, ph);
        String[] names = {"_A", "_B", "_C0", "_C1", "_C2", "_K0"};
        for (int k = 0; k < names.length; k++) {
            int at = k * 4;
            instance.vec4(names[k], at < v.length ? v[at] : 0f, at + 1 < v.length ? v[at + 1] : 0f,
                    at + 2 < v.length ? v[at + 2] : 0f, at + 3 < v.length ? v[at + 3] : 0f);
        }
        var proxy = CgMaterialProxy.of(instance);
        instance.sampler("_Map", proxy.samplerUnit("_Map"), n.picture() != null ? n.picture()
                : second != null ? second : picture);
        instance.sampler("_Data", proxy.samplerUnit("_Data"), dataOf(n));
        filterElement(CgUiElements.FILL_TEXTURE, 0xFFFFFFFF, true, 0f, 0f, pw, ph);
        filters.draw(CgInstanceKind.ELEMENT, instance, null, picture, null, 0, filterRecord, 0, 1, 0f, 0f, pw, ph);
        filters.end();
        return out;
    }

    /** A tile cut down to whole pixels, as Chrome repeats one: {@code v[2]} and {@code v[3]} are its size. */
    private static float[] wholePixelTile(float[] v, float across, float down) {
        float w = (float) Math.floor(v[2] * Math.abs(across) + 0.01f), h = (float) Math.floor(v[3] * Math.abs(down) + 0.01f);
        if (w < 1f || h < 1f) return v;
        float[] whole = v.clone();
        whole[2] = w / Math.abs(across);
        whole[3] = h / Math.abs(down);
        return whole;
    }

    /** One texture drawn into a node's result: where, and how it lands on what is under it. */
    private record Layer(CgGraphTexture texture, CgBlendMode blend, float dx, float dy) {
    }

    /** A texture of {@code pw} by {@code ph} the layers drawn into, first at the bottom. */
    private CgGraphTexture layered(int pw, int ph, Layer... layers) {
        CgGraphTexture out = layerTexture(pw, ph);
        filters.begin(canvas.recording, out, CgLoad.CLEAR, filterLens.screenLens(pw, ph).time(canvas.camera.time()));
        for (Layer layer : layers) {
            filterElement(CgUiElements.FILL_TEXTURE, 0xFFFFFFFF, true, layer.dx, layer.dy, pw, ph);
            filters.draw(CgInstanceKind.ELEMENT, CgUiMaterials.element(layer.blend), null, layer.texture, null, 0,
                    filterRecord, 0, 1, layer.dx, layer.dy, layer.dx + pw, layer.dy + ph);
        }
        filters.end();
        return out;
    }

    /** The whole of a texture filled with {@code argb}, premultiplied. */
    private CgGraphTexture flooded(int pw, int ph, int argb) {
        CgGraphTexture out = layerTexture(pw, ph);
        filters.begin(canvas.recording, out, CgLoad.CLEAR, filterLens.screenLens(pw, ph).time(canvas.camera.time()));
        filterElement(CgUiElements.FILL_COLOR, argb, false, 0f, 0f, pw, ph);
        filters.draw(CgInstanceKind.ELEMENT, CgUiMaterials.element(CgBlendMode.PREMULTIPLIED), null, null, null, 0,
                filterRecord, 0, 1, 0f, 0f, pw, ph);
        filters.end();
        return out;
    }

    /** {@code picture}'s alpha with black colour: SVG's {@code SourceAlpha}. */
    private CgGraphTexture alphaOf(CgGraphTexture picture) {
        int pw = picture.getWidth(), ph = picture.getHeight();
        CgGraphTexture out = layerTexture(pw, ph);
        CgComputePass pass = canvas.recording.compute("canvas.layer.matrix");
        CgGpuOps.colorMatrix(pass, picture, 0, 0, pw, ph, out, new float[] {
                0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f});
        pass.end();
        return out;
    }

    /** Porter-Duff {@code a} with {@code b}, each by the blend state that makes it. */
    private CgGraphTexture composited(int pw, int ph, CgGraphTexture a, CgGraphTexture b, CgFilterGraph.Operator operator) {
        Layer under = new Layer(b, CgBlendMode.PREMULTIPLIED, 0f, 0f);
        return switch (operator) {
            case OVER -> layered(pw, ph, under, new Layer(a, CgBlendMode.PREMULTIPLIED, 0f, 0f));
            case IN -> layered(pw, ph, under, new Layer(a, CgBlendMode.SOURCE_IN, 0f, 0f));
            case OUT -> layered(pw, ph, under, new Layer(a, CgBlendMode.SOURCE_OUT, 0f, 0f));
            case XOR -> layered(pw, ph, under, new Layer(a, CgBlendMode.XOR, 0f, 0f));
            case LIGHTER -> layered(pw, ph, under, new Layer(a, CgBlendMode.PLUS, 0f, 0f));
            case ATOP -> {
                // a where b is, and b where a is not: the two halves are disjoint, so they add
                CgGraphTexture inside = layered(pw, ph, under, new Layer(a, CgBlendMode.SOURCE_IN, 0f, 0f));
                CgGraphTexture outside = layered(pw, ph, under, new Layer(a, CgBlendMode.ERASE, 0f, 0f));
                yield layered(pw, ph, new Layer(inside, CgBlendMode.PREMULTIPLIED, 0f, 0f),
                        new Layer(outside, CgBlendMode.PLUS, 0f, 0f));
            }
        };
    }

    /** {@code picture}'s shape grown by {@code spread} of the filter's units, or shrunk where negative. */
    private CgGraphTexture spread(CgCanvasLayer l, CgGraphTexture picture, float spread, float kx, float ky) {
        float rx = spread * hypot(l.fa, l.fc) * kx, ry = spread * hypot(l.fb, l.fd) * ky;
        if (Math.max(Math.abs(rx), Math.abs(ry)) < 0.05f) return picture;
        CgGraphTexture out = layerTexture(picture.getWidth(), picture.getHeight());
        CgComputePass pass = canvas.recording.compute("canvas.layer.spread");
        CgGpuOps.dilate(pass, picture, out, rx, ry);
        pass.end();
        return out;
    }

    /** {@code picture} with the frame of {@code l}'s rect bent round its corners: {@link CgFilter#bend}'s values. */
    private CgGraphTexture bent(CgCanvasLayer l, CgGraphTexture picture, float[] v) {
        if (Float.isNaN(l.rectX)) throw new IllegalStateException("CgFilter.bend needs a layer given a rect");
        float det = l.ta * l.td - l.tb * l.tc;
        // Flattened to nothing: there is nothing to bend
        if (Math.abs(det) < 1e-9f) return picture;
        float ia = l.td / det, ib = -l.tb / det, ic = -l.tc / det, id = l.ta / det;
        int pw = picture.getWidth(), ph = picture.getHeight();
        // A texel's step in the rect's units, and the picture's top-left among them
        float sx = l.w / (float) pw, sy = l.h / (float) ph;
        float dx = l.x0 - l.tx, dy = l.y0 - l.ty;
        CgGraphTexture out = layerTexture(pw, ph);
        filters.begin(canvas.recording, out, CgLoad.CLEAR, filterLens.screenLens(pw, ph).time(canvas.camera.time()));
        CgMaterialInstance instance = filterInstance(CgUiMaterials.bend());
        instance.vec4("_Units", ia * sx, ib * sx, ic * sy, id * sy);
        instance.vec4("_Origin", ia * dx + ic * dy - l.rectX, ib * dx + id * dy - l.rectY, l.rectW, l.rectH);
        instance.vec4("_TopRadii", v[0], v[1], v[2], v[3]);
        instance.vec4("_BottomRadii", v[4], v[5], v[6], v[7]);
        instance.vec4("_Widths", v[8], v[9], v[10], v[11]);
        filterElement(CgUiElements.FILL_TEXTURE, 0xFFFFFFFF, true, 0f, 0f, pw, ph);
        filters.draw(CgInstanceKind.ELEMENT, instance, null, picture, null, 0, filterRecord, 0, 1, 0f, 0f, pw, ph);
        filters.end();
        return out;
    }

    /**
     * {@code picture}, {@code kx} by {@code ky} of its texels a device pixel, blurred by sigmas in the units
     * {@code l}'s filter was given in. Each axis is reduced by itself first where its blur is wide, as Skia does, so one
     * blurred along a single axis stays sharp on the other.
     *
     * <p>Under the transform the Gaussian's covariance is {@code M diag(sx2, sy2) Mt}: one that leans takes a slanted
     * pass.</p>
     */
    private CgGraphTexture blurred(CgCanvasLayer l, CgGraphTexture picture, float sigmaX, float sigmaY, float kx,
                                   float ky) {
        float ax = l.fa * sigmaX, cx = l.fc * sigmaY, bx = l.fb * sigmaX, dx = l.fd * sigmaY;
        float sx = hypot(ax, cx), sy = hypot(bx, dx);
        if (Math.max(sx * kx, sy * ky) < 0.25f) return picture;
        // Each axis held to the widest blur there is, then in the picture's texels
        kx *= Math.min(1f, CgFilter.MAX_SIGMA / Math.max(sx, 1e-6f));
        ky *= Math.min(1f, CgFilter.MAX_SIGMA / Math.max(sy, 1e-6f));
        sx *= kx;
        sy *= ky;
        // A render target's row 0 is its bottom, so what leans one way on screen leans the other here
        float lean = -(ax * bx + cx * dx) * kx * ky;
        boolean leans = Math.abs(lean) > 0.01f * sx * sy;
        int fx = reduction(sx), fy = reduction(sy);
        sx = working(sx, fx);
        sy = working(sy, fy);
        int pw = picture.getWidth(), ph = picture.getHeight(), w = pw / fx, h = ph / fy;
        CgGraphTexture out = layerTexture(w, h);
        CgComputePass pass = canvas.recording.compute("canvas.layer.blur");
        if (!leans && fx == fy && fx <= SCALED) {
            // It reduces the picture itself, cheaper than a shrink
            CgGpuOps.blurScaled(pass, picture, 0, 0, pw, ph, out, sx * fx, sy * fy, CgGpuOps.Edge.CLAMP);
        } else {
            if (fx > 1 || fy > 1) {
                CgGraphTexture small = layerTexture(w, h);
                CgGpuOps.shrink(pass, picture, 0f, 0f, pw, ph, small, 0, 0, w, h);
                picture = small;
            }
            if (leans) CgGpuOps.blurSkewed(pass, picture, out, sx * sx, lean / (fx * fy), sy * sy);
            else CgGpuOps.blurScaled(pass, picture, 0, 0, w, h, out, sx, sy, CgGpuOps.Edge.CLAMP);
        }
        pass.end();
        return out;
    }

    /**
     * The sigma to blur an axis by once it is {@code by} times smaller, for one of {@code sigma} in all. Reducing and
     * drawing it back large blur it too: a box {@code by} wide, variance 1/12 of its square, and bilinear's tent, 1/6.
     */
    private static float working(float sigma, int by) {
        float variance = (sigma * sigma - 0.25f * (by * by - 1)) / (by * by);
        // Next to nothing is left sharp: its Gaussian's weights are too small to divide by
        return variance < 0.01f ? 0f : (float) Math.sqrt(variance);
    }

    /**
     * A new picture the size of {@code picture}: a shadow's alpha under it, offset and tinted; or the picture through a
     * material filter, {@code unit} texels to a canvas unit.
     */
    private CgGraphTexture composed(CgGraphTexture picture, @Nullable CgGraphTexture shadow, float dx, float dy,
                                    int shadowArgb, @Nullable CgMaterialInterface through,
                                    @Nullable String textureParameter, float unit) {
        int pw = picture.getWidth(), ph = picture.getHeight();
        CgGraphTexture out = layerTexture(pw, ph);
        filters.begin(canvas.recording, out, CgLoad.CLEAR, filterLens.screenLens(pw, ph).time(canvas.camera.time()));
        if (shadow != null) {
            filterElement(CgUiElements.FILL_MASK, shadowArgb, false, dx, dy, pw, ph);
            filters.draw(CgInstanceKind.ELEMENT, CgUiMaterials.element(), null, shadow, null, 0, filterRecord, 0, 1,
                    dx, dy, dx + pw, dy + ph);
        }
        filterElement(CgUiElements.FILL_TEXTURE, 0xFFFFFFFF, true, 0f, 0f, pw, ph);
        CgMaterialInterface material = CgUiMaterials.element();
        if (through != null) {
            CgMaterialInstance instance = filterInstance(through);
            if (!textureParameter.equals("_MainTex")) instance.sampler(textureParameter, 0, picture);
            material = instance;
            CgUiElements.unit(filterRecord, 0, unit);
        }
        filters.draw(CgInstanceKind.ELEMENT, material, null, picture, null, 0, filterRecord, 0, 1, 0f, 0f, pw, ph);
        filters.end();
        return out;
    }

    /**
     * What is drawn so far over {@code capture}: the canvas's target where the capture is of what lies behind it, then
     * each open layer's picture, outermost first. What a pane in the innermost sees behind it.
     */
    void drawOver(CgGraphTexture capture, boolean behind, int w, int h) {
        filters.begin(canvas.recording, capture, CgLoad.load(),
                filterLens.screenLens(capture.getWidth(), capture.getHeight()).time(canvas.camera.time()));
        float top = capture.getHeight() - h;
        if (behind) {
            filterElement(CgUiElements.FILL_TEXTURE, 0xFFFFFFFF, true, 0f, top, w, h);
            filters.draw(CgInstanceKind.ELEMENT, CgUiMaterials.element(), null, canvas.target, null, 0, filterRecord, 0, 1,
                    0f, top, w, top + h);
        }
        drawLayers(0, 0f, top);
        filters.end();
    }

    /**
     * Open layers {@code first} on over {@code capture}, whose top-left is {@code (x, y)} of the root's device pixels
     * carried to it: what a pane sees over the kept layer below them.
     */
    void drawOver(CgGraphTexture capture, int first, float x, float y) {
        filters.begin(canvas.recording, capture, CgLoad.load(),
                filterLens.screenLens(capture.getWidth(), capture.getHeight()).time(canvas.camera.time()));
        drawLayers(first, x, y);
        filters.end();
    }

    private void drawLayers(int first, float dx, float dy) {
        for (int i = first; i < count; i++) {
            CgCanvasLayer l = stack[i];
            if (!l.opened) continue;
            float x = l.ownerX + l.x0 + dx, y = l.ownerY + l.y0 + dy;
            filterElement(CgUiElements.FILL_TEXTURE, 0xFFFFFFFF, true, x, y, l.w, l.h);
            filters.draw(CgInstanceKind.ELEMENT, CgUiMaterials.element(), null, l.texture, null, 0, filterRecord, 0, 1,
                    x, y, x + l.w, y + l.h);
        }
    }

    private void filterElement(int fill, int argb, boolean premultiplied, float x, float y, int w, int h) {
        Arrays.fill(filterRecord, 0f);
        CgUiElements.fill(filterRecord, 0, fill, argb, 0f);
        CgUiElements.flag(filterRecord, 0, CgUiElements.FLAG_PREMULTIPLIED, premultiplied);
        // A render target's row 0 is its bottom
        CgUiElements.uv(filterRecord, 0, 0f, 1f, 1f, 0f);
        CgUiElements.rect(filterRecord, 0, x, y, x + w, y + h);
        CgUiElements.nodes(filterRecord, 0, CgPalette.pack(0, 0), 0);
        CgUiElements.opacity(filterRecord, 0, 1f, 1f);
    }

    /** What a material step draws through now, its moving values written; null to leave it out. */
    @Nullable
    CgMaterialInterface drawing(CgFilter.Op op) {
        CgMaterialInterface material = drawable(op);
        if (material == null || op.source() == null || !op.source().moves()) return material;
        CgMaterialInstance instance = filterInstance(material);
        op.source().write(instance);
        return instance;
    }

    /** What a material step draws through now; null to leave it out, its element then showing as without it. */
    @Nullable
    private CgMaterialInterface drawable(CgFilter.Op op) {
        CgMaterialInterface material = op.drawn();
        if (material == null) {
            if (op.source() != null && op.source().pending()) canvas.loading();
            return null;
        }
        return drawable(material, "a filter", op.source() != null ? op.source().definition().id() : material);
    }

    /** {@code material} where it can draw now as {@code what}'s, else null. */
    @Nullable
    private CgMaterialInterface drawable(CgMaterialInterface material, String what, Object name) {
        CgMaterialProxy proxy = CgMaterialProxy.of(material);
        CgInstanceKind kind = proxy.canvasKind();
        String why = kind == null || proxy.lastCompileError() != null ? "it does not compile"
                : kind != CgInstanceKind.ELEMENT ? "it has to be Primitive Element" : null;
        if (why == null) {
            // Compiling: left out until it can be drawn without waiting
            if (proxy.pipeline(kind).precache()) return material;
            canvas.loading();
            return null;
        }
        if (leftOut.put(material.material(), Boolean.TRUE) == null) {
            LOG.warn("{}'s material is left out, {}: {}", what, why, name);
        }
        return null;
    }

    /** A material filter's instance for this turn: the caller's own, or one of the canvas's over a material. */
    private CgMaterialInstance filterInstance(CgMaterialInterface material) {
        if (material instanceof CgMaterialInstance own) return own;
        CgMaterial asset = material.material();
        for (int i = filterInstancesUsed; i < filterInstances.size(); i++) {
            if (filterInstances.get(i).material() == asset) {
                Collections.swap(filterInstances, i, filterInstancesUsed);
                return filterInstances.get(filterInstancesUsed++);
            }
        }
        CgMaterialInstance made = asset.instance();
        filterInstances.add(filterInstancesUsed, made);
        filterInstancesUsed++;
        return made;
    }

    /**
     * {@code picture}, a region around a pane, through {@code material} into one the same size: the whole region is
     * drawn, and the material measures from the pane's box inside it. {@code node} carries the box's units to the
     * region's pixels; {@code quad} is the region's corners in them, {@code box} the pane's x, y, width, height and
     * {@code radii} its corners.
     */
    CgGraphTexture drawnOver(CgMaterialInterface material, CgGraphTexture picture, int node, float[] quad, float[] box,
                             @Nullable CgCornerRadii radii) {
        int w = picture.getWidth(), h = picture.getHeight();
        CgGraphTexture out = layerTexture(w, h);
        filters.begin(canvas.recording, out, CgLoad.CLEAR, filterLens.screenLens(w, h).time(canvas.camera.time()));
        Arrays.fill(filterRecord, 0f);
        CgUiElements.fill(filterRecord, 0, CgUiElements.FILL_TEXTURE, 0xFFFFFFFF, 0f);
        CgUiElements.flag(filterRecord, 0, CgUiElements.FLAG_PREMULTIPLIED, true);
        CgUiElements.flag(filterRecord, 0, CgUiElements.FLAG_SCREEN_UV, true);
        CgUiElements.uv(filterRecord, 0, 0f, 0f, 1f / w, 1f / h);
        CgUiElements.rect(filterRecord, 0, quad[0], quad[1], quad[2], quad[3]);
        if (radii != null && !radii.isNone()) {
            CgCornerRadii fit = radii.fitted(box[2], box[3]);
            CgUiElements.radii(filterRecord, 0, fit, 1f, 1f);
        }
        CgUiElements.open(filterRecord, 0, box[0] - quad[0], box[1] - quad[1], box[2], box[3]);
        CgUiElements.nodes(filterRecord, 0, CgPalette.pack(node, 0), 0);
        CgUiElements.opacity(filterRecord, 0, 1f, 1f);
        filters.draw(CgInstanceKind.ELEMENT, material, null, picture, null, 0, filterRecord, 0, 1, 0f, 0f, w, h);
        filters.end();
        return out;
    }

    /** {@code element} drawn by {@code material} alone into a picture of its own, {@code w} by {@code h}. */
    CgGraphTexture drawnAlone(CgMaterialInterface material, int w, int h) {
        CgGraphTexture out = layerTexture(w, h);
        filters.begin(canvas.recording, out, CgLoad.CLEAR, filterLens.screenLens(w, h).time(canvas.camera.time()));
        // Grown past the picture, so no edge of the element's coverage is in it
        filterElement(CgUiElements.FILL_COLOR, 0xFFFFFFFF, false, -2f, -2f, w + 4, h + 4);
        filters.draw(CgInstanceKind.ELEMENT, material, null, null, null, 0, filterRecord, 0, 1, -2f, -2f, w + 2f, h + 2f);
        filters.end();
        return out;
    }

    static CgGraphTexture layerTexture(int w, int h) {
        return CgGraphTexture.transientTexture("canvas_layer", CgTextureDesc.of(w, h, CgFormat.RGBA16_FLOAT));
    }

    /** The picture drawn as one element at the layer's region, under the clip and opacity outside it. */
    private void composite(CgCanvasLayer l, CgGraphTexture picture) {
        CgCanvas cv = canvas;
        float ex0 = l.x0, ey0 = l.y0, ex1 = l.x0 + l.w, ey1 = l.y0 + l.h;
        if (l.maskPath != null) {
            ex0 = Math.max(ex0, maskX0);
            ey0 = Math.max(ey0, maskY0);
            ex1 = Math.min(ex1, maskX1);
            ey1 = Math.min(ey1, maskY1);
        }
        if (ex1 <= ex0 || ey1 <= ey0 || !l.flat && cv.clippedOut(ex0, ey0, ex1, ey1)) return;
        cv.pass();
        int at = l.flat ? CgCanvasTables.of(cv.recording).spatial()
                .add(cv.base, l.placeA, l.placeB, l.placeC, l.placeD, l.placeX, l.placeY, false) : cv.base;
        float[] record = cv.clear();
        CgUiElements.fill(record, 0, CgUiElements.FILL_TEXTURE, (Math.round(255f * l.opacity) << 24) | 0x00FFFFFF, 0f);
        CgUiElements.flag(record, 0, CgUiElements.FLAG_PREMULTIPLIED, true);
        // A render target's row 0 is its bottom
        CgUiElements.uv(record, 0, (ex0 - l.x0) / l.w, 1f - (ey0 - l.y0) / l.h, (ex1 - l.x0) / l.w, 1f - (ey1 - l.y0) / l.h);
        CgUiElements.rect(record, 0, ex0, ey0, ex1, ey1);
        cv.finish(at, 1f);
        cv.element(CgUiMaterials.element(l.blend),
                picture, null, at, ex0, ey0, ex1, ey1);
    }

    /** Where the rect of a plane shows by {@code toDevice}, x0, y0, x1, y1 into {@code out}: whole pixels, a pixel out. */
    static void planeBounds(Matrix3fc toDevice, float left, float top, float width, float height, float[] out) {
        float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            float x = left + (i == 1 || i == 2 ? width : 0f), y = top + (i >= 2 ? height : 0f);
            float w = toDevice.m02() * x + toDevice.m12() * y + toDevice.m22();
            // A corner behind the eye: the picture runs off any bounds, so the whole target is asked
            if (w <= 1e-4f) {
                out[0] = out[1] = -MAX_SIDE;
                out[2] = out[3] = MAX_SIDE;
                return;
            }
            float px = (toDevice.m00() * x + toDevice.m10() * y + toDevice.m20()) / w;
            float py = (toDevice.m01() * x + toDevice.m11() * y + toDevice.m21()) / w;
            x0 = Math.min(x0, px);
            y0 = Math.min(y0, py);
            x1 = Math.max(x1, px);
            y1 = Math.max(y1, py);
        }
        out[0] = (float) Math.floor(x0) - 1f;
        out[1] = (float) Math.floor(y0) - 1f;
        out[2] = (float) Math.ceil(x1) + 1f;
        out[3] = (float) Math.ceil(y1) + 1f;
    }

    private final float[] planeBounds = new float[4];
    private final Matrix3f planeBack = new Matrix3f(), planeUnit = new Matrix3f();

    /**
     * A plane's picture over the bounds of where it shows, each pixel taken back into it. The picture covers the rect
     * given, in the plane's units, and the top-left {@code (shareX, shareY)} of its texture.
     */
    void project(Matrix3fc toDevice, CgGraphTexture picture, float left, float top, float width, float height,
                 float shareX, float shareY, float opacity) {
        CgCanvas cv = canvas;
        planeBounds(toDevice, left, top, width, height, planeBounds);
        float x0 = Math.max(planeBounds[0], cv.clipX0), y0 = Math.max(planeBounds[1], cv.clipY0);
        float x1 = Math.min(planeBounds[2], cv.clipX1), y1 = Math.min(planeBounds[3], cv.clipY1);
        if (!(x1 > x0 && y1 > y0)) return;

        // Pixel -> the plane's units -> the picture's 0..1
        Matrix3f back = planeBack.set(toDevice).invert();
        planeUnit.set(1f / width, 0f, 0f, 0f, 1f / height, 0f, -left / width, -top / height, 1f).mul(back, back);

        CgMaterialInstance instance = filterInstance(CgUiMaterials.project());
        instance.vec4("_Row0", back.m00(), back.m10(), back.m20(), shareX);
        instance.vec4("_Row1", back.m01(), back.m11(), back.m21(), shareY);
        instance.vec4("_Row2", back.m02(), back.m12(), back.m22(), opacity);
        cv.pass();
        float[] record = cv.clear();
        CgUiElements.fill(record, 0, CgUiElements.FILL_TEXTURE, 0xFFFFFFFF, 0f);
        CgUiElements.flag(record, 0, CgUiElements.FLAG_PREMULTIPLIED, true);
        CgUiElements.uv(record, 0, x0, y0, x1, y1);
        CgUiElements.rect(record, 0, x0, y0, x1, y1);
        cv.finish(cv.base, 1f);
        cv.element(instance, picture, null, cv.base, x0, y0, x1, y1);
    }

    /**
     * The innermost open layer glass here sees nothing behind, CSS's backdrop root: a kept layer being walked, or one
     * that is filtered. An index into the open layers; -1 for none.
     */
    int backdropRoot() {
        for (int i = count - 1; i >= 0; i--) if (stack[i].kept != null || !stack[i].filter.isNone()) return i;
        return -1;
    }

    /** {@code l}'s picture ready to be read, empty if nothing is drawn in it yet. */
    void readable(CgCanvasLayer l) {
        if (l.opened) return;
        place(l);
        canvas.recording.raster("canvas.layer.clear").color(l.texture, CgLoad.CLEAR).camera(l.lens).end();
        l.load = CgLoad.load();
    }

    /** Forgets open layers: a canvas begun again or abandoned with them open. */
    void drop() {
        for (int i = 0; i < count; i++) {
            stack[i].live = false;
            if (stack[i].kept != null) stack[i].kept.layer().invalidate();
        }
        count = 0;
        canvas.keptLayers.dropWalks();
    }
}
