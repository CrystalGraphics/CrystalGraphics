package com.crystalgraphics.api.canvas;

import org.joml.Vector4f;
import org.joml.Matrix4fc;
import com.crystalgraphics.render.draw.CgPassConstants;
import com.crystalgraphics.media.clock.CgMediaTimeline;
import org.joml.Matrix3fc;
import com.crystalgraphics.api.paint.effect.CgEffect;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.logging.Logger;
import java.util.function.Consumer;

import javax.annotation.Nullable;

import org.joml.Matrix4f;

import com.crystalgraphics.api.material.CgMaterialInterface;
import com.crystalgraphics.api.paint.CgPaint;
import com.crystalgraphics.api.paint.brush.CgBrush;
import com.crystalgraphics.api.paint.pattern.CgGrid;
import com.crystalgraphics.api.text.CgText;
import com.crystalgraphics.api.texture.CgSampler;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.media.image.CgImage;
import com.crystalgraphics.api.vector.CgCornerRadii;
import com.crystalgraphics.api.vector.CgStroke;
import com.crystalgraphics.api.vector.CgVectorPath;
import com.crystalgraphics.svg.SvgPicture;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.compute.ops.CgGpuOps;
import com.crystalgraphics.text.color.CgPaintKernel;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.render.CgFrameClock;
import com.crystalgraphics.render.CgRenderer;
import com.crystalgraphics.render.draw.CgDrawChunk;
import com.crystalgraphics.render.draw.CgInstanceKind;
import com.crystalgraphics.render.ui.effect.CgPictureFieldKernels;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.render.precache.CgPipelineList;
import com.crystalgraphics.render.ui.CgCanvasTables;
import com.crystalgraphics.render.ui.CgUiRecorder;
import com.crystalgraphics.render.ui.element.CgUiElements;
import com.crystalgraphics.render.ui.property.CgClipTree;
import com.crystalgraphics.render.ui.property.CgPalette;
import com.crystalgraphics.render.ui.property.CgSpatialTree;
import com.crystalgraphics.render.view.CgView;
import com.crystalgraphics.text.render.CgTextDraw;
import com.crystalgraphics.text.render.CgTextGamma;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;

/**
 * A 2D canvas for screens, HUDs and textures: rectangles filled by any paint, rounded, bordered and shadowed; images
 * and nine-slices; under a transform, opacity and clip stack. What it draws lands in a recording as batched element
 * draws, in paint order. Coordinates are logical pixels from the top-left corner, scaled to the target by its
 * {@link #scale}.
 *
 * <pre>{@code
 * CgCanvas canvas = frame.canvas();                                  // a HUD or screen stage's, in window pixels
 * canvas.fill(8, 8, 200, 40, 0xC0101418);                            // a flat rect
 * canvas.box(8, 56, 200, 40).fill(CgGradient.linear(90).stop(0, 0xFF3060FF).stop(1, 0xFF60C0FF))
 *       .radius(8).border(1, 0x40FFFFFF).shadow(CgShadow.of(0, 4, 12, 0x80000000)).draw();
 * canvas.image(CgBrush.sprite(sheet, "button"), 8, 104, 120, 24);    // a nine-slice from a sprite sheet
 * canvas.svg(SvgPicture.of("mymod:ui/icons/save.svg"), 8, 136, 16, 16);  // an icon, sharp at any size
 * try (CgCanvasLayer l = canvas.layer().opacity(0.5f)) { ... }        // a group faded as one picture
 * }</pre>
 *
 * <pre>{@code
 * canvas.save();
 * canvas.translate(cx, cy).rotate(angle).translate(-16, -16);
 * canvas.opacity(0.5f).clip(0, 0, 32, 32, CgCornerRadii.of(6));
 * canvas.image(icon, 0, 0, 32, 32);
 * canvas.restore();                                                  // transform, opacity and clip as before
 * }</pre>
 *
 * <ul>
 *   <li>Items keep paint order: a later item draws over an earlier one it overlaps. Items that overlap nothing between
 *       them draw in one call whatever their order.</li>
 *   <li>Axis-aligned edges snap to device pixels unless {@link #pixelSnap pixelSnap(false)}; rotated items antialias
 *       their edges instead.</li>
 *   <li>Colours are {@code 0xAARRGGBB}, straight alpha; {@link #intensity} raises them past 1 on an HDR target.</li>
 *   <li>One thread draws a canvas at a time; separate canvases record concurrently.</li>
 *   <li>Every {@link #save} needs its {@link #restore}; {@link #end} drops what is left on the stack.</li>
 * </ul>
 */
public final class CgCanvas {

    /** A save's fields: the affine, opacity, intensity, clip entry, clip rect and whether it is one, clip node, cull rect. */
    private static final int SAVED = 30;
    /** Minecraft's missing texture's magenta, with black in the other two quarters. */
    private static final int MISSING_MAGENTA = 0xFFF800F8;

    private static final Logger LOGGER = Logger.getLogger(CgCanvas.class.getName());

    // Its jobs, each holding the canvas: Skia's device to its SkCanvas
    final CgCanvasLayers layers = new CgCanvasLayers(this);
    final CgCanvasKeptLayers keptLayers = new CgCanvasKeptLayers(this);
    final CgCanvasPaths paths = new CgCanvasPaths(this);
    final CgCanvasSvg svg = new CgCanvasSvg(this);
    final CgCanvasBackdrop backdrop = new CgCanvasBackdrop(this);
    final CgCanvasBoxes boxes = new CgCanvasBoxes(this);
    final CgCanvasCurves curves = new CgCanvasCurves(this);
    final CgCanvasText text = new CgCanvasText(this);

    final CgUiRecorder recorder = new CgUiRecorder();
    /** The element record each item is written into before it lands. */
    final float[] record = new float[CgUiElements.FLOATS];
    private final CgCanvasBox box = new CgCanvasBox(this);
    private final Matrix4f pose = new Matrix4f();
    boolean linearTarget;
    /** Draws from the path atlas so far: a chunk holding one keeps the atlas's resets it was taken at. */
    long pathDraws;
    private final float[] bounds = new float[4], rect = new float[4], origin = new float[2];
    private final float[] noRadii = new float[4], clipRx = new float[4], clipRy = new float[4];

    @Nullable CgRecording recording;
    @Nullable CgGraphTexture target;
    private CgLoad load;
    CgCamera camera;
    /** What {@link #beginNow} records into, and whether {@link #end} executes it. */
    @Nullable private CgRecording nowRecording;
    private final CgCamera nowCamera = new CgCamera();
    private boolean executeAtEnd;
    private float targetHeight;
    private float scale = 1f;
    boolean snap = true;
    /** {@link #glyphTravel}'s, while {@link #travels}. */
    float ta = 1f, tb, tc, td = 1f, ttx, tty;
    boolean travels;
    /** Set while a picture draws: its small axis-aligned paths come from the path cache even off the pixel grid, filtered where they land. */
    boolean subpixelPaths;

    // The transform from logical units to the target's pixels: x' = a x + c y + tx, y' = b x + d y + ty
    float a = 1f, b, c, d = 1f, tx, ty;
    /** The effect node items are drawn in: 0, full opacity, unless a {@link #fader} is open. */
    int effect;
    float opacity = 1f, intensity = 1f;
    // The clip: its entry, and for culling and intersecting, its device rect where it is one at node 0
    int clip;
    private boolean clipIsRect = true;
    float clipX0 = -Float.MAX_VALUE, clipY0 = -Float.MAX_VALUE, clipX1 = Float.MAX_VALUE, clipY1 = Float.MAX_VALUE;
    int clipNode;

    /**
     * What can show, conservatively, in the base node's device units: the clips' bounds, carried into a translation
     * node and cut to a kept picture inside its walk. Apart from the clip rect, which a clip entry made inside a scroll
     * node must not take: the node moves with the viewport's rect left behind. @see #clipBounds
     */
    float cullX0, cullY0, cullX1, cullY1;
    // The spatial node of the transform now, made at the first item that needs one after it changed
    private int node;
    private boolean nodeStale;
    // The movable node items bake into ({@link #movable}), 0 for the target, and the clip it was opened under
    int base;
    private int clipBase;

    // A paint chunk being taken: what the tables held at its start, and the union of what it drew
    private boolean chunking;
    private int chunkClips, chunkNodes, chunkClip, chunkNode, chunkEffects, chunkEffect;
    private long chunkTextDraws, chunkDegraded, chunkLive, chunkPathDraws, chunkPlayback;
    private int chunkEpoch;
    private long chunkPasses;
    private float chunkX0, chunkY0, chunkX1, chunkY1;

    private float[] stack = new float[SAVED * 16];
    /** Pictures this recording asked for that held nothing yet: {@link #picturesPending}. */
    private int picturesPending;
    int depth;
    /** The save depth {@link #uncull} holds from; -1 outside one. */
    int unculled = -1;

    /**
     * What this canvas draws ahead of its first frame: the element under each blend it composites with, glass in every
     * set of its layers, and its layers' blur, spread and
     * colour-matrix kernels. {@code CgCanvasPrimitives.precache} calls it.
     */
    public static void precache(CgPipelineList list) {
        CgUiMaterials.precache(list);
        CgCanvasGlass.precache(list);
        list.kernels(() -> {
            CgGpuOps.precacheBlur(CgFormat.RGBA16_FLOAT);
            CgGpuOps.precacheBlurSkewed();
            CgGpuOps.precacheColorMatrix();
            CgGpuOps.precacheDilate();
            CgGpuOps.precacheShrink(CgFormat.RGBA16_FLOAT);
            CgPictureFieldKernels.precache();
            CgPaintKernel.precache();
        });
    }

    /** Forgets its shared materials at a context's teardown: the material registry frees them. Engine. */
    public static synchronized void releaseAll() {
        CgUiMaterials.releaseAll();
        CgCanvasGlass.release();
    }

    /**
     * Records later items into {@code target} in {@code recording}, seen through {@code camera} ({@code CgCamera.screen}
     * for a screen), at {@code scale} target pixels per logical pixel. The stack starts empty.
     */
    public CgCanvas begin(CgRecording recording, CgGraphTexture target, CgLoad load, CgCamera camera, float scale) {
        end();
        backdrop.beginTurn();
        recorder.paintings(null);
        this.recording = Objects.requireNonNull(recording, "recording");
        this.target = Objects.requireNonNull(target, "target");
        this.load = Objects.requireNonNull(load, "load");
        this.camera = Objects.requireNonNull(camera, "camera");
        this.targetHeight = camera.height();
        this.scale = scale;
        a = scale;
        d = scale;
        b = c = tx = ty = 0f;
        opacity = intensity = 1f;
        linearTarget = false;
        recorder.scene(null, null);
        snap = true;
        glyphTravel(1f, 0f, 0f, 1f, 0f, 0f);
        resetClip();
        cullX0 = cullY0 = 0f;
        cullX1 = camera.width();
        cullY1 = camera.height();
        node = 0;
        nodeStale = false;
        effect = 0;
        layers.beginTurn();
        paths.begin();
        keptLayers.sweep();
        picturesPending = 0;
        nextChange = Double.POSITIVE_INFINITY;
        return this;
    }

    /**
     * How many pictures this recording asked for that held nothing yet: each will show from a later frame. What a
     * screen holds its first frame on until its content can draw (Chromium's paint holding).
     *
     * <pre>{@code
     * paint(canvas);
     * boolean complete = canvas.picturesPending() == 0;
     * }</pre>
     */
    /**
     * What is drawn from here is tested against {@code depth} and never writes it: for 3D strokes
     * ({@link CgCanvasSpline#line(float, float, float, float, float, float)}) over a scene. Before the first draw.
     *
     * @param constants the pass's camera and time where a stage firing's own are wanted, else null for the canvas's
     */
    public CgCanvas depth(CgGraphTexture depth, @Nullable CgPassConstants constants) {
        recorder.scene(Objects.requireNonNull(depth, "depth"), constants);
        return this;
    }

    /** As {@link #depth(CgGraphTexture, CgPassConstants)}, under the canvas's camera. */
    public CgCanvas depth(CgGraphTexture depth) {
        return depth(depth, null);
    }

    /**
     * What is drawn from here writes the scene's depth as it is tested: it blocks what is drawn behind it later, as a
     * solid surface does. After {@link #depth}.
     *
     * <pre>{@code
     * canvas.begin(recording, frame.target(), CgLoad.load(), camera, 1f).depth(frame.depth()).writesDepth();
     * }</pre>
     */
    public CgCanvas writesDepth() {
        recorder.writesDepth(true);
        return this;
    }

    /** The pass's constants without a depth: a firing's own camera, for 3D strokes drawn over everything. */
    public CgCanvas constants(CgPassConstants constants) {
        recorder.scene(null, Objects.requireNonNull(constants, "constants"));
        return this;
    }

    /** The target holds linear light: 3D strokes write their colours so. */
    public CgCanvas linearTarget() {
        linearTarget = true;
        return this;
    }

    public int picturesPending() {
        return picturesPending;
    }

    /**
     * Records later items over the current target ({@code CgExecutor.into}), in its pixels, and draws them at
     * {@link #end}: a canvas outside any stage, as a loading screen or a host's own overlay draws. Render thread, inside
     * a frame and a current target.
     *
     * <pre>{@code
     * CgCanvas canvas = new CgCanvas();                  // held, reused each frame
     * canvas.beginNow(width, height);
     * canvas.fill(0, 0, width, height, 0x80000000);
     * canvas.end();                                      // drawn here
     * }</pre>
     *
     * <ul>
     *   <li>Inside a stage's turn, draw on {@code frame.canvas()} instead: it lands in paint order with the rest of the
     *       frame.</li>
     * </ul>
     */
    public CgCanvas beginNow(int width, int height) {
        end();
        if (nowRecording == null) nowRecording = new CgRecording();
        nowRecording.reset();
        begin(nowRecording, CgGraphTexture.current(), CgLoad.load(),
                nowCamera.screenLens(width, height).time(CgFrameClock.seconds()), 1f);
        executeAtEnd = true;
        return this;
    }

    /** Lands everything drawn and records nowhere until the next {@link #begin}; after {@link #beginNow}, draws it. */
    public void end() {
        if (layers.count > 0) {
            // Not thrown: a turn ends in a finally, and an exception thrown inside the layer is the one to see
            LOGGER.warning("a canvas ended with " + layers.count + " layer(s) open: their drawing is dropped (close every"
                    + " layer; try-with-resources does)");
            layers.drop();
            recorder.abandon();
        }
        recorder.end();
        CgRecording drawn = executeAtEnd ? recording : null;
        executeAtEnd = false;
        recording = null;
        target = null;
        depth = 0;
        unculled = -1;
        if (drawn != null) CgRenderer.executeNow(drawn);
    }

    /** Drops what is drawn and not landed, and records nowhere: its recording is being discarded. */
    public void abandon() {
        layers.abandon();
        recorder.abandon();
        paths.abandon();
        recording = null;
        target = null;
        chunking = false;
        executeAtEnd = false;
        depth = 0;
        unculled = -1;
    }

    /**
     * Names who draws from here on, for a trace: each pass opened meanwhile is timed as {@code gpu:ui <owner> <size>}
     * while {@code crystalgraphics.gpu.passes} is on. Answers who drew before, to be given back; null for nobody.
     *
     * <pre>{@code
     * String outer = canvas.traceOwner("minimap");
     * drawMinimap(canvas);
     * canvas.traceOwner(outer);
     * }</pre>
     */
    @Nullable
    public String traceOwner(@Nullable String owner) {
        String outer = recorder.traceOwner;
        recorder.traceOwner = owner;
        return outer;
    }

    /** Lands what is drawn; a later item opens a new pass after whatever is recorded between. */
    public void endPass() {
        recorder.end();
    }

    /** A pass open on the target, or on the innermost layer's picture. */
    void pass() {
        if (recorder.recording()) return;
        if (layers.count > 0) {
            CgCanvasLayer top = layers.top();
            if (!top.opened) layers.place(top);
            recorder.begin(recording, top.texture, top.load, top.lens);
            recorder.view(top.outerBase, top.ownerX + top.x0, top.ownerY + top.y0);
            recorder.layered(true);
            top.load = CgLoad.load();
            return;
        }
        recorder.begin(recording, target, load, camera);
        load = CgLoad.load();
    }

    /** Whether it records anywhere. */
    public boolean recording() {
        return recording != null;
    }

    /** Target pixels per logical pixel. */
    public float scale() {
        return scale;
    }

    // ── State ──────────────────────────────────────────────────────────

    /**
     * Records later items as paintings for a scene: nothing lands in a pass, each finished chunk is handed to
     * {@code into}, to be placed among the scene's translucent draws ({@code CgDrawCommands.painted}). Draw on a
     * {@link #plane} only. Ended by {@link #end}.
     *
     * <pre>{@code
     * canvas.beginPaintings(frame.recording(), frame.target(), frame.camera(), chunk -> commands.painted(chunk, key));
     * canvas.save();
     * canvas.plane(toWorld);
     * canvas.box(0, 0, 200, 100).fill(0xC0101418).radius(12).draw();
     * canvas.restore();
     * canvas.end();
     * }</pre>
     *
     * <ul>
     *   <li>Its draws are depth-tested against the scene and never write it.</li>
     *   <li>Layers, backdrop filters and blend modes have no form here, and throw.</li>
     * </ul>
     */
    public CgCanvas beginPaintings(CgRecording recording, CgGraphTexture target, CgCamera camera,
                                   Consumer<CgDrawChunk> into) {
        begin(recording, target, CgLoad.load(), camera, 1f);
        recorder.paintings(Objects.requireNonNull(into, "into"));
        return this;
    }

    /**
     * Whether later paintings are drawn over everything rather than tested against the scene's depth. Before an item;
     * after {@link #beginPaintings}.
     */
    public CgCanvas paintingsOverAll(boolean over) {
        recorder.overAll(over);
        return this;
    }

    private final Matrix4f planed = new Matrix4f();

    /**
     * Stands later items on a plane in the world until the matching {@link #restore}: {@code toWorld} carries the
     * plane's own units, x right and y down, into the space the camera sees. Every 2D call keeps working in those
     * units, under a transform and a clip stack of their own. Between {@link #save} and {@code restore}.
     *
     * <pre>{@code
     * // 100 units a block, facing +z, its top-left at (x, y, z)
     * canvas.save();
     * canvas.plane(new Matrix4f().translation(x, y, z).scale(0.01f, -0.01f, 0.01f));
     * canvas.box(0, 0, 200, 100).fill(0xC0101418).draw();
     * canvas.restore();
     * }</pre>
     *
     * <ul>
     *   <li>Clips from before it do not reach it, and nothing on it snaps to pixels.</li>
     *   <li>A layer on it is a flat picture at the plane's raster, its composite tilted; one with no rect needs a
     *       clip rect to bound it.</li>
     * </ul>
     */
    public CgCanvas plane(Matrix4fc toWorld) {
        return plane(toWorld, 1f);
    }

    /**
     * {@link #plane(Matrix4fc)}, rasterised at {@code raster} pixels a plane unit: what paths and pictures are made at,
     * for a painting that stands larger or smaller on screen than its own units.
     *
     * <pre>{@code
     * canvas.plane(toWorld, 2f);     // twice as fine: a sign seen close
     * }</pre>
     */
    public CgCanvas plane(Matrix4fc toWorld, float raster) {
        if (recording == null) throw new IllegalStateException("a plane on a canvas that records nowhere");
        int n = CgCanvasTables.of(recording).spatial().addPlane(planed.set(toWorld).scale(1f / raster, 1f / raster, 1f));
        a = d = raster;
        b = c = tx = ty = 0f;
        base = n;
        nodeStale = true;
        clip = 0;
        clipBase = 0;
        clipIsRect = true;
        clipNode = n;
        clipX0 = clipY0 = -Float.MAX_VALUE;
        clipX1 = clipY1 = Float.MAX_VALUE;
        cullX0 = cullY0 = -Float.MAX_VALUE;
        cullX1 = cullY1 = Float.MAX_VALUE;
        snap = false;
        return this;
    }

    /** Refuses what a plane has no form for: the painting is made as a picture instead. */
    void requireFlat(String what) {
        if (onPlane()) throw new CgNotOnPlane(what);
    }

    /** Whether items now stand on a plane in the world. */
    boolean onPlane() {
        return base != 0 && CgCanvasTables.of(recording).spatial().plane(base) != 0;
    }

    /* Where a point of the plane now stood on shows in a target of width x height, y down; false behind the eye */
    boolean onScreen(float x, float y, int width, int height, float[] out) {
        shows.set(x, y, 0f, 1f).mul(planed);
        camera.view().transform(shows);
        camera.projection().transform(shows);
        if (shows.w <= 1e-4f) return false;
        out[0] = (shows.x / shows.w * 0.5f + 0.5f) * width;
        out[1] = (0.5f - shows.y / shows.w * 0.5f) * height;
        return true;
    }

    private final Vector4f shows = new Vector4f();

    /* A painting has one pass it does not own: no layer of it can be composited there */
    private void requirePass(String what) {
        if (recorder.painting()) requireFlat(what);
    }

    /** Pushes the transform, opacity, intensity, clip, pixel snapping and glyph shift; {@link #restore} pops them. */
    public CgCanvas save() {
        if ((depth + 1) * SAVED > stack.length) stack = Arrays.copyOf(stack, stack.length * 2);
        int o = depth++ * SAVED;
        stack[o] = a;
        stack[o + 1] = b;
        stack[o + 2] = c;
        stack[o + 3] = d;
        stack[o + 4] = tx;
        stack[o + 5] = ty;
        stack[o + 6] = opacity;
        stack[o + 7] = intensity;
        stack[o + 8] = Float.intBitsToFloat(clip);
        stack[o + 9] = clipX0;
        stack[o + 10] = clipY0;
        stack[o + 11] = clipX1;
        stack[o + 12] = clipY1;
        stack[o + 13] = clipIsRect ? 1f : 0f;
        stack[o + 14] = Float.intBitsToFloat(clipNode);
        stack[o + 15] = Float.intBitsToFloat(base);
        stack[o + 16] = Float.intBitsToFloat(clipBase);
        stack[o + 17] = snap ? 1f : 0f;
        stack[o + 18] = Float.intBitsToFloat(effect);
        stack[o + 19] = cullX0;
        stack[o + 20] = cullY0;
        stack[o + 21] = cullX1;
        stack[o + 22] = cullY1;
        stack[o + 23] = ta;
        stack[o + 24] = tb;
        stack[o + 25] = tc;
        stack[o + 26] = td;
        stack[o + 27] = ttx;
        stack[o + 28] = tty;
        stack[o + 29] = travels ? 1f : 0f;
        return this;
    }

    /** Pops what the matching {@link #save} pushed. */
    public CgCanvas restore() {
        if (depth == 0) throw new IllegalStateException("restore() without a save()");
        while (layers.count > 0 && layers.top().clips && depth == layers.top().saveDepth && !layers.closing) {
            layers.close(layers.top());
        }
        if (depth == 0) throw new IllegalStateException("restore() without a save()");
        if (layers.count > 0 && depth == layers.top().saveDepth && layers.top().live && !layers.closing) {
            throw new IllegalStateException("restore() past an open layer's opening: close the layer first");
        }
        int o = --depth * SAVED;
        if (unculled > depth) unculled = -1;
        boolean moved = a != stack[o] || b != stack[o + 1] || c != stack[o + 2] || d != stack[o + 3]
                || tx != stack[o + 4] || ty != stack[o + 5];
        a = stack[o];
        b = stack[o + 1];
        c = stack[o + 2];
        d = stack[o + 3];
        tx = stack[o + 4];
        ty = stack[o + 5];
        if (moved) nodeStale = true;
        opacity = stack[o + 6];
        intensity = stack[o + 7];
        clip = Float.floatToRawIntBits(stack[o + 8]);
        clipX0 = stack[o + 9];
        clipY0 = stack[o + 10];
        clipX1 = stack[o + 11];
        clipY1 = stack[o + 12];
        clipIsRect = stack[o + 13] != 0f;
        clipNode = Float.floatToRawIntBits(stack[o + 14]);
        int savedBase = Float.floatToRawIntBits(stack[o + 15]);
        if (savedBase != base) nodeStale = true;
        base = savedBase;
        clipBase = Float.floatToRawIntBits(stack[o + 16]);
        snap = stack[o + 17] != 0f;
        effect = Float.floatToRawIntBits(stack[o + 18]);
        cullX0 = stack[o + 19];
        cullY0 = stack[o + 20];
        cullX1 = stack[o + 21];
        cullY1 = stack[o + 22];
        ta = stack[o + 23];
        tb = stack[o + 24];
        tc = stack[o + 25];
        td = stack[o + 26];
        ttx = stack[o + 27];
        tty = stack[o + 28];
        travels = stack[o + 29] != 0f;
        return this;
    }

    /** Moves later items by {@code (x, y)}. */
    public CgCanvas translate(float x, float y) {
        if (x == 0f && y == 0f) return this;
        tx += a * x + c * y;
        ty += b * x + d * y;
        nodeStale = true;
        return this;
    }

    /** Scales later items about the origin. */
    public CgCanvas scale(float sx, float sy) {
        a *= sx;
        b *= sx;
        c *= sy;
        d *= sy;
        nodeStale = true;
        return this;
    }

    /** Rotates later items about the origin, clockwise on the screen, by {@code degrees}. */
    public CgCanvas rotate(float degrees) {
        double r = Math.toRadians(degrees);
        float cos = (float) Math.cos(r), sin = (float) Math.sin(r);
        return concat(cos, sin, -sin, cos, 0f, 0f);
    }

    /** Applies the affine {@code x' = m00 x + m01 y + m02, y' = m10 x + m11 y + m12} before the transform now. */
    public CgCanvas concat(float m00, float m10, float m01, float m11, float m02, float m12) {
        float na = a * m00 + c * m10, nb = b * m00 + d * m10;
        float nc = a * m01 + c * m11, nd = b * m01 + d * m11;
        tx += a * m02 + c * m12;
        ty += b * m02 + d * m12;
        a = na;
        b = nb;
        c = nc;
        d = nd;
        nodeStale = true;
        return this;
    }

    /**
     * Replaces the transform with {@code x' = m00 x + m01 y + m02, y' = m10 x + m11 y + m12}, in the space of the node
     * drawn in (the canvas's own, or the innermost {@link #movable}'s): Canvas 2D's {@code setTransform}. For a caller
     * that computes each item's whole transform, as a box tree does from its boxes' {@code localToWorld}.
     *
     * <pre>{@code
     * canvas.save().setTransform(base.m00(), base.m01(), base.m10(), base.m11(), base.m30(), base.m31());
     * paintBox(canvas);
     * canvas.restore();
     * }</pre>
     */
    public CgCanvas setTransform(float m00, float m10, float m01, float m11, float m02, float m12) {
        if (a != m00 || b != m10 || c != m01 || d != m11 || tx != m02 || ty != m12) nodeStale = true;
        a = m00;
        b = m10;
        c = m01;
        d = m11;
        tx = m02;
        ty = m12;
        return this;
    }

    /** The opacity later items are drawn at: the product of every {@link #opacity(float)} in force. */
    public float currentOpacity() {
        return opacity;
    }

    /** Multiplies later items' opacity by {@code f}, 0..1. */
    public CgCanvas opacity(float f) {
        opacity *= Math.max(0f, Math.min(1f, f));
        return this;
    }

    /** Multiplies later items' colour by {@code f}: past 1 on an HDR target, as an emissive UI. */
    public CgCanvas intensity(float f) {
        intensity *= Math.max(0f, f);
        return this;
    }

    /** Whether axis-aligned edges snap to device pixels; on by default. */
    public CgCanvas pixelSnap(boolean on) {
        snap = on;
        return this;
    }

    /** Whether {@link #pixelSnap(boolean)} is on now. */
    public boolean pixelSnap() {
        return snap;
    }

    /**
     * Says later text is drawn moved from where it rests, by this transform of target pixels ({@code x' = a x + c y +
     * tx}, {@code y' = b x + d y + ty}): its glyphs are sized and snapped where they rest, then moved, rotated and
     * scaled whole. Text being animated travels between pixels, keeps one raster size and arrives without a jump,
     * whatever place it rests at. Replaces what an outer {@link #save} said.
     *
     * <pre>{@code
     * canvas.save().translate(restX + slide, y);
     * canvas.glyphTravel(1, 0, 0, 1, slide, 0);
     * canvas.text(title, 0, 0);
     * canvas.restore();
     *
     * // Growing about (cx, cy): the transform draws it large, the travel says that is not where it rests
     * canvas.save().translate(cx, cy).scale(s, s).translate(-cx, -cy);
     * canvas.glyphTravel(s, 0, 0, s, cx - s * cx, cy - s * cy);
     * }</pre>
     *
     * <ul>
     *   <li>The transform now is still where the text is drawn; this only says how much of it is travel.</li>
     *   <li>A travel that cannot be undone (a scale of zero) is ignored. {@link #pixelSnap} is the boxes' own.</li>
     * </ul>
     */
    public CgCanvas glyphTravel(float a, float b, float c, float d, float tx, float ty) {
        travels = (a != 1f || b != 0f || c != 0f || d != 1f || tx != 0f || ty != 0f) && Math.abs(a * d - b * c) > 1e-6f;
        ta = travels ? a : 1f;
        tb = travels ? b : 0f;
        tc = travels ? c : 0f;
        td = travels ? d : 1f;
        ttx = travels ? tx : 0f;
        tty = travels ? ty : 0f;
        return this;
    }

    /** Clips later items to a rect, intersected with the clip now. */
    public CgCanvas clip(float x, float y, float w, float h) {
        return clip(x, y, w, h, null);
    }

    /**
     * Clips later items to a rounded rect, intersected with the clip now. One whose intersection with it is a rounded
     * rect too, as a card's in a panel is, costs nothing. The others nest, and past what a draw carries
     * ({@link CgClipTree#MAX_DEPTH}) become a mask layer over the shape, closed by
     * the {@link #restore} that pops the level: inside a {@code save()}, as every clip should be.
     */
    public CgCanvas clip(float x, float y, float w, float h, @Nullable CgCornerRadii radii) {
        boolean rounded = radii != null && !radii.isNone();
        if (!rounded && axisAligned() && clipNode == base && clipIsRect) {
            // Square clips at node 0 intersect on the CPU rather than nest: deep scroll panes cost no depth
            float x0 = Math.max(clipX0, deviceX(x)), y0 = Math.max(clipY0, deviceY(y));
            float x1 = Math.min(clipX1, deviceX(x + w)), y1 = Math.min(clipY1, deviceY(y + h));
            clipX0 = x0;
            clipY0 = y0;
            clipX1 = Math.max(x0, x1);
            clipY1 = Math.max(y0, y1);
            cull(clipX0, clipY0, clipX1, clipY1);
            pose.identity();
            int entry = CgCanvasTables.of(recording).clips().add(clipBase, base, pose, targetHeight, clipX0, clipY0, clipX1, clipY1, noRadii,
                    noRadii, null);
            if (entry > 0) clip = entry;
            return this;
        }
        int at = spatial();
        float x0 = x, y0 = y, x1 = x + w, y1 = y + h;
        if (at == base) {
            x0 = deviceX(x);
            y0 = deviceY(y);
            x1 = deviceX(x + w);
            y1 = deviceY(y + h);
        }
        float k = at == base ? Math.abs(a) : 1f, kv = at == base ? Math.abs(d) : 1f;
        if (rounded) {
            CgCornerRadii fit = radii.fitted(w, h);
            clipRx[0] = fit.topLeftX() * k;
            clipRx[1] = fit.topRightX() * k;
            clipRx[2] = fit.bottomRightX() * k;
            clipRx[3] = fit.bottomLeftX() * k;
            clipRy[0] = fit.topLeftY() * kv;
            clipRy[1] = fit.topRightY() * kv;
            clipRy[2] = fit.bottomRightY() * kv;
            clipRy[3] = fit.bottomLeftY() * kv;
            for (int corner = 0; corner < 4 && fit.cuts() != 0; corner++) {
                float sign = CgUiElements.sign(fit, 1 << corner);
                clipRx[corner] *= sign;
                clipRy[corner] *= sign;
            }
        }
        // In a chunk, only with its own: replayed, the ones around it may be others
        int entry = CgCanvasTables.of(recording).clips().addJoined(clip, chunking ? chunkClips : 1, at, targetHeight, x0, y0, x1, y1,
                rounded ? clipRx : noRadii, rounded ? clipRy : noRadii);
        if (entry < 0) {
            // Deeper than a draw carries: a mask layer over the shape, which composites under the clips outside
            if (depth == 0) {
                throw new IllegalStateException("clips nest at most " + CgClipTree.MAX_DEPTH
                        + " deep past their square intersections outside a save()");
            }
            CgVectorPath.Builder shape = CgVectorPath.builder();
            return clip((rounded ? shape.addRoundRect(x, y, w, h, radii) : shape.addRect(x, y, w, h)).build());
        }
        clip = entry;
        clipIsRect = false;
        clipNode = at;
        if (at == base) {
            clipX0 = Math.max(clipX0, x0);
            clipY0 = Math.max(clipY0, y0);
            clipX1 = Math.min(clipX1, x1);
            clipY1 = Math.min(clipY1, y1);
            cull(x0, y0, x1, y1);
        }
        return this;
    }

    /** Cuts the cull rect to {@code (x0, y0)-(x1, y1)} in the base node's device units. */
    void cull(float x0, float y0, float x1, float y1) {
        cullX0 = Math.max(cullX0, x0);
        cullY0 = Math.max(cullY0, y0);
        cullX1 = Math.max(cullX0, Math.min(cullX1, x1));
        cullY1 = Math.max(cullY0, Math.min(cullY1, y1));
    }

    /**
     * Stops culling to what shows until the matching {@link #restore}, for what a compositor moves without a new
     * recording: what is recorded is kept whole, so moving it onto the screen shows all of it. Clips still apply.
     *
     * <pre>{@code
     * canvas.save();
     * canvas.translate(0, slideY).movable();   // half off the screen now, slid fully on by a replay
     * canvas.uncull();
     * paintBar(canvas);
     * canvas.restore();
     * }</pre>
     */
    public CgCanvas uncull() {
        cullX0 = cullY0 = -Float.MAX_VALUE;
        cullX1 = cullY1 = Float.MAX_VALUE;
        if (unculled < 0) unculled = depth;
        return this;
    }

    /**
     * What can show of what is drawn now, conservatively, into {@code out} as {@code x0, y0, x1, y1}: the clips' and
     * the target's bounds in the device units of the node drawn in (the canvas's own, or the innermost
     * {@link #movable}'s). Skia's {@code getDeviceClipBounds}: what a caller culls a subtree against before drawing it.
     *
     * <pre>{@code
     * float[] can = canvas.clipBounds(new float[4]);
     * if (inkX1 <= can[0] || inkY1 <= can[1] || inkX0 >= can[2] || inkY0 >= can[3]) return;   // nothing would show
     * }</pre>
     *
     * <ul>
     *   <li>Inside a {@link #kept} walk, the walk's picture: a held picture keeps what is off the target.</li>
     *   <li>Under a scroll node, the bounds as recorded: drawing culled by them is missing if the node later moves
     *       without a new recording.</li>
     * </ul>
     */
    public float[] clipBounds(float[] out) {
        out[0] = cullX0;
        out[1] = cullY0;
        out[2] = cullX1;
        out[3] = cullY1;
        return out;
    }

    /**
     * Clips later items to {@code path}'s inside, antialiased at any transform, until the {@link #restore} that pops the
     * level it is made at: a mask layer over the path's bounds, so call it inside a {@link #save}.
     *
     * <pre>{@code
     * canvas.save().clip(CgVectorPath.builder().addCircle(32, 32, 32).build());
     * canvas.image(avatar, 0, 0, 64, 64);
     * canvas.restore();                                  // the clip's layer composites here
     * }</pre>
     *
     * @throws IllegalStateException outside a {@code save()}: nothing would close it
     */
    public CgCanvas clip(CgVectorPath path) {
        Objects.requireNonNull(path, "path");
        if (depth == 0) throw new IllegalStateException("clip(path) closes at a restore(): call it inside a save()");
        CgCanvasLayer l = layers.open(path.minX(), path.minY(), path.maxX() - path.minX(), path.maxY() - path.minY());
        l.mask(path);
        l.clips = true;
        return this;
    }

    /**
     * Opens a movable spatial node at the transform now and answers its id: what later items are positioned in until
     * the matching {@link #restore}. A sealed frame moves it by its values, with nothing recorded again
     * ({@code frame.values().translate(node, dx, dy)}); batching treats what is inside apart from what is outside.
     *
     * <pre>{@code
     * canvas.save();
     * int scroller = canvas.translate(0, -scrollY).movable();   // a scroll the compositor moves
     * paintRows(canvas);
     * canvas.restore();
     * }</pre>
     */
    public int movable() {
        return movable(1f, 0f, 0f, 1f, 0f, 0f);
    }

    /**
     * As {@link #movable()}, the node carrying the transform now followed by the affine
     * {@code x' = m00 x + m01 y + m02, y' = m10 x + m11 y + m12}: an animated transform a replay sets again with
     * {@link #moved}, nothing drawn.
     *
     * <pre>{@code
     * canvas.save();
     * int spin = canvas.movable(cos, sin, -sin, cos, 0, 0);    // recorded once, in a chunk
     * paintBadge(canvas);
     * canvas.restore();
     * // a later frame: canvas.replay(kept); canvas.save(); canvas.moved(kept.node(spin), cos2, sin2, -sin2, cos2, 0, 0); ...
     * }</pre>
     *
     * <ul>
     *   <li>An axis-aligned scale now stays baked into what is drawn inside, so text is rasterised at it; the node
     *       carries the rest. A replay must begin under the same scale.</li>
     * </ul>
     */
    public int movable(float m00, float m10, float m01, float m11, float m02, float m12) {
        if (recording == null) throw new IllegalStateException("a movable node on a canvas that records nowhere");
        int n = CgCanvasTables.of(recording).spatial().add(base, 1f, 0f, 0f, 1f, 0f, 0f, true);
        enterNode(n, m00, m10, m01, m11, m02, m12);
        base = n;
        nodeStale = true;
        clipBase = clip;
        clipIsRect = true;
        clipNode = n;
        clipX0 = clipY0 = -Float.MAX_VALUE;
        clipX1 = clipY1 = Float.MAX_VALUE;
        cullInto(n);
        return n;
    }

    /**
     * Draws later items in {@code node} again, a node {@link #movable} opened this frame under the node drawn in now,
     * until the matching {@link #restore}: one scroll's content split by children that hold still, as a table's
     * header between its rows. The transform is left as it is: set it in the node's space.
     *
     * <pre>{@code
     * canvas.save();
     * int content = canvas.translate(0, -scrollY).movable();
     * paintRows(canvas, 0, 20);
     * canvas.restore();
     * paintHeader(canvas);                         // holds still
     * canvas.save();
     * canvas.enter(content);
     * paintRows(canvas, 20, 40);                   // scrolls with the first rows
     * canvas.restore();
     * }</pre>
     *
     * @throws IllegalArgumentException for a node that is not movable, or was opened under another
     */
    public CgCanvas enter(int node) {
        if (recording == null) throw new IllegalStateException("entering a node on a canvas that records nowhere");
        CgSpatialTree tree = CgCanvasTables.of(recording).spatial();
        if (node <= 0 || node >= tree.count() || !tree.movable(node) || tree.parent(node) != base) {
            throw new IllegalArgumentException("spatial node " + node + " is not a movable node opened under node " + base);
        }
        base = node;
        nodeStale = true;
        clipBase = clip;
        clipIsRect = true;
        clipNode = node;
        clipX0 = clipY0 = -Float.MAX_VALUE;
        clipX1 = clipY1 = Float.MAX_VALUE;
        cullInto(node);
        return this;
    }

    /** The cull rect carried into node {@code n}'s space: through a translation, else the whole plane. */
    private void cullInto(int n) {
        CgSpatialTree tree = CgCanvasTables.of(recording).spatial();
        if (tree.local(n, 0) == 1f && tree.local(n, 1) == 0f && tree.local(n, 2) == 0f && tree.local(n, 3) == 1f) {
            float dx = tree.local(n, 4), dy = tree.local(n, 5);
            cullX0 -= dx;
            cullY0 -= dy;
            cullX1 -= dx;
            cullY1 -= dy;
        } else {
            cullX0 = cullY0 = -Float.MAX_VALUE;
            cullX1 = cullY1 = Float.MAX_VALUE;
        }
    }

    // ── Layers ─────────────────────────────────────────────────────────

    /**
     * Opens a layer over the live clip: what is drawn until it closes lands in a picture of its own, composited as one.
     * Set it up (opacity, filter, mask) before drawing in it. @see CgCanvasLayer
     */
    public CgCanvasLayer layer() {
        requirePass("a layer");
        return layers.open(Float.NaN, 0f, 0f, 0f);
    }

    /** As {@link #layer()}, its picture bounded by a rect in the units now, grown by its filter's reach. */
    public CgCanvasLayer layer(float x, float y, float w, float h) {
        if (!(w >= 0f && h >= 0f)) throw new IllegalArgumentException("a layer of " + w + " x " + h);
        requirePass("a layer");
        return layers.open(x, y, w, h);
    }

    /**
     * A layer whose picture is taken square to its rect, however the canvas is turned or sheared, and turned back as it
     * composites: what {@link #layer(float, float, float, float)} cannot give a filter that works along the content, such
     * as a squeeze toward one end or a blur down a turned word. UMG's retainer box does this.
     *
     * <pre>{@code
     * canvas.rotate(20);
     * try (CgCanvasLayer word = canvas.flatLayer(0, 0, w, h).filter(CgFilter.material(taper))) {
     *     canvas.text(COMBO, 0, 0);          // the taper sees it unturned
     * }
     * }</pre>
     *
     * <ul>
     *   <li>The same as {@link #layer(float, float, float, float)} under a transform that only moves and scales.</li>
     *   <li>The whole rect is drawn, clipped or not, and the clip outside applies as it composites.</li>
     * </ul>
     */
    public CgCanvasLayer flatLayer(float x, float y, float w, float h) {
        if (!(w >= 0f && h >= 0f)) throw new IllegalArgumentException("a layer of " + w + " x " + h);
        return layers.openFlat(x, y, w, h);
    }

    /**
     * A layer drawn flat and shown through a perspective: CSS's 3D {@code transform} on a group. What is drawn in it is
     * in the units now; {@code placement} says where each of those points shows, as {@code (X, Y, W) = placement (x, y,
     * 1)}, at {@code (X / W, Y / W)} under the transform now.
     *
     * <pre>{@code
     * Matrix3f turned = new Matrix3f();           // a card turned about its middle, seen from 600 units away
     * ...
     * try (CgCanvasLayer card = canvas.projectedLayer(0, 0, w, h, turned)) {
     *     drawCard(canvas);
     * }
     * }</pre>
     *
     * <ul>
     *   <li>Only the rect is kept: draw nothing outside it that should show.</li>
     *   <li>Where {@code W} is not positive the picture is behind the eye, and not shown.</li>
     *   <li>Only what can show of it is drawn, at the resolution its largest side shows at, up to four times the
     *       transform's: a floor running past the target costs about what the target does.</li>
     * </ul>
     */
    public CgCanvasLayer projectedLayer(float x, float y, float w, float h, Matrix3fc placement) {
        if (!(w >= 0f && h >= 0f)) throw new IllegalArgumentException("a layer of " + w + " x " + h);
        return layers.openProjected(x, y, w, h, placement);
    }

    // ── Kept layers ────────────────────────────────────────────────────

    /**
     * Walks {@code kept} over a rect in the units now, composited when the walk closes: drawn when {@code revision} or
     * its device size changed since the last walk, else held and nothing recorded for it. @see CgKeptLayer
     */
    public CgKeptLayer.Walk kept(CgKeptLayer kept, float x, float y, float w, float h, long revision) {
        listRefuse();
        return keptLayers.walk(kept, x, y, w, h, revision);
    }

    /**
     * As {@link #projectedLayer}, its flat picture kept across frames: a card, a floor or a sign in perspective whose
     * contents rarely change. Turning it draws nothing again; a new {@code revision}, another part of it coming into
     * view and a nearer look do.
     *
     * <pre>{@code
     * static final CgKeptLayer CARD = new CgKeptLayer();                     // once, kept
     *
     * try (CgKeptLayer.Walk walk = canvas.kept(CARD, 0, 0, w, h, turned, revision)) {
     *     if (walk != null && walk.draws()) drawCard(canvas);                // in the card's own flat units
     * }
     * }</pre>
     *
     * <ul>
     *   <li>Null where none of it can show: past the clip, behind the eye, or empty.</li>
     *   <li>Draw all of the rect on a walk that draws: which part of it can show is the canvas's to work out.</li>
     *   <li>For contents that change every frame use {@link #projectedLayer}, which keeps no texture.</li>
     * </ul>
     */
    @Nullable
    public CgKeptLayer.Walk kept(CgKeptLayer kept, float x, float y, float w, float h, Matrix3fc placement, long revision) {
        listRefuse();
        return keptLayers.walk(kept, x, y, w, h, placement, revision);
    }

    /**
     * {@code kept}'s picture over a rect in the units now, as last drawn: a preview. Nothing when it holds none.
     *
     * <pre>{@code
     * canvas.picture(WINDOW, x, y, 320, 200);
     * }</pre>
     */
    public CgCanvas picture(CgKeptLayer kept, float x, float y, float w, float h) {
        return picture(kept, 0f, 0f, kept.pictureWidth(), kept.pictureHeight(), x, y, w, h);
    }

    /**
     * Part of {@code kept}'s picture, {@code (sx, sy, sw, sh)} in its device pixels from its top-left, over a rect in the
     * units now: Canvas 2D's nine-argument {@code drawImage}. A window's border box without the shadow its picture holds.
     *
     * <pre>{@code
     * canvas.picture(WINDOW, 12, 12, 640, 400, x, y, 320, 200);
     * }</pre>
     */
    public CgCanvas picture(CgKeptLayer kept, float sx, float sy, float sw, float sh, float x, float y, float w, float h) {
        listRefuse();
        keptLayers.picture(kept, sx, sy, sw, sh, x, y, w, h);
        return this;
    }

    /**
     * {@code picture} over a rect in the units now, premultiplied, asked for at the rect's device size: an item's icon,
     * an entity Minecraft draws, anything another producer keeps drawing. Nothing while it holds nothing; Minecraft's
     * missing texture where it failed.
     *
     * <pre>{@code
     * canvas.picture(CgCustomPicture.of("mymod:radar").renderer(Radar::draw), x, y, 128, 128);
     * }</pre>
     */
    public CgCanvas picture(CgPicture picture, float x, float y, float w, float h) {
        return picture(picture, x, y, w, h, 1f);
    }

    /**
     * {@code picture} over a rect, each of its units {@code zoom} units now: what it draws is that much larger in the
     * same rect, and as crisp, as Minecraft draws it at that size. A 16-unit item filling a 64-unit rect:
     *
     * <pre>{@code
     * canvas.picture(strip, x, y, 64, 64, 4f);   // the picture is 16 by 16 of its units
     * }</pre>
     */
    public CgCanvas picture(CgPicture picture, float x, float y, float w, float h, float zoom) {
        int pw = Math.max(1, Math.round(w * (float) Math.hypot(a, b)));
        int ph = Math.max(1, Math.round(h * (float) Math.hypot(c, d)));
        float scale = deviceScale() * zoom;
        CgPicture.Image image = picture.image(pw, ph, scale);
        if (image == null) {
            picturesPending++;
            listRefuse();
            keptLayers.pictured(picture, x, y, w, h, pw, ph, scale);
            return this;
        }
        if (image == CgPicture.Image.MISSING) {
            listRefuse();
            keptLayers.pictured(picture, x, y, w, h, pw, ph, scale);
            return fill(x, y, w, h, CgGrid.checker(MISSING_MAGENTA, 0xFF000000).cell(w * 0.5f, h * 0.5f));
        }
        // What it draws past its rect (count text, a tooltip's frame) widens the quad and what a kept layer damages
        float bx = x - image.left * w, by = y - image.top * h;
        float bw = w * (1f + image.left + image.right), bh = h * (1f + image.top + image.bottom);
        listRefuse();
        keptLayers.pictured(picture, bx, by, bw, bh, pw, ph, scale);
        CgCanvasBox box = box(bx, by, bw, bh).fill(image.texture).premultiplied().region(image.u0, image.v0, image.u1, image.v1);
        if (image.matte != null) box.material(image.matte);
        return box.draw();
    }

    /**
     * {@code picture} at its own size ({@link CgPicture#naturalWidth}), its top-left at {@code (x, y)}: a tooltip.
     * Nothing while it does not know its size yet; it is asked for all the same, so its producer measures it.
     *
     * <pre>{@code
     * canvas.picture(CgTooltipPicture.of(stack), pointerX + 12, pointerY - 12);
     * }</pre>
     */
    public CgCanvas picture(CgPicture picture, float x, float y) {
        float w = picture.naturalWidth(), h = picture.naturalHeight();
        if (w <= 0f || h <= 0f) {
            picturesPending++;
            picture.image(1, 1, deviceScale());
            return this;
        }
        return picture(picture, x, y, w, h);
    }

    /**
     * {@code kept}'s picture as {@link #picture} draws it, filtered down to the rect's device size first: each pixel the
     * average of the texels it covers, where one bilinear tap of a picture several times larger flickers as it moves.
     *
     * <pre>{@code
     * canvas.thumbnail(WINDOW, x, y, 160, 100);
     * if (WINDOW.thumbnailStale()) repaintSoon();   // it trails the picture
     * }</pre>
     *
     * <ul>
     *   <li>The filtered copy is kept and filtered again about every 100 ms while the picture changes.</li>
     *   <li>A picture under one and a half times the size asked, or smaller on either axis, draws as {@link #picture}.</li>
     * </ul>
     */
    public CgCanvas thumbnail(CgKeptLayer kept, float x, float y, float w, float h) {
        return thumbnail(kept, 0f, 0f, kept.pictureWidth(), kept.pictureHeight(), x, y, w, h);
    }

    /** As {@link #thumbnail(CgKeptLayer, float, float, float, float)}, of part of the picture as {@link #picture} takes it. */
    public CgCanvas thumbnail(CgKeptLayer kept, float sx, float sy, float sw, float sh, float x, float y, float w,
                              float h) {
        listRefuse();
        keptLayers.thumbnail(kept, sx, sy, sw, sh, x, y, w, h);
        return this;
    }

    // ── Portable chunks ────────────────────────────────────────────────

    /* The portable chunk being taken, or null */
    @Nullable private CgChunkParts portable;

    /**
     * Starts a chunk that can be drawn anywhere later: under another transform, on a plane, in another recording. It keeps
     * layers and glass, its text is drawn as distance fields, and moving materials are kept
     * ({@link CgPaintChunk#stillChanging}). Ended by {@link #endChunk}; ordinary chunks may be taken inside it.
     *
     * <pre>{@code
     * canvas.beginPortableChunk();
     * paintWindow(canvas);                    // drawn as usual, and kept
     * canvas.endChunk(window);
     *
     * // any later frame, on any canvas
     * canvas.plane(toWorld);
     * if (!canvas.replay(window)) showThePicture();      // nothing was drawn
     * }</pre>
     *
     * <ul>
     *   <li>Take it at an identity transform: what it drew is replayed under the transform then.</li>
     *   <li>Replaying makes its layers and glass again.</li>
     *   <li>Not kept: CSS 3D and {@code flatLayer}, kept layers.</li>
     * </ul>
     */
    public CgCanvas beginPortableChunk() {
        if (portable != null || chunking) throw new IllegalStateException("beginPortableChunk() inside a chunk");
        pass();
        CgChunkParts parts = new CgChunkParts();
        portable = parts;
        recorder.listing(parts::landed);
        parts.base(clip, base, effect);
        parts.live = liveDraws();
        parts.degraded = degradedDraws();
        parts.playback = playbackDraws();
        text.fields(true);
        return this;
    }

    private CgPaintChunk.Refusal endPortable(CgPaintChunk into) {
        CgChunkParts parts = portable;
        recorder.listing(null);
        parts.cut(recording, this);
        parts.taken();
        portable = null;
        text.fields(false);
        parts.changing = liveDraws() != parts.live || degradedDraws() != parts.degraded
                || playbackDraws() != parts.playback;
        return into.keep(parts);
    }

    /* What a segment just cut would go stale by: replayed chunks in it drew text and paths the counts miss */
    void guard(CgPaintChunk chunk) {
        chunk.guard(text.gamma, true, playbackDraws() != portable.playback ? CgMediaTimeline.epoch() : -1);
    }

    /* Ends the segment in progress; what lands until listResume is not kept */
    private void listPause() {
        recorder.land();
        portable.cut(recording, this);
        portable.quiet++;
    }

    private void listResume() {
        recorder.land();
        portable.quiet--;
        portable.base(clip, base, effect);
    }

    /* The state a layer or a pane is made under, to make it again */
    private CgChunkParts.State listState() {
        CgChunkParts.State s = new CgChunkParts.State();
        s.names.captureClosed(List.of(), recording, portable.baseClip(), portable.baseNode(), portable.baseEffect(),
                new int[] {clip, base, effect});
        s.clip = clip;
        s.a = a;
        s.b = b;
        s.c = c;
        s.d = d;
        s.tx = tx;
        s.ty = ty;
        s.opacity = opacity;
        s.intensity = intensity;
        s.clipX0 = clipX0;
        s.clipY0 = clipY0;
        s.clipX1 = clipX1;
        s.clipY1 = clipY1;
        s.cullX0 = cullX0;
        s.cullY0 = cullY0;
        s.cullX1 = cullX1;
        s.cullY1 = cullY1;
        s.clipIsRect = clipIsRect;
        return s;
    }

    /* A layer opened: its entry, or null when no list keeps it */
    @Nullable
    CgChunkParts.Open listOpening() {
        if (portable == null || portable.quiet > 0) return null;
        listPause();
        CgChunkParts.Open open = new CgChunkParts.Open(listState());
        portable.entries.add(open);
        return open;
    }

    void listOpened() {
        listResume();
    }

    /* Before a layer composites or turns to its second picture; listOpened() after */
    void listClosing(CgChunkParts.Entry entry) {
        listPause();
        portable.entries.add(entry);
    }

    void listPane(CgCanvasBox box) {
        if (portable == null || portable.quiet > 0) {
            backdrop.pane(box);
            return;
        }
        listPause();
        portable.entries.add(new CgChunkParts.Pane(listState(), box.copy()));
        backdrop.pane(box);
        listResume();
    }

    boolean listing() {
        return portable != null;
    }

    /* A path drawn while a portable chunk is taken: kept as itself. False when none keeps it here */
    boolean listPath(CgVectorPath path, @Nullable CgStroke stroke, CgPaint paint, CgMaterialInterface material) {
        if (portable == null || portable.quiet > 0) return false;
        listPause();
        portable.entries.add(new CgChunkParts.Path(listState(), path, stroke, paint, material));
        paths.draw(path, stroke, paint, material);
        listResume();
        return true;
    }

    /* A box sampling a frame graph texture while a portable chunk is taken: kept as itself */
    boolean listSampled(CgCanvasBox box) {
        if (portable == null || portable.quiet > 0) return false;
        listPause();
        portable.entries.add(new CgChunkParts.Sampled(listState(), box.copy()));
        boxes.draw(box);
        listResume();
        return true;
    }

    void listRefuse() {
        if (portable != null) portable.refuse(CgPaintChunk.Refusal.KIND);
    }

    /* A portable chunk under the transform, clip and opacity here; false, with nothing drawn, when what it names has gone */
    private boolean replayParts(CgChunkParts list) {
        for (CgChunkParts.Entry entry : list.entries) {
            if (entry instanceof CgChunkParts.Segment segment && segment.chunk.stale(text.gamma)) return false;
        }
        save();
        int outerBase = this.base, outerClipBase = clipBase;
        planedBefore.set(planed);
        // Everything recorded is drawn under one node carrying the transform here, in the units it was recorded in
        int moved = CgCanvasTables.of(recording).spatial().add(base, a, b, c, d, tx, ty, false);
        planed.mul(onto.set(a, b, 0f, 0f, c, d, 0f, 0f, 0f, 0f, 1f, 0f, tx, ty, 0f, 1f));
        this.base = moved;
        clipBase = clip;
        a = d = 1f;
        b = c = tx = ty = 0f;
        nodeStale = true;
        float rootOpacity = opacity, rootIntensity = intensity;
        clipX0 = clipY0 = cullX0 = cullY0 = -Float.MAX_VALUE;
        clipX1 = clipY1 = cullX1 = cullY1 = Float.MAX_VALUE;
        clipNode = moved;
        int open = layers.count;
        try {
            for (CgChunkParts.Entry entry : list.entries) {
                if (entry instanceof CgChunkParts.Segment segment) {
                    pass();
                    segment.chunk.replay(this, recording, clip, this.base, effect, text.gamma);
                } else if (entry instanceof CgChunkParts.Open opening) {
                    save();
                    restoreState(opening.state, rootOpacity, rootIntensity);
                    CgCanvasLayer s = opening.settings;
                    layers.open(s.rectX, s.rectY, s.rectW, s.rectH).take(s);
                } else if (entry instanceof CgChunkParts.Next) {
                    layers.next(layers.top());
                } else if (entry instanceof CgChunkParts.Close) {
                    layers.close(layers.top());
                    restore();
                } else if (entry instanceof CgChunkParts.Sampled sampled) {
                    save();
                    restoreState(sampled.state, rootOpacity, rootIntensity);
                    boxes.draw(sampled.box);
                    restore();
                } else if (entry instanceof CgChunkParts.Path drawn) {
                    save();
                    restoreState(drawn.state, rootOpacity, rootIntensity);
                    paths.draw(drawn.path, drawn.stroke, drawn.paint, drawn.material);
                    restore();
                } else {
                    CgChunkParts.Pane pane = (CgChunkParts.Pane) entry;
                    save();
                    restoreState(pane.state, rootOpacity, rootIntensity);
                    backdrop.pane(pane.box);
                    restore();
                }
            }
        } finally {
            while (layers.count > open) layers.close(layers.top());
            this.base = outerBase;
            clipBase = outerClipBase;
            planed.set(planedBefore);
            restore();
            nodeStale = true;
        }
        return true;
    }

    private final Matrix4f planedBefore = new Matrix4f(), onto = new Matrix4f();

    private void restoreState(CgChunkParts.State s, float rootOpacity, float rootIntensity) {
        s.names.replay(this, recording, clip, base, effect, text.gamma);
        clip = s.names.replayedClip(s.clip, clip);
        a = s.a;
        b = s.b;
        c = s.c;
        d = s.d;
        tx = s.tx;
        ty = s.ty;
        opacity = s.opacity * rootOpacity;
        intensity = s.intensity * rootIntensity;
        clipX0 = s.clipX0;
        clipY0 = s.clipY0;
        clipX1 = s.clipX1;
        clipY1 = s.clipY1;
        cullX0 = s.cullX0;
        cullY0 = s.cullY0;
        cullX1 = s.cullX1;
        cullY1 = s.cullY1;
        clipIsRect = s.clipIsRect;
        clipNode = base;
        nodeStale = true;
    }

    // ── Paint chunks ───────────────────────────────────────────────────

    /** Starts taking what is drawn from now as a paint chunk, ended by {@link #endChunk}. Chunks do not nest. */
    public CgCanvas beginChunk() {
        if (chunking) throw new IllegalStateException("beginChunk() inside a chunk");
        pass();
        recorder.tape();
        recorder.openPass();
        chunking = true;
        chunkPasses = recorder.passes();
        chunkClips = CgCanvasTables.of(recording).clips().count();
        chunkNodes = CgCanvasTables.of(recording).spatial().count();
        chunkEffects = CgCanvasTables.of(recording).effects().count();
        chunkEffect = effect;
        chunkClip = clip;
        chunkNode = spatial();
        chunkX0 = chunkY0 = Float.MAX_VALUE;
        chunkX1 = chunkY1 = -Float.MAX_VALUE;
        chunkTextDraws = text.draws;
        chunkPathDraws = pathDraws;
        chunkDegraded = degradedDraws();
        chunkLive = liveDraws();
        chunkPlayback = playbackDraws();
        chunkEpoch = CgMediaTimeline.epoch();
        return this;
    }

    /**
     * Ends the chunk {@link #beginChunk} began and keeps what it drew in {@code into}, answering
     * {@link CgPaintChunk.Refusal#NONE}, or why it kept nothing.
     */
    public CgPaintChunk.Refusal endChunk(CgPaintChunk into) {
        if (!chunking && portable != null) return endPortable(into);
        if (!chunking) throw new IllegalStateException("endChunk() without beginChunk()");
        chunking = false;
        int count = recorder.untape();
        into.fields = text.fields;
        return into.capture(this, count, recording, chunkClips, chunkNodes, chunkEffects, chunkClip, chunkNode, chunkEffect,
                recorder.passes() == chunkPasses, degradedDraws() != chunkDegraded, liveDraws() != chunkLive,
                playbackDraws() != chunkPlayback ? chunkEpoch : -1,
                text.draws != chunkTextDraws ? text.gamma : null, pathDraws != chunkPathDraws, chunkX0, chunkY0, chunkX1,
                chunkY1);
    }

    /**
     * Adds what {@code chunk} kept, drawing nothing: at the state it was taken in, as the caller's key promises. False,
     * with nothing added, when nothing is kept or its clips would nest too deep: then draw it.
     */
    public boolean replay(CgPaintChunk chunk) {
        if (recording == null) throw new IllegalStateException("replaying on a canvas that records nowhere");
        pass();
        if (chunk.parts != null) return replayParts(chunk.parts);
        if (chunk.kept() && chunk.fields != text.fields) return false;
        return chunk.replay(this, recording, clip, spatial(), effect, text.gamma);
    }

    /**
     * Opens an effect node, an opacity group drawn at {@code opacity} times the one around it, and answers its id: what
     * later items are drawn in until the matching {@link #restore}. Every item multiplies its own opacity by it, as
     * Slate's render opacity does; a sealed frame or a replayed chunk changes it with nothing drawn again
     * ({@link #nodeOpacity}, {@code frame.values().opacity(node, f)}). The effect twin of {@link #movable}.
     *
     * <pre>{@code
     * canvas.save();
     * int fade = canvas.fader(0.5f);
     * paintCard(canvas);
     * canvas.restore();
     * }</pre>
     *
     * <ul>
     *   <li>Per item, not as a group: overlapping items show through each other. For a group faded as one picture,
     *       {@code layer().opacity(f)}.</li>
     * </ul>
     */
    public int fader(float opacity) {
        if (recording == null) throw new IllegalStateException("an effect node on a canvas that records nowhere");
        effect = CgCanvasTables.of(recording).effects().add(effect, Math.max(0f, Math.min(1f, opacity)));
        return effect;
    }

    /**
     * Sets a replayed chunk's movable node as {@link #movable(float, float, float, float, float, float)} opened it,
     * here: the transform now followed by the affine; later transforms are inside it, as they were. Records nothing: a
     * replay's pose walk, between {@link #save} and {@link #restore}.
     *
     * <pre>{@code
     * if (canvas.replay(kept)) {
     *     canvas.save();
     *     canvas.moved(kept.node(spin), cos, sin, -sin, cos, 0, 0);
     *     canvas.restore();
     * }
     * }</pre>
     */
    public CgCanvas moved(int node, float m00, float m10, float m01, float m11, float m02, float m12) {
        if (recording == null) throw new IllegalStateException("a node value on a canvas that records nowhere");
        if (!CgCanvasTables.of(recording).spatial().movable(node)) {
            throw new IllegalArgumentException("spatial node " + node + " is not movable: open it with movable()");
        }
        enterNode(node, m00, m10, m01, m11, m02, m12);
        return this;
    }

    /**
     * Node {@code n}'s affine: the transform now, then {@code m}; the transform becomes what stays baked inside it. An
     * axis-aligned scale stays, so its items' edges snap and its text rasterises at it; anything else is the node's.
     */
    private void enterNode(int n, float m00, float m10, float m01, float m11, float m02, float m12) {
        float na = a * m00 + c * m10, nb = b * m00 + d * m10;
        float nc = a * m01 + c * m11, nd = b * m01 + d * m11;
        float ntx = a * m02 + c * m12 + tx, nty = b * m02 + d * m12 + ty;
        if (axisAligned()) {
            CgCanvasTables.of(recording).spatial().set(n, na / a, nb / a, nc / d, nd / d, ntx, nty);
            b = c = tx = ty = 0f;
        } else {
            CgCanvasTables.of(recording).spatial().set(n, na, nb, nc, nd, ntx, nty);
            a = d = 1f;
            b = c = tx = ty = 0f;
        }
        nodeStale = true;
    }

    /** The transform now into {@code out}: {@code x' = out[0] x + out[2] y + out[4], y' = out[1] x + out[3] y + out[5]}. */
    public float[] transform(float[] out) {
        out[0] = a;
        out[1] = b;
        out[2] = c;
        out[3] = d;
        out[4] = tx;
        out[5] = ty;
        return out;
    }

    /**
     * The transform text is laid out under, as {@link #transform} writes it: the one now less the
     * {@link #glyphTravel travel}. Text placed on a whole pixel is rounded against this one; rounded against
     * {@link #transform} it lands a pixel off where it rests, as it stops moving.
     *
     * <pre>{@code
     * float[] t = canvas.restTransform(affine);
     * float onPixel = (Math.round(y * t[3] + t[5]) - t[5]) / t[3];
     * }</pre>
     */
    public float[] restTransform(float[] out) {
        transform(out);
        if (travels) {
            float det = ta * td - tc * tb;
            float ia = td / det, ib = -tb / det, ic = -tc / det, id = ta / det;
            float x = tx - ttx, y = ty - tty;
            // Undone afresh each frame, so rounded: the same place to the bit while only the travel changes, or text on
            // a half pixel flips between frames
            out[0] = steady(ia * a + ic * b, 65536f);
            out[1] = steady(ib * a + id * b, 65536f);
            out[2] = steady(ia * c + ic * d, 65536f);
            out[3] = steady(ib * c + id * d, 65536f);
            out[4] = steady(ia * x + ic * y, 256f);
            out[5] = steady(ib * x + id * y, 256f);
        }
        return out;
    }

    private final float[] snapping = new float[6];

    private static float steady(float value, float perUnit) {
        return Math.round(value * perUnit) / perUnit;
    }

    /** Whether a chunk is being taken: {@link #beginChunk} and {@link #endChunk} do not nest. */
    public boolean chunking() {
        return chunking;
    }

    /**
     * Sets movable node {@code node}'s affine in its parent's space for this frame: a node made by {@link #movable}, or
     * one a replayed chunk made ({@link CgPaintChunk#node}).
     *
     * <pre>{@code
     * if (canvas.replay(kept)) canvas.nodeTransform(kept.node(window), 1, 0, 0, 1, x, y);   // moved, nothing drawn
     * }</pre>
     */
    public CgCanvas nodeTransform(int node, float a, float b, float c, float d, float tx, float ty) {
        if (recording == null) throw new IllegalStateException("a node value on a canvas that records nowhere");
        if (!CgCanvasTables.of(recording).spatial().movable(node)) {
            throw new IllegalArgumentException("spatial node " + node + " is not movable: open it with movable()");
        }
        CgCanvasTables.of(recording).spatial().set(node, a, b, c, d, tx, ty);
        return this;
    }

    /** Sets effect node {@code node}'s opacity for this frame: one {@link #fader} made, or a replayed chunk's. */
    public CgCanvas nodeOpacity(int node, float opacity) {
        if (recording == null) throw new IllegalStateException("a node value on a canvas that records nowhere");
        CgCanvasTables.of(recording).effects().set(node, Math.max(0f, Math.min(1f, opacity)));
        return this;
    }

    CgDrawChunk taped(int i) {
        return recorder.taped(i);
    }

    /** A copy of a kept chunk to renumber and {@link #addChunk}. */
    CgDrawChunk copyChunk(CgDrawChunk source, int spatial) {
        return recorder.copy(source, spatial);
    }

    void addChunk(CgDrawChunk sealed) {
        recorder.add(sealed);
        if (backdrop.captured) {
            for (int d = 0; d < sealed.draws(); d++) {
                backdrop.painted(sealed.spatial(), sealed.x0(d), sealed.y0(d), sealed.x1(d), sealed.y1(d));
            }
        }
    }

    // ── Items ──────────────────────────────────────────────────────────

    /** A rect in one colour. */
    public CgCanvas fill(float x, float y, float w, float h, int argb) {
        return box(x, y, w, h).fill(argb).draw();
    }

    /** A rect in any paint: a colour, a gradient, a grid or a brush. */
    public CgCanvas fill(float x, float y, float w, float h, CgPaint paint) {
        return box(x, y, w, h).fill(paint).draw();
    }

    /** A box to describe and {@link CgCanvasBox#draw draw}: its fill, corners, border, shadow and material. */
    public CgCanvasBox box(float x, float y, float w, float h) {
        return box.reset(x, y, w, h);
    }

    /** An image stretched over a rect. */
    public CgCanvas image(CgTexture texture, float x, float y, float w, float h) {
        return box(x, y, w, h).fill(texture).draw();
    }

    /**
     * A picture stretched over a rect, decoded at the size it shows; an animation plays.
     *
     * <pre>{@code
     * static final CgImage PARTY = CgImages.of("mymod:textures/emoji/party.gif");
     * canvas.image(PARTY, x, y, 32, 32);          // nothing until decoded, then playing
     * }</pre>
     */
    public CgCanvas image(CgImage picture, float x, float y, float w, float h) {
        return box(x, y, w, h).fill(picture).draw();
    }

    /** A brush over a rect: its region, nine-slice, tiling, sampler and tint; an SVG brush's document fitted to it. */
    public CgCanvas image(CgBrush brush, float x, float y, float w, float h) {
        return box(x, y, w, h).fill(brush).draw();
    }

    /**
     * Rects of a brush's image laid onto rects of the canvas, meeting as a nine-slice's pieces do: a side inside the
     * bounds is hard, so two pieces meeting inside a pixel cover it once. CSS's {@code border-image}, an atlas layout.
     *
     * <pre>{@code
     * CgBrush atlas = CgBrush.image(CgImages.of("mymod:textures/ui/frame.png")).sampler(CgSampler.NEAREST_CLAMP);
     * canvas.pieces(atlas, x, y, 64, 16, pieces -> {
     *     pieces.piece(x, y, 8, 16, 0, 0, 8, 16);            // the left cap, texel for texel
     *     pieces.piece(x + 8, y, 56, 16, 8, 0, 4, 16);       // four columns of the file, stretched
     * });
     * }</pre>
     *
     * <ul>
     *   <li>The brush is an image or a texture; its sampler, tint and region apply, its nine-slice and tiling do not.</li>
     *   <li>{@code x, y, w, h} bound every piece; one reaching outside is drawn there unclipped.</li>
     *   <li>A picture still loading lays nothing and counts as loading; an animation plays, every piece one frame.</li>
     * </ul>
     */
    public CgCanvas pieces(CgBrush brush, float x, float y, float w, float h, Consumer<CgPieceSink> lay) {
        boxes.pieces(box.reset(x, y, w, h), brush, lay);
        return this;
    }

    /**
     * {@code view}'s picture over a rect: its scene drawn now through its camera, at the rect's size in device pixels
     * ({@link CgView#renderPicture}), then placed as an image. An editor's viewport, a preview, a minimap.
     *
     * <pre>{@code
     * CgView lab = CgView.of(labScene);                  // once, kept: it holds the view's histories
     * labScene.tick(dt);
     * lab.camera().set(x, y, z, rotation, projection);
     * canvas.view(lab, 20, 40, 320, 200);
     * canvas.box(20, 40, 320, 200).radius(8).border(1, 0x40FFFFFF).draw();   // a frame over it
     * }</pre>
     *
     * <ul>
     *   <li>Its picture is kept on the view and remade only on a new size: a rect that animates its size remakes it.</li>
     *   <li>Square corners; for rounded ones, draw it in a layer masked by a path.</li>
     * </ul>
     */
    public CgCanvas view(CgView view, float x, float y, float w, float h) {
        int pw = Math.max(1, Math.round(w * (float) Math.hypot(a, b)));
        int ph = Math.max(1, Math.round(h * (float) Math.hypot(c, d)));
        return box(x, y, w, h).fill(view.renderPicture(pw, ph, 0xFF000000)).region(0f, 1f, 1f, 0f).draw();
    }

    /**
     * A photograph of what this canvas's target holds so far, read back without waiting ({@link CgPhotograph}). False
     * when three are already on their way.
     *
     * <pre>{@code
     * canvas.photograph(320, (w, h, rgb) -> thumbnail = rgb);   // the sink runs frames later, on the render thread
     * }</pre>
     */
    public boolean photograph(int maxWidth, CgPhotograph.Sink sink) {
        if (target == null) throw new IllegalStateException("photograph() outside a turn");
        recorder.end();
        return CgPhotograph.take(recording, target, Math.max(1, Math.round(camera.width())),
                Math.max(1, Math.round(camera.height())), maxWidth, sink);
    }

    // ── Text ───────────────────────────────────────────────────────────

    /** {@code text} with its layout's origin at ({@code x}, {@code y}): as its style paints it, white by default. */
    public CgCanvas text(CgText text, float x, float y) {
        return text(text, x, y, 0xFFFFFFFF);
    }

    /**
     * {@code text} at ({@code x}, {@code y}), every layer of its style tinted by {@code argb}. Its glyphs rasterise at
     * their size on the target, under the transform and scale now; while one is still generating it draws a lower
     * tier and counts in {@link #degradedDraws}.
     */
    public CgCanvas text(CgText text, float x, float y, int argb) {
        if (recording == null) throw new IllegalStateException("drawing on a canvas that records nowhere: begin() first");
        if (opacity <= 0f) return this;
        this.text.draw(text, x, y, argb);
        return this;
    }

    /**
     * Text drawn as a {@link CgTextDraw}, the canvas's one, under the transform, clip and gamma now: every knob of the
     * text renderer (a layer's scope, a pixel size, a paragraph) with nothing made per draw. Build and submit in one
     * expression; {@link #text(CgText, float, float, int)} is the everyday form.
     *
     * <pre>{@code
     * canvas.textDraw().layout(cached).family(ui).at(x, y).color(argb).submit();
     * }</pre>
     *
     * <ul>
     *   <li>Its colour is multiplied by the canvas's opacity when it is handed out, as every item's is.</li>
     * </ul>
     */
    public CgTextDraw textDraw() {
        if (recording == null) throw new IllegalStateException("drawing on a canvas that records nowhere: begin() first");
        return text.draw();
    }

    /** The coverage correction later text is drawn with; {@link CgTextGamma#initial()} at first. Not saved. */
    public CgCanvas textGamma(CgTextGamma gamma) {
        text.gamma = Objects.requireNonNull(gamma, "gamma");
        return this;
    }

    /**
     * Text items that drew a glyph or shadow below the tier they asked for, still generating. Rises only: a caller
     * keeping what it drew (a surface, a chunk) paints again while it moves.
     */
    public long degradedDraws() {
        return text.degraded() + loading;
    }

    /**
     * Those of {@link #degradedDraws} that drew a hole, a glyph or shadow with nothing yet, rather than a stand-in at a
     * lower tier: what a picture on show is held back for ({@code CgPictureHold}). Rises only.
     */
    public long incompleteDraws() {
        return text.incomplete() + loading;
    }

    /**
     * Counts an item that drew nothing because what it draws is still loading, as a glyph still generating counts:
     * {@link #degradedDraws} and {@link #incompleteDraws} rise, so a kept chunk isn't kept and a held picture waits.
     * Whoever draws it asks for another frame.
     *
     * <pre>{@code
     * CgMaterialDefinition d = ref.loaded();
     * if (d == null) canvas.loading();                       // drawn next frame, once it has loaded
     * else canvas.box(x, y, w, h).fill(CgBrush.material(d)).draw();
     * }</pre>
     */
    public CgCanvas loading() {
        loading++;
        return this;
    }

    /**
     * Counts an item drawn with a material: a material may change its picture every frame (a shader reading the
     * frame's time, a texture someone writes), so nothing drawn with one is kept. {@link #liveDraws} rises, so a chunk
     * that drew one isn't kept, and a kept layer that drew one walks again next frame. Text's and picture effects'
     * material steps and a material brush count themselves; a draw of a material of your own calls it.
     *
     * <pre>{@code
     * canvas.box(x, y, w, h).fill(CgBrush.material(aurora)).draw();   // counted by the brush
     * pass.draw(mesh, myMaterial);  canvas.live();                     // a material drawn another way
     * }</pre>
     */
    public CgCanvas live() {
        live++;
        CgTrace.add(CgChannels.GL, CgUiRecorder.LIVE, 1);
        return this;
    }

    /**
     * Engine side: animated pictures drawn since the canvas was made, playing or not. Whoever keeps a drawing that
     * counted one draws it again when {@code CgMediaTimeline.epoch()} moves. Rises only.
     */
    public long playbackDraws() {
        return playbackDraws + text.playbackDraws();
    }

    /**
     * As {@link #live()}, for a draw known to stay as it is until {@code until}, in {@link CgFrameClock#seconds()}: an
     * animated picture's next frame. Not kept by a chunk or a layer, but a whole frame holds until then.
     *
     * <pre>{@code
     * canvas.live(image.nextFrameAt(CgFrameClock.seconds()));
     * }</pre>
     */
    public CgCanvas live(double until) {
        live();
        timed++;
        nextChange = Math.min(nextChange, until);
        return this;
    }

    /**
     * The soonest {@link #live(double)} named since {@link #begin}: while the clock is short of it, what this frame
     * drew still stands, unless {@link #untimedLiveDraws()} rose too. Positive infinity where none did.
     */
    public double nextChange() {
        return nextChange;
    }

    /** {@link #liveDraws()} that may differ on any frame: those no {@link #live(double)} counted. Rises only. */
    public long untimedLiveDraws() {
        return liveDraws() - timed;
    }

    /** Items drawn with a material since the canvas was made: see {@link #live()}. Rises only. */
    public long liveDraws() {
        return live + text.live();
    }

    /**
     * A picture's strokes, glows and shadows, drawn from its silhouette ({@link CgPictureField}) as a glyph's are from
     * its field: {@code effect}'s steps under the picture ({@code over} false), then, once the caller has drawn the
     * picture at the same rect, those over it. The effect's first {@code FILL} is the picture itself; any other
     * {@code FILL} paints the silhouette. A step takes any paint, tinted by {@code argb}; a material
     * reads the silhouette's distance, and a stencil step's material draws an edge of its own.
     *
     * <pre>{@code
     * CgPictureField field = CgPictureFields.of("mymod:textures/gui/icon.png", canvas.deviceSize(w, h),
     *         canvas.deviceLength(GLOWING.fieldReach()));
     * if (field == null) canvas.loading();                                  // drawn plain until its field is built
     * else canvas.pictureEffects(field, x, y, w, h, GLOWING, 0xFFFFFFFF, false);
     * canvas.box(x, y, w, h).fill(icon).draw();
     * if (field != null) canvas.pictureEffects(field, x, y, w, h, GLOWING, 0xFFFFFFFF, true);
     * }</pre>
     *
     * <ul>
     *   <li>An effect reaches at most half the field's range past the edge ({@code CgPictureFields.range}); past it
     *       the shader clamps, as for a glyph.</li>
     *   <li>A gradient step throws, naming it. A step whose material is still loading is skipped, and the canvas
     *       counts it as {@link #loading()}.</li>
     * </ul>
     *
     * @return whether anything was drawn
     */
    public boolean pictureEffects(CgPictureField field, float x, float y, float w, float h, CgEffect effect,
                                  int argb, boolean over) {
        if (recording == null) throw new IllegalStateException("drawing on a canvas that records nowhere: begin() first");
        if (opacity <= 0f) return false;
        return text.pictureEffects(field, x, y, w, h, effect, argb, over);
    }

    /**
     * {@code picture}'s strokes, glows and shadows, as {@link #pictureEffects(CgPictureField, float, float, float, float,
     * CgEffect, int, boolean)} draws a field's: its field built on the GPU from what its producer drew
     * ({@link CgPictureFields#of(CgPicture.Image, long, int)}), at the size and over the rect {@link #picture(CgPicture,
     * float, float, float, float, float)} shows it, what it draws past its rect included.
     *
     * <pre>{@code
     * canvas.pictureEffects(item, x, y, 32, 32, 2f, GLOWING, 0xFFFFFFFF, false);   // under
     * canvas.picture(item, x, y, 32, 32, 2f);
     * canvas.pictureEffects(item, x, y, 32, 32, 2f, GLOWING, 0xFFFFFFFF, true);    // over
     * }</pre>
     *
     * <ul>
     *   <li>Nothing while the picture holds nothing or failed. Its first field is built after the frame that asks for
     *       it: until then nothing draws, and the canvas counts it as {@link #loading()}.</li>
     *   <li>A picture whose pixels change ({@link CgPicture#version}) has its field built again; the last one draws
     *       meanwhile.</li>
     * </ul>
     *
     * @return whether anything was drawn
     */
    public boolean pictureEffects(CgPicture picture, float x, float y, float w, float h, float zoom, CgEffect effect,
                                  int argb, boolean over) {
        int pw = Math.max(1, Math.round(w * (float) Math.hypot(a, b)));
        int ph = Math.max(1, Math.round(h * (float) Math.hypot(c, d)));
        CgPicture.Image image = picture.image(pw, ph, deviceScale() * zoom);
        if (image == null || image == CgPicture.Image.MISSING) return false;
        CgPictureField field = CgPictureFields.of(image, picture.version(), deviceLength(effect.fieldReach()));
        if (field == null) {
            if (!over) loading();
            return false;
        }
        return pictureEffects(field, x - image.left * w, y - image.top * h, w * (1f + image.left + image.right),
                h * (1f + image.top + image.bottom), effect, argb, over);
    }

    /** Items that drew nothing yet, still loading: {@link #loading()}. Rises only. */
    private long loading, live, timed;
    private double nextChange = Double.POSITIVE_INFINITY;
    /** Pictures with more than one frame drawn: what was kept with one is drawn again when playback is changed. */
    long playbackDraws;
    /** The frame animated pictures draw held on, or null: {@link #hold}. */
    @Nullable
    CgFrameHold hold;

    /**
     * Holds every animated picture drawn from now on at one frame, or releases them with {@code null}. Not part of
     * {@link #save}: set it round the draws it is for and clear it after.
     *
     * <pre>{@code
     * canvas.hold(CgFrameHold.first());   // image-animation: stopped
     * try { paintBackground(); } finally { canvas.hold(null); }
     * }</pre>
     */
    public CgCanvas hold(@Nullable CgFrameHold hold) {
        this.hold = hold;
        return this;
    }

    // ── Paths ──────────────────────────────────────────────────────────

    /** {@code path} filled in one colour, by its fill rule. */
    public CgCanvas fill(CgVectorPath path, int argb) {
        return fill(path, CgPaint.color(argb));
    }

    /**
     * {@code path} filled by its fill rule in {@code paint}: a colour or a gradient, the gradient laid over the path's
     * own bounds. Exact-area coverage, at any transform.
     */
    public CgCanvas fill(CgVectorPath path, CgPaint paint) {
        paths.draw(path, null, paint, CgUiMaterials.element());
        return this;
    }

    /** {@code path} outlined by {@code stroke} in one colour. */
    public CgCanvas stroke(CgVectorPath path, CgStroke stroke, int argb) {
        return stroke(path, stroke, CgPaint.color(argb));
    }

    /**
     * {@code path} outlined by {@code stroke} in {@code paint}. Stroked in the path's units, so a non-uniform scale
     * shapes the pen; thinner than a device pixel, it draws a pixel wide and fades instead.
     */
    public CgCanvas stroke(CgVectorPath path, CgStroke stroke, CgPaint paint) {
        paths.draw(path, Objects.requireNonNull(stroke, "stroke"), paint, CgUiMaterials.element());
        return this;
    }

    // ── SVG ────────────────────────────────────────────────────────────

    /** {@code svg} fitted into the rect and centred, in its own colours: {@code image(CgBrush.svg(svg), x, y, w, h)}. */
    public CgCanvas svg(SvgPicture svg, float x, float y, float w, float h) {
        return image(CgBrush.svg(svg), x, y, w, h);
    }

    // ── Splines ─────────────────────────────────────────────────────────

    /**
     * A line or Bezier curve to stroke: build it and {@link CgCanvasSpline#draw()} in one expression.
     *
     * <pre>{@code
     * canvas.spline().cubic(x0, y0, c1x, c1y, c2x, c2y, x1, y1).width(3f).colors(from, to).draw();
     * }</pre>
     */
    public CgCanvasSpline spline() {
        return curves.spline.reset();
    }

    /**
     * A filled triangle: build it and {@link CgCanvasTriangle#draw()} in one expression.
     *
     * <pre>{@code
     * canvas.triangle(x0, y0, x1, y1, x2, y2).color(argb).draw();
     * }</pre>
     */
    public CgCanvasTriangle triangle(float x0, float y0, float x1, float y1, float x2, float y2) {
        return curves.triangle.reset(x0, y0, x1, y1, x2, y2);
    }

    // ── The record: what every part writes an item through ─────────────

    /** The record as one element in node {@code at}, over {@code (x0, y0)-(x1, y1)} in its units. */
    void element(CgMaterialInterface material, @Nullable CgTexture texture, @Nullable CgSampler sampler, int at,
                 float x0, float y0, float x1, float y1) {
        recorder.draw(CgInstanceKind.ELEMENT, material, null, texture, sampler, at, record, 0, 1, x0, y0, x1, y1);
        grow(at, x0, y0, x1, y1);
    }

    /** What is drawn grows a chunk being taken in its node, and what was painted over the capture. */
    void grow(int at, float x0, float y0, float x1, float y1) {
        if (backdrop.captured) backdrop.painted(at, x0, y0, x1, y1);
        if (chunking && at == chunkNode) {
            chunkX0 = Math.min(chunkX0, x0);
            chunkY0 = Math.min(chunkY0, y0);
            chunkX1 = Math.max(chunkX1, x1);
            chunkY1 = Math.max(chunkY1, y1);
        }
    }

    /**
     * The rect in node {@code at}'s space into the record: device pixels at the base node, snapped when asked; null when
     * it is outside the clip, its ink reaching {@code reach} past it.
     */
    @Nullable
    float[] rect(int at, float x, float y, float w, float h, boolean snapIt, float reach) {
        float x0 = x, y0 = y, x1 = x + w, y1 = y + h;
        if (at == base) {
            x0 = deviceX(x);
            y0 = deviceY(y);
            x1 = deviceX(x + w);
            y1 = deviceY(y + h);
            if (snapIt && snap) {
                x0 = Math.round(x0);
                y0 = Math.round(y0);
                x1 = Math.round(x1);
                y1 = Math.round(y1);
                if (x1 <= x0 || y1 <= y0) return null;
            }
            if (clipNode == base && (x1 + reach <= clipX0 || y1 + reach <= clipY0 || x0 - reach >= clipX1
                    || y0 - reach >= clipY1)) {
                return null;
            }
        }
        CgUiElements.rect(record, 0, x0, y0, x1, y1);
        rect[0] = x0;
        rect[1] = y0;
        rect[2] = x1;
        rect[3] = y1;
        return rect;
    }

    /** The record's nodes and opacity: drawn in node {@code at}, its colour times {@code gain}. */
    void finish(int at, float gain) {
        CgUiElements.unit(record, 0, at == base ? (float) Math.sqrt(Math.abs(a * d)) : 1f);
        CgUiElements.nodes(record, 0, CgPalette.pack(at, effect), clip);
        CgUiElements.opacity(record, 0, opacity, intensity * gain);
    }

    /** The record, fresh: zero but its uv, the whole texture. */
    float[] clear() {
        Arrays.fill(record, 0f);
        CgUiElements.uv(record, 0, 0f, 0f, 1f, 1f);
        return record;
    }

    // ── The transform ──────────────────────────────────────────────────

    /** Whether the transform has no rotation or skew: {@link #snapX} and {@link #snapY} then both land on whole pixels. */
    public boolean rectilinear() {
        return Math.abs(b) < 1e-5f && Math.abs(c) < 1e-5f;
    }

    /**
     * How many device pixels one unit covers under the transform now, on its larger axis: what a level-of-detail
     * decision keys on, since one logical size is twice the pixels at a scale of 2.
     */
    public float deviceScale() {
        return (float) Math.max(Math.hypot(a, b), Math.hypot(c, d));
    }

    /**
     * The device pixels a {@code w} by {@code h} rect covers on its long side under the transform now: the size a
     * picture's field is asked for at, so its edges hold at any zoom.
     *
     * <pre>{@code
     * CgPictureField field = CgPictureFields.of(icon, canvas.deviceSize(w, h), canvas.deviceLength(GLOWING.fieldReach()));
     * }</pre>
     */
    public int deviceSize(float w, float h) {
        return (int) Math.ceil(Math.max(Math.abs(w) * Math.hypot(a, b), Math.abs(h) * Math.hypot(c, d)));
    }

    /**
     * The device pixels {@code length} units span under the transform now, on its larger axis: how far an effect
     * reaches on screen, which a picture's field is asked to cover.
     *
     * <pre>{@code
     * CgPictureFields.of(icon, canvas.deviceSize(w, h), canvas.deviceLength(GLOWING.fieldReach()));
     * }</pre>
     */
    public int deviceLength(float length) {
        return (int) Math.ceil(Math.abs(length) * deviceScale());
    }

    /**
     * The X nearest {@code x} that lands on a whole device pixel: hinted icon art keeps its edges sharp there. {@code x}
     * itself where an upright line leans on the screen, by a turn or a {@code skewX}.
     *
     * <p>Rounded where it rests ({@link #restTransform}): what is animating keeps one place in its own units, and lands
     * on the pixel when it stops. Round with this rather than from {@link #transform}.</p>
     */
    public float snapX(float x) {
        float[] t = restTransform(snapping);
        if (Math.abs(t[2]) > 1e-5f || Math.abs(t[0]) < 1e-6f) return x;
        return (Math.round(t[0] * x + t[4]) - t[4]) / t[0];
    }

    /** The Y-axis twin of {@link #snapX}: {@code y} itself where a level line leans. */
    public float snapY(float y) {
        float[] t = restTransform(snapping);
        if (Math.abs(t[1]) > 1e-5f || Math.abs(t[3]) < 1e-6f) return y;
        return (Math.round(t[3] * y + t[5]) - t[5]) / t[3];
    }

    /**
     * Whether {@code (x0, y0)-(x1, y1)}, in the device pixels of the node drawn in, misses what the clip can show:
     * a cull, conservative as {@link #clipBounds} is. Allocates nothing.
     */
    public boolean outsideClip(float x0, float y0, float x1, float y1) {
        return x1 <= cullX0 || x0 >= cullX1 || y1 <= cullY0 || y0 >= cullY1;
    }

    /** Whether the transform maps axes to axes with positive scale: what bakes into the record at node 0. */
    boolean axisAligned() {
        return b == 0f && c == 0f && a > 0f && d > 0f;
    }

    /**
     * The spatial node items are positioned in: the base node when the transform is axis-aligned (baked into their
     * rects), else a node under it with the transform, made once per change.
     */
    int spatial() {
        if (axisAligned()) return base;
        if (nodeStale || node == 0) {
            node = CgCanvasTables.of(recording).spatial().add(base, a, b, c, d, tx, ty, false);
            nodeStale = false;
        }
        return node;
    }

    private float deviceX(float x) {
        return a * x + tx;
    }

    private float deviceY(float y) {
        return d * y + ty;
    }

    /** Logical to record units along x, y: the scale where baked, 1 under a node. */
    float kx(int at) {
        return at == base ? a : 1f;
    }

    float ky(int at) {
        return at == base ? d : 1f;
    }

    /** The transform's mean linear scale: what a blur's sigma scales by. */
    float linearScale() {
        return (float) Math.sqrt(Math.abs(a * d - b * c));
    }

    private void resetClip() {
        clip = 0;
        clipBase = 0;
        base = 0;
        clipIsRect = true;
        clipNode = 0;
        clipX0 = clipY0 = -Float.MAX_VALUE;
        clipX1 = clipY1 = Float.MAX_VALUE;
    }

    /** The state inside a layer just opened: items in {@code node}, unclipped, at full opacity. */
    void enterLayer(int node) {
        base = node;
        nodeStale = true;
        clip = 0;
        clipBase = 0;
        clipIsRect = true;
        clipNode = node;
        opacity = 1f;
        intensity = 1f;
        effect = 0;
    }

    /** Whether a device rect at the base node is wholly outside the clip rect: nothing of it would show. */
    boolean clippedOut(float x0, float y0, float x1, float y1) {
        return clipNode == base && (x1 <= clipX0 || y1 <= clipY0 || x0 >= clipX1 || y0 >= clipY1);
    }

    /** The device bounds of a local rect under the affine given, into a scratch array: x0, y0, x1, y1. */
    float[] affineBounds(float x0, float y0, float x1, float y1, float ra, float rb, float rc, float rd,
                         float rtx, float rty) {
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < 4; i++) {
            float x = (i & 1) == 0 ? x0 : x1, y = (i & 2) == 0 ? y0 : y1;
            float px = ra * x + rc * y + rtx, py = rb * x + rd * y + rty;
            minX = Math.min(minX, px);
            minY = Math.min(minY, py);
            maxX = Math.max(maxX, px);
            maxY = Math.max(maxY, py);
        }
        bounds[0] = minX;
        bounds[1] = minY;
        bounds[2] = maxX;
        bounds[3] = maxY;
        return bounds;
    }

    /** A point under the transform now, x and y. */
    float mapX(float x, float y) {
        return a * x + c * y + tx;
    }

    float mapY(float x, float y) {
        return b * x + d * y + ty;
    }

    /** A node's recorded translation in the root, into a scratch array. */
    float[] recordedOrigin(int n) {
        CgSpatialTree tree = CgCanvasTables.of(recording).spatial();
        float ox = 0f, oy = 0f;
        for (; n != 0; n = tree.parent(n)) {
            ox += tree.local(n, 4);
            oy += tree.local(n, 5);
        }
        origin[0] = ox;
        origin[1] = oy;
        return origin;
    }

    /** Two {@code 0xAARRGGBB} colours multiplied channel by channel. */
    static int mul(int p, int q) {
        if (q == 0xFFFFFFFF) return p;
        if (p == 0xFFFFFFFF) return q;
        int out = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            int x = (p >>> shift) & 255, y = (q >>> shift) & 255;
            out |= ((x * y + 127) / 255) << shift;
        }
        return out;
    }
}
