package com.crystalgraphics.render.scene.renderer;

import java.util.List;
import java.util.function.Consumer;

import com.crystalgraphics.api.canvas.CgCanvas;
import com.crystalgraphics.api.canvas.CgPaintChunk;
import com.crystalgraphics.api.material.CgRenderQueue;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.render.draw.CgDrawChunk;
import com.crystalgraphics.render.draw.CgDrawCommands;
import com.crystalgraphics.render.scene.component.CgCanvasComponent;
import com.crystalgraphics.render.scene.sort.CgSortKey;
import com.crystalgraphics.render.scene.sort.CgSortLayer;
import com.crystalgraphics.render.stage.CgStageFiring;

import org.joml.Matrix4dc;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * A view's canvas components as draws among its translucent ones: each painting stands on its plane, relative to the
 * eye, at its distance.
 */
final class CgScenePaintings implements Consumer<CgDrawChunk> {

    /** Toward the eye by 0.025% of the distance, as vanilla layers its block outline: one flat on a face would else tie. */
    private static final float BIAS = 0.99975f;
    /** A row of sort priority 0, so a painting and a mesh at one distance keep the order they were added. */
    private static final int PRIORITY = 128;

    private final CgCanvas canvas = new CgCanvas();
    private final Matrix4f plane = new Matrix4f();
    private final Vector3d middle = new Vector3d();
    private final Quaternionf turn = new Quaternionf();
    private final Vector3f forward = new Vector3f();
    private CgDrawCommands into;
    private long key;

    void add(CgStageFiring firing, CgCamera camera, CgDrawCommands commands, List<CgCanvasComponent> canvases) {
        into = commands;
        camera.view().positiveZ(forward).negate();
        canvas.beginPaintings(firing.recording(), firing.target(), camera, this);
        for (int i = 0; i < canvases.size(); i++) {
            CgCanvasComponent c = canvases.get(i);
            if (c == null || !c.visible() || !firing.view().sees(c)) continue;
            Matrix4dc world = c.worldTransform();
            world.getTranslation(middle).sub(camera.x(), camera.y(), camera.z());
            // As a mesh row measures: how far ahead of the eye along the view's forward, 0 behind it
            float distance = Math.max(0f, (float) (middle.x * forward.x + middle.y * forward.y + middle.z * forward.z));
            key = CgSortKey.transparent(CgRenderQueue.TRANSPARENT_THRESHOLD, CgSortLayer.DEFAULT.rank(), distance, false, PRIORITY,
                    0, distance);
            paint(c, world);
        }
        canvas.end();
        into = null;
    }

    private void paint(CgCanvasComponent c, Matrix4dc world) {
        float ppb = c.pixelsPerBlock(), w = c.width() * ppb, h = c.height() * ppb;
        plane.scaling(BIAS)
                .translate((float) middle.x, (float) middle.y, (float) middle.z)
                .rotate(world.getNormalizedRotation(turn))
                .translate(-c.width() * 0.5f, c.height() * 0.5f, 0f)
                .scale(1f / ppb, -1f / ppb, 1f / ppb);
        canvas.save();
        canvas.plane(plane);
        CgPaintChunk kept = c.kept();
        if (!canvas.replay(kept)) {
            canvas.beginChunk();
            c.painter().paint(canvas, w, h);
            canvas.endChunk(kept);
        }
        canvas.restore();
    }

    @Override
    public void accept(CgDrawChunk chunk) {
        into.painted(chunk, key);
    }
}
