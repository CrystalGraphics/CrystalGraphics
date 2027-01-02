package com.crystalgraphics.render.scene.renderer;

import java.util.List;
import java.util.function.Consumer;

import com.crystalgraphics.api.canvas.CgCanvas;
import com.crystalgraphics.api.canvas.CgNotOnPlane;
import com.crystalgraphics.api.canvas.CgPaintChunk;
import com.crystalgraphics.api.material.CgRenderQueue;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.render.draw.CgDrawChunk;
import com.crystalgraphics.render.draw.CgDrawCommands;
import com.crystalgraphics.render.scene.component.CgCanvasComponent;
import com.crystalgraphics.render.scene.component.CgQuadComponent;
import com.crystalgraphics.render.scene.sort.CgSortKey;
import com.crystalgraphics.render.scene.sort.CgSortLayer;
import com.crystalgraphics.render.stage.CgStageFiring;

import lombok.extern.java.Log;

import org.joml.Matrix4dc;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * A view's canvas components as draws among its translucent ones: each painting stands on its plane, relative to the
 * eye, sorted by how far ahead it is.
 */
@Log
final class CgScenePaintings implements Consumer<CgDrawChunk> {

    /** Toward the eye by 0.025% of the distance, as vanilla layers its block outline: one flat on a face would else tie. */
    private static final float BIAS = 0.99975f;
    /** A painting's most raster pixels a side. */
    private static final float MAX_PIXELS = 4096f;

    private final CgCanvas canvas = new CgCanvas();
    private final Matrix4f plane = new Matrix4f(), clip = new Matrix4f();
    private final Vector3d at = new Vector3d();
    /** The plane's axes in the world, unit long: along the painting's x, up its y, and out of it. */
    private final Vector3f right = new Vector3f(), up = new Vector3f(), out = new Vector3f();
    private final Vector3f middle = new Vector3f(), corner = new Vector3f(), forward = new Vector3f();
    private final Vector3f eye = new Vector3f();
    private final Vector4f projected = new Vector4f();

    private CgStageFiring firing;
    private CgCamera camera;
    private CgDrawCommands into;
    private int targetWidth, targetHeight;
    private long key;

    void add(CgStageFiring firing, CgCamera camera, CgDrawCommands commands, List<CgCanvasComponent> spawned,
             List<CgCanvasComponent> once, boolean afterPost) {
        this.firing = firing;
        this.camera = camera;
        this.into = commands;
        // The output's pixels: a view upscaling its world draws it smaller than it is seen
        targetWidth = Math.max(1, firing.view().outputWidth());
        targetHeight = Math.max(1, firing.view().outputHeight());
        clip.set(camera.projection()).mul(camera.view());
        camera.view().positiveZ(forward).negate();
        camera.view().originAffine(eye);
        canvas.beginPaintings(firing.recording(), firing.target(), camera, this);
        for (int i = 0; i < spawned.size(); i++) {
            CgCanvasComponent c = spawned.get(i);
            if (c != null && c.afterPost() == afterPost && c.drawnFrom(camera.x(), camera.y(), camera.z())
                    && firing.view().sees(c)) draw(c);
        }
        for (int i = 0; i < once.size(); i++) {
            CgCanvasComponent c = once.get(i);
            if (c.afterPost() == afterPost && c.drawnFrom(camera.x(), camera.y(), camera.z())) draw(c);
        }
        canvas.end();
        this.firing = null;
        this.into = null;
    }

    private void draw(CgCanvasComponent c) {
        if (!c.drawable()) return;
        Matrix4dc world = c.worldTransform();
        world.getTranslation(at).sub(camera.x(), camera.y(), camera.z());
        middle.set((float) at.x, (float) at.y, (float) at.z);
        boolean screen = c.screenWidth() > 0f;
        orient(world, screen ? CgQuadComponent.Facing.CAMERA : c.facing());

        // A painting pixel in blocks, and the screen pixels it covers at the painting's middle
        float depth = -camera.view().transformPosition(corner.set(middle)).z;
        float perPixelAtOne = Math.abs(camera.projection().m11()) * targetHeight * 0.5f;
        float unit, w, h, raster;
        if (screen) {
            if (depth <= 1e-3f) return;
            unit = depth / perPixelAtOne;
            w = c.screenWidth();
            h = c.screenHeight();
            raster = 1f;
        } else {
            float ppb = c.pixelsPerBlock();
            unit = 1f / ppb;
            w = c.width() * ppb;
            h = c.height() * ppb;
            raster = raster(unit * perPixelAtOne / Math.max(1e-3f, depth), Math.max(w, h));
        }
        if (!(w > 0f) || !(h > 0f)) return;

        // Its top left
        corner.set(middle).fma(-w * unit * 0.5f, right).fma(h * unit * 0.5f, up);
        if (screen) snap(unit);
        plane.set(right.x * unit, right.y * unit, right.z * unit, 0f,
                -up.x * unit, -up.y * unit, -up.z * unit, 0f,
                out.x * unit, out.y * unit, out.z * unit, 0f,
                corner.x, corner.y, corner.z, 1f)
                // About the eye, which is the origin only where the host's view holds no translation
                .translateLocal(-eye.x, -eye.y, -eye.z).scaleLocal(BIAS).translateLocal(eye.x, eye.y, eye.z);
        if (outside(plane, w, h)) return;

        float ahead = Math.max(0f, middle.dot(forward));
        CgSortLayer layer = c.foreground() && c.sortLayer() == CgSortLayer.DEFAULT ? CgSortLayer.OVERLAY : c.sortLayer();
        key = CgSortKey.transparent(CgRenderQueue.TRANSPARENT_THRESHOLD, layer.rank(), ahead, false,
                Math.max(0, Math.min(255, c.priority() + 128)), 0, ahead);
        paint(c, w, h, raster);
    }

    private void orient(Matrix4dc world, CgQuadComponent.Facing facing) {
        if (facing == CgQuadComponent.Facing.NONE) {
            right.set((float) world.m00(), (float) world.m01(), (float) world.m02()).normalize();
            up.set((float) world.m10(), (float) world.m11(), (float) world.m12()).normalize();
            out.set((float) world.m20(), (float) world.m21(), (float) world.m22()).normalize();
            return;
        }
        // The view's axes in the world are its rows. Upright keeps Y and turns the forward axis level
        Matrix4fc v = camera.view();
        right.set(v.m00(), v.m10(), v.m20());
        up.set(v.m01(), v.m11(), v.m21());
        out.set(v.m02(), v.m12(), v.m22());
        if (facing != CgQuadComponent.Facing.UPRIGHT) return;
        out.y = 0f;
        if (out.lengthSquared() < 1e-12f) out.set(0f, 0f, 1f);
        out.normalize();
        up.set(0f, 1f, 0f);
        up.cross(out, right);
    }

    /** Moves {@link #corner} so a screen-sized painting's top left lands on a whole pixel. */
    private void snap(float unit) {
        clip.transform(projected.set(corner, 1f));
        if (projected.w <= 1e-4f) return;
        float x = (projected.x / projected.w * 0.5f + 0.5f) * targetWidth;
        float y = (projected.y / projected.w * 0.5f + 0.5f) * targetHeight;
        corner.fma((Math.round(x) - x) * unit, right).fma((Math.round(y) - y) * unit, up);
    }

    /** Screen pixels a painting pixel, as a power of two: paths rasterise at it, and a step repaints. */
    private static float raster(float seen, float side) {
        float raster = 0.25f;
        while (raster < seen && raster < 4f) raster *= 2f;
        while (side * raster > MAX_PIXELS && raster > 1f / 64f) raster *= 0.5f;
        return raster;
    }

    /** Whether the painting's four corners all miss one side of the frustum. */
    private boolean outside(Matrix4f plane, float w, float h) {
        int all = 31;
        for (int i = 0; i < 4 && all != 0; i++) {
            clip.transform(plane.transform(projected.set((i & 1) * w, (i >> 1) * h, 0f, 1f)));
            float x = projected.x, y = projected.y, pw = projected.w;
            all &= (x < -pw ? 1 : 0) | (x > pw ? 2 : 0) | (y < -pw ? 4 : 0) | (y > pw ? 8 : 0) | (pw <= 0f ? 16 : 0);
        }
        return all != 0;
    }

    private void paint(CgCanvasComponent c, float w, float h, float raster) {
        canvas.paintingsOverAll(c.foreground());
        if (c.pictured()) {
            picture(c, w, h, raster);
            return;
        }
        CgPaintChunk kept = c.kept(raster);
        int before = into.size();
        try {
            canvas.save();
            canvas.plane(plane, raster);
            if (!canvas.replay(kept)) {
                canvas.beginChunk();
                c.painter().paint(canvas, w, h);
                canvas.endChunk(kept);
            }
            canvas.restore();
        } catch (CgNotOnPlane e) {
            restart(before);
            c.picture(w, h, raster);   // painted before the next frame's views
        } catch (RuntimeException e) {
            restart(before);
            log.warning(c + " draws nothing until repaint(): its painter threw " + e);
            c.failed();
        }
    }

    /** The picture route: what {@link CgCanvasComponent} painted into a texture, on the plane. */
    private void picture(CgCanvasComponent c, float w, float h, float raster) {
        CgTexture picture = c.picture(w, h, raster);
        if (picture == null) return;
        canvas.save();
        canvas.plane(plane, raster);
        // A render target's row 0 is its bottom
        canvas.box(0f, 0f, w, h).fill(picture).premultiplied().region(0f, 1f, 1f, 0f).draw();
        canvas.restore();
    }

    /** Gives up on what a painting had drawn, and on whatever it left open. */
    private void restart(int keep) {
        canvas.abandon();
        into.dropPainted(keep);
        canvas.beginPaintings(firing.recording(), firing.target(), camera, this);
    }

    @Override
    public void accept(CgDrawChunk chunk) {
        into.painted(chunk, key);
    }
}
