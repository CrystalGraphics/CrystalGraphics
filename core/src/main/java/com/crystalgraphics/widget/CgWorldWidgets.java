package com.crystalgraphics.widget;

import com.crystalgraphics.world.placement.client.CgEye;
import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.api.mesh.CgMesh;
import com.crystalgraphics.api.mesh.CgMeshShapes;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.render.graph.CgDepthAccess;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRasterPass;
import com.crystalgraphics.render.precache.CgPipelineList;
import com.crystalgraphics.render.stage.CgRenderStage;
import com.crystalgraphics.render.stage.CgStageFrame;
import com.crystalgraphics.render.target.CgRenderTarget;
import com.crystalgraphics.render.view.CgView;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector4f;

import com.crystalgraphics.platform.world.CgLevels;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/*
 * Draws the widgets standing in the world, at the transparent stage, furthest first. A widget that asked for its backdrop
 * has the scene behind it mapped into its shape beforehand, in the same firing, so nothing lags.
 */
final class CgWorldWidgets {

    private static final String BACKDROP = "crystalgraphics:shaders/world/panel_backdrop.shader";
    private static final String PICTURE = "crystalgraphics:shaders/materials/surface/picture.shader";
    /* Before the backdrop is read, so it holds the opaque world and no widget */
    private static final int ORDER = 1000;

    private static final List<CgWidgetComponent> ALL = new ArrayList<>();
    private static final int MOST_LIVE = 8;
    static volatile long budgetNanos = (long) (Double.parseDouble(
            System.getProperty("crystalgraphics.widget.worldBudgetMs", "3")) * 1_000_000);
    private static boolean registered;
    static volatile boolean allHidden;

    private CgWorldWidgets() {
    }

    static void add(CgWidgetComponent widget) {
        if (!registered) {
            registered = true;
            CgRenderStage.TRANSLUCENT.register(ORDER, CgWorldWidgets::draw);
        }
        ALL.add(widget);
    }

    static void remove(CgWidgetComponent widget) {
        ALL.remove(widget);
    }

    static List<CgWidgetComponent> all() {
        return ALL;
    }

    static void precache(CgPipelineList list) {
        list.add(CgMaterial.load(BACKDROP), false);
    }

    /* One widget's targets and materials, kept while it stands */
    static final class Drawn {
        private CgRenderTarget behind, small;
        private CgMaterialInstance map, shown, copy;
        /* What it drew last, what drawing it costs, and whether it was in view then */
        private CgTexture last;
        private long cost;
        private boolean seen, still;

        void release() {
            if (behind != null) behind.release();
            if (small != null) small.release();
            behind = small = null;
            last = null;
        }
    }

    private static void draw(CgStageFrame frame) {
        if (ALL.isEmpty() || frame.view() != CgView.main()) return;
        CgCamera eye = frame.camera();
        Object level = CgLevels.clientLevel();
        for (int i = ALL.size() - 1; i >= 0; i--) {
            if (ALL.get(i).world != level) ALL.get(i).remove();
        }
        CgEye viewer = CgEye.of(eye);
        for (CgWidgetComponent widget : ALL) widget.carry(viewer);
        if (allHidden) return;
        CgWidgetInteraction.frame(eye);
        List<CgWidgetComponent> order = new ArrayList<>(ALL);
        order.sort(Comparator.comparingDouble((CgWidgetComponent widget) -> {
            double dx = widget.placement.x() - eye.x(), dy = widget.placement.y() - eye.y();
            double dz = widget.placement.z() - eye.z();
            return dx * dx + dy * dy + dz * dz;
        }).reversed());
        budget(order);
        for (CgWidgetComponent widget : order) {
            if (!widget.hidden) draw(frame, eye, widget);
        }
    }

    /*
     * Nearest first, panels are live until their cost passes the frame's budget or there are too many: the rest keep
     * the picture they have. The nearest, and the one pointed at, are always live.
     */
    private static void budget(List<CgWidgetComponent> furthestFirst) {
        long spent = 0;
        int live = 0;
        for (int i = furthestFirst.size() - 1; i >= 0; i--) {
            CgWidgetComponent widget = furthestFirst.get(i);
            Drawn drawn = widget.drawn;
            if (widget.hidden) continue;
            drawn.still = drawn.last != null && live > 0 && !CgWidgetInteraction.on(widget)
                    && (live >= MOST_LIVE || spent + drawn.cost > budgetNanos);
            if (!drawn.still && drawn.seen) {
                live++;
                spent += drawn.cost;
            }
        }
    }

    private static void draw(CgStageFrame frame, CgCamera eye, CgWidgetComponent widget) {
        Drawn drawn = widget.drawn;
        int width = widget.pixels;
        int height = Math.max(1, Math.round(width * widget.placement.height() / widget.placement.width()));
        Matrix4f model = new Matrix4f()
                .translation((float) (widget.placement.x() - eye.x()), (float) (widget.placement.y() - eye.y()),
                        (float) (widget.placement.z() - eye.z()))
                .rotate(widget.placement.rotation(new Quaternionf()))
                .scale(widget.placement.width(), widget.placement.height(), 1);
        CgMesh quad = CgMeshShapes.quad();
        Matrix4f clip = new Matrix4f(eye.projection()).mul(eye.view()).mul(model);
        // Out of view, its content is neither asked nor painted: Unreal's redraw-when-recently-rendered
        drawn.seen = !outside(clip);
        if (!drawn.seen) return;
        if (drawn.still) {
            show(frame, eye, drawn, drawn.last, model);
            return;
        }
        long began = System.nanoTime();
        CgTexture backdrop = null;
        if (widget.backdrop) {
            if (drawn.behind == null || drawn.behind.width() != width || drawn.behind.height() != height) {
                drawn.release();
                drawn.behind = CgRenderTarget.create("widget_backdrop", width, height, CgRenderTarget.Format.RGBA16F);
            }
            if (drawn.map == null) drawn.map = CgMaterial.load(BACKDROP).instance();
            map(drawn.map, clip);
            CgCamera flat = new CgCamera().screenLens(width, height);
            CgRasterPass behind = frame.recording().raster("widget.backdrop")
                    .color(CgGraphTexture.imported("widget.backdrop", drawn.behind.beginDraw(false)), CgLoad.CLEAR)
                    .camera(flat).readsColor(frame.target());
            behind.draw(quad, drawn.map)
                    .transform(new Matrix4f().translation(width / 2f, height / 2f, 0).scale(width, -height, 1));
            behind.end();
            drawn.behind.drawn();
            backdrop = drawn.behind.texture();
        }
        CgTexture picture = widget.content.draw(frame, width, height, backdrop);
        drawn.cost = (drawn.cost * 4 + System.nanoTime() - began) / 5;
        if (picture == null) return;
        // Drawn well under its picture's size, single pixels would be skipped and text would shimmer: from mips then
        if (across(clip, frame.width(), frame.height()) < width * 0.75f) picture = mipped(frame, drawn, picture, width, height);
        drawn.last = picture;
        show(frame, eye, drawn, picture, model);
    }

    private static void show(CgStageFrame frame, CgCamera eye, Drawn drawn, CgTexture picture, Matrix4f model) {
        if (drawn.shown == null) drawn.shown = CgMaterial.load(PICTURE).instance();
        drawn.shown.sampler("_Picture", 0, picture);
        CgRasterPass pass = frame.recording().raster("widget.world").color(frame.target(), CgLoad.load())
                .depth(frame.depth(), CgLoad.load(), CgDepthAccess.WRITE).camera(eye);
        // A canvas target's rows run up where an image's run down, and the picture shader reads an image
        pass.draw(CgMeshShapes.quad(), drawn.shown).transform(model.scale(1, -1, 1));
        pass.end();
    }

    /*
     * The picture copied into a target that keeps a chain of halves. The chain is built here, before this frame's copy
     * runs, so it is a frame behind the full size; the first frame has none and draws the picture itself.
     */
    private static CgTexture mipped(CgStageFrame frame, Drawn drawn, CgTexture picture, int width, int height) {
        boolean built = drawn.small != null && drawn.small.width() == width && drawn.small.height() == height;
        if (!built) {
            if (drawn.small != null) drawn.small.release();
            drawn.small = CgRenderTarget.withMips("widget_picture", width, height, CgRenderTarget.Format.RGBA8);
        }
        if (drawn.copy == null) drawn.copy = CgMaterial.load(PICTURE).instance();
        drawn.copy.sampler("_Picture", 0, picture);
        if (built) drawn.small.drawn();
        CgRasterPass pass = frame.recording().raster("widget.mips")
                .color(CgGraphTexture.imported("widget.mips", drawn.small.beginDrawKept(false)), CgLoad.CLEAR)
                .camera(new CgCamera().screenLens(width, height));
        pass.draw(CgMeshShapes.quad(), drawn.copy)
                .transform(new Matrix4f().translation(width / 2f, height / 2f, 0).scale(width, height, 1));
        pass.end();
        return built ? drawn.small.texture() : picture;
    }

    /* How many screen pixels the panel's longer top or bottom edge spans; all of them once a corner is behind the eye */
    private static float across(Matrix4f clip, int screenWidth, int screenHeight) {
        float longest = 0;
        for (int row = 0; row < 2; row++) {
            Vector4f a = clip.transform(new Vector4f(-0.5f, row - 0.5f, 0, 1));
            Vector4f b = clip.transform(new Vector4f(0.5f, row - 0.5f, 0, 1));
            if (a.w <= 0 || b.w <= 0) return Float.MAX_VALUE;
            float x = (b.x / b.w - a.x / a.w) * screenWidth / 2, y = (b.y / b.w - a.y / a.w) * screenHeight / 2;
            longest = Math.max(longest, (float) Math.hypot(x, y));
        }
        return longest;
    }

    /* Whether all four corners lie past the same side of what the camera sees, or behind it */
    private static boolean outside(Matrix4f clip) {
        int every = 0x1F;
        for (int corner = 0; corner < 4; corner++) {
            Vector4f p = clip.transform(new Vector4f((corner & 1) - 0.5f, (corner >> 1) - 0.5f, 0, 1));
            every &= (p.x < -p.w ? 1 : 0) | (p.x > p.w ? 2 : 0) | (p.y < -p.w ? 4 : 0) | (p.y > p.w ? 8 : 0)
                    | (p.w <= 0 ? 16 : 0);
        }
        return every != 0;
    }

    /* From the picture's (u, v), v from its top, to where the camera sees that point: linear before the divide */
    private static void map(CgMaterialInstance material, Matrix4f clip) {
        Vector4f origin = clip.transform(new Vector4f(-0.5f, 0.5f, 0, 1));
        Vector4f along = clip.transform(new Vector4f(0.5f, 0.5f, 0, 1)).sub(origin);
        Vector4f down = clip.transform(new Vector4f(-0.5f, -0.5f, 0, 1)).sub(origin);
        material.vec4("_Hx", (along.x + along.w) / 2, (down.x + down.w) / 2, (origin.x + origin.w) / 2, 0);
        material.vec4("_Hy", (along.y + along.w) / 2, (down.y + down.w) / 2, (origin.y + origin.w) / 2, 0);
        material.vec4("_Hw", along.w, down.w, origin.w, 0);
    }
}
