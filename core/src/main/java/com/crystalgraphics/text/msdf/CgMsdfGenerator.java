package com.crystalgraphics.text.msdf;

import com.crystalgraphics.msdfgen.MSDFBitmap;
import com.crystalgraphics.msdfgen.MSDFConstants;
import com.crystalgraphics.msdfgen.FreeTypeMSDFIntegration;
import com.crystalgraphics.msdfgen.MSDFGenerator;
import com.crystalgraphics.msdfgen.MSDFException;
import com.crystalgraphics.msdfgen.MSDFShape;
import com.crystalgraphics.msdfgen.MSDFShapeSynthesis;
import com.crystalgraphics.msdfgen.MSDFTransform;
import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.api.font.CgGlyphKey;
import com.crystalgraphics.text.atlas.CgGlyphAtlas;
import com.crystalgraphics.text.cache.CgFontRegistry;
import com.crystalgraphics.text.cache.CgGlyphGenerationResult;
import com.crystalgraphics.text.cache.CgMsdfAtlasKey;

import javax.annotation.Nullable;
import java.util.logging.Level;
import java.util.logging.Logger;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;

/**
 * Render-thread MSDF generator for glyph atlases.
 *
 * <p>This class converts glyph outlines from the local msdfgen bindings into
 * RGB float MSDF images and uploads them into a {@link CgGlyphAtlas}. A strict
 * per-frame budget is enforced to avoid frame spikes. When generation is not
 * allowed for the current glyph or budget, callers are expected to use the
 * bitmap fallback path.</p>
 *
 * <h3>Pipeline Role</h3>
 * <p>CgMsdfGenerator is the <em>render-thread MSDF rasterizer</em> in the glyph
 * cache pipeline.  {@link CgFontRegistry} delegates paged MSDF generation here.
 * The generator loads glyph outlines via msdfgen's FreeType integration, applies
 * edge-coloring and projection, then hands the resulting pixel data to the
 * {@link CgGlyphAtlas} for GPU upload.</p>
 *
 * <h3>Visibility</h3>
 * <p>The class is {@code public} because the debug harness and
 * {@link CgGlyphKey} reference
 * its constants.  Normal rendering code should not instantiate this class
 * directly &mdash; it is owned and called by {@link CgFontRegistry}.</p>
 *
 * <h3>Reading Order</h3>
 * <ol>
 *   <li><strong>Paged generation</strong> &mdash; {@link #prepareGlyphWithinBudget} /
 *       {@link #prepareGlyph} (the only path)</li>
 *   <li><strong>Shape preparation</strong> &mdash; normalize, orient, edge-color</li>
 *   <li><strong>Heuristics / utilities</strong> &mdash; cell sizing, complexity threshold, row flip</li>
 * </ol>
 *
 * <h3>Coordinate Convention</h3>
 * <p>Glyphs are loaded with EM-normalized coordinates and then mapped into atlas
 * pixels using explicit layout math.</p>
 *
 * <h3>Error Correction</h3>
 * <p>MSDF generation uses {@code ERROR_CORRECTION_EDGE_PRIORITY} (see
 * {@link CgMsdfAtlasConfig#DEFAULT_ERROR_CORRECTION_MODE}).</p>
 *
 * <p>This was previously disabled, on the belief that msdfgen's error-correction pass crashed on
 * certain glyph shapes — {@code EXCEPTION_ACCESS_VIOLATION} in
 * {@code freetype_msdfgen_harfbuzz_jni.dll}. That diagnosis was wrong. The crash was a reachability
 * race in the bindings: generation passes raw handles owned by finalizable wrappers into a native
 * call lasting 13-32 ms, and the wrappers could be collected and finalized — freeing those handles —
 * while the call was still running. Error correction was implicated only because it widened the
 * window. See {@code NativeReachability} and the "finalizers can free a handle mid-call" section of
 * {@code freetype-msdfgen-harfbuzz-bindings/AGENTS.md}.</p>
 */
public class CgMsdfGenerator {

    private static final Logger LOGGER = Logger.getLogger(CgMsdfGenerator.class.getName());

    public static final float PX_RANGE = CgMsdfAtlasConfig.DEFAULT_PX_RANGE;

    /**
     * Hard ceiling on synchronous generations per frame, retained as a backstop under
     * {@link #FRAME_BUDGET_NANOS}. The time budget is the real limit; this only bounds per-glyph
     * fixed overhead in the degenerate case where every glyph is nearly free.
     */
    public static final int MAX_PER_FRAME = 4;

    /**
     * How much wall time synchronous glyph generation may take from a single frame.
     *
     * <p>This used to be a count of four glyphs, which silently assumed glyphs cost the same. They
     * do not: measured on the shipped fonts, one glyph ranges from under a millisecond for simple
     * Latin to 32 ms for dense CJK, because msdfgen's cost scales with box area times edge count.
     * Four of the expensive kind is 128 ms — an eight-frame stall at 60 Hz, produced by a limit
     * whose whole purpose was to prevent frame spikes.
     *
     * <p>Two milliseconds is a slice a frame can absorb, and the check deliberately reads the budget
     * <em>before</em> generating rather than predicting cost. That makes the behaviour fall out
     * without a special case: the first glyph of a frame always proceeds, since nothing has been
     * spent yet, so progress is guaranteed even when a single glyph costs more than the entire
     * budget — but it also exhausts the frame, so an expensive glyph stalls once instead of four
     * times. Cheap glyphs keep fitting several per frame, which is the common case.
     *
     * <p>Glyphs refused here are not lost. They fall back to the bitmap path for the frame and are
     * picked up by the background generation executor, so the visible cost is a few frames at lower
     * fidelity rather than a hitch.
     */
    private static final long FRAME_BUDGET_NANOS = 2_000_000L;
    static final int COMPLEXITY_EDGE_THRESHOLD = 24;
    static final int SIMPLE_MSDF_MIN_PX = 32;
    static final int COMPLEX_MSDF_MIN_PX = 48;

    /**
     * Synthetic-bold strength as a fraction of 1 em — Skia's pixel-space formula is
     * {@code strength_px = pixelSize / 24} (see {@code FTFace.outlineEmbolden} javadoc); since
     * glyphs here are loaded EM-normalized ({@link FreeTypeMSDFIntegration#FONT_SCALING_EM_NORMALIZED},
     * 1.0 unit = 1 em = the current pixel size), the same strength expressed as a fraction of
     * em is size-independent: {@code (pixelSize / 24) / pixelSize = 1 / 24}.
     */
    private static final double SYNTHETIC_BOLD_STRENGTH_EM = 1.0 / 24.0;

    private int generatedThisFrame;
    private long generationNanosThisFrame;

    public CgMsdfGenerator() {
        this.generatedThisFrame = 0;
        this.generationNanosThisFrame = 0L;
    }

    public CgGlyphGenerationResult prepareGlyphWithinBudget(CgGlyphKey key,
                                                            CgFontKey sourceFontKey,
                                                            FreeTypeMSDFIntegration.Font font,
                                                            CgMsdfAtlasKey atlasKey) {
        if (generatedThisFrame >= MAX_PER_FRAME || generationNanosThisFrame >= FRAME_BUDGET_NANOS) {
            CgTrace.add(CgChannels.TEXT, "msdfgen.syncBudgetRefused", 1);
            return null;
        }
        long start = System.nanoTime();
        CgGlyphGenerationResult result = prepareGlyph(
                key,
                sourceFontKey,
                font,
                atlasKey,
                atlasKey.getConfig());
        // Charged even for empty/failed geometry: the frame spent the time either way, and not
        // charging it would let a run of failures blow the budget without ever tripping it.
        generationNanosThisFrame += System.nanoTime() - start;
        if (result != null && !result.isEmptyGeometry()) {
            generatedThisFrame++;
        }
        return result;
    }

    public static CgGlyphGenerationResult prepareGlyph(CgGlyphKey key,
                                                       CgFontKey sourceFontKey,
                                                       FreeTypeMSDFIntegration.Font font,
                                                       CgMsdfAtlasKey atlasKey,
                                                       CgMsdfAtlasConfig config) {
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "msdfgen.prepareGlyph")) {
            return prepareGlyphInternal(key, sourceFontKey, font, atlasKey, config);
        }
    }

    private static CgGlyphGenerationResult prepareGlyphInternal(CgGlyphKey key,
                                                       CgFontKey sourceFontKey,
                                                       FreeTypeMSDFIntegration.Font font,
                                                       CgMsdfAtlasKey atlasKey,
                                                       CgMsdfAtlasConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("config must not be null");
        }

        FreeTypeMSDFIntegration.GlyphData glyphData;
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "msdfgen.loadGlyph")) {
            glyphData = font.loadGlyphByIndex(key.getGlyphId(), FreeTypeMSDFIntegration.FONT_SCALING_EM_NORMALIZED);
        } catch (MSDFException e) {
            // WARNING, matching the bitmap rasterization path's severity for the
            // same class of failure (CgFontRegistry's "Failed to rasterize glyph..."
            // catch) — this call site has a known history of native crashes in
            // msdfgen (see class javadoc), so silently degrading at FINE is
            // under-alarmed for a failure mode already known to be real.
            LOGGER.log(Level.WARNING, "Failed to load glyph index " + key.getGlyphId(), e);
            return null;
        }

        // Freed explicitly in the finally block below on every exit path (empty
        // shape, empty layout, or successful generation) — safe now that
        // MSDFShape.free() is idempotent/thread-safe against a concurrent
        // finalizer (see its javadoc), so this no longer has to leave the
        // shape's native memory to be reclaimed whenever GC gets to it.
        MSDFShape shape = glyphData.getShape();
        try {
            if (shape.getEdgeCount() == 0) {
                return CgGlyphGenerationResult.emptyMsdf(sourceFontKey, key, atlasKey, config.pxRange());
            }
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "msdfgen.normalize")) {
                normalizeShape(shape);
            }
            // A distance field is never generated sheared: a synthetic slant shears the glyph's quad, at any angle,
            // with no glyph of its own. Synthetic BOLD is
            // deliberately NOT done as a geometry edit here (see SYNTHETIC_BOLD_STRENGTH_EM's
            // javadoc): naive per-vertex "inflate" schemes on Bezier curves reliably produce
            // self-intersecting slivers on tight curves (o/d/g counters) — exactly the garbled
            // look this replaces. Bold is applied further down as a distance-field threshold
            // bias instead, the standard technique real SDF/MSDF text engines use (e.g. Slug,
            // TextMeshPro's "Face Dilate") — mathematically safe on a continuous field with no
            // topology to break.
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "msdfgen.edgeColor")) {
                orientAndColorShape(shape, key.getGlyphId(), config);
            }

            int targetPx = config.atlasScalePx();

            // A distance-field bias needs headroom in the stored range to still show a smooth
            // (anti-aliased) transition at the new, dilated edge — the normal pxRange only
            // budgets for AA at the shape's own true edge. Widen it for synthetic-bold glyphs
            // specifically, both for the layout/generation below and the placement's stored
            // pxRange (read back by the shader at draw time), so the two stay consistent.
            // Headroom needed is the actual per-edge dilation in pixels -- see applyBoldBias's
            // call site below for why that's SYNTHETIC_BOLD_STRENGTH_EM/2, not the full value.
            float effectivePxRange = config.pxRange();
            if (key.isSyntheticBold()) {
                effectivePxRange += (float) (SYNTHETIC_BOLD_STRENGTH_EM * targetPx);
            }

            double[] bounds;
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "msdfgen.bounds")) {
                bounds = shape.getBounds();
                if (config.miterLimit() > 0.0f) {
                    double border = (effectivePxRange * 0.5) / targetPx;
                    bounds = shape.getBoundsMiters(bounds, border, config.miterLimit(), 1);
                }
            }
            double shapeL = bounds[0];
            double shapeB = bounds[1];
            double shapeR = bounds[2];
            double shapeT = bounds[3];

            CgMsdfGlyphLayout layout = CgMsdfGlyphLayout.compute(
                    shapeL, shapeB, shapeR, shapeT,
                    targetPx,
                    effectivePxRange,
                    config.miterLimit(),
                    config.alignOriginX(),
                    config.alignOriginY());

            if (layout.isEmpty()) {
                return CgGlyphGenerationResult.emptyMsdf(sourceFontKey, key, atlasKey, config.pxRange());
            }

            int boxWidth = layout.getBoxWidth();
            int boxHeight = layout.getBoxHeight();
            double scale = layout.getScale();
            double tx = layout.getTranslateX();
            double ty = layout.getTranslateY();
            double rangeInShapeUnits = layout.getRangeInShapeUnits();

            MSDFBitmap bitmap;
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "msdfgen.allocBitmap")) {
                bitmap = config.mtsdf()
                        ? MSDFBitmap.allocMtsdf(boxWidth, boxHeight)
                        : MSDFBitmap.allocMsdf(boxWidth, boxHeight);
            }
            MSDFTransform transform = new MSDFTransform()
                    .scale(scale)
                    .translate(tx, ty)
                    .range(-rangeInShapeUnits, rangeInShapeUnits);
            try {
                // Only pay for overlap resolution on shapes whose contours can actually meet.
                boolean overlapSupport;
                try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "msdfgen.overlapGate")) {
                    overlapSupport = config.overlapSupport() && needsOverlapSupport(shape);
                }
                CgTrace.counter(CgChannels.TEXT, "msdfgen.overlapUsed", overlapSupport ? 1 : 0);

                // msdfgen's own order without Skia's geometry pass: generate, fix every pixel's sign by a nonzero
                // scanline fill, then correct errors with no distance check, which the sign pass invalidates. A contour
                // that crosses itself, as variable fonts keep them, otherwise draws its loop as a notch.
                try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "msdfgen.generate")) {
                    if (config.mtsdf()) {
                        MSDFGenerator.generateMtsdf(bitmap, shape, transform, overlapSupport,
                                MSDFConstants.ERROR_CORRECTION_DISABLED, config.distanceCheckMode(),
                                config.minDeviationRatio(), config.minImproveRatio());
                    } else {
                        MSDFGenerator.generateMsdf(bitmap, shape, transform, overlapSupport,
                                MSDFConstants.ERROR_CORRECTION_DISABLED, config.distanceCheckMode(),
                                config.minDeviationRatio(), config.minImproveRatio());
                    }
                }
                float[] pixelData;
                int channels = config.mtsdf() ? 4 : 3;
                try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "msdfgen.signCorrection")) {
                    float[] unsigned = bitmap.getPixelData();
                    MSDFGenerator.distanceSignCorrection(bitmap, shape, transform, FILL_NONZERO);
                    MSDFGenerator.errorCorrection(bitmap, shape, transform, config.errorCorrectionMode(),
                            MSDFConstants.DISTANCE_CHECK_NONE, config.minDeviationRatio(), config.minImproveRatio());
                    pixelData = bitmap.getPixelData();
                    flattenFlipped(unsigned, pixelData, channels);
                }
                CgTrace.counter(CgChannels.TEXT, "msdfgen.pixelFloats", pixelData.length);
                try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "msdfgen.flipRows")) {
                    flipRows(pixelData, boxWidth, boxHeight, channels);
                }

                // Before the bold bias, which shifts the distances this compares
                if (config.mtsdf()) {
                    try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "msdfgen.limitFalseEdges")) {
                        limitFalseEdges(pixelData, (float) (2.0 * rangeInShapeUnits * scale), config.miterLimit());
                    }
                }

                if (key.isSyntheticBold()) {
                    // Dilate: shift every distance channel, MTSDF's alpha too, toward "inside"
                    // so the reconstructed 0.5-threshold edge moves
                    // outward, uniformly, on the already-correct (unmodified) shape's distance
                    // field — no geometry, no self-intersection risk.
                    //
                    // A uniform SDF bias dilates EVERY edge by the full bias amount, all
                    // around the shape -- unlike FreeType's FT_Outline_Embolden(strength),
                    // which the bitmap path uses and which moves each edge outward by only
                    // strength/2 (so a stroke's total width grows by strength, both edges
                    // combined; see FTFace#outlineEmbolden's javadoc). To match that same
                    // total growth here, each edge must dilate by SYNTHETIC_BOLD_STRENGTH_EM/2,
                    // not the full value -- using the full value here doubles the effective
                    // bold weight (both edges each growing by the full amount instead of half).
                    float bias = (float) ((SYNTHETIC_BOLD_STRENGTH_EM / 2.0) / (2.0 * rangeInShapeUnits));
                    applyBoldBias(pixelData, channels, bias);
                }

                float bearingX = (float) (layout.getPlaneLeft() * scale);
                float bearingY = (float) (layout.getPlaneTop() * scale);
                float planeLeft = (float) (layout.getPlaneLeft() * scale);
                float planeBottom = (float) (layout.getPlaneBottom() * scale);
                float planeRight = (float) (layout.getPlaneRight() * scale);
                float planeTop = (float) (layout.getPlaneTop() * scale);
                float metricsWidth = (float) ((shapeR - shapeL) * scale);
                float metricsHeight = (float) ((shapeT - shapeB) * scale);

                // THE RANGE THE FIELD ACTUALLY CARRIES, which is not the configured pxRange. The
                // layout reserves one texel -- (pxRange - 1) / 2 per side -- so the field stops short
                // of the cell edge and cannot bleed under bilinear sampling, and it hands msdfgen that
                // same half-range. The shader scales every distance by what it is told, so passing the
                // nominal range over-scales by pxRange/(pxRange-1) -- 9% at the shipping 12, 20% at the 6
                // this was found on -- and turns the shader's one-pixel coverage clamp into a sub-pixel
                // ramp: every glyph edge crisper than the antialiasing intends.
                float storedPxRange = (float) (2.0 * rangeInShapeUnits * scale);

                byte[] texels;
                try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "msdfgen.texels")) {
                    texels = toTexels(pixelData, channels);
                }

                return CgGlyphGenerationResult.msdf(sourceFontKey, key, atlasKey, pixelData, texels, boxWidth, boxHeight,
                        bearingX, bearingY,
                        planeLeft, planeBottom, planeRight, planeTop,
                        metricsWidth, metricsHeight, storedPxRange);
            } finally {
                bitmap.free();
            }
        } finally {
            shape.free();
        }
    }

    public void tickFrame() {
        CgTrace.counter(CgChannels.TEXT, "msdfgen.syncFrameMicros", generationNanosThisFrame / 1000L);
        generatedThisFrame = 0;
        generationNanosThisFrame = 0L;
    }

    public static int cellSizeForFontPx(int fontPx) {
        if (fontPx >= 64) {
            // Scale cell to fit the widest glyphs: fontPx + PX_RANGE, rounded up to multiple of 8
            int needed = fontPx + (int) PX_RANGE;
            return ((needed + 7) / 8) * 8;
        }
        if (fontPx >= 36) {
            return 48;
        }
        return 32;
    }

    public static boolean shouldUseMsdf(MSDFShape shape, int fontPx) {
        int totalEdges = shape.getEdgeCount();
        if (totalEdges > COMPLEXITY_EDGE_THRESHOLD) {
            return fontPx >= COMPLEX_MSDF_MIN_PX;
        }
        return fontPx >= SIMPLE_MSDF_MIN_PX;
    }

    /**
     * Whether this shape can actually benefit from msdfgen's overlap-support path.
     *
     * <p>Overlap support is the most expensive generation flag by a wide margin — measured at 36% of
     * total generation time, or roughly 12ms down to 8ms per dense CJK glyph. It exists for outlines
     * built from overlapping contours, where the plain winding rule resolves the sign incorrectly
     * where two strokes cross. It cannot change the result anywhere else: with nothing to overlap,
     * per-contour resolution and whole-shape resolution agree by construction.
     *
     * <p>Measured on the shipped fonts, disabling it wholesale is bit-identical across all sampled
     * Latin glyphs, and identical for all but one CJK glyph in 120 — where it differs by a full sign
     * inversion. So the flag is nearly always dead weight and occasionally load-bearing, which makes
     * it a gating problem rather than something to turn off.
     *
     * <p>The gate is deliberately conservative: it compares axis-aligned contour bounds, which
     * over-approximate the contours themselves. Disjoint bounds prove the contours cannot touch, so
     * skipping is always safe; overlapping bounds do not prove they do touch, so some glyphs still
     * pay for overlap they never needed. That asymmetry is the right way round — a false "needed"
     * costs milliseconds, a false "not needed" corrupts a glyph.
     */
    static boolean needsOverlapSupport(MSDFShape shape) {
        int contourCount = shape.getContourCount();
        // A single contour has nothing to overlap with; the per-contour path degenerates to the
        // plain one. Zero contours cannot generate anything at all.
        if (contourCount < 2) {
            return false;
        }
        // Bounds are [minX, minY, maxX, maxY] in shape units, flattened to avoid n small arrays.
        double[] bounds = new double[contourCount * 4];
        for (int i = 0; i < contourCount; i++) {
            double[] contourBounds = shape.getContour(i).getBounds();
            System.arraycopy(contourBounds, 0, bounds, i * 4, 4);
        }
        for (int a = 0; a < contourCount; a++) {
            int ai = a * 4;
            for (int b = a + 1; b < contourCount; b++) {
                int bi = b * 4;
                boolean disjoint =
                        bounds[ai + 2] < bounds[bi] - BOUNDS_TOUCH_EPSILON      // a entirely left of b
                        || bounds[bi + 2] < bounds[ai] - BOUNDS_TOUCH_EPSILON   // b entirely left of a
                        || bounds[ai + 3] < bounds[bi + 1] - BOUNDS_TOUCH_EPSILON // a entirely below b
                        || bounds[bi + 3] < bounds[ai + 1] - BOUNDS_TOUCH_EPSILON; // b entirely below a
                if (!disjoint) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Slack applied when testing contour bounds for disjointness, in em-normalized shape units.
     *
     * <p>Signed the safe way: it treats bounds that merely come close as overlapping, so
     * floating-point noise in the bounds can only ever push a glyph onto the slower correct path,
     * never off it.
     */
    private static final double BOUNDS_TOUCH_EPSILON = 1e-6;

    /** The bindings' fill rule for {@code distanceSignCorrection}: any value but 0 is non-zero, as FreeType fills. */
    private static final int FILL_NONZERO = 1;

    public static void applyEdgeColoring(MSDFShape shape, CgMsdfAtlasConfig config) {
        CgMsdfEdgeColoringMode mode = config.edgeColoringMode();
        double threshold = config.edgeColoringAngleThreshold();
        if (mode == CgMsdfEdgeColoringMode.INK_TRAP) {
            shape.edgeColoringInkTrap(threshold);
            return;
        }
        if (mode == CgMsdfEdgeColoringMode.DISTANCE) {
            shape.edgeColoringByDistance(threshold);
            return;
        }
        shape.edgeColoringSimple(threshold);
    }

    /**
     * Split into two halves so synthetic bold/italic (see
     * {@link MSDFShapeSynthesis}) can run between them — normalize first (topological
     * cleanup: splits mixed segments, on the shape as FreeType/msdfgen actually produced it),
     * then synthesize, then orient+color the FINAL synthesized geometry. Coloring must see the
     * post-synthesis shape: edge colors are assigned from corner angles, and assigning them
     * before a geometric change (especially embolden, which meaningfully alters corner
     * sharpness) leaves them describing angles that no longer exist, which is exactly the
     * kind of mismatch that produces MSDF reconstruction artifacts.
     */
    private static void normalizeShape(MSDFShape shape) {
        shape.normalize();
    }

    private static void orientAndColorShape(MSDFShape shape, int glyphId, CgMsdfAtlasConfig config) {
        orientOutline(shape);
        if (!shape.validate()) {
            LOGGER.log(Level.WARNING,
                    "MSDF shape validation failed for glyph {0}; continuing with normalized shape",
                    Integer.valueOf(glyphId));
        }
        applyEdgeColoring(shape, config);
    }

    /**
     * Reverses every contour when a point far outside the shape reads as inside, so distance is positive
     * inside the glyph and negative outside -- what every field consumer here thresholds on.
     */
    private static void orientOutline(MSDFShape shape) {
        double[] bounds = shape.getBounds();
        double outerX = bounds[0] - (bounds[2] - bounds[0]) - 1.0;
        double outerY = bounds[1] - (bounds[3] - bounds[1]) - 1.0;
        if (shape.getOneShotDistance(outerX, outerY) > 0.0) {
            for (int i = 0; i < shape.getContourCount(); i++) {
                shape.getContour(i).reverse();
            }
        }
    }

    /**
     * One glyph's true signed distance, in device pixels, positive inside, row 0 at the top. {@code left}
     * and {@code top} place pixel (0, 0)'s corner against the pen, {@code top} above the baseline.
     */
    public record TrueDistance(double[] distancePx, int width, int height, int left, int top) {
    }

    /**
     * A glyph's single-channel true distance at {@code px}, on a raster aligned to whole device pixels
     * from the pen, for thresholding {@code thresholdPx} past the outline (inside it when negative): the
     * raster reaches that far and the distance is exact that far.
     *
     * <pre>{@code
     * TrueDistance d = CgMsdfGenerator.trueDistance(font, glyphId, 32, 3f, false);   // a 3px spread
     * }</pre>
     *
     * <p>Synthetic style is the distance tier's: bold moves the outline out by half
     * the embolden strength, so the distance is to the glyph as that tier draws it. Unlike a glyph
     * field it has no range to fit an atlas band, so a text shadow can spread past what the atlas stores.</p>
     *
     * @return null for a glyph with no outline
     */
    @Nullable
    public static TrueDistance trueDistance(FreeTypeMSDFIntegration.Font font, int glyphId, float px,
                                            float thresholdPx, boolean syntheticBold) {
        FreeTypeMSDFIntegration.GlyphData glyph;
        try {
            glyph = font.loadGlyphByIndex(glyphId, FreeTypeMSDFIntegration.FONT_SCALING_EM_NORMALIZED);
        } catch (MSDFException e) {
            return null;
        }
        MSDFShape shape = glyph.getShape();
        try {
            if (shape.getEdgeCount() == 0) return null;
            normalizeShape(shape);
            orientOutline(shape);

            float boldPx = syntheticBold ? (float) (SYNTHETIC_BOLD_STRENGTH_EM / 2.0 * px) : 0f;
            float reachPx = thresholdPx + boldPx;
            double[] bounds = shape.getBounds();
            float margin = Math.max(0f, reachPx) + 1f;
            int left = (int) Math.floor(bounds[0] * px - margin);
            int bottom = (int) Math.floor(bounds[1] * px - margin);
            int right = (int) Math.ceil(bounds[2] * px + margin);
            int top = (int) Math.ceil(bounds[3] * px + margin);
            int width = right - left;
            int height = top - bottom;
            if (width <= 0 || height <= 0) return null;

            // msdfgen maps pixel centre (x + 0.5) to (x + 0.5) / scale - translate, so translating by
            // -left / scale puts column x at device pixel left + x from the pen. Y is up, row 0 at the bottom.
            double rangeEm = (Math.abs(reachPx) + 2.0) / px;
            MSDFBitmap bitmap = MSDFBitmap.allocSdf(width, height);
            try {
                MSDFGenerator.generateSdf(bitmap, shape,
                        new MSDFTransform().scale(px).translate(-left / (double) px, -bottom / (double) px)
                                .range(-rangeEm, rangeEm));
                float[] field = bitmap.getPixelData();
                double[] distancePx = new double[width * height];
                for (int y = 0; y < height; y++) {
                    int src = (height - 1 - y) * width;
                    int dst = y * width;
                    for (int x = 0; x < width; x++) {
                        distancePx[dst + x] = (field[src + x] * 2.0 - 1.0) * rangeEm * px + boldPx;
                    }
                }
                return new TrueDistance(distancePx, width, height, left, top);
            } finally {
                bitmap.free();
            }
        } finally {
            shape.free();
        }
    }

    /**
     * Gives each texel the sign pass flipped one distance in all three colour channels. A flipped texel's channels are
     * right on its own but disagree with its neighbours', so sampled between them the median crossed the edge: specks
     * of background inside letters whose contours overlap.
     */
    private static void flattenFlipped(float[] unsigned, float[] signed, int channels) {
        for (int i = 0; i < signed.length; i += channels) {
            float median = median(signed, i);
            if (median(unsigned, i) > 0.5f != median > 0.5f) signed[i] = signed[i + 1] = signed[i + 2] = median;
        }
    }

    private static float median(float[] texels, int at) {
        float r = texels[at], g = texels[at + 1], b = texels[at + 2];
        return Math.max(Math.min(r, g), Math.min(Math.max(r, g), b));
    }

    /** Texels the median may claim nearer than {@link #limitFalseEdges}'s limit, for what a texel's sampling blurs. */
    private static final float FALSE_EDGE_SLACK_TEXELS = 0.25f;

    /**
     * Limits, outside the shape, how near an MTSDF's median may put the edge: no nearer than its true distance (alpha)
     * over {@code miterLimit}, which is as far as a mitred corner reads. msdfgen's edge extensions can leave a ridge
     * near 0.5 far from any outline, drawn as a hairline, and its error correction keeps it. Nothing inside the shape
     * changes, and no texel crosses 0.5.
     *
     * @param field   RGBA floats, 0.5 on the edge
     * @param pxRange texels the field's 0..1 spans
     */
    static void limitFalseEdges(float[] field, float pxRange, float miterLimit) {
        float miter = Math.max(1f, miterLimit);
        float slack = FALSE_EDGE_SLACK_TEXELS / pxRange;
        for (int i = 0; i < field.length; i += 4) {
            float outside = 0.5f - field[i + 3];
            if (outside <= 0f) continue;
            float limit = 0.5f - Math.max(0f, outside / miter - slack);
            float r = field[i], g = field[i + 1], b = field[i + 2];
            if (Math.max(Math.min(r, g), Math.min(Math.max(r, g), b)) <= limit) continue;
            field[i] = Math.min(r, limit);
            field[i + 1] = Math.min(g, limit);
            field[i + 2] = Math.min(b, limit);
        }
    }

    /**
     * Flips pixel data rows vertically in-place.
     *
     * <p>msdfgen produces bitmaps in math convention (row 0 = bottom, Y-up),
     * but OpenGL {@code glTexSubImage2D} expects image convention (row 0 = top).
     * This swaps rows so row 0 becomes the topmost row of the glyph.</p>
     *
     * @param pixels   row-major float array ({@code height * width * channels})
     * @param width    bitmap width in pixels
     * @param height   bitmap height in pixels
     * @param channels number of channels per pixel (3 for MSDF)
     */
    public static void flipRows(float[] pixels, int width, int height, int channels) {
        int rowStride = width * channels;
        float[] tmp = new float[rowStride];
        for (int top = 0, bot = height - 1; top < bot; top++, bot--) {
            int topOff = top * rowStride;
            int botOff = bot * rowStride;
            System.arraycopy(pixels, topOff, tmp, 0, rowStride);
            System.arraycopy(pixels, botOff, pixels, topOff, rowStride);
            System.arraycopy(tmp, 0, pixels, botOff, rowStride);
        }
    }

    /**
     * A field as the atlas's RGBA8 texels, four bytes a pixel: each channel clamped to [0, 1] and rounded to 256 levels,
     * as GL quantises a float upload, and alpha 255 where the field has three channels. Done where the field is made, a
     * glyph worker, so the render thread uploads texels as the page stores them.
     *
     * <pre>{@code
     * byte[] texels = CgMsdfGenerator.toTexels(field, config.mtsdf() ? 4 : 3);
     * atlas.allocateMsdf(key, texels, width, height, ...);
     * }</pre>
     */
    public static byte[] toTexels(float[] field, int channels) {
        int pixels = field.length / channels;
        byte[] texels = new byte[pixels * 4];
        for (int p = 0, from = 0, to = 0; p < pixels; p++, from += channels, to += 4) {
            for (int c = 0; c < channels; c++) {
                float v = field[from + c];
                texels[to + c] = (byte) Math.round((v < 0f ? 0f : (v > 1f ? 1f : v)) * 255f);
            }
            if (channels == 3) texels[to + 3] = (byte) 0xFF;
        }
        return texels;
    }

    /**
     * Adds {@code bias} to every distance channel, MTSDF's true distance included, clamped to {@code [0,1]}:
     * {@code text.shader} reads the alpha for a round outline's edge and a shadow's spread, which must grow with
     * the bold. See the synthetic-bold call site in {@link #prepareGlyph} for why this replaces a geometry-level
     * embolden.
     */
    private static void applyBoldBias(float[] pixels, int channels, float bias) {
        for (int i = 0; i < pixels.length; i += channels) {
            for (int c = 0; c < channels; c++) {
                float v = pixels[i + c] + bias;
                pixels[i + c] = v < 0f ? 0f : (v > 1f ? 1f : v);
            }
        }
    }

    public int getGeneratedThisFrame() {
        return generatedThisFrame;
    }

    public void simulateGeneration() {
        generatedThisFrame++;
    }
}
