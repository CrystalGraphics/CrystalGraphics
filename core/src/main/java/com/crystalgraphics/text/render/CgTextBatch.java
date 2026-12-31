package com.crystalgraphics.text.render;

import com.crystalgraphics.media.clock.CgMediaTimeline;
import com.crystalgraphics.api.paint.effect.CgBevel;
import com.crystalgraphics.gpu.resource.CgTexture2DArray;
import com.crystalgraphics.svg.SvgPicture;
import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.material.CgMaterialInstance;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;
import lombok.Getter;
import static com.crystalgraphics.render.ui.effect.CgEffectQuads.*;
import com.crystalgraphics.media.image.CgImage;
import com.crystalgraphics.render.ui.effect.CgEffectPaintQuads;
import com.crystalgraphics.api.material.CgMaterialDefinition;
import com.crystalgraphics.material.CgMaterialProxy;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.api.font.CgGlyphKey;
import com.crystalgraphics.api.font.CgGlyphPlacement;
import com.crystalgraphics.api.mesh.CgMesh;
import com.crystalgraphics.api.state.CgColorMask;
import com.crystalgraphics.api.state.CgDepthState;
import com.crystalgraphics.api.state.CgRenderState;
import com.crystalgraphics.api.text.CgBakedGlyphs;
import com.crystalgraphics.api.text.CgTextDecorationRect;
import com.crystalgraphics.api.text.CgText;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.render.CgFrameClock;
import com.crystalgraphics.render.ui.CgUiRecorder;
import com.crystalgraphics.render.ui.element.CgQuadRecord;
import com.crystalgraphics.render.draw.CgBufferHandle;
import com.crystalgraphics.render.draw.CgChunkBuilder;
import com.crystalgraphics.render.draw.CgInstanceKind;
import com.crystalgraphics.render.draw.CgPipeline;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.render.ui.property.CgPalette;
import com.crystalgraphics.text.atlas.CgGlyphAtlas;
import com.crystalgraphics.text.cache.CgFontRegistry;
import com.crystalgraphics.text.layout.CgTextLayoutCache;
import com.crystalgraphics.api.paint.effect.CgEffect;
import com.crystalgraphics.api.paint.effect.CgEffectPaint;
import com.crystalgraphics.text.style.CgTextStyle;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;
import com.crystalgraphics.variable.CgVar;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector2f;
import org.joml.Vector3f;

import javax.annotation.Nullable;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import com.crystalgraphics.api.material.CgMaterialInterface;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.render.draw.CgMaterialBindings;

/**
 * A canvas's text: what a canvas's text items draw through. Resolves a draw's glyphs from the font registry's
 * atlases (bitmap, MSDF or MTSDF, by size on screen), plans its shadows, and hands its quads to the canvas in its
 * style's order: each layer, bottom first, the under-lines before the first fill or outline and line-through after the
 * last fill. Neighbouring quads of one atlas, tier and layer material, within a draw or across draws, are one canvas
 * run.
 *
 * <p>Engine: a canvas makes its own. Code that keeps glyphs on the GPU itself (world labels) makes one with no
 * canvas, gives it a {@link #camera}, and uses {@link #capture} and {@link #drawCaptured}:</p>
 *
 * <pre>{@code
 * CgTextBatch labels = new CgTextBatch(null);
 * labels.camera(projection, view, width, height);
 * boolean whole = labels.capture(label, kept);   // false: a glyph or shadow is still building
 * CgTextBatch.drawCaptured(chunks, kept.batch(b), kept.look(b), gpuRecords, kept.count(b), placements, linear);
 * }</pre>
 *
 * <ul>
 *   <li>One thread at a time, as its canvas.</li>
 *   <li>Under a perspective camera a draw is world text: always distance-field, its tier from its size on
 *       screen, never re-wrapped, never pixel-snapped.</li>
 * </ul>
 */
public final class CgTextBatch {

    /** Its own class: the statics need a platform, and a variable is declared without one. */
    private static final class Trace {
        // A System.nanoTime() per quad: about 0.2 ms on a 1.1 ms loop.
        static final boolean QUAD_LOOP = CgVar.bool("crystalgraphics.text.traceQuadLoop", false,
                CgVar.DEV | CgVar.RESTART, "Time every iteration of text's quad-submission loop and report the slowest: tells"
                        + " a blocking call inside the loop from the render thread being descheduled. Costs a fifth of the loop.").get();
    }

    /** {@code -Dcrystalgraphics.text.replay=false} records every draw, for comparison. */
    private static final boolean REPLAYS = CgVar.bool("crystalgraphics.text.replay", true,
            CgVar.DEV | CgVar.RESTART, "Replay unchanged text draws; off records every draw, for comparison.").get();
    private static final int REPLAY_FRAMES = 30, MAX_REPLAYS = 1024;
    private static final int MOTION_IDLE_FRAMES = 120, MAX_MOTIONS = 1024;

    /** Paint steps besides a style's layers: the decorations under the text, and over it. */
    static final int STEP_UNDER = -1, STEP_OVER = -2;

    private static final int RECORD = CgQuadRecord.FLOATS;
    private static final int R_ORIGIN = CgQuadRecord.ORIGIN, R_RIGHT = CgQuadRecord.RIGHT,
            R_UP = CgQuadRecord.UP, R_UV0 = CgQuadRecord.UV0, R_UV1 = CgQuadRecord.UV1,
            R_STEP = CgQuadRecord.STEP,
            R_PAINT_RECT = CgQuadRecord.PAINT_RECT, R_PAINT_ASPECT = CgQuadRecord.PAINT_ASPECT,
            R_COLOR = CgQuadRecord.COLOR, R_ATLAS_LAYER = CgQuadRecord.ATLAS_LAYER,
            R_CUSTOM0 = CgQuadRecord.CUSTOM0, R_CUSTOM1 = CgQuadRecord.CUSTOM1,
            R_CUSTOM2 = CgQuadRecord.CUSTOM2, R_CLIP = CgQuadRecord.CLIP, R_NODE = CgQuadRecord.NODE;

    /** What a canvas's text batch draws onto: its camera, what it can see, its target, and its quads' destination. */
    public interface Target {

        /** What the canvas is seen through: picks screen or world text, and the raster size. */
        CgCamera camera();

        /** Whether the rect in {@code pose}'s space can reach the target: false skips the draw before any glyph. */
        boolean visible(@Nullable Matrix4fc pose, float x0, float y0, float x1, float y1);

        /** The texture drawn into: a float one blends text linearly. Null for a host's own target. */
        @Nullable
        CgGraphTexture target();

        /** Takes {@code count} glyph quads from record {@code from} of {@code records}, in paint order. */
        void textQuads(CgMaterialInterface material, @Nullable CgRenderState state, @Nullable CgTexture texture,
                       float[] records, int from, int count, int spatial);

        /**
         * Ends the draw quads are joining, so what follows blends with what has been drawn so far: before each step of a
         * mode that {@link CgBlendMode#readsBehind reads what is behind}.
         */
        default void separate() {
        }
    }

    @Nullable
    private final Target canvas;
    private final CgFontRegistry registry = CgFontRegistry.get();
    private final CgTextDraw scratch;
    private final CgResolvedGlyphs resolvedGlyphs = new CgResolvedGlyphs(registry);
    private final CgTextShadowPlan shadowPlan = new CgTextShadowPlan(registry);
    /** This draw's shadow layers, gathered from its style. */
    private final CgTextShadowList shadowList = new CgTextShadowList();
    /** Per layer of this draw's style: its shadow in {@link #shadowList}, or -1; its paint's step record, 0, or -1 while loading. */
    private int[] layerShadow = new int[8];
    private int[] layerStep = new int[8];
    /** Per layer: whether an outline draws its ring alone (a fill is under it), or the whole grown glyph. */
    private boolean[] layerRing = new boolean[8];
    /** This draw's paint steps, bottom first: a layer's index, {@link #STEP_UNDER} or {@link #STEP_OVER}. */
    private int[] steps = new int[16];
    private int stepCount;

    /** Each font's last screen raster size and tier, which {@link CgTextRaster}'s hysteresis damps against. */
    private final Map<CgTextLayout, CgTextRasterMotion> motions = new IdentityHashMap<>();
    /** Whether this draw is under a perspective camera: world text. */
    private boolean world;

    /** A canvas-less batch's camera, from {@link #camera}. */
    private final Matrix4f ownProjection = new Matrix4f(), ownView = new Matrix4f();
    private float ownWidth = 1f, ownHeight = 1f;

    /**
     * This draw's projection times view; view times pose; and that in the target's pixels, which picks the raster
     * size and snaps: glyphs rasterise in device pixels whatever units the camera is in.
     */
    private final Matrix4f camera = new Matrix4f(), viewPose = new Matrix4f(), pixelPose = new Matrix4f();
    private static final Matrix4f IDENTITY = new Matrix4f();

    private long degradedDraws, incompleteDraws, materialDraws, animatedDraws, playbackDraws;

    /** Sort keys, grown to the glyph count. */
    private long[] sortKeys = new long[0];
    private final Matrix4f inverseModelView = new Matrix4f();
    private final Vector3f localDelta = new Vector3f(), posePhase = new Vector3f(), gridFraction = new Vector3f();
    private final Vector3f bakeOrigin = new Vector3f(), bakeRight = new Vector3f(), bakeUp = new Vector3f();
    private float quadX, quadY, quadW, quadH;

    // ── This draw's output: records, cut into runs of one paint rank and batch ──
    private float[] records = new float[RECORD * 256];
    private int recordCount;
    private int[] runRank = new int[16], runAtlas = new int[16], runFrom = new int[16], runCount = new int[16],
            runLayer = new int[16];
    private long[] runBatch = new long[16];
    private boolean[] runDistanceField = new boolean[16];
    private int runs;

    @Nullable
    private CgTextCapture capturing;
    private final Map<CgTextLayout, Replay> replays = new IdentityHashMap<>();

    public CgTextBatch(@Nullable Target canvas) {
        this.canvas = canvas;
        this.scratch = new CgTextDraw(this, null);
    }

    /**
     * The canvas's one scratch draw, reset, placed by {@code pose} in spatial node {@code spatial}, clipped by entry
     * {@code clip}, faded by effect node {@code effect} and drawn at {@code opacity}: the canvas's state, which its
     * caller never sets.
     */
    public CgTextDraw draw(Matrix4f pose, int clip, int spatial, int effect, float opacity) {
        return scratch.reset().pose(pose).clip(clip).node(spatial, effect).opacity(opacity);
    }

    /** Draws {@code draw}, whoever made it. @return whether everything drew as asked */
    public boolean draw(CgTextDraw draw) {
        draw.validate("submit");
        if (canvas == null) throw new IllegalStateException("a text batch with no canvas draws nothing: capture instead");
        long before = degradedDraws;
        drawInternal(draw, poseOf(draw));
        return degradedDraws == before;
    }

    /**
     * Draws {@code text} with its origin at ({@code x}, {@code y}) in {@code pose}'s space: a canvas's text item. Its
     * constraints are in those units, so a scaled pose wraps it where {@link CgText#measure} does.
     *
     * @param spatial the spatial node {@code pose} is in
     * @param effect  the effect node (opacity group) it is drawn in
     * @return whether everything drew as asked; false while a glyph or shadow is still generating
     */
    public boolean draw(CgText text, float x, float y, int argb, Matrix4f pose, int clip, int spatial, int effect,
                        CgTextGamma gamma, float shiftX, float shiftY) {
        // A draw's constraints are screen pixels; the value's are the pose's units
        float scale = CgTextRaster.maxScale(pose);
        CgTextDraw draw = scratch.reset().of(text).at(x, y).color(argb).pose(pose).clip(clip).node(spatial, effect).gamma(gamma)
                .shift(shiftX, shiftY);
        draw.constraints(text.maxWidth() * scale, text.maxHeight() * scale);
        return draw(draw);
    }

    /** {@code text}'s layout at its own size: where a canvas lays it out under an unscaled pose. Any thread. */
    public static CgTextLayout measure(CgText text) {
        CgTextDraw draw = MEASURING.get().reset().of(text).constraints(text.maxWidth(), text.maxHeight());
        draw.validate("measure");
        return layoutOf(draw, fonts(draw, new Fonts()), 1f);
    }

    /** {@code text}'s box at its own size ({@link CgText#measureSize}). Any thread. */
    public static Vector2f measureSize(CgText text, Vector2f out) {
        CgTextLayout measured = measure(text);
        return MEASURING.get().box(measured, out);
    }

    /** A thread's draw for {@link #measure}: filled and read, never submitted. */
    private static final ThreadLocal<CgTextDraw> MEASURING = ThreadLocal.withInitial(CgTextDraw::detached);

    /** How many draws resolved a glyph or shadow below what they asked for. Rises only. */
    public long degradedDraws() {
        return degradedDraws;
    }

    /** Runs drawn with a material step since the batch was made, whose picture may change every frame. Rises only. */
    public long materialDraws() {
        return materialDraws;
    }

    /** Draws holding an animated picture that will show another frame on its own. Rises only. */
    public long animatedDraws() {
        return animatedDraws;
    }

    /**
     * Draws holding an animated picture, playing or not. Whoever keeps a drawing that counted one draws it again when
     * {@code CgMediaTimeline.epoch()} moves. Rises only.
     */
    public long playbackDraws() {
        return playbackDraws;
    }

    /**
     * How many of those drew a hole: a glyph or shadow with nothing yet, not a stand-in at a lower tier. What a held
     * picture waits out ({@code CgPictureHold}); a stand-in is whole, and only painted again. Rises only.
     */
    public long incompleteDraws() {
        return incompleteDraws;
    }

    /** The camera of a batch with no canvas: what its captures are culled and tiered under. */
    public CgTextBatch camera(Matrix4fc projection, Matrix4fc view, float width, float height) {
        ownProjection.set(projection);
        ownView.set(view);
        ownWidth = Math.max(1f, width);
        ownHeight = Math.max(1f, height);
        return this;
    }

    CgTextLayout measure(CgTextDraw draw) {
        Matrix4f pose = poseOf(draw);
        useCamera(pose);
        return resolveDraw(draw).layout();
    }

    private static Matrix4f poseOf(CgTextDraw draw) {
        Matrix4f pose = draw.poseNow();
        return pose != null ? pose : IDENTITY;
    }

    /** Takes the camera this draw is under, and picks its space. */
    private void useCamera(Matrix4f pose) {
        Matrix4fc projection, view;
        float w, h;
        if (canvas != null) {
            CgCamera camera = canvas.camera();
            projection = camera.projection();
            view = camera.view();
            w = camera.width();
            h = camera.height();
        } else {
            projection = ownProjection;
            view = ownView;
            w = ownWidth;
            h = ownHeight;
        }
        // A perspective projection divides by depth: its w row reads z.
        world = projection.m23() != 0f;
        camera.set(projection).mul(view);
        viewPose.set(view).mul(pose);
        if (!world && w > 1f && h > 1f) {
            // An orthographic projection's units to the target's pixels, per axis.
            pixelPose.scaling(Math.abs(projection.m00()) * w * 0.5f, Math.abs(projection.m11()) * h * 0.5f, 1f).mul(viewPose);
        } else {
            pixelPose.set(viewPose);
        }
    }

    // ══════════════════════════════════════════════════════════════════════════════════════════
    //  Capture: world labels' glyphs kept on the GPU
    // ══════════════════════════════════════════════════════════════════════════════════════════

    /**
     * Records {@code draw}'s quads into {@code into} instead of drawing them, in the draw's own space: its pose is not
     * applied and nothing is culled. Draw them, frame after frame, with {@link #drawCaptured}.
     *
     * <p>The tier is the camera's for an identity pose, so capture only where the tier does not follow the pose:
     * under a perspective camera, whose tier is fixed.</p>
     *
     * @return whether everything drew as asked; false while a glyph or shadow is still building, the capture then
     *         holding what was ready
     */
    public boolean capture(CgTextDraw draw, CgTextCapture into) {
        draw.validate("capture");
        List<CgEffect.Step> layers = draw.style.effect().steps();
        long before = degradedDraws;
        into.begin(CgTextCapture.current());
        capturing = into;
        try {
            drawInternal(draw, IDENTITY);
        } finally {
            capturing = null;
        }
        for (int r = 0; r < runs; r++) {
            CgEffect.Step l = runLayer[r] >= 0 ? layers.get(runLayer[r]) : null;
            CgMaterialDefinition paint = l != null ? paintMaterial(l) : null;
            if (loading(l, paint)) {
                degradedDraws++;   // not whole: captured again once its material has loaded
                continue;
            }
            into.add(runRank[r], runBatch[r], l == null ? CgTextCapture.Look.OVER
                    : CgTextCapture.Look.of(l.blend(), paint, l.paint()), records, runFrom[r],
                    runCount[r]);
        }
        runs = 0;
        recordCount = 0;
        return degradedDraws == before;
    }

    /**
     * Draws {@code count} captured records of {@code batch} ({@link CgTextCapture#batch}) from {@code records} into
     * {@code chunks}' open chunk under its {@code look}, each placed by the model matrix of the object record its
     * {@code node} names in {@code labels}: one draw of the {@code WORLD_LABEL} variant of {@code text.shader}, or of
     * the layer's own material, under the pass's projection.
     *
     * <pre>{@code
     * chunks.begin(0, 0, 0);
     * boolean linear = CgTextBatch.blendsLinearly(stage.target());
     * text.drawCaptured(chunks, batch, look, glyphs, glyphCount, labels, linear);   // labels: OBJECT records
     * canvas.add(chunks.end());
     * }</pre>
     *
     * <ul>
     *   <li>{@code records} and {@code labels} need {@code STORAGE}; a graph buffer is read after the pass writing it.</li>
     *   <li>A record's {@code node} is an index into {@code labels}, as a float; the placement holds the view.</li>
     *   <li>{@code linearTarget}: the pass draws into a float target ({@link #blendsLinearly}), whose fills take the
     *       linear-blend correction in place of text gamma.</li>
     * </ul>
     */
    public static void drawCaptured(CgChunkBuilder chunks, long batch, CgTextCapture.Look look, CgBufferHandle records,
                                    int count, CgBufferHandle labels, boolean linearTarget) {
        drawCaptured(chunks, batch, look, records, count, labels, false, linearTarget);
    }

    /**
     * {@link #drawCaptured}'s depth pass: the records' solid core (alpha 0.5 and up) into depth alone. Drawn for every
     * label's text before any label's colour, it makes a nearer label's text hide a farther one's in any order. The
     * glyph's shape alone: a batch's look does not change what it writes.
     */
    public static void drawCapturedDepth(CgChunkBuilder chunks, long batch, CgBufferHandle records, int count,
                                         CgBufferHandle labels) {
        drawCaptured(chunks, batch, CgTextCapture.Look.OVER, records, count, labels, true, false);
    }

    private static void drawCaptured(CgChunkBuilder chunks, long batch, CgTextCapture.Look look, CgBufferHandle records,
                                     int count, CgBufferHandle labels, boolean depthPass, boolean linearTarget) {
        if (count <= 0) return;
        boolean df = CgTextSortKey.isDistanceField(batch);
        CgMaterialInterface material;
        CgRenderState state;
        if (look.material() != null && !depthPass) {
            material = CgTextMaterials.paintLabel(look.material(), df, look.blend());
            state = CgTextMaterials.labelPaintState(material, look.blend());
            if (state == null) return;   // its program is still building: held, as a canvas draw is
        } else {
            material = CgTextMaterials.label(df, depthPass, CgTextGamma.initial(), linearTarget,
                    depthPass ? CgBlendMode.ALPHA : look.blend());
            state = null;
        }
        CgPipeline pipeline = CgMaterialProxy.of(material).pipeline(CgInstanceKind.OBJECT);
        if (pipeline == null) return;
        CgMaterialBindings bindings;
        synchronized (material) {
            if (look.paint() != null && !depthPass) CgTextMaterials.write((CgMaterialInstance) material, look.paint());
            bindings = CgMaterialProxy.of(material).bindings().with(0,
                    CgGlyphAtlas.texture(CgTextSortKey.atlasIdOf(batch)));
        }
        pipeline = pipeline.withState(labelState(state != null ? state : pipeline.state(), depthPass));
        chunks.draw(pipeline, bindings, CgMesh.quads(1)).objects(labels, 0, count)
                .buffer(CgQuadRecord.SLOT, records);
    }

    /**
     * A label's state from the text pass's: the depth pass with colour off and depth written, the colour passes with
     * colour declared on, since the text pass leaves the mask undeclared and the depth pass's would stand. Kept per
     * state (one a look's material and blend): a pipeline is keyed by its identity.
     */
    private static synchronized CgRenderState labelState(CgRenderState text, boolean depthPass) {
        CgRenderState[] made = LABEL_STATES.get(text);
        if (made == null) {
            made = new CgRenderState[] {text.withColorMask(CgColorMask.ALL),
                    text.withColorMask(CgColorMask.NONE).withDepth(CgDepthState.TEST_WRITE)};
            LABEL_STATES.put(text, made);
        }
        return made[depthPass ? 1 : 0];
    }

    private static final Map<CgRenderState, CgRenderState[]> LABEL_STATES = new IdentityHashMap<>();

    /** A layer's paint material: null for a colour or gradient, for a material still loading, and for one that failed. */
    @Nullable
    private static CgMaterialDefinition paintMaterial(CgEffect.Step l) {
        return l.paint().kind() == CgEffectPaint.Kind.MATERIAL ? l.paint().drawable() : null;
    }

    private static boolean loading(@Nullable CgEffect.Step l, @Nullable CgMaterialDefinition paint) {
        return paint == null && l != null && l.paint().kind() == CgEffectPaint.Kind.MATERIAL && !l.paint().failed();
    }

    // ══════════════════════════════════════════════════════════════════════════════════════════
    //  Resolve
    // ══════════════════════════════════════════════════════════════════════════════════════════

    /** What a draw and its measure share, so a measure never drifts from the draw. */
    /** One per batch, filled per draw. */
    @Getter
    @Accessors(fluent = true)
    private static final class ResolvedDraw {
        private CgFontKey fontKey;
        private float effectiveTargetPx;
        private boolean wantMsdf, moving;
        private CgTextLayout layout;

        ResolvedDraw set(CgFontKey fontKey, float effectiveTargetPx, boolean wantMsdf, CgTextLayout layout, boolean moving) {
            this.fontKey = fontKey;
            this.effectiveTargetPx = effectiveTargetPx;
            this.wantMsdf = wantMsdf;
            this.layout = layout;
            this.moving = moving;
            return this;
        }
    }

    private final ResolvedDraw resolution = new ResolvedDraw();

    /** A draw's fonts, sized: a family, or one font as a family, and the key its raster history goes by. */
    @Getter
    @Accessors(fluent = true)
    @NoArgsConstructor
    private static final class Fonts {
        @Nullable private CgFontFamily family;
        @Nullable private CgFont font;
        private CgFontKey key;
    }

    /** {@link #resolveDraw}'s, filled per draw. */
    private final Fonts drawFonts = new Fonts();

    private static Fonts fonts(CgTextDraw draw, Fonts out) {
        CgFontFamily resolvedFamily = null;
        CgFont resolvedFont = null;
        CgFontKey fontKey;
        if (draw.family != null) {
            resolvedFamily = draw.targetPx > 0 ? sizeFamily(draw.family, draw.targetPx) : draw.family;
            fontKey = resolvedFamily.getPrimarySource().getKey();
        } else if (draw.font != null || draw.styleFont() != null) {
            CgFont font = draw.font != null ? draw.font : draw.styleFont();
            if (draw.targetPx > 0) {
                resolvedFont = requireSizedFont(font, draw.targetPx);
            } else if (draw.layout == null && draw.paragraph == null) {
                resolvedFont = requireSizedFont(font);   // a layout built from text needs a sized font
            } else {
                resolvedFont = font;
            }
            fontKey = resolvedFont.getKey();
        } else {
            // A laid-out layout names its fonts: its first glyph's stands for the raster history.
            CgFontKey[] bakedKeys = draw.layout.baked().fontKeys();
            if (bakedKeys.length == 0) {
                throw new IllegalStateException("a text draw needs font(...) or family(...) when its layout has no glyphs");
            }
            fontKey = bakedKeys[0];
        }
        out.family = resolvedFamily;
        out.font = resolvedFont;
        out.key = fontKey;
        return out;
    }

    /**
     * {@code draw}'s layout: its own, or wrapped at its constraints over {@code scale}, the screen pixels a unit of its
     * pose is. Drawing and measuring share it, so a measure never drifts from a draw.
     */
    private static CgTextLayout layoutOf(CgTextDraw draw, Fonts fonts, float scale) {
        if (draw.layout != null) return draw.layout;
        float maxWidth = scaleConstraint(draw.maxWidth, scale), maxHeight = scaleConstraint(draw.maxHeight, scale);
        // Slate's LetterSpacing: thousandths of an em, at the text's own size.
        float spacing = draw.style.letterSpacing() * fonts.key().getTargetPx() / 1000f;
        if (draw.paragraph != null) return draw.paragraph.layout(maxWidth, maxHeight);
        if (fonts.family() != null && draw.family != null) {
            return layout(draw.transformedText(), fonts.family(), maxWidth, maxHeight, spacing);
        }
        return layout(draw.transformedText(), fonts.font(), maxWidth, maxHeight, spacing);
    }

    /** Font, raster tier and layout for {@code draw}, wrapped for the pose; {@link #useCamera} first. */
    private ResolvedDraw resolveDraw(CgTextDraw draw) {
        Fonts fonts = fonts(draw, drawFonts);
        CgFontKey fontKey = fonts.key();
        float basePx = fontKey.getTargetPx();
        // Constraints are screen pixels: divided by the pose's own scale, not effective/base px, which is clamped at
        // CgTextRaster.MAX_PX. Never for world text, which must not reflow with the camera.
        CgTextLayout layout = layoutOf(draw, fonts, world ? 1f : CgTextRaster.maxScale(viewPose));

        float effectiveTargetPx;
        boolean sizeWantsMsdf;
        boolean moving = false;
        if (world) {
            effectiveTargetPx = CgTextRaster.worldPx(basePx);
            sizeWantsMsdf = true;
        } else {
            // Per draw (its layout), not per font: two draws of one face are not one animation.
            long frame = CgFrameClock.frameIndex();
            CgTextRasterMotion motion = motion(layout, frame);
            float exact = CgTextRaster.screenPx(basePx, CgTextRaster.maxScale(pixelPose), motion != null ? motion.exactPx() : -1);
            float before = motion != null ? motion.lastPx() : -1;
            effectiveTargetPx = motion != null ? motion.resolve(exact, frame) : exact;
            moving = motion != null && motion.moving(frame);
            boolean previousMsdf = motion != null && before > 0 ? motion.wasMsdf : effectiveTargetPx >= 32;
            sizeWantsMsdf = CgTextRaster.msdf(effectiveTargetPx, previousMsdf);
            // The size-derived decision, not the forced ones below: the hysteresis damps size changes only.
            if (motion != null) motion.wasMsdf = sizeWantsMsdf;
            if (before != effectiveTargetPx && CgTrace.isEnabled(CgChannels.TEXT)) {
                CgTrace.marker(CgChannels.TEXT, "text.rasterPx", "base=" + basePx + " px=" + effectiveTargetPx
                        + (sizeWantsMsdf ? " msdf" : " bitmap") + (motion != null && motion.moving(frame) ? " moving" : ""));
            }
        }

        // The style's request over the size's pick; world text is always a field.
        boolean wantMsdf = world || switch (draw.style.raster()) {
            case MSDF -> true;
            case BITMAP -> false;
            case AUTO -> sizeWantsMsdf;
        };
        if (!wantMsdf && !CgTextRaster.isAxisAligned(pixelPose)) {
            wantMsdf = true;
            CgTrace.add(CgChannels.TEXT, "text.msdfForcedByTransform", 1);
        }
        // An outline or a skew needs a distance field, down to the size the field can antialias.
        if (!wantMsdf && (hasOutline(draw.style) || hasBevel(draw.style) || draw.style.skew() != 0f)
                && effectiveTargetPx >= registry.getResolvedMsdfConfig(fontKey).minAntialiasablePx()) {
            wantMsdf = true;
            CgTrace.add(CgChannels.TEXT, "text.msdfForcedByStroke", 1);
        }

        return resolution.set(fontKey, effectiveTargetPx, wantMsdf, layout, moving);
    }

    /** {@code layout}'s raster motion, made the first time it draws; null for a layout with no state to keep. */
    private CgTextRasterMotion motion(CgTextLayout layout, long frame) {
        if (layout == null) return null;
        CgTextRasterMotion m = motions.get(layout);
        if (m != null) return m;
        if (motions.size() >= MAX_MOTIONS) motions.values().removeIf(x -> frame - x.lastUsed >= MOTION_IDLE_FRAMES);
        if (motions.size() >= MAX_MOTIONS) return null;
        m = new CgTextRasterMotion();
        motions.put(layout, m);
        return m;
    }

    /** {@code value / scale}, unbounded staying unbounded and a scale of about 1 skipped. */
    private static float scaleConstraint(float value, float scale) {
        if (value <= 0f || scale <= 0f || Math.abs(scale - 1f) < 0.0001f) return value;
        return value / scale;
    }

    /** Resolves {@code draw}, then replays it or records and lands its quads. */
    private void drawInternal(CgTextDraw draw, Matrix4f pose) {
        useCamera(pose);
        // The grid travels with what is sliding: a glyph snaps where it rests, then moves as far as it has
        gridFraction.set(draw.shiftX - (float) Math.floor(draw.shiftX), draw.shiftY - (float) Math.floor(draw.shiftY), 0f);
        ResolvedDraw resolved = resolveDraw(draw);
        CgTextLayout layout = resolved.layout();
        runs = 0;
        recordCount = 0;
        if (layout == null || layout.lines().isEmpty()) return;
        float originX = draw.originX(), originY = draw.originY();

        // Before resolving: an off-screen layout otherwise pays for every glyph first. See CgTextCuller.
        if (capturing != null) {
            capturing.layout(layout);
        } else if (draw.spatialNode == 0 && !visible(layout, originX, originY, pose, draw.reach())) {
            CgTrace.add(CgChannels.TEXT, "text.drawsCulled", 1);
            return;
        }

        long frame = CgFrameClock.frameIndex();
        if (REPLAYS && capturing == null) {
            Replay replay = replays.get(layout);
            if (replay != null && replay.matches(draw, pose, camera, resolved.effectiveTargetPx(), resolved.wantMsdf(), resolved.moving(), frame)) {
                land(draw, replay.records, replay);
                CgTrace.add(CgChannels.TEXT, "draw.replayed", 1);
                return;
            }
        }
        long degradedBefore = degradedDraws;
        long playedBefore = playbackDraws;
        recordDraw(draw, pose, resolved, originX, originY, frame);
        if (capturing != null) return;
        // A replay holds one frame of an animated picture
        if (REPLAYS && degradedDraws == degradedBefore && playbackDraws == playedBefore) {
            keepReplay(layout, draw, pose, resolved, frame);
        }
        land(draw, records, null);
    }

    /**
     * Whether the layout can reach the canvas's target. Glyphs overhang their box (bearings, descenders, italic shear,
     * underlines), so the box grows by a layout height and the shadows' reach on every side: a rare, position-dependent
     * clip at the view's edge otherwise. Per draw, never per glyph, which costs more than the quad it saves.
     */
    private boolean visible(CgTextLayout layout, float x, float y, Matrix4f pose, float reach) {
        float w = layout.totalWidth(), h = layout.totalHeight();
        if (!(w > 0f) || !(h > 0f)) return true;
        float slack = h + Math.max(0f, reach);
        return canvas.visible(pose, x - slack, y - slack, x + w + slack, y + h + slack);
    }

    /** Hands this draw's runs to the canvas, each under its layer's material and blend, and its atlas. */
    private void land(CgTextDraw draw, float[] src, @Nullable Replay replay) {
        int n = replay != null ? replay.runs : runs;
        List<CgEffect.Step> layers = draw.style.effect().steps();
        boolean linear = canvas != null && blendsLinearly(canvas.target());
        CgTrace.add(CgChannels.TEXT, "draw.runs", n);
        int landed = Integer.MIN_VALUE;
        for (int r = 0; r < n; r++) {
            boolean df = replay != null ? replay.distanceField[r] : runDistanceField[r];
            int atlasId = replay != null ? replay.atlas[r] : runAtlas[r];
            int from = replay != null ? replay.from[r] : runFrom[r];
            int count = replay != null ? replay.count[r] : runCount[r];
            int layer = replay != null ? replay.layer[r] : runLayer[r];
            CgEffect.Step l = layer >= 0 ? layers.get(layer) : null;
            CgBlendMode blend = l != null ? l.blend() : CgBlendMode.ALPHA;
            if (blend.readsBehind() && layer != landed) canvas.separate();
            landed = layer;
            CgMaterialInterface material;
            CgRenderState state = null;
            CgMaterialDefinition paint = l != null ? paintMaterial(l) : null;
            if (loading(l, paint)) {
                incompleteDraws++;   // its material is still loading: painted again, as for a glyph still generating
                continue;
            }
            if (paint != null) {
                material = CgTextMaterials.paint(paint, df, blend);
                state = CgTextMaterials.paintState(material, !world, blend);
                if (state == null) continue;   // its program is still building: held, as any draw is
            } else {
                boolean pictured = l != null && l.paint().kind() == CgEffectPaint.Kind.IMAGE;
                boolean vector = pictured && CgTextMaterials.vector(l.paint().image());
                CgImage image = pictured && !vector ? CgTextMaterials.image(l.paint().image()) : null;
                CgTexture2DArray tile = vector ? CgTextMaterials.tile(l.paint(), patternPixels()) : null;
                material = tile != null ? CgTextMaterials.pattern(tile, df, !world, draw.gamma, blend, linear)
                        : image != null && image.ready()
                        ? CgTextMaterials.pattern(image, df, !world, draw.gamma, blend, linear)
                        : CgTextMaterials.of(df, !world, draw.gamma, blend, linear);
            }
            if (paint != null && l.paint().writes()) {
                synchronized (material) {
                    CgTextMaterials.write((CgMaterialInstance) material, l.paint());
                    canvas.textQuads(material, state, CgGlyphAtlas.texture(atlasId), src, from, count, draw.spatialNode);
                }
            } else {
                canvas.textQuads(material, state, CgGlyphAtlas.texture(atlasId), src, from, count, draw.spatialNode);
            }
            if (paint != null) {
                materialDraws++;
                CgTrace.add(CgChannels.GL, CgUiRecorder.LIVE, 1);
            }
        }
    }

    /**
     * Whether {@code target} is a float target (the HDR scene), where a blend mixes light: text gamma there would
     * thicken coverage a second time, so text's fills take the linear-blend correction instead. False for null or a
     * host's own target.
     */
    public static boolean blendsLinearly(@Nullable CgGraphTexture target) {
        CgTextureDesc desc = target != null ? target.desc() : null;
        if (desc == null) return false;
        return desc.format().isFloat();
    }

    /** Local pixels per raster pixel of the draw's bitmap glyphs: {@link CgTextRaster#bitmapScale}. */
    private float bitmapScale = 1f;

    /** The draw's glyphs resolved and its quads recorded into {@link #records}, past the cull and a replay. */
    private void recordDraw(CgTextDraw draw, Matrix4f pose, ResolvedDraw resolved, float originX, float originY,
                            long frame) {
        CgFontKey fontKey = resolved.fontKey();
        float effectiveTargetPx = resolved.effectiveTargetPx();
        boolean wantMsdf = resolved.wantMsdf();
        CgTextLayout layout = resolved.layout();
        bitmapScale = world ? CgResolvedGlyphs.logicalMetricScale(fontKey.getTargetPx(), effectiveTargetPx)
                : CgTextRaster.bitmapScale(fontKey.getTargetPx(), effectiveTargetPx, pixelPose, resolved.moving());
        boolean large = wantMsdf && !world && effectiveTargetPx >= CgTextRaster.LARGE_ENTER && onlyFilled(draw.style);
        int glyphCount;
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "glyph.resolveGlyphs")) {
            // The pose's own sub-pixel phase: a transform moves text through the pose, not through at().
            posePhase.set(originX, originY, 0f);
            pixelPose.transformPosition(posePhase);
            // Under the registry's lock, so a glyph a worker commits cannot land halfway through one resolve.
            synchronized (registry) {
                // 0: a glyph's colour is its span's, or none, so a fill tells a span's colour from its own paint.
                glyphCount = resolvedGlyphs.resolve(layout, originX, originY, frame, world,
                        effectiveTargetPx, wantMsdf, large, fontKey, 0, posePhase.x - gridFraction.x, 1f / bitmapScale);
            }
        }
        CgTrace.counter(CgChannels.TEXT, "draw.glyphCount", glyphCount);
        if (resolvedGlyphs.playsPictures) playbackDraws++;
        if (resolvedGlyphs.picturesAnimating) {
            animatedDraws++;
            if (capturing != null) degradedDraws++;   // captured again for the next frame
        }

        // A glyph not yet in the atlas, or refused by the budget at its tier, makes the draw degraded: paint again. One
        // not in the atlas at all is also a hole.
        boolean standIn = resolvedGlyphs.standInPictures, hole = false;
        for (int i = 0; i < glyphCount; i++) {
            CgGlyphPlacement placement = resolvedGlyphs.placements[i];
            if (placement == null) {
                hole = true;
                break;
            }
            if (wantMsdf && !placement.isPicture() && resolvedGlyphs.isStandIn(placement, large)) standIn = true;
        }
        if (hole || standIn) degradedDraws++;

        // Lengths are Slate units at the style's size: local pixels times its unit, and in the glyph's own texels
        // painted in local space and transformed with the text, the only form an anisotropic transform can carry.
        float unit = draw.unit();
        float texelsPerLocal = texelsPerLocal(registry.getResolvedMsdfConfig(fontKey).atlasScalePx(), fontKey.getTargetPx());
        CgEffect.Step outline = firstOutline(draw.style);
        // A stand-in has no field, so an outlined one is missing its outline as much as a hole its glyph
        if (hole || standIn && outline != null) incompleteDraws++;
        // An outline the tier cannot draw resolves to none here, so a style may always have one.
        float outlineTexels = outline != null && wantMsdf ? outline.width() * unit * texelsPerLocal : 0f;
        float outlineAlign = outline != null ? alignOf(outline) : CgTextDraw.ALIGN_OUTSET;
        gatherLayers(draw, unit, wantMsdf ? CgTextStyle.MAX_FIELD_WIDTH_EM * fontKey.getTargetPx() : Float.MAX_VALUE);

        if (shadowList.count() > 0 && glyphCount > 0) {
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT_DETAIL, "draw.planShadows")) {
                boolean degraded;
                synchronized (registry) {
                    degraded = shadowPlan.plan(shadowList, resolvedGlyphs.placements, resolvedGlyphs.cached,
                            layout.baked(), glyphCount, fontKey, effectiveTargetPx, outlineTexels, outlineAlign, world,
                            resolved.moving(), frame);
                }
                if (degraded) {
                    degradedDraws++;
                    incompleteDraws++;
                }
            }
        }

        CgTextDecorationRect[] decorations = draw.solid != 0 ? NO_DECORATIONS : layout.baked().decorations();
        if (glyphCount > 0 || decorations.length > 0) {
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT_DETAIL, "draw.submitSortedQuads")) {
                sortAndRecord(glyphCount, decorations, fontKey.getTargetPx(), effectiveTargetPx, wantMsdf, draw, pose,
                        layout, outline, outlineTexels, outlineAlign, unit, texelsPerLocal);
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════════════════════════════
    //  Sort and record
    // ══════════════════════════════════════════════════════════════════════════════════════════

    /**
     * Distance-field texels per local pixel of text keyed at {@code targetPx}: the field is generated at
     * {@code atlasScalePx} whatever the size, so an outline's width in local pixels is scaled by this into texels.
     * In floats: 80 / 84 in ints is 0, which sent every outline above the atlas scale as a second fill.
     */
    static float texelsPerLocal(int atlasScalePx, float targetPx) {
        return atlasScalePx / (float) Math.max(1, targetPx);
    }

    /**
     * The synthetic slant glyph {@code i} of {@code layout} still needs on its quad: the run's skew, less what
     * {@code placement}'s raster was sheared by. A distance field and a shadow cell are never sheared, so they take all
     * of it; a bitmap glyph is, so it takes none, or the rounding its key's 64ths left.
     */
    private static float slantLeft(CgTextLayout layout, int i, CgGlyphPlacement placement) {
        float[] skews = layout.baked().syntheticSkew();
        if (i >= skews.length || skews[i] == 0f) return 0f;
        return skews[i] - placement.key().getSyntheticSkew() / 64f;
    }

    /** Whether {@code style} has an outline layer, which needs a distance field. */
    private static boolean hasBevel(CgTextStyle style) {
        List<CgEffect.Step> steps = style.effect().steps();
        for (int i = 0; i < steps.size(); i++) {
            CgEffect.Kind kind = steps.get(i).kind();
            if (kind.isBevel() || kind == CgEffect.Kind.SATIN) return true;
        }
        return false;
    }

    /** Whether {@code style} only fills its glyphs, reading nothing of a field but its edge. */
    private static boolean onlyFilled(CgTextStyle style) {
        List<CgEffect.Step> steps = style.effect().steps();
        for (int i = 0; i < steps.size(); i++) {
            if (steps.get(i).kind() != CgEffect.Kind.FILL || overDistance(steps.get(i))) return false;
        }
        return true;
    }

    private static boolean hasOutline(CgTextStyle style) {
        return firstOutline(style) != null;
    }

    /** {@code style}'s lowest outline layer: the shape an outlined shadow casts. Null without one. */
    @Nullable
    private static CgEffect.Step firstOutline(CgTextStyle style) {
        List<CgEffect.Step> layers = style.effect().steps();
        for (int i = 0; i < layers.size(); i++) {
            if (layers.get(i).kind() == CgEffect.Kind.STROKE) return layers.get(i);
        }
        return null;
    }



    /**
     * This draw's layers as the quad loop reads them: each shadow layer into {@link #shadowList}, in the style's local
     * pixels; each gradient's ramp row; each outline's ring or grown glyph. Indexed loops: nothing allocated.
     *
     * @param fieldReach the widest outline, in local pixels, every glyph's field carries: a grown-glyph outline wider
     *                   than it joins the shadows, as a spread with no offset or blur, so each glyph draws it from its
     *                   field where it fits and from a true-distance cell where it does not, never clamped
     */
    private void gatherLayers(CgTextDraw draw, float unit, float fieldReach) {
        List<CgEffect.Step> layers = draw.style.effect().steps();
        int n = layers.size();
        if (layerShadow.length < n) {
            layerShadow = new int[n * 2];
            layerStep = new int[n * 2];
            layerRing = new boolean[n * 2];
        }
        int shadows = 0;
        for (int i = 0; i < n; i++) {
            layerRing[i] = ring(layers, i);
            if (layers.get(i).isShadow() || grownPastField(layers.get(i), layerRing[i], unit, fieldReach)) shadows++;
        }
        shadowList.clear();
        shadowList.count(shadows);
        int s = 0;
        for (int i = 0; i < n; i++) {
            CgEffect.Step l = layers.get(i);
            layerShadow[i] = -1;
            int paintStep = stepRecordOf(l.paint());
            layerStep[i] = paintStep < 0 ? paintStep : CgEffectPaintQuads.falloff(paintStep, l);
            if (l.isShadow()) {
                // A distance gradient reads the field, which a blurred cell has none of: planned sharp, blurred below
                shadowList.set(s, l.offsetX() * unit, l.offsetY() * unit, overDistance(l) ? 0f : l.blur() * unit,
                        l.spread() * unit,
                        stepArgb(draw.argb(), l), l.inset(), l.outlined());
                if (l.knockout()) shadowList.knockout(s);
            } else if (grownPastField(l, layerRing[i], unit, fieldReach)) {
                shadowList.set(s, 0f, 0f, 0f, l.width() * unit, stepArgb(draw.argb(), l), false, false);
            } else {
                continue;
            }
            int scope = draw.scopeOf(i);
            if (scope >= 0) shadowList.scope(s, scope);
            layerShadow[i] = s++;
        }
        if (draw.glyphScopes != null) shadowList.glyphScopes(draw.glyphScopes);
    }

    /**
     * Whether {@code l} is an outline under a fill wider than every glyph's field carries, which a shadow's spread draws
     * the same: the glyph grown by the true distance, as Slate's round-joined stroke. A ring, a mitre, a gradient or
     * material, or an additive outline has no shadow form and stays at the field's width.
     */
    private static boolean grownPastField(CgEffect.Step l, boolean ring, float unit, float fieldReach) {
        return l.kind() == CgEffect.Kind.STROKE && !ring && l.join() == CgEffect.Join.ROUND
                && l.align() == CgEffect.Align.OUTSIDE && l.blend() == CgBlendMode.ALPHA
                && l.paint().kind() == CgEffectPaint.Kind.COLOUR && l.width() * unit > fieldReach;
    }


    private void planSteps(CgTextStyle style) {
        if (steps.length < style.effect().steps().size() + 2) steps = new int[style.effect().steps().size() + 2];
        stepCount = steps(style.effect().steps(), steps);
    }

    /**
     * {@code layers}' paint steps into {@code out}, bottom first: each layer's index, with {@link #STEP_UNDER} (the
     * decorations under the text) before the first fill or outline and {@link #STEP_OVER} after the last fill, or the
     * last outline where there is none: CSS's order for text-decoration. Returns how many; {@code out} holds n + 2.
     */
    static int steps(List<CgEffect.Step> layers, int[] out) {
        int n = layers.size(), first = -1, last = -1;
        for (int i = 0; i < n; i++) {
            CgEffect.Kind k = layers.get(i).kind();
            if (k.isShadow()) continue;
            if (first < 0) first = i;
            if (k == CgEffect.Kind.FILL || last < 0 || layers.get(last).kind() != CgEffect.Kind.FILL) last = i;
        }
        int count = 0;
        for (int i = 0; i < n; i++) {
            if (i == first) out[count++] = STEP_UNDER;
            out[count++] = i;
            if (i == last) out[count++] = STEP_OVER;
        }
        if (first < 0) {
            out[count++] = STEP_UNDER;
            out[count++] = STEP_OVER;
        }
        return count;
    }

    /**
     * One draw's glyphs, decorations and shadows as quads, sorted by paint step, then a colour glyph's layer level,
     * then atlas and mode
     * ({@link CgTextSortKey}), so its runs are as few as its states. An underline runs with its font's glyphs.
     */
    /** The font of each glyph of the draw being recorded. */
    private CgFontKey[] glyphFontKeys;

    private void sortAndRecord(int glyphCount, CgTextDecorationRect[] decorations, float baseTargetPx,
                               float effectiveTargetPx, boolean wantMsdf, CgTextDraw draw, Matrix4f pose,
                               CgTextLayout layout, @Nullable CgEffect.Step outline, float outlineTexels,
                               float outlineAlign, float unit, float texelsPerLocal) {
        CgGlyphPlacement[] placements = resolvedGlyphs.placements;
        glyphFontKeys = layout.baked().fontKeys();
        byte[] colourLayer = layout.baked().colourLayer();
        float[] penX = layout.baked().penX(), penY = layout.baked().penY();
        List<CgEffect.Step> layers = draw.style.effect().steps();

        List<CgResolvedGlyphs.ResolvedDecoration> resolvedDecorations = List.of();
        if (decorations.length > 0) {
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT_DETAIL, "glyph.resolveDecorations")) {
                synchronized (registry) {
                    resolvedDecorations = resolvedGlyphs.resolveDecorations(decorations, draw.originX(), draw.originY(),
                            decorationArgb(draw), effectiveTargetPx, wantMsdf);
                }
            }
        }
        int perStage = glyphCount + resolvedDecorations.size();
        if (perStage == 0) return;
        planSteps(draw.style);
        int keys = perStage * stepCount;
        if (keys > sortKeys.length) sortKeys = Arrays.copyOf(sortKeys, Math.max(keys, sortKeys.length * 2));

        // Snap to pixels on screen only: in the world a block spans under a unit and every glyph would floor together.
        boolean pixelSnap = !world;
        if (pixelSnap) inverseModelView.set(pixelPose).invert();
        float devicePerLocal = effectiveTargetPx / (float) Math.max(1, baseTargetPx);

        int lastPaint = stepCount - 1;
        long emitted = 0;
        for (int window = 0; window <= lastPaint; window += CgTextSortKey.MAX_STAGE + 1) {
            int windowEnd = Math.min(lastPaint, window + CgTextSortKey.MAX_STAGE);
            int count = 0;
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT_DETAIL, "draw.sortKeys")) {
                for (int paint = window; paint <= windowEnd; paint++) {
                    int stage = paint - window, step = steps[paint];
                    if (step < 0) {
                        boolean under = step == STEP_UNDER;
                        for (int i = 0; i < resolvedDecorations.size(); i++) {
                            if (resolvedDecorations.get(i).underText() == under) {
                                sortKeys[count++] = CgTextSortKey.forDecoration(resolvedDecorations.get(i), i, stage);
                            }
                        }
                        continue;
                    }
                    CgEffect.Step l = layers.get(step);
                    if (layerShadow[step] >= 0) {
                        int shadow = layerShadow[step];
                        if (!shadowList.casts(shadow)) continue;
                        for (int i = 0; i < glyphCount; i++) {
                            if (shadowPlan.kind(shadow, i) != CgTextShadowPlan.NONE) {
                                sortKeys[count++] = CgTextSortKey.forGlyph(shadowPlan.placement(shadow, i), i, stage);
                            }
                        }
                        if (shadowList.scoped(shadow)) continue;
                        for (int i = 0; i < resolvedDecorations.size(); i++) {
                            sortKeys[count++] = CgTextSortKey.forDecoration(resolvedDecorations.get(i), i, stage);
                        }
                        continue;
                    }
                    // A bevel is drawn from the field too, and like a stroke has no business inside an emoji
                    boolean field = l.kind().isBevel() || l.kind() == CgEffect.Kind.SATIN;
                    boolean outlineLayer = l.kind() == CgEffect.Kind.STROKE || field;
                    if (outlineLayer && !(wantMsdf && (field || l.width() > 0f))) continue;
                    int scope = draw.scopeOf(step);
                    // The colour glyph layer last keyed, and its level: its layers paint bottom first
                    int under = -1, level = 0;
                    long underKey = 0L;
                    for (int i = 0; i < glyphCount; i++) {
                        CgGlyphPlacement p = placements[i];
                        if (p == null || !p.hasGeometry() || outlineLayer && !p.isDistanceField()) continue;
                        // Stroking each layer of an emoji would draw lines inside its picture
                        if (outlineLayer && (colourLayer[i] & CgBakedGlyphs.LAYER) != 0) continue;
                        if (scope >= 0 && draw.glyphScope(i) != scope) continue;
                        long key = CgTextSortKey.forGlyph(p, i, stage);
                        if ((colourLayer[i] & CgBakedGlyphs.LAYER) != 0) {
                            // One colour glyph's layers share a pen position
                            level = under >= 0 && penX[under] == penX[i] && penY[under] == penY[i]
                                    ? CgTextSortKey.levelOver(underKey, key, level) : 0;
                            under = i;
                            underKey = key;
                            key = CgTextSortKey.atLevel(key, level);
                        }
                        sortKeys[count++] = key;
                    }
                }
                Arrays.sort(sortKeys, 0, count);
            }
            emitted += count;
            recordSorted(count, window, resolvedDecorations, placements, draw, layout,
                    devicePerLocal, pixelSnap, pose, outline, outlineTexels, outlineAlign, unit, texelsPerLocal);
        }
        // A counter over the frame (draw.glyphCount is the last draw's sample). Unculled: off-screen quads count.
        CgTrace.add(CgChannels.TEXT, "draw.quadsEmitted", emitted);
    }

    private void recordSorted(int count, int window, List<CgResolvedGlyphs.ResolvedDecoration> resolvedDecorations,
                              CgGlyphPlacement[] placements, CgTextDraw draw, CgTextLayout layout,
                              float devicePerLocal, boolean pixelSnap,
                              Matrix4f pose, @Nullable CgEffect.Step outline, float outlineTexels, float outlineAlign,
                              float unit, float texelsPerLocal) {
        List<CgEffect.Step> layers = draw.style.effect().steps();
        byte[] colourLayer = layout.baked().colourLayer();
        float skew = draw.style.skew();
        boolean roundOutline = outline != null && outline.join() == CgEffect.Join.ROUND;
        float node = CgPalette.pack(draw.spatialNode, draw.effectNode);
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT_DETAIL, "draw.quadLoop")) {
            // Per-iteration timing (-Dcrystalgraphics.text.traceQuadLoop=true): one blocking call inside the loop or
            // the thread preempted.
            long traceMaxNanos = 0, traceMaxIndex = -1, traceSlowIters = 0, traceIterStart = 0;
            if (Trace.QUAD_LOOP) traceIterStart = System.nanoTime();
            for (int s = 0; s < count; s++) {
                long key = sortKeys[s];
                long batchBits = CgTextSortKey.batchOf(key);
                boolean isDecoration = CgTextSortKey.isDecoration(key);
                int localIndex = CgTextSortKey.localIndexOf(key);
                int paint = window + CgTextSortKey.stageOf(key);
                int step = steps[paint];
                CgEffect.Step layer = step >= 0 ? layers.get(step) : null;
                int shadow = layer != null ? layerShadow[step] : -1;

                CgGlyphPlacement p;
                boolean isDistanceField;
                int atlasId;
                float pxRange;
                float u0, v0, u1, v1;
                int rgba, atlasLayer;
                // The instance's custom slots, as canvas/primitives/text.glsl lays them out.
                float c0x = 0f, c0y = 0f, c0z = 0f, c0w = 0f, c1x = 0f, c1y = 0f, c1z = 0f, c1w = 0f, c2 = 0f;
                int stepRecord = 0;
                // A glyph's quad shears about its baseline with the style's skew; a decoration's never does.
                boolean sheared = false;
                // And by the slant its face lacks, less what its raster already has: a bitmap is rasterised sheared
                float slant = 0f;
                float baseline = 0f;

                if (isDecoration) {
                    CgResolvedGlyphs.ResolvedDecoration d = resolvedDecorations.get(localIndex);
                    isDistanceField = d.isDistanceField();
                    atlasId = d.atlasId();
                    pxRange = d.pxRange();
                    quadX = d.qx(); quadY = d.qy(); quadW = d.w(); quadH = d.h();
                    u0 = d.u0(); v0 = d.v0(); u1 = d.u1(); v1 = d.v1();
                    rgba = d.rgba();
                    atlasLayer = d.atlasPageIndex();
                    c1w = pxRange;
                    if (shadow >= 0) {
                        rgba = shadowList.argb(shadow);
                        float sigma = shadowList.sigma(shadow);
                        boolean blurred = CgTextShadowPlan.blurs(sigma, devicePerLocal);
                        float spread = shadowList.spread(shadow);
                        if (!shadowList.inset(shadow)) {
                            quadX += shadowList.x(shadow) - spread;
                            quadY += shadowList.y(shadow) - spread;
                            quadW += 2f * spread;
                            quadH += 2f * spread;
                            if (blurred) {
                                // Graphite's AnalyticBlurMask::MakeRect, in the quad's unit parameter: the quad
                                // reaches three sigma past the rect, and the shader's rect is the rect inset by
                                // three sigma, so its edge is where the integral's t is 0.
                                float threeSigma = 3f * sigma;
                                float outW = quadW + 2f * threeSigma;
                                float outH = quadH + 2f * threeSigma;
                                c0x = outW / (6f * sigma);
                                c0y = outH / (6f * sigma);
                                c0w = KIND_RECT_OUTER;
                                c1x = 2f * threeSigma / outW;
                                c1y = 2f * threeSigma / outH;
                                c1z = quadW / outW;
                                c1w = quadH / outH;
                                quadX -= threeSigma;
                                quadY -= threeSigma;
                                quadW = outW;
                                quadH = outH;
                            }
                        } else {
                            c0x = shadowList.x(shadow) / quadW;
                            c0y = shadowList.y(shadow) / quadH;
                            c0z = blurred ? quadW / (6f * sigma) : 0f;
                            c0w = KIND_RECT_INSET;
                            c1x = blurred ? quadH / (6f * sigma) : 0f;
                            c1y = spread / quadW;
                            c1z = spread / quadH;
                            c1w = 0f;
                        }
                    }
                } else if (shadow < 0) {
                    p = placements[localIndex];
                    isDistanceField = p.isDistanceField();
                    atlasId = p.atlasId();
                    pxRange = p.pxRange();
                    placeGlyph(p, localIndex, pixelSnap && !p.isDistanceField(), 0f, 0f);
                    sheared = !p.isPicture();
                    slant = slantLeft(layout, localIndex, p);
                    baseline = resolvedGlyphs.originY + resolvedGlyphs.glyphY[localIndex];
                    u0 = p.u0(); v0 = p.v0(); u1 = p.u1(); v1 = p.v1();
                    atlasLayer = p.atlasPageIndex();
                    c1w = pxRange;
                    // Atlas texels per em: a fill's size fade, and a material's distance in em
                    c2 = p.key().getFontKey().getTargetPx();
                    if (layer.kind() == CgEffect.Kind.FILL) {
                        rgba = (colourLayer[localIndex] & CgBakedGlyphs.OWN_COLOUR) != 0
                                ? ownArgb(draw.argb(), resolvedGlyphs.argbColor[localIndex], layer)
                                : fillArgb(draw.argb(), draw.solid != 0 ? draw.solid : resolvedGlyphs.argbColor[localIndex], layer);
                    } else if (layer.kind() == CgEffect.Kind.SATIN) {
                        rgba = stepArgb(draw.argb(), layer);
                        c0w = KIND_SATIN;
                        c0x = layer.offsetX() * unit * (u1 - u0) / quadW * 0.5f;
                        c0y = layer.offsetY() * unit * (v1 - v0) / quadH * 0.5f;
                        c0z = layer.blur() * unit * texelsPerLocal;
                        c1x = layer.invert() ? 1f : 0f;
                        c1y = p.atlasType() == CgGlyphAtlas.Type.MTSDF ? 1f : 0f;
                    } else if (layer.kind().isBevel()) {
                        rgba = stepArgb(draw.argb(), layer);
                        CgBevel bevel = layer.bevel();
                        c0w = KIND_BEVEL;
                        c0x = layer.kind() == CgEffect.Kind.BEVEL_HIGHLIGHT ? 1f : 0f;
                        c0y = p.atlasType() == CgGlyphAtlas.Type.MTSDF ? 1f : 0f;
                        c0z = bevel.soften() * unit * texelsPerLocal;
                        c1x = bevel.size() * unit * texelsPerLocal;
                        if (bevel.style() == CgBevel.Style.STROKE && outline != null) {
                            float width = outline.width() * unit * texelsPerLocal;
                            c1y = (outlineAlign == ALIGN_INSET ? 0f : outlineAlign == ALIGN_CENTER ? width / 2f : width);
                            c1z = width;
                        }
                    } else {
                        rgba = stepArgb(draw.argb(), layer);
                        c1x = layer.width() * unit * texelsPerLocal;
                        c1y = alignCode(alignOf(layer),
                                layer.join() == CgEffect.Join.ROUND && p.atlasType() == CgGlyphAtlas.Type.MTSDF);
                        c1z = layerRing[step] ? 1f : 0f;
                    }
                    CgEffectPaint paintOf = layer.paint();
                    if (p.isPicture()) {
                        // Its own colours: no gradient, and the tint's alpha alone (ownArgb above)
                        c0w = KIND_PICTURE;
                        c1x = 1f;
                    } else if (paintOf.kind() == CgEffectPaint.Kind.MATERIAL) {
                        mapMaterial(layout, draw.originX(), draw.originY());
                        c0x = mapA; c0y = mapB; c0z = mapC; c0w = mapD;
                    }
                } else {
                    byte kind = shadowPlan.kind(shadow, localIndex);
                    p = shadowPlan.placement(shadow, localIndex);
                    isDistanceField = p.isDistanceField();
                    atlasId = p.atlasId();
                    pxRange = p.pxRange();
                    u0 = p.u0(); v0 = p.v0(); u1 = p.u1(); v1 = p.v1();
                    rgba = shadowList.argb(shadow);
                    atlasLayer = p.atlasPageIndex();
                    boolean inset = shadowList.inset(shadow);
                    float ox = inset ? 0f : shadowList.x(shadow);
                    float oy = inset ? 0f : shadowList.y(shadow);
                    // A shadow snaps exactly when its text does, so the two stay on one grid; a cell's plane bounds are
                    // device pixels of the glyph's raster, so a downsampled cell stretches back over its extent.
                    placeGlyph(p, localIndex,
                            pixelSnap && !placements[localIndex].isDistanceField(), ox, oy);
                    sheared = !placements[localIndex].isPicture();
                    slant = slantLeft(layout, localIndex, p);
                    baseline = resolvedGlyphs.originY + resolvedGlyphs.glyphY[localIndex] + oy;
                    if (kind == CgTextShadowPlan.CELL) {
                        c0w = KIND_CELL;
                    } else if (p.isPicture()) {
                        // c1x 0: the shadow's colour under the picture's alpha
                        c0w = KIND_PICTURE;
                    } else {
                        c1w = pxRange;
                        c2 = placements[localIndex].key().getFontKey().getTargetPx();
                        if (kind == CgTextShadowPlan.FIELD_OUTER || kind == CgTextShadowPlan.FIELD_INSET) {
                            c1x = shadowList.outlined(shadow) ? outlineTexels : 0f;
                            c1y = alignCode(outlineAlign, roundOutline && p.atlasType() == CgGlyphAtlas.Type.MTSDF);
                            c1z = shadowPlan.spreadTexels(shadow);
                            c0w = kind == CgTextShadowPlan.FIELD_OUTER ? KIND_FIELD_OUTER : KIND_FIELD_INSET;
                            if (kind == CgTextShadowPlan.FIELD_INSET) {
                                // The hole is sampled at uv minus the offset, in the atlas's own uv units.
                                c0x = shadowList.x(shadow) * (u1 - u0) / quadW;
                                c0y = shadowList.y(shadow) * (v1 - v0) / quadH;
                                c0z = shadowPlan.insetSigmaTexels(shadow, localIndex);
                            }
                            if (kind == CgTextShadowPlan.FIELD_OUTER && layer.knockout()) {
                                c0x = shadowList.x(shadow) * (u1 - u0) / quadW;
                                c0y = shadowList.y(shadow) * (v1 - v0) / quadH;
                            }
                            if (overDistance(layer)) {
                                // Blurred from the field, which reaches half its range: past that the blur never ends
                                float room = Math.max(0f, 0.5f * pxRange - 1f - c1z);
                                c0z = Math.min(layer.blur() * unit * texelsPerLocal, room / 2.5f);
                            }
                        }
                    }
                }

                if (layer != null && !isDecoration) {
                    stepRecord = layerStep[step];
                    if (stepRecord < 0) continue;   // its picture is still loading
                }

                // A stencil step's material decides its coverage from the field: text.glsl reads a negative pxRange
                if (layer != null && layer.stencil() && c1w > 0f && c0w > KIND_CELL) c1w = -c1w;

                int o = reserve(paint, step, batchBits, isDistanceField, atlasId);
                float[] q = records;
                // As Quad.submit bakes a pose, through the same JOML calls, so the floats are the same. Slate's skew:
                // each point moves right by skew times its height above the baseline (SlateTextShaper.cpp:300-309).
                float shear = sheared ? skew + slant : 0f;
                bakeOrigin.set(quadX + shear * (baseline - quadY), quadY, 0f);
                bakeRight.set(quadW, 0f, 0f);
                bakeUp.set(-shear * quadH, quadH, 0f);
                boolean[] upright = isDecoration ? null : layout.baked().upright();
                if (upright != null && upright[localIndex]) turnUpright();
                pose.transformPosition(bakeOrigin);
                pose.transformDirection(bakeRight);
                pose.transformDirection(bakeUp);
                q[o + R_ORIGIN] = bakeOrigin.x; q[o + R_ORIGIN + 1] = bakeOrigin.y; q[o + R_ORIGIN + 2] = bakeOrigin.z;
                q[o + R_RIGHT] = bakeRight.x; q[o + R_RIGHT + 1] = bakeRight.y; q[o + R_RIGHT + 2] = bakeRight.z;
                q[o + R_UP] = bakeUp.x; q[o + R_UP + 1] = bakeUp.y; q[o + R_UP + 2] = bakeUp.z;
                q[o + R_UV0] = u0; q[o + R_UV0 + 1] = v0;
                q[o + R_UV1] = u1; q[o + R_UV1 + 1] = v1;
                // Division, not a reciprocal multiply: CgBufferWriter.colorAt's exact floats.
                q[o + R_COLOR] = ((rgba >>> 16) & 0xFF) / 255f;
                q[o + R_COLOR + 1] = ((rgba >>> 8) & 0xFF) / 255f;
                q[o + R_COLOR + 2] = (rgba & 0xFF) / 255f;
                q[o + R_COLOR + 3] = ((rgba >>> 24) & 0xFF) / 255f;
                q[o + R_ATLAS_LAYER] = atlasLayer;
                q[o + R_CUSTOM2] = c2;
                q[o + R_CLIP] = draw.clip;
                q[o + R_NODE] = node;
                q[o + R_STEP] = stepRecord;
                if (stepRecord > 0 && (layer.paint().kind() == CgEffectPaint.Kind.GRADIENT
                        || layer.paint().kind() == CgEffectPaint.Kind.IMAGE)) {
                    CgEffectPaint painted = layer.paint();
                    CgEffectPaint.Tile tile = painted.tile();
                    if (tile != null && tile.canvas()) {
                        CgEffectPaintQuads.map(painted, 0f, 0f, 1f, 1f, bakeOrigin.x, bakeOrigin.y, bakeRight.x,
                                bakeUp.y, paintMap);
                    } else {
                        spanBox(painted.space(), layout, localIndex, draw.originX(), draw.originY());
                        if (painted.space() == CgEffectPaint.Space.BOX && draw.paintW > 0f) {
                            spanX = draw.paintX;
                            spanY = draw.paintY;
                            spanW = draw.paintW;
                            spanH = draw.paintH;
                        }
                        CgEffectPaintQuads.map(painted, spanX, spanY, spanW, spanH, quadX, quadY, quadW, quadH,
                                paintMap);
                    }
                    q[o + R_PAINT_RECT] = paintMap[0]; q[o + R_PAINT_RECT + 1] = paintMap[1];
                    q[o + R_PAINT_RECT + 2] = paintMap[2]; q[o + R_PAINT_RECT + 3] = paintMap[3];
                    q[o + R_PAINT_ASPECT] = paintMap[4];
                } else if (c0w < 0f && layer != null && !isDecoration && layer.paint().kind() == CgEffectPaint.Kind.MATERIAL) {
                    // A shadow's custom0 is its own, so its material's run uv goes here; an offset shadow keeps the
                    // letters' mapping (cg_text_run_uv)
                    boolean moved = shadow >= 0 && !shadowList.inset(shadow);
                    mapMaterial(layout, draw.originX() + (moved ? shadowList.x(shadow) : 0f),
                            draw.originY() + (moved ? shadowList.y(shadow) : 0f));
                    q[o + R_PAINT_RECT] = mapA; q[o + R_PAINT_RECT + 1] = mapB;
                    q[o + R_PAINT_RECT + 2] = mapC; q[o + R_PAINT_RECT + 3] = mapD;
                }
                q[o + R_CUSTOM0] = c0x; q[o + R_CUSTOM0 + 1] = c0y; q[o + R_CUSTOM0 + 2] = c0z; q[o + R_CUSTOM0 + 3] = c0w;
                q[o + R_CUSTOM1] = c1x; q[o + R_CUSTOM1 + 1] = c1y; q[o + R_CUSTOM1 + 2] = c1z; q[o + R_CUSTOM1 + 3] = c1w;

                if (Trace.QUAD_LOOP) {
                    long now = System.nanoTime();
                    long iterNanos = now - traceIterStart;
                    traceIterStart = now;
                    if (iterNanos > traceMaxNanos) { traceMaxNanos = iterNanos; traceMaxIndex = s; }
                    if (iterNanos > 1_000_000L) traceSlowIters++;
                }
            }
            if (Trace.QUAD_LOOP) {
                CgTrace.counter(CgChannels.TEXT, "draw.quadLoop.maxIterUs", traceMaxNanos / 1000.0);
                CgTrace.counter(CgChannels.TEXT, "draw.quadLoop.maxIterIndex", traceMaxIndex);
                CgTrace.counter(CgChannels.TEXT, "draw.quadLoop.slowIters", traceSlowIters);
            }
        }
    }

    /** Where the placed glyph's pen is, which an upright glyph turns about. */
    private float pivotX, pivotY;

    /** The quad a quarter turn anticlockwise about its pen, for a line that is drawn turned clockwise. */
    private void turnUpright() {
        bakeOrigin.set(pivotX + (bakeOrigin.y - pivotY), pivotY - (bakeOrigin.x - pivotX), 0f);
        bakeRight.set(bakeRight.y, -bakeRight.x, 0f);
        bakeUp.set(bakeUp.y, -bakeUp.x, 0f);
    }

    /** {@link #mapMaterial}'s answer: a material's run uv (a, b) + (u, v) * (c, d). */
    private float mapA, mapB, mapC, mapD;
    /** The box the last {@link #spanBox} found, and {@link CgEffectPaintQuads#map}'s answer. */
    private float spanX, spanY, spanW, spanH;
    private final float[] paintMap = new float[5];
    private final float[] uvScratch = new float[4];

    /** A material's run uv for the current quad ({@link #quadX} and friends, before any skew), over the whole text. */
    private void mapMaterial(CgTextLayout layout, float originX, float originY) {
        float[] uv = uvScratch;
        runUv(quadX, quadY, quadW, quadH, originX, originY, layout.totalWidth(), layout.totalHeight(), uv);
        mapA = uv[0];
        mapB = uv[1];
        mapC = uv[2];
        mapD = uv[3];
    }

    /**
     * A quad's run uv: {@code out} = (a, b, c, d), so the uv at the quad's (u, v) is (a, b) + (u, v) * (c, d), 0 to 1
     * across a text {@code totalW} by {@code totalH} whose top left is ({@code originX}, {@code originY}).
     */
    static void runUv(float x, float y, float w, float h, float originX, float originY,
                      float totalW, float totalH, float[] out) {
        float bw = Math.max(totalW, 1e-6f), bh = Math.max(totalH, 1e-6f);
        out[0] = (x - originX) / bw;
        out[1] = (y - originY) / bh;
        out[2] = w / bw;
        out[3] = h / bh;
    }

    /** What {@code space} spans for the current quad of {@code glyph}: the quad, its line's box or the whole text's. */
    private void spanBox(CgEffectPaint.Space space, CgTextLayout layout, int glyph, float originX, float originY) {
        spanX = originX;
        spanY = originY;
        spanW = layout.totalWidth();
        spanH = layout.totalHeight();
        if (space == CgEffectPaint.Space.GLYPH) {
            spanX = quadX;
            spanY = quadY;
            spanW = quadW;
            spanH = quadH;
        } else if (space == CgEffectPaint.Space.LINE) {
            int[] lineStart = layout.baked().lineStart();
            float[] lineHeight = layout.baked().lineHeight();
            float top = originY;
            for (int line = 0; line < lineHeight.length; line++) {
                if (glyph < lineStart[line + 1]) {
                    spanY = top;
                    spanH = lineHeight[line];
                    break;
                }
                top += lineHeight[line];
            }
        }
    }

    /** The step record a quad of {@code paint} names: 0 for a colour or material, -1 while its picture is loading. */
    private int stepRecordOf(CgEffectPaint paint) {
        if (paint.kind() == CgEffectPaint.Kind.GRADIENT) return CgEffectPaintQuads.gradient(paint);
        if (paint.kind() != CgEffectPaint.Kind.IMAGE) return 0;
        if (CgTextMaterials.vector(paint.image())) return vectorStep(paint);
        CgImage image = CgTextMaterials.image(paint.image());
        if (!image.ready()) {
            if (image.error() == null) {
                incompleteDraws++;
                degradedDraws++;   // no replay of a draw that is missing a step
            }
            return -1;
        }
        if (CgTextMaterials.plays(image)) playbackDraws++;
        if (image.animating()) {
            animatedDraws++;
            if (capturing != null) degradedDraws++;   // captured again for the next frame
        }
        return CgEffectPaintQuads.image(paint, image);
    }

    private int vectorStep(CgEffectPaint paint) {
        SvgPicture svg = SvgPicture.of(paint.image());
        if (svg == null || CgTextMaterials.tile(paint, patternPixels()) == null) {
            if (svg != null || SvgPicture.loading(paint.image())) {
                incompleteDraws++;
                degradedDraws++;   // no replay of a draw that is missing a step
            }
            return -1;
        }
        return CgEffectPaintQuads.image(paint, (int) Math.ceil(svg.width()), (int) Math.ceil(svg.height()), true);
    }

    /** Device pixels a text unit; a world label's tiles are drawn at four times their size. */
    private float patternPixels() {
        return world ? 4f : CgTextRaster.maxScale(pixelPose);
    }

    private static boolean overDistance(CgEffect.Step step) {
        // And Precise reads the distance, a knockout the shape: both are drawn from the field too
        return step.needsField()
                || step.paint().kind() == CgEffectPaint.Kind.GRADIENT && step.paint().space() == CgEffectPaint.Space.DISTANCE;
    }


    private static final CgTextDecorationRect[] NO_DECORATIONS = new CgTextDecorationRect[0];

    /**
     * A fill's colour on one glyph: its span's colour in place of a colour paint (under a gradient or a material, over
     * it), else the paint's; then the draw's tint and the layer's opacity. {@code span} is 0 where no span sets one.
     */
    private static int fillArgb(int tint, int span, CgEffect.Step layer) {
        if (span == 0) return stepArgb(tint, layer);
        int argb = multiply(tint, span);
        int a = Math.round((argb >>> 24) * layer.opacity());
        return a << 24 | argb & 0xFFFFFF;
    }

    /**
     * A colour glyph layer's own colour: the font's palette colour, which neither the paint nor the tint's colour
     * changes; only the tint's alpha and the layer's opacity fade it, as {@code opacity} fades a picture.
     */
    private static int ownArgb(int tint, int own, CgEffect.Step layer) {
        int a = Math.round((own >>> 24) * (tint >>> 24) / 255f * layer.opacity());
        return a << 24 | own & 0xFFFFFF;
    }

    /** The decorations' colour: the draw's tint over its style's first fill's colour (a gradient's first stop). */
    private static int decorationArgb(CgTextDraw draw) {
        List<CgEffect.Step> layers = draw.style.effect().steps();
        for (int i = 0; i < layers.size(); i++) {
            CgEffect.Step l = layers.get(i);
            if (l.kind() == CgEffect.Kind.FILL) return multiply(draw.argb(), l.paint().colour());
        }
        return draw.argb();
    }


    /** Room for one record, in the run of {@code (rank, batchBits)} drawing {@code layer}; returns its float offset. */
    private int reserve(int rank, int layer, long batchBits, boolean distanceField, int atlasId) {
        if (runs == 0 || runRank[runs - 1] != rank || runBatch[runs - 1] != batchBits) {
            if (runs == runRank.length) {
                int n = runs * 2;
                runRank = Arrays.copyOf(runRank, n);
                runAtlas = Arrays.copyOf(runAtlas, n);
                runFrom = Arrays.copyOf(runFrom, n);
                runCount = Arrays.copyOf(runCount, n);
                runBatch = Arrays.copyOf(runBatch, n);
                runDistanceField = Arrays.copyOf(runDistanceField, n);
                runLayer = Arrays.copyOf(runLayer, n);
            }
            runRank[runs] = rank;
            runBatch[runs] = batchBits;
            runDistanceField[runs] = distanceField;
            runAtlas[runs] = atlasId;
            runLayer[runs] = layer;
            runFrom[runs] = recordCount;
            runCount[runs] = 0;
            runs++;
        }
        if ((recordCount + 1) * RECORD > records.length) records = Arrays.copyOf(records, records.length * 2);
        runCount[runs - 1]++;
        return recordCount++ * RECORD;
    }

    /**
     * A glyph's quad from its placement, moved by {@code (dx, dy)} local pixels, into {@link #quadX} and friends,
     * snapped to whole device pixels after the move when {@code snap} is set.
     */
    private void placeGlyph(CgGlyphPlacement p, int localIndex, boolean snap, float dx, float dy) {
        float placementTargetPx = p.key().getFontKey().getTargetPx();
        // A shadow cell or a picture's cell keeps the raster size it was built at, which one standing in for a cell
        // still building at a new size does not share with this draw; nor does a picture too small for the size drawn.
        boolean ownRaster = p.isDistanceField() || p.isPicture() || p.key().getShadowCell() != null;
        // A raster of its own is scaled by the glyph's size, which a synthetic small capital's is not the draw's
        float scale = ownRaster
                ? CgResolvedGlyphs.logicalMetricScale(glyphFontKeys[localIndex].getTargetPx(), placementTargetPx)
                : bitmapScale;
        // Plane bounds are in raster space: normalised to the layout's. Bearings are from the pen, Y down.
        float bearingX = p.planeLeft() * scale, bearingY = p.planeTop() * scale;
        quadW = p.getPlaneWidth() * scale;
        quadH = p.getPlaneHeight() * scale;
        float baseline = resolvedGlyphs.originY + resolvedGlyphs.glyphY[localIndex] + dy;
        quadX = resolvedGlyphs.originX + resolvedGlyphs.glyphX[localIndex] + bearingX + dx;
        quadY = baseline - bearingY;
        pivotX = resolvedGlyphs.originX + resolvedGlyphs.glyphX[localIndex] + dx;
        pivotY = baseline;
        // From the line's baseline, so every glyph on a line takes the same correction.
        if (snap) {
            pixelSnapDelta(pixelPose, inverseModelView, quadX, baseline, gridFraction, localDelta);
            quadX += localDelta.x;
            quadY += localDelta.y;
            pivotX += localDelta.x;
            pivotY += localDelta.y;
        }
    }

    /**
     * The local-space offset that puts the glyph on a whole pixel on screen after {@code modelView}, X on the
     * sub-pixel grid. Screen text only.
     */
    private static void pixelSnapDelta(Matrix4f modelView, Matrix4f invModelView, float qx, float qy, Vector3f grid,
                                       Vector3f out) {
        out.set(qx, qy, 0f);
        modelView.transformPosition(out);
        // X rounds to the sub-pixel grid first, the bucket (CgGlyphKey.SUB_PIXEL_BUCKETS) taking the rest; flooring
        // separately is off by 0.75 px. Y floors.
        int quartersX = CgResolvedGlyphs.subPixelQuarters(out.x - grid.x);
        float snappedX = Math.floorDiv(quartersX, CgGlyphKey.SUB_PIXEL_BUCKETS) + grid.x;
        out.set(snappedX - out.x, CgResolvedGlyphs.floorPixel(out.y - grid.y) + grid.y - out.y, 0f);
        invModelView.transformDirection(out);
    }

    // ══════════════════════════════════════════════════════════════════════════════════════════
    //  Replays
    // ══════════════════════════════════════════════════════════════════════════════════════════
    // A draw the same as one before it (its layout object, every field, pose, camera, the tier it resolved to, no
    // atlas eviction or cleared effect paint since) lands the records that one recorded, skipping glyph resolve, the shadow plan, the sort and
    // the quad loop. Kept REPLAY_FRAMES at most: resolving stamps each glyph's use, which the atlas evicts by.

    private static final class Replay {
        final CgTextDraw draw = CgTextDraw.detached();
        final Matrix4f pose = new Matrix4f(), camera = new Matrix4f();
        float targetPx;
        int runs;
        boolean msdf, moving;
        long evictions, frame;
        float[] records = new float[0];
        int[] from = new int[0], count = new int[0], atlas = new int[0], layer = new int[0];
        boolean[] distanceField = new boolean[0];

        boolean matches(CgTextDraw d, Matrix4f p, Matrix4f cam, float px, boolean df, boolean moves, long now) {
            return now - frame < REPLAY_FRAMES && evictions == CgTextCapture.current() && targetPx == px
                    && msdf == df && moving == moves && pose.equals(p) && camera.equals(cam) && draw.sameAs(d);
        }
    }

    private void keepReplay(CgTextLayout layout, CgTextDraw draw, Matrix4f pose, ResolvedDraw resolved, long frame) {
        Replay replay = replays.get(layout);
        if (replay == null) {
            // Full: drop those past their frames, and keep nothing new while every one is live, rather than thrash.
            if (replays.size() >= MAX_REPLAYS) replays.values().removeIf(r -> frame - r.frame >= REPLAY_FRAMES);
            if (replays.size() >= MAX_REPLAYS) return;
            replay = new Replay();
            replays.put(layout, replay);
        }
        replay.draw.set(draw);
        replay.pose.set(pose);
        replay.camera.set(camera);
        replay.targetPx = resolved.effectiveTargetPx();
        replay.msdf = resolved.wantMsdf();
        replay.moving = resolved.moving();
        replay.evictions = CgTextCapture.current();
        replay.frame = frame;
        int floats = recordCount * RECORD;
        if (replay.records.length < floats) replay.records = new float[floats];
        System.arraycopy(records, 0, replay.records, 0, floats);
        if (replay.from.length < runs) {
            replay.from = new int[runs];
            replay.count = new int[runs];
            replay.atlas = new int[runs];
            replay.layer = new int[runs];
            replay.distanceField = new boolean[runs];
        }
        System.arraycopy(runFrom, 0, replay.from, 0, runs);
        System.arraycopy(runCount, 0, replay.count, 0, runs);
        System.arraycopy(runAtlas, 0, replay.atlas, 0, runs);
        System.arraycopy(runLayer, 0, replay.layer, 0, runs);
        System.arraycopy(runDistanceField, 0, replay.distanceField, 0, runs);
        replay.runs = runs;
    }

    // ══════════════════════════════════════════════════════════════════════════════════════════
    //  Layouts and fonts
    // ══════════════════════════════════════════════════════════════════════════════════════════

    /** The layout of {@code text}, from {@link CgTextLayoutCache}; shared, never mutate it. */
    /** A layout lookup's key, per thread: text is laid out on any. */
    private static final ThreadLocal<CgTextLayoutCache.Key> LOOKUP = ThreadLocal.withInitial(CgTextLayoutCache.Key::new);

    static CgTextLayout layout(String text, CgFont font, float maxWidth, float maxHeight, float letterSpacing) {
        if (text == null) throw new IllegalArgumentException("text must not be null");
        CgTextLayoutCache.Key key = LOOKUP.get().set(text, font, maxWidth, maxHeight, letterSpacing);
        CgTextLayout cached = CgTextLayoutCache.get(key);
        if (cached != null) return cached;
        CgTextLayout built = CgTextLayout.of(text, font).maxWidth(maxWidth).maxHeight(maxHeight)
                .letterSpacing(letterSpacing).build();
        CgTextLayoutCache.put(key, built);
        return built;
    }

    static CgTextLayout layout(String text, CgFontFamily family, float maxWidth, float maxHeight, float letterSpacing) {
        if (text == null) throw new IllegalArgumentException("text must not be null");
        CgTextLayoutCache.Key key = LOOKUP.get().set(text, family, maxWidth, maxHeight, letterSpacing);
        CgTextLayout cached = CgTextLayoutCache.get(key);
        if (cached != null) return cached;
        CgTextLayout built = CgTextLayout.of(text, family).maxWidth(maxWidth).maxHeight(maxHeight)
                .letterSpacing(letterSpacing).build();
        CgTextLayoutCache.put(key, built);
        return built;
    }

    static CgFont requireSizedFont(CgFont font) {
        if (font == null) throw new IllegalArgumentException("font must not be null");
        if (!font.isSizeBound()) throw new IllegalArgumentException("font must be size-bound or supplied with targetPx");
        return font;
    }

    static CgFont requireSizedFont(CgFont font, float targetPx) {
        if (font == null) throw new IllegalArgumentException("font must not be null");
        if (targetPx <= 0) throw new IllegalArgumentException("targetPx must be > 0, got: " + targetPx);
        return font.isSizeBound() && font.getTargetPx() == targetPx ? font : font.atSize(targetPx);
    }

    static CgFontFamily sizeFamily(CgFontFamily family, float targetPx) {
        if (family == null) throw new IllegalArgumentException("family must not be null");
        if (targetPx <= 0) throw new IllegalArgumentException("targetPx must be > 0, got: " + targetPx);
        return family.atSize(targetPx);
    }
}
