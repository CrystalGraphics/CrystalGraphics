package com.crystalgraphics.render.ui;

import java.util.function.Consumer;
import com.crystalgraphics.api.state.CgDepthState;
import com.crystalgraphics.render.draw.CgPassConstants;
import com.crystalgraphics.render.graph.CgDepthAccess;
import com.crystalgraphics.platform.gl.driver.GLC;

import com.crystalgraphics.api.state.CgBlendState;

import java.util.Map;

import java.util.IdentityHashMap;

import java.util.Arrays;
import java.util.Objects;

import javax.annotation.Nullable;

import com.crystalgraphics.api.canvas.CgNotOnPlane;
import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.material.CgMaterialInterface;
import com.crystalgraphics.api.state.CgRenderState;
import com.crystalgraphics.api.texture.CgSampler;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.material.CgMaterialProxy;
import com.crystalgraphics.render.draw.CgChunkBuilder;
import com.crystalgraphics.render.draw.CgDrawChunk;
import com.crystalgraphics.render.draw.CgMaterialBindings;
import com.crystalgraphics.render.draw.CgInstanceKind;
import com.crystalgraphics.render.ui.element.CgUiElements;
import com.crystalgraphics.render.draw.CgOrder;
import com.crystalgraphics.render.draw.CgPipeline;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRasterPass;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;

/**
 * The UI canvas's rendering policy: its records (elements, glyph quads) into a recording's raster passes, as chunks
 * the frame's batcher joins. One draw per run of one kind, material, state and texture, one chunk per spatial node;
 * the pass orders
 * {@link CgOrder#LOOKBACK}, so a later draw joins an earlier batch of its key where it overlaps nothing between
 * (Skia's bounds-checked batching, {@code CgBatcher}).
 *
 * <pre>{@code
 * recorder.begin(recording, target, CgLoad.CLEAR, CgCamera.screen(w, h));
 * recorder.draw(CgInstanceKind.ELEMENT, material, null, texture, sampler, spatial, records, 0, 1, x0, y0, x1, y1);
 * recorder.end();
 * }</pre>
 *
 * <ul>
 *   <li>Bounds are in the spatial node's space, as the records' rects are.</li>
 *   <li>One recorder records one pass at a time, on one thread.</li>
 * </ul>
 */
public final class CgUiRecorder {

    /**
     * Trace counters, per frame: what {@code UiHints} reads. {@code LIVE} counts what was drawn with a material, never
     * kept ({@code CgCanvas.live()}).
     */
    public static final String ELEMENTS = "ui-elements", DRAWS = "ui-draws", PASSES = "ui-passes",
            LIVE = "ui-live-draws";

    /* Lent by the recording while one is open: its chunks are refilled after the recording's reset */
    @Nullable private CgChunkBuilder chunk;
    @Nullable private CgRecording recording;
    @Nullable private CgRasterPass pass;
    private CgGraphTexture target;
    private CgLoad load;
    private CgCamera camera;

    private boolean chunkOpen, drawOpen;
    /** A blend mode's draw is in the open chunk, and whether the open pass has declared its copy. */
    private boolean chunkReadsBehind, passCopies;
    private int spatial = -1;
    @Nullable private CgPipeline pipeline;
    @Nullable private CgMaterialBindings binding;
    @Nullable private CgMaterialInterface material;
    private long materialChanges;
    @Nullable private CgInstanceKind kind;
    @Nullable private CgRenderState state;
    @Nullable private CgTexture texture;
    @Nullable private CgSampler sampler;
    private int viewOwner;
    private float viewX, viewY;
    private boolean layered, once;
    /** Each pipeline's layer form, made once. Threads: the recorder's own. */
    private final Map<CgPipeline, CgPipeline> layerForms = new IdentityHashMap<>();

    /** Passes opened since made: a paint chunk spanning two is not kept. */
    private long passes;
    /** The chunks landed since {@link #tape} began: what a paint chunk keeps. */
    private CgDrawChunk[] tape = new CgDrawChunk[8];
    private int taped;
    private boolean taping;

    /** Who draws now, which a pass opened from here is timed as; null for nobody. */
    @Nullable
    public String traceOwner;
    /** A scene's depth the pass tests against, and the constants it draws under; null for neither. */
    @Nullable private CgGraphTexture sceneDepth;
    @Nullable private CgPassConstants sceneConstants;

    public void scene(@Nullable CgGraphTexture depth, @Nullable CgPassConstants constants) {
        sceneDepth = depth;
        sceneConstants = constants;
        writesDepth = false;
        drawOpen = false;
        material = null;
    }

    /** Draws tested against the scene's depth write it too: they block what is recorded behind them later. */
    public void writesDepth(boolean writes) {
        writesDepth = writes;
        drawOpen = false;
        material = null;
    }

    /** Told of every chunk landed while set, beside the tape: a display list being recorded. */
    @Nullable private Consumer<CgDrawChunk> listing;

    public void listing(@Nullable Consumer<CgDrawChunk> into) {
        land();
        listing = into;
    }

    /**
     * Run before a chunk joins its pass, and as the pass ends: for a pass whose picture the chunk samples, which has to
     * have ended by then. Null for none.
     */
    @Nullable
    public Runnable beforeLand;

    /** Where chunks go instead of a pass; null to record passes. */
    @Nullable private Consumer<CgDrawChunk> paintings;
    private final Map<CgPipeline, CgPipeline> paintingForms = new IdentityHashMap<>();
    private final Map<CgPipeline, CgPipeline> overForms = new IdentityHashMap<>();
    private final Map<CgPipeline, CgPipeline> writingForms = new IdentityHashMap<>();
    private boolean writesDepth;
    private boolean overAll;

    /** Whether chunks go to a painting's consumer rather than a pass of its own. */
    public boolean painting() {
        return paintings != null;
    }

    /** Whether paintings are drawn over everything, testing no depth. */
    public void overAll(boolean over) {
        if (over == overAll) return;
        overAll = over;
        drawOpen = false;
        material = null;
    }

    /**
     * Hands each finished chunk to {@code into}, opening no pass: what stands on a plane in a scene, depth-tested and
     * never writing depth. Kept across {@link #begin} and {@link #end}; null records passes again.
     */
    public void paintings(@Nullable Consumer<CgDrawChunk> into) {
        paintings = into;
        overAll = false;
    }

    /** Records later elements into {@code target} in {@code recording}, seen through {@code camera}. */
    public void begin(CgRecording recording, CgGraphTexture target, CgLoad load, CgCamera camera) {
        end();
        this.recording = Objects.requireNonNull(recording, "recording");
        this.target = Objects.requireNonNull(target, "target");
        this.load = Objects.requireNonNull(load, "load");
        this.camera = Objects.requireNonNull(camera, "camera");
        chunk = recording.lendChunks();
        viewOwner = 0;
        viewX = viewY = 0f;
        layered = false;
        once = false;
    }

    /** Its passes are drawn by the frame's first execution only ({@link CgRasterPass#once}). After {@link #begin}. */
    public void once() {
        once = true;
    }

    /**
     * Whether its target is a layer's picture, composited later: every draw then blends by its blend's layer form
     * ({@link CgBlendState#layered}), so a straight-alpha draw leaves its coverage in alpha rather than its square.
     * Premultiplied and {@code PLUS} draws are unchanged.
     */
    public void layered(boolean layered) {
        this.layered = layered;
    }

    /**
     * Places the target {@link #begin} named at {@code (x, y)} of the recording's root space, moving with node
     * {@code owner}: a layer's texture, its (0, 0) at the region's corner ({@code CgRasterPass.view}).
     */
    public void view(int owner, float x, float y) {
        viewOwner = owner;
        viewX = x;
        viewY = y;
    }

    /** Whether it records anywhere. */
    public boolean recording() {
        return recording != null;
    }

    /** The recording it records into; null between passes. */
    @Nullable
    public CgRecording recordingNow() {
        return recording;
    }

    /**
     * Appends {@code count} records of {@code kind} from float {@code at} of {@code records}, drawn under
     * {@code material} (its render state replaced by {@code state} where one is given) with {@code texture} at unit 0
     * (null for the material's own), positioned in spatial node {@code spatial}, inside the rect given in that node's
     * space. Elements and a text item's glyph quads, in paint order.
     */
    public void draw(CgInstanceKind kind, CgMaterialInterface material, @Nullable CgRenderState state,
                     @Nullable CgTexture texture, @Nullable CgSampler sampler, int spatial, float[] records, int at,
                     int count, float x0, float y0, float x1, float y1) {
        if (recording == null) throw new IllegalStateException("drawing with nowhere to record it: begin() first");
        if (spatial != this.spatial) {
            sealChunk();
            this.spatial = spatial;
        }
        if (!drawOpen || kind != this.kind || material != this.material || material.changes() != materialChanges
                || state != this.state || texture != this.texture || sampler != this.sampler) {
            capture(kind, material, state, texture, sampler);
        }
        if (pipeline == null) return;
        if (!chunkOpen) {
            chunk.begin(spatial, 0, 0);
            chunkOpen = true;
        }
        if (!drawOpen) {
            chunk.draw(pipeline, binding);
            drawOpen = true;
            CgTrace.add(CgChannels.GL, DRAWS, 1);
        }
        chunk.instances(records, at, count);
        chunk.bounds(x0, y0, x1, y1);
        if (pipeline.blendsBehind()) {
            chunkReadsBehind = true;
            // Each element blends with what the ones before it left; a run of glyphs is one picture, and shares
            if (kind != CgInstanceKind.QUAD) drawOpen = false;
        }
        CgTrace.add(CgChannels.GL, ELEMENTS, count);
    }

    /** Lands what is drawn so far as its own chunk: the next element starts a new one. */
    public void land() {
        sealChunk();
    }

    /** Passes opened since this recorder was made. */
    public long passes() {
        return passes;
    }

    /** Starts keeping every chunk landed from now, forgetting what was kept. */
    public void tape() {
        land();
        Arrays.fill(tape, 0, taped, null);
        taped = 0;
        taping = true;
    }

    /** Stops keeping chunks; answers how many were kept, read by {@link #taped(int)}. */
    public int untape() {
        land();
        taping = false;
        return taped;
    }

    /** The {@code i}th chunk kept since {@link #tape}. */
    public CgDrawChunk taped(int i) {
        return tape[i];
    }

    /** Adds a sealed chunk to the open pass, opening one if none is: a paint chunk's replay. */
    public void add(CgDrawChunk sealed) {
        if (recording == null) throw new IllegalStateException("a chunk with nowhere to record it: begin() first");
        sealChunk();
        openPass();
        for (int d = 0; d < sealed.draws(); d++) {
            if (CgPipeline.byId(sealed.pipeline(d)).blendsBehind()) {
                copyBehind();
                break;
            }
        }
        landed(sealed);
    }

    /** A copy of {@code source} in {@code spatial}, to rewrite and {@link #add}: {@link CgChunkBuilder#copy}. */
    public CgDrawChunk copy(CgDrawChunk source, int spatial) {
        if (chunk == null) throw new IllegalStateException("a chunk with nowhere to record it: begin() first");
        sealChunk();
        return chunk.copy(source, spatial);
    }

    /** Ends the open draw, so what is drawn next is a draw of its own. */
    public void separate() {
        drawOpen = false;
    }

    /** Declares that the open pass's draws may sample a copy of what it has drawn: before the draws that do. */
    private void copyBehind() {
        if (paintings != null) throw new CgNotOnPlane("a blend mode");
        if (passCopies) return;
        pass.readsColor(target);
        passCopies = true;
    }

    /** Lands what is drawn and ends the open pass; later elements need {@link #begin}. */
    public void end() {
        sealChunk();
        if (beforeLand != null) beforeLand.run();
        // A clear is owed with nothing drawn: a raster ends the pass before its first draw, and the next one loads
        if (pass == null && recording != null && load == CgLoad.CLEAR) openPass();
        if (pass != null) {
            pass.end();
            pass = null;
        }
        giveBack();
        recording = null;
        spatial = -1;
        material = null;
    }

    /** Forgets what is drawn and not landed: its recording is being discarded. */
    public void abandon() {
        chunkOpen = false;
        drawOpen = false;
        pass = null;
        if (chunk != null) chunk.reset();
        giveBack();
        recording = null;
        spatial = -1;
        material = null;
    }

    private void giveBack() {
        if (chunk != null) recording.returnChunks(chunk);
        chunk = null;
    }

    private void capture(CgInstanceKind kind, CgMaterialInterface material, @Nullable CgRenderState state,
                         @Nullable CgTexture texture, @Nullable CgSampler sampler) {
        drawOpen = false;
        this.kind = kind;
        this.material = material;
        this.materialChanges = material.changes();
        this.state = state;
        this.texture = texture;
        this.sampler = sampler;
        CgMaterialProxy proxy = CgMaterialProxy.of(material);
        pipeline = proxy.pipeline(kind);
        if (pipeline != null && state != null) pipeline = pipeline.withState(state);
        // PLUS adds coverage already: ADDITIVE's state, whose layer form would keep the layer's alpha untouched
        if (pipeline != null && layered && material.material().state().blend() != CgBlendMode.PLUS) {
            pipeline = layerForm(pipeline);
        }
        // A layer's own picture has no depth to test: its composite is tested, as one element
        if (pipeline != null && (paintings != null || sceneDepth != null && !layered)) pipeline = testedForm(pipeline);
        CgMaterialBindings drawn = proxy.bindings();
        // An element's array is the primitive's second texture; text's atlas, an array, is its first
        int slot = kind == CgInstanceKind.ELEMENT && texture != null && texture.isArray() ? CgUiElements.ARRAY_SLOT
                : CgUiElements.IMAGE_SLOT;
        binding = texture != null ? drawn.with(slot, texture, sampler) : drawn;
    }

    /** {@code pipeline} tested against the scene's depth, which a canvas's own draws never are. */
    private CgPipeline testedForm(CgPipeline pipeline) {
        Map<CgPipeline, CgPipeline> forms = overAll ? overForms : writesDepth ? writingForms : paintingForms;
        CgPipeline form = forms.get(pipeline);
        if (form == null) {
            form = pipeline.withState(pipeline.state().withDepth(overAll ? CgDepthState.NONE
                    : writesDepth ? CgDepthState.TEST_WRITE : CgDepthState.TEST_ONLY));
            forms.put(pipeline, form);
        }
        return form;
    }

    /** {@code pipeline} under its blend's layer form; a blend with none (a multiply) cannot land in a layer. */
    private CgPipeline layerForm(CgPipeline pipeline) {
        CgPipeline form = layerForms.get(pipeline);
        if (form != null) return form;
        CgRenderState state = pipeline.state();
        CgBlendState blend = state.getBlend() == null ? CgBlendState.DISABLED : state.getBlend();
        // A Porter-Duff operator (a mask, an xor) treats the layer's alpha as its colour: it is its own form
        CgBlendState inLayer = blend.enabled() && blend.srcRgb() == blend.srcAlpha() && (blend.srcRgb() == GLC.GL_ZERO
                || blend.srcRgb() == GLC.GL_DST_ALPHA || blend.srcRgb() == GLC.GL_ONE_MINUS_DST_ALPHA)
                ? blend : blend.layered();
        if (inLayer == null) {
            throw new IllegalStateException("a draw blended " + blend + " in a layer: a layer composites what is drawn into"
                    + " it over what is under, and that blend has no form for it (draw it outside the layer)");
        }
        form = inLayer.equals(blend) ? pipeline : pipeline.withState(state.withBlend(inLayer));
        layerForms.put(pipeline, form);
        return form;
    }

    private void sealChunk() {
        drawOpen = false;
        if (!chunkOpen) return;
        chunkOpen = false;
        if (beforeLand != null) beforeLand.run();
        openPass();
        if (chunkReadsBehind) copyBehind();
        chunkReadsBehind = false;
        landed(chunk.end());
    }

    /** Opens a pass on the target now, if none is open: what a paint chunk starts inside. */
    public void openPass() {
        if (pass != null || paintings != null) return;
        pass = recording.raster("ui").color(target, load).camera(camera).order(CgOrder.LOOKBACK);
        if (traceOwner != null) pass.owner(traceOwner);
        if (sceneDepth != null && !layered) {
            pass.depth(sceneDepth, CgLoad.load(), writesDepth ? CgDepthAccess.WRITE : CgDepthAccess.READ);
        }
        if (sceneConstants != null && !layered) pass.constants(sceneConstants);
        if (once) pass.once();
        if (viewOwner != 0 || viewX != 0f || viewY != 0f) pass.view(viewOwner, viewX, viewY);
        passCopies = false;
        load = CgLoad.load();
        passes++;
        CgTrace.add(CgChannels.GL, PASSES, 1);
    }

    private void landed(CgDrawChunk sealed) {
        if (paintings != null) paintings.accept(sealed);
        else pass.add(sealed);
        keep(sealed);
    }

    private void keep(CgDrawChunk sealed) {
        if (listing != null) listing.accept(sealed);
        if (!taping) return;
        if (taped == tape.length) tape = Arrays.copyOf(tape, taped * 2);
        tape[taped++] = sealed;
    }
}
