package com.crystalgraphics.render.scene.component;

import org.joml.Vector3d;
import com.crystalgraphics.api.canvas.CgCanvas;
import com.crystalgraphics.api.vector.CgStrokeCap;
import java.util.Arrays;

import javax.annotation.Nullable;

import org.joml.Matrix4dc;

import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.render.scene.CgScene;
import com.crystalgraphics.render.scene.batch.CgMeshBatches;
import com.crystalgraphics.render.view.CgView;
import com.crystalgraphics.shape.bounds.CgAABB;
import com.crystalgraphics.shape.bounds.CgAABBc;

/**
 * Lines and boxes in a scene, each line's width in screen pixels at any distance: Unreal's {@code ULineBatchComponent}.
 * What markers, outlines and a tool's preview draw with: a picked block's outline, a selection's box, a grid's axes.
 *
 * <pre>{@code
 * CgLineBatchComponent outline = CgLineBatchComponent.of(scene).thickness(2f).spawn();
 * for (CgAABBc box : hit.outline()) outline.box(box, 0xFF000000);     // as vanilla outlines a block
 * outline.clear();                                                     // the next pick's
 * }</pre>
 *
 * <pre>{@code
 * CgLineBatchComponent axes = CgLineBatchComponent.of(scene).foreground(true).thickness(3f).spawn();
 * axes.line(0, 0, 0, 1, 0, 0, 0xFFFF4040).line(0, 0, 0, 0, 1, 0, 0xFF40FF40).line(0, 0, 0, 0, 0, 1, 0xFF4080FF);
 * }</pre>
 *
 * <ul>
 *   <li>Lines are in its own space: placed, turned and attached as any component, they move with it.</li>
 *   <li>Depth-tested by default, writing no depth: one line never hides another. {@code foreground(true)} draws them
 *       over everything (Unreal's {@code SDPG_Foreground}).</li>
 *   <li>Unlit, translucent by their colour's alpha. Kept until {@link #clear}: unlike {@code CgDebugDraw}, nothing
 *       expires.</li>
 *   <li>Painted by the canvas as 3D strokes, anti-aliased with round ends, after the scene's translucent draws.</li>
 *   <li>Changed on any thread.</li>
 * </ul>
 */
public final class CgLineBatchComponent extends CgPrimitiveComponent<CgLineBatchComponent> {

    // Segments in its own space, six floats each, and a colour each
    private float[] points = new float[6 * 16];
    private int[] colours = new int[16];
    private int count;
    private float thickness = 1f;
    private boolean foreground;
    private final Vector3d a = new Vector3d(), b = new Vector3d();

    private CgLineBatchComponent(CgScene scene) {
        super(scene.primitives());
    }

    /** An empty batch in {@code scene}, to fill and spawn. */
    public static CgLineBatchComponent of(CgScene scene) {
        return new CgLineBatchComponent(scene);
    }

    /** Each line's width in screen pixels; 1 by default. */
    public synchronized CgLineBatchComponent thickness(float pixels) {
        if (!(pixels > 0f)) throw new IllegalArgumentException("a line's thickness is positive, not " + pixels);
        thickness = pixels;
        return this;
    }

    /** Over everything, the scene's depth ignored, where {@code on}; depth-tested by default. */
    public synchronized CgLineBatchComponent foreground(boolean on) {
        foreground = on;
        return this;
    }

    /** A line from {@code a} to {@code b}, in its own space, coloured ARGB. */
    public synchronized CgLineBatchComponent line(double ax, double ay, double az, double bx, double by, double bz, int argb) {
        if (count == colours.length) {
            colours = Arrays.copyOf(colours, count * 2);
            points = Arrays.copyOf(points, count * 12);
        }
        int at = count * 6;
        points[at] = (float) ax;
        points[at + 1] = (float) ay;
        points[at + 2] = (float) az;
        points[at + 3] = (float) bx;
        points[at + 4] = (float) by;
        points[at + 5] = (float) bz;
        colours[count++] = argb;
        boundsChanged();
        return this;
    }

    /** A box's twelve edges, in its own space. */
    public CgLineBatchComponent box(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, int argb) {
        for (int i = 0; i < 4; i++) {
            double y = (i & 1) == 0 ? minY : maxY, z = (i & 2) == 0 ? minZ : maxZ;
            line(minX, y, z, maxX, y, z, argb);
            double x = (i & 1) == 0 ? minX : maxX;
            line(x, minY, z, x, maxY, z, argb);
            double y2 = (i & 2) == 0 ? minY : maxY;
            line(x, y2, minZ, x, y2, maxZ, argb);
        }
        return this;
    }

    public CgLineBatchComponent box(CgAABBc box, int argb) {
        return box(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ(), argb);
    }

    /** Every line gone. */
    public synchronized CgLineBatchComponent clear() {
        count = 0;
        boundsChanged();
        return this;
    }

    /** How many lines it holds. */
    public synchronized int lines() {
        return count;
    }

    // ── Engine side ─────────────────────────────────────────────────────────────────────────────────────────

    public boolean isForeground() {
        return foreground;
    }

    /**
     * Its segments as the canvas's 3D strokes, about the eye at {@code (x, y, z)}. A thickness is the whole width, as
     * the line batcher's; round ends join the corners.
     */
    public synchronized void paint(CgCanvas canvas, double x, double y, double z) {
        Matrix4dc at = worldTransform();
        for (int i = 0; i < count; i++) {
            int o = i * 6;
            at.transformPosition(a.set(points[o], points[o + 1], points[o + 2]));
            at.transformPosition(b.set(points[o + 3], points[o + 4], points[o + 5]));
            canvas.spline()
                    .line((float) (a.x - x), (float) (a.y - y), (float) (a.z - z),
                            (float) (b.x - x), (float) (b.y - y), (float) (b.z - z))
                    .width(thickness).color(colours[i]).cap(CgStrokeCap.ROUND).draw();
        }
    }

    @Override
    boolean keepsCommands() {
        return false;
    }

    @Override
    public boolean keepsPrevious() {
        return false;
    }

    @Override
    void onSpawn() {
        scene.holdLines(this);
    }

    @Override
    void onRemove() {
        scene.dropLines(this);
    }

    @Override
    void onMoved() {
    }

    @Override
    void onLooked() {
    }

    @Override
    synchronized boolean kindBounds(CgAABB out) {
        if (count == 0) return false;
        float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, z0 = Float.MAX_VALUE;
        float x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE, z1 = -Float.MAX_VALUE;
        for (int i = 0; i < count * 6; i += 3) {
            x0 = Math.min(x0, points[i]);
            y0 = Math.min(y0, points[i + 1]);
            z0 = Math.min(z0, points[i + 2]);
            x1 = Math.max(x1, points[i]);
            y1 = Math.max(y1, points[i + 1]);
            z1 = Math.max(z1, points[i + 2]);
        }
        out.set(x0, y0, z0, x1, y1, z1);
        return true;
    }

    // Painted by the scene renderer (paint), not drawn as rows
    @Override
    void gather(CgView view, CgCamera camera, CgMeshBatches out, CgSceneGather gather) {
    }
}
