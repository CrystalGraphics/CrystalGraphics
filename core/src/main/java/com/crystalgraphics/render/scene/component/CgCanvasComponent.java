package com.crystalgraphics.render.scene.component;

import java.util.Objects;

import javax.annotation.Nullable;

import com.crystalgraphics.api.canvas.CgCanvas;
import com.crystalgraphics.api.canvas.CgPaintChunk;
import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.api.paint.effect.CgBackdropFilter;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.media.clock.CgMediaTimeline;
import com.crystalgraphics.gpu.resource.CgFrameRing;
import com.crystalgraphics.render.graph.CgExecutor;
import com.crystalgraphics.render.scene.batch.CgMeshBatches;
import com.crystalgraphics.render.scene.sort.CgSortLayer;
import com.crystalgraphics.render.target.CgRenderTarget;
import com.crystalgraphics.render.view.CgView;
import com.crystalgraphics.shape.bounds.CgAABB;
import com.crystalgraphics.widget.CgUserWidget;

import lombok.extern.java.Log;

import org.joml.Matrix3f;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * A painting standing in the world, drawn by the 2D canvas straight into the scene: a sign, a plate, a readout, a
 * marker. Sharp at any distance, depth-tested, sorted among the translucent draws.
 *
 * <pre>{@code
 * CgCanvasComponent sign = scene.canvas((canvas, w, h) -> canvas.box(0, 0, w, h).fill(0xC0101418).radius(12).draw())
 *         .size(2f, 1f).at(x, y, z).rotation(facingSouth).spawn();      // 200 x 100 painting pixels
 * sign.repaint();                                                       // what it shows changed
 * }</pre>
 *
 * <pre>{@code
 * scene.canvas(plate).facing(CgQuadComponent.Facing.CAMERA).size(1.2f, 0.3f).at(x, y, z).spawn();  // turns with the view
 * scene.canvas(marker).screenSize(96, 24).at(x, y, z).spawn();          // 96 x 24 screen pixels at any distance
 * scene.canvas(hint).foreground(true).size(1f, 0.25f).at(x, y, z).spawn();   // over everything
 * scene.canvas(damage).size(0.5f, 0.2f).at(x, y, z).once();             // this frame only
 * }</pre>
 *
 * <ul>
 *   <li>It stands about its position. {@link #size} is in blocks, painted at {@link #pixelsPerBlock}, 100 unless said.</li>
 *   <li>The painting is kept: the painter runs again only after {@link #repaint}, where what it drew cannot be kept (an
 *       animating material), or where it comes to stand much larger or smaller on screen.</li>
 *   <li>A painter that opens a layer, filters a backdrop or blends by a mode is painted into a picture instead, and that
 *       shown: sharp at the size it stands, a frame late the first time. Its backdrop is the painting itself; for the
 *       scene behind, {@link #backdropFilter}.</li>
 *   <li>A painter that throws is logged once and its component draws nothing until {@link #repaint}.</li>
 *   <li>Render thread, as its scene.</li>
 * </ul>
 */
@Log
public final class CgCanvasComponent extends CgPrimitiveComponent<CgCanvasComponent> {

    static final String SOLID_SHADER = "crystalgraphics:shaders/materials/surface/solid_backing.shader";

    private CgCanvasPainter painter;
    private boolean afterPost;
    @Nullable
    private CgUserWidget widget;
    private long widgetChanges;
    /** Its picture route: painted into a texture of its own, where a layer, backdrop filter or blend mode asked. */
    private boolean pictured;
    @Nullable
    private CgRenderTarget picture;
    /** The painting size and raster its last view asked its picture for, and the epoch of an animated one in it. */
    private float paintWidth, paintHeight, paintRaster = 1f;
    private int paintedEpoch = -1;
    @Nullable
    private CgBackdropFilter glassFilter;
    private float glassRadius, glassUnit = Float.NaN;
    @Nullable
    private CgMaterialInstance glass;
    private final CgMeshCollector collector = new CgMeshCollector();
    private final Quaternionf turn = new Quaternionf();
    private final Matrix3f basis = new Matrix3f();
    private final Vector3f eyeSpace = new Vector3f();
    /** The backing's corner radius in painting pixels, -1 for none. */
    private float solidRadius = -1f;
    private CgMaterialInstance backing;
    private float backingWidth = Float.NaN, backingHeight = Float.NaN, backingRadius = Float.NaN;
    private final CgPaintChunk kept = new CgPaintChunk();
    private float width = 1f, height = 1f, pixelsPerBlock = 100f, screenWidth, screenHeight, raster;
    private CgQuadComponent.Facing facing = CgQuadComponent.Facing.NONE;
    private boolean foreground, stale, failed;
    private int slot = -1;
    private long onceFrame = -1;

    CgCanvasComponent(CgScenePrimitives scene, CgCanvasPainter painter) {
        super(scene);
        this.painter = Objects.requireNonNull(painter, "painter");
    }

    /** Its width and height in blocks. 1 by 1 unless set. */
    public CgCanvasComponent size(float width, float height) {
        this.width = width;
        this.height = height;
        screenWidth = screenHeight = 0f;
        return repaint();
    }

    /** The painting pixels a block of its {@link #size} holds. */
    public CgCanvasComponent pixelsPerBlock(float pixels) {
        this.pixelsPerBlock = pixels;
        return repaint();
    }

    /**
     * Covers {@code width} by {@code height} screen pixels at any distance, facing the camera, a painting pixel a screen
     * pixel. {@link #size} goes back to blocks.
     */
    public CgCanvasComponent screenSize(float width, float height) {
        this.screenWidth = width;
        this.screenHeight = height;
        return repaint();
    }

    /** How it turns toward the view; its own rotation unless said. A {@link #screenSize} painting always faces it. */
    public CgCanvasComponent facing(CgQuadComponent.Facing facing) {
        this.facing = Objects.requireNonNull(facing, "facing");
        return this;
    }

    /** Drawn over everything, whatever stands before it. */
    public CgCanvasComponent foreground(boolean over) {
        if (over == foreground) return this;
        foreground = over;
        return repaint();
    }

    /**
     * Drawn over the finished picture, after post-processing and temporal anti-aliasing: the HUD's colours exactly, and
     * no ghosting where it moves. Still hidden by solid geometry in front, but not sorted among translucents, not bloomed
     * or fogged, and edges against that geometry may shimmer under temporal anti-aliasing.
     *
     * <pre>{@code
     * scene.canvas(nameplate).facing(CgQuadComponent.Facing.CAMERA).afterPost(true).at(x, y, z).spawn();
     * }</pre>
     */
    public CgCanvasComponent afterPost(boolean afterPost) {
        this.afterPost = afterPost;
        return this;
    }

    public boolean afterPost() {
        return afterPost;
    }

    /**
     * Glass behind the painting: the scene through {@code filter}, its lengths and {@code radius} in painting pixels,
     * its blur in screen pixels. Paint over it what should show on the pane.
     *
     * <pre>{@code
     * scene.canvas(card).backdropFilter(CgBackdropFilter.FROSTED, 16f).size(2f, 1f).at(x, y, z).spawn();
     * }</pre>
     *
     * <p>Spawned components alone, not {@link #once}, and none in the foreground.</p>
     */
    public CgCanvasComponent backdropFilter(CgBackdropFilter filter, float radius) {
        glassFilter = Objects.requireNonNull(filter, "filter");
        glassRadius = Math.max(0f, radius);
        glassUnit = Float.NaN;
        return this;
    }

    /**
     * Shows {@code widget}, laid out at {@code designWidth} by {@code designHeight} widget units over the whole painting,
     * and painted again whenever anything it shows changes. Render thread, as the widget.
     */
    public CgCanvasComponent widget(CgUserWidget widget, float designWidth, float designHeight) {
        Objects.requireNonNull(widget, "widget");
        if (!(designWidth > 0f && designHeight > 0f)) {
            throw new IllegalArgumentException("design size " + designWidth + " x " + designHeight + ": both above 0");
        }
        widget.allot(designWidth, designHeight);
        this.widget = widget;
        widgetChanges = widget.changes();
        painter = (canvas, w, h) -> {
            canvas.save().scale(w / designWidth, h / designHeight);
            widget.paint(canvas);
            canvas.restore();
        };
        pictured = false;
        return repaint();
    }

    /**
     * Hides what is behind it from everything drawn after the solid scene, as a screen does: depth is written over its
     * rect, corners of {@code radius} painting pixels left out, whatever the painter leaves clear. Without it a painting
     * is a translucent draw, and a glow behind it shows through.
     *
     * <pre>{@code
     * scene.canvas(screen).size(4f, 2.25f).solid(12f).at(x, y, z).spawn();
     * }</pre>
     *
     * <ul>
     *   <li>Paint its whole face: a clear part shows what was drawn before it, with glows behind it cut away.</li>
     *   <li>Spawned components alone, not {@link #once}.</li>
     * </ul>
     */
    public CgCanvasComponent solid(float radius) {
        solidRadius = Math.max(0f, radius);
        return this;
    }

    /** {@link #solid(float)} with square corners. */
    public CgCanvasComponent solid() {
        return solid(0f);
    }

    /** What it shows changed: painted again at its next draw. */
    public CgCanvasComponent repaint() {
        stale = true;
        failed = false;
        return this;
    }

    /** Draws it in this frame alone, without spawning it: set it up again, or call this again, each frame. */
    public void once() {
        onceFrame = CgFrameRing.frame();
        scene.onceCanvas(this);
    }

    public float width() {
        return width;
    }

    public float height() {
        return height;
    }

    public float pixelsPerBlock() {
        return pixelsPerBlock;
    }

    /** Its width in screen pixels where {@link #screenSize} gave one, else 0. */
    public float screenWidth() {
        return screenWidth;
    }

    public float screenHeight() {
        return screenHeight;
    }

    public CgQuadComponent.Facing facing() {
        return facing;
    }

    public boolean foreground() {
        return foreground;
    }

    public CgCanvasPainter painter() {
        return painter;
    }

    // -- The renderer's side ------------------------------------------------

    public CgSortLayer sortLayer() {
        return layer;
    }

    public int priority() {
        return sortPriority;
    }

    /** The frame {@link #once} last asked for, -1 for never. */
    public long onceFrame() {
        return onceFrame;
    }

    /**
     * The painting kept between frames at {@code raster} pixels a painting pixel, emptied first where {@link #repaint}
     * asked or the raster changed.
     */
    public CgPaintChunk kept(float raster) {
        widgetChanged();
        if (stale || raster != this.raster) {
            kept.clear();
            stale = false;
            this.raster = raster;
        }
        return kept;
    }

    /** Whether it draws a picture of its painting rather than the painting itself. */
    public boolean pictured() {
        return pictured;
    }

    /**
     * Its picture route, asked by a view drawing it {@code width} by {@code height} painting pixels at {@code raster}
     * screen pixels each: the picture to show, or null before its first is painted.
     */
    @Nullable
    public CgTexture picture(float width, float height, float raster) {
        pictured = true;
        paintWidth = width;
        paintHeight = height;
        paintRaster = raster;
        return picture != null ? picture.texture() : null;
    }

    /** Engine side, before the frame's first view: paints its picture where it changed. Render thread, outside a recording. */
    void updatePicture(CgCanvas canvas) {
        if (!pictured || failed || !(paintWidth > 0f)) return;
        widgetChanged();
        int wide = Math.max(1, Math.round(paintWidth * paintRaster)), high = Math.max(1, Math.round(paintHeight * paintRaster));
        boolean resized = picture == null || picture.width() != wide || picture.height() != high;
        if (!resized && !stale && (paintedEpoch < 0 || paintedEpoch == CgMediaTimeline.epoch())) return;
        if (resized) {
            if (picture != null) picture.release();
            picture = CgRenderTarget.create("canvas_picture", wide, high, CgRenderTarget.Format.RGBA16F)
                    .clearColor(0f, 0f, 0f, 0f);
        }
        boolean again;
        try (CgExecutor.Into ignored = CgExecutor.into(picture.beginDraw(false))) {
            canvas.beginNow(wide, high);
            long degraded = canvas.degradedDraws(), live = canvas.liveDraws(), playback = canvas.playbackDraws();
            int epoch = CgMediaTimeline.epoch();
            canvas.save().scale(wide / paintWidth, high / paintHeight);
            painter.paint(canvas, paintWidth, paintHeight);
            canvas.restore();
            again = canvas.degradedDraws() != degraded || canvas.liveDraws() != live;
            paintedEpoch = canvas.playbackDraws() != playback ? epoch : -1;
            canvas.end();
        } catch (RuntimeException e) {
            canvas.abandon();
            log.warning(this + " draws nothing until repaint(): its painter threw " + e);
            failed();
            return;
        }
        picture.drawn();
        // Again next frame where keeping it would freeze it: what was still loading, and a material's draw
        stale = again;
    }

    private void widgetChanged() {
        if (widget != null && widget.changes() != widgetChanges) {
            widgetChanges = widget.changes();
            stale = true;
        }
    }

    /** Its painter threw: drawn no more until {@link #repaint}. */
    public void failed() {
        failed = true;
        kept.clear();
    }

    public boolean drawable() {
        return !failed;
    }

    @Override
    void onSpawn() {
        slot = scene.holdCanvas(this);
    }

    @Override
    void onRemove() {
        scene.dropCanvas(slot);
        slot = -1;
        kept.clear();
        if (picture != null) {
            picture.release();
            picture = null;
        }
    }

    @Override
    void onMoved() {
    }

    @Override
    void onLooked() {
    }

    @Override
    boolean kindBounds(CgAABB out) {
        return false;
    }

    @Override
    void gather(CgView view, CgCamera camera, CgMeshBatches out, CgSceneGather gather) {
        if (failed || foreground || solidRadius < 0f && glassFilter == null) return;
        Matrix4d w = world();
        // A painting pixel in blocks, and the size in painting pixels, as the painting itself is sized
        float unit, boxWide, boxHigh;
        if (screenWidth > 0f) {
            float depth = -camera.view().transformPosition(eyeSpace.set((float) (w.m30() - camera.x()),
                    (float) (w.m31() - camera.y()), (float) (w.m32() - camera.z()))).z;
            if (depth <= 1e-3f) return;
            unit = depth / (Math.abs(camera.projection().m11()) * Math.max(1, view.outputHeight()) * 0.5f);
            boxWide = screenWidth;
            boxHigh = screenHeight;
        } else {
            unit = 1f / pixelsPerBlock;
            boxWide = width * pixelsPerBlock;
            boxHigh = height * pixelsPerBlock;
        }
        orient(w, camera, screenWidth > 0f ? CgQuadComponent.Facing.CAMERA : facing);
        collector.begin(out, this, camera, gather);
        if (solidRadius >= 0f) {
            if (backing == null) backing = CgMaterial.load(SOLID_SHADER).instance();
            if (boxWide != backingWidth || boxHigh != backingHeight || solidRadius != backingRadius) {
                backing.vec2("_BoxSize", backingWidth = boxWide, backingHeight = boxHigh);
                backing.set1f("_CornerRadius", backingRadius = solidRadius);
            }
            row(w, backing, boxWide * unit, boxHigh * unit);
        }
        if (glassFilter != null) {
            if (glass == null) glass = CgMaterial.load(CgQuadComponent.GLASS_SHADER).instance();
            if (unit != glassUnit) {
                glassUnit = unit;
                glass.set1f("_Blur", glassFilter.blur());
                glassFilter.scaled(unit).writeTo(glass);
                float r = glassRadius * unit;
                glass.vec4("_CornerRadius", r, r, r, r);
            }
            glass.vec2("_BoxSize", boxWide * unit, boxHigh * unit);
            row(w, glass, boxWide * unit, boxHigh * unit);
        }
    }

    private void row(Matrix4d w, CgMaterialInstance material, float wide, float high) {
        collector.mesh(CgQuadComponent.QUAD, material).at(w.m30(), w.m31(), w.m32()).rotation(turn)
                .scale(wide, high, 1f).add();
    }

    /** {@link #turn}: how it faces under {@code camera}. */
    private void orient(Matrix4d w, CgCamera camera, CgQuadComponent.Facing facing) {
        if (facing == CgQuadComponent.Facing.NONE) {
            w.getNormalizedRotation(turn);
            return;
        }
        Matrix4f v = camera.view();
        float rx = v.m00(), ry = v.m10(), rz = v.m20();
        float ux = v.m01(), uy = v.m11(), uz = v.m21();
        float bx = v.m02(), by = v.m12(), bz = v.m22();
        if (facing == CgQuadComponent.Facing.UPRIGHT) {
            float len = (float) Math.sqrt(bx * bx + bz * bz);
            bx = len < 1e-6f ? 0f : bx / len;
            bz = len < 1e-6f ? 1f : bz / len;
            by = 0f;
            ux = 0f;
            uy = 1f;
            uz = 0f;
            rx = bz;
            ry = 0f;
            rz = -bx;
        }
        turn.setFromNormalized(basis.set(rx, ry, rz, ux, uy, uz, bx, by, bz));
    }

    @Override
    public String toString() {
        return screenWidth > 0f ? "CgCanvasComponent(" + screenWidth + " x " + screenHeight + " px)"
                : "CgCanvasComponent(" + width + " x " + height + ")";
    }
}
