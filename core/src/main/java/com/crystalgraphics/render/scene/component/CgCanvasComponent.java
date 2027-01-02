package com.crystalgraphics.render.scene.component;

import java.util.Objects;

import com.crystalgraphics.api.canvas.CgPaintChunk;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.render.scene.batch.CgMeshBatches;
import com.crystalgraphics.render.view.CgView;
import com.crystalgraphics.shape.bounds.CgAABB;

/**
 * A painting standing in the world until removed, drawn by the 2D canvas straight into the scene: a sign, a plate, a
 * readout. Sharp at any distance, depth-tested, sorted among the translucent draws.
 *
 * <pre>{@code
 * CgCanvasComponent sign = scene.canvas((canvas, w, h) -> canvas.box(0, 0, w, h).fill(0xC0101418).radius(12).draw())
 *         .size(2f, 1f).at(x, y, z).rotation(facingSouth).spawn();
 * sign.repaint();                                   // what it shows changed
 * }</pre>
 *
 * <ul>
 *   <li>Its size is in blocks; it paints {@link #pixelsPerBlock} pixels a block, 100 unless said, about its middle.</li>
 *   <li>The painting is kept: the painter runs again only after {@link #repaint}, or where it cannot be kept.</li>
 *   <li>Render thread, as its scene.</li>
 * </ul>
 */
public final class CgCanvasComponent extends CgPrimitiveComponent<CgCanvasComponent> {

    private final CgCanvasPainter painter;
    private final CgPaintChunk kept = new CgPaintChunk();
    private float width = 1f, height = 1f, pixelsPerBlock = 100f;
    private int slot = -1;

    CgCanvasComponent(CgScenePrimitives scene, CgCanvasPainter painter) {
        super(scene);
        this.painter = Objects.requireNonNull(painter, "painter");
    }

    /** Its width and height in blocks. 1 by 1 unless set. */
    public CgCanvasComponent size(float width, float height) {
        this.width = width;
        this.height = height;
        return repaint();
    }

    /** The pixels it paints a block with. */
    public CgCanvasComponent pixelsPerBlock(float pixels) {
        this.pixelsPerBlock = pixels;
        return repaint();
    }

    /** What it shows changed: painted again at its next frame. */
    public CgCanvasComponent repaint() {
        kept.clear();
        return this;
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

    public CgCanvasPainter painter() {
        return painter;
    }

    /** The painting the renderer keeps between frames. */
    public CgPaintChunk kept() {
        return kept;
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
        return "CgCanvasComponent(" + width + " x " + height + ")";
    }
}
