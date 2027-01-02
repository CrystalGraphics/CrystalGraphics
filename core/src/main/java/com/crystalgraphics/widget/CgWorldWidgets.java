package com.crystalgraphics.widget;

import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;
import com.crystalgraphics.api.vector.CgCornerRadii;
import com.crystalgraphics.api.canvas.CgNotOnPlane;
import com.crystalgraphics.world.placement.client.CgEye;
import com.crystalgraphics.api.canvas.CgCanvas;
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
import org.joml.Vector2i;
import org.joml.Vector3f;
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
    /* The widest a panel's picture is drawn */
    private static final int MOST_PIXELS = 4096;
    /* Paints each panel's picture onto its plane, one at a time */
    private static final CgCanvas SHOW = new CgCanvas();
    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");
    private static final boolean DIRECT = !"false".equals(System.getProperty("crystalgraphics.world.direct"));

    private static final List<CgWidgetComponent> ALL = new ArrayList<>();
    private static final int MOST_LIVE = 8;
    /* A panel's first draws are live whatever they cost, and are not what it costs: they load and compile */
    private static final int SETTLING = 30;
    /* A panel over budget is still redrawn this often, which is also how its cost is measured again */
    private static final int STILL_FRAMES = 20;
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
        /* Something in it has no form on a plane */
        private boolean pictured;
        /* Live draws while settling, and frames since the last one */
        private int settled, waited;
        /* How many steps of the square root of two its picture is wider than its panel's, while it stands close */
        private int detail;
        /* The width it was drawn at last, 0 before: what a pointer's place on it counts in */
        int width;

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
                    && drawn.settled >= SETTLING && drawn.waited < STILL_FRAMES
                    && (live >= MOST_LIVE || spent + drawn.cost > budgetNanos);
            if (!drawn.still && drawn.seen) {
                live++;
                spent += drawn.cost;
            }
        }
    }

    private static final Vector2i POINTED = new Vector2i();

    private static void draw(CgStageFrame frame, CgCamera eye, CgWidgetComponent widget) {
        Matrix4f model = new Matrix4f()
                .translation((float) (widget.placement.x() - eye.x()), (float) (widget.placement.y() - eye.y()),
                        (float) (widget.placement.z() - eye.z()))
                .rotate(widget.placement.rotation(new Quaternionf()))
                .scale(widget.placement.width(), widget.placement.height(), 1);
        panel(frame, eye, widget, model);
        cursor(frame, eye, widget, model);
    }

    /* The pointer on it: a plain dot until the cursors are drawn, the same size on screen at any distance */
    private static void cursor(CgStageFrame frame, CgCamera eye, CgWidgetComponent widget, Matrix4f model) {
        Drawn drawn = widget.drawn;
        if (!drawn.seen || drawn.width == 0 || !CgWidgetInteraction.pointer(widget, POINTED)) return;
        int width = drawn.width;
        int height = Math.max(1, Math.round(width * widget.placement.height() / widget.placement.width()));
        if (POINTED.x < 0 || POINTED.y < 0 || POINTED.x > width || POINTED.y > height) return;
        float pixel = width / Math.max(1f, across(new Matrix4f(eye.projection()).mul(eye.view()).mul(model),
                frame.width(), frame.height()));
        float ring = 7 * pixel, dot = 5 * pixel;
        SHOW.begin(frame.recording(), frame.target(), CgLoad.load(), eye, 1f).depth(frame.depth(), frame.constants());
        SHOW.save();
        // Lifted off the panel, which has its depth written
        SHOW.plane(new Matrix4f(model).translate(-0.5f, 0.5f, 0.005f).scale(1f / width, -1f / height, 1f));
        SHOW.box(POINTED.x - ring, POINTED.y - ring, 2 * ring, 2 * ring).fill(0xC0101418).radius(ring).draw();
        SHOW.box(POINTED.x - dot, POINTED.y - dot, 2 * dot, 2 * dot).fill(0xFFFFFFFF).radius(dot).draw();
        SHOW.restore();
        SHOW.end();
    }

    private static void panel(CgStageFrame frame, CgCamera eye, CgWidgetComponent widget, Matrix4f model) {
        Drawn drawn = widget.drawn;
        CgMesh quad = CgMeshShapes.quad();
        Matrix4f clip = new Matrix4f(eye.projection()).mul(eye.view()).mul(model);
        // Out of view, its content is neither asked nor painted: Unreal's redraw-when-recently-rendered
        drawn.seen = !outside(clip);
        if (!drawn.seen) return;
        if (drawn.still) {
            drawn.waited++;
            show(frame, eye, widget, drawn.last, model);
            return;
        }
        float across = across(clip, frame.width(), frame.height());
        drawn.detail = detail(drawn.detail, widget.pixels, density(frame, eye, model, widget.placement.width()));
        int width = drawn.width = width(widget.pixels, drawn.detail);
        int height = Math.max(1, Math.round(width * widget.placement.height() / widget.placement.width()));
        long began = System.nanoTime();
        // Near, straight onto its plane; far, a picture and its mips: direct text drawn under its layout's size shimmers
        boolean direct = DIRECT && !widget.pictureOnly && !drawn.pictured && across >= widget.pixels * 0.75f
                && paint(frame, eye, widget, model, width, height);
        CgTexture backdrop = null;
        if (!direct && widget.backdrop) {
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
        CgTexture picture = direct ? null : widget.content.draw(frame, width, height, backdrop);
        drawn.waited = 0;
        long took = System.nanoTime() - began;
        if (drawn.settled < SETTLING) {
            drawn.settled++;
            drawn.cost = took;
        } else {
            drawn.cost = (drawn.cost * 4 + took) / 5;
        }
        if (direct) {
            drawn.last = null;
            return;
        }
        if (picture == null) return;
        // Drawn well under its picture's size, single pixels would be skipped and text would shimmer: from mips then
        if (across < width * 0.65f) picture = mipped(frame, drawn, picture, width, height);
        drawn.last = picture;
        show(frame, eye, widget, picture, model);
    }

    /*
     * Screen pixels the panel's width would cover were all of it as near as its nearest point: what its picture has to
     * hold there. Its corners cannot say, as one is behind the eye when standing close to a turned panel.
     */
    private static float density(CgStageFrame frame, CgCamera eye, Matrix4f model, float blocksWide) {
        Vector3f near = model.invert(new Matrix4f()).transformPosition(new Vector3f());
        near.set(Math.max(-0.5f, Math.min(0.5f, near.x)), Math.max(-0.5f, Math.min(0.5f, near.y)), 0f);
        float distance = Math.max(0.05f, model.transformPosition(near).length());
        return blocksWide * frame.height() * 0.5f * Math.abs(eye.projection().m11()) / distance;
    }

    /* Its content drawn onto its plane; false where it is a picture this frame */
    private static boolean paint(CgStageFrame frame, CgCamera eye, CgWidgetComponent widget, Matrix4f model, int width,
                                 int height) {
        SHOW.begin(frame.recording(), frame.target(), CgLoad.load(), eye, 1f).depth(frame.depth(), frame.constants());
        boolean painted = false;
        try {
            Matrix4f plane = new Matrix4f(model).translate(-0.5f, 0.5f, 0f).scale(1f / width, -1f / height, 1f);
            float radius = widget.radius * width;
            CgCornerRadii shape = radius > 0f ? CgCornerRadii.of(radius) : null;
            SHOW.save();
            SHOW.plane(plane);
            SHOW.clip(0f, 0f, width, height, shape);
            painted = widget.content.paint(frame, SHOW, width, height);
            SHOW.restore();
            if (painted) {
                // Its depth once, after: drawn per item, coplanar items of a tilted panel cut holes in each other
                SHOW.writesDepth();
                SHOW.save();
                SHOW.plane(plane);
                SHOW.box(0f, 0f, width, height).fill(0x00000000).radius(radius).draw();
                SHOW.restore();
            }
            SHOW.end();
        } catch (CgNotOnPlane e) {
            widget.drawn.pictured = true;
            LOG.info("A world panel is drawn as a picture: " + e.getMessage());
            SHOW.abandon();
            return false;
        }
        return painted;
    }

    static int width(int pixels, int detail) {
        return detail == 0 ? pixels : (int) Math.round(pixels * Math.pow(2, detail * 0.5));
    }

    /*
     * The picture holds between one and about 1.4 times the screen's pixels across the panel, and is narrowed only past
     * 1.5, so one at a boundary does not repaint at two sizes in turn.
     */
    static int detail(int now, int pixels, float across) {
        while (across > width(pixels, now) * 1.02f && width(pixels, now + 1) <= MOST_PIXELS) now++;
        while (now > 0 && across < width(pixels, now) / 1.5f) now--;
        return now;
    }

    private static void show(CgStageFrame frame, CgCamera eye, CgWidgetComponent widget, CgTexture picture,
                             Matrix4f model) {
        int width = picture.getWidth(), height = picture.getHeight();
        SHOW.begin(frame.recording(), frame.target(), CgLoad.load(), eye, 1f).depth(frame.depth(), frame.constants()).writesDepth();
        SHOW.save();
        // The unit quad's top-left corner and axes, in the picture's pixels
        SHOW.plane(new Matrix4f(model).translate(-0.5f, 0.5f, 0f).scale(1f / width, -1f / height, 1f));
        // A canvas target's rows run up where an image's run down
        SHOW.box(0f, 0f, width, height).fill(picture).premultiplied().region(0f, 1f, 1f, 0f)
                .radius(widget.radius * width).draw();
        SHOW.restore();
        SHOW.end();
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
