package com.crystalgraphics.render.scene.component;

import java.util.Objects;

import javax.annotation.Nullable;

import com.crystalgraphics.api.canvas.CgPaintChunk;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.gpu.resource.CgFrameRing;
import com.crystalgraphics.render.scene.batch.CgMeshBatches;
import com.crystalgraphics.render.scene.sort.CgSortLayer;
import com.crystalgraphics.render.view.CgView;
import com.crystalgraphics.shape.bounds.CgAABB;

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
 *   <li>Layers, backdrop filters and blend modes have no form on a plane. A painter that throws is logged once and its
 *       component draws nothing until {@link #repaint}.</li>
 *   <li>Render thread, as its scene.</li>
 * </ul>
 */
public final class CgCanvasComponent extends CgPrimitiveComponent<CgCanvasComponent> {

    private final CgCanvasPainter painter;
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
        if (stale || raster != this.raster) {
            kept.clear();
            stale = false;
            this.raster = raster;
        }
        return kept;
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
    }

    @Override
    public String toString() {
        return screenWidth > 0f ? "CgCanvasComponent(" + screenWidth + " x " + screenHeight + " px)"
                : "CgCanvasComponent(" + width + " x " + height + ")";
    }
}
