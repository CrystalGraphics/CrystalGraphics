package com.crystalgraphics.text.cache;

import com.crystalgraphics.variable.CgVar;
import com.crystalgraphics.api.text.CgGlyphPicture;
import com.crystalgraphics.api.emoji.CgEmoji;
import com.crystalgraphics.freetype.FTBitmap;
import com.crystalgraphics.freetype.FTFace;
import com.crystalgraphics.freetype.FTLoadFlags;
import com.crystalgraphics.freetype.FTRenderMode;
import com.crystalgraphics.freetype.FreeTypeException;
import com.crystalgraphics.msdfgen.FreeTypeMSDFIntegration;
import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.api.font.CgGlyphKey;
import com.crystalgraphics.api.font.CgGlyphPlacement;
import com.crystalgraphics.text.atlas.CgGlyphAtlasPage;
import com.crystalgraphics.text.atlas.CgGlyphAtlas;
import com.crystalgraphics.text.msdf.CgMsdfAtlasConfig;
import com.crystalgraphics.text.msdf.CgMsdfGenerator;
import com.crystalgraphics.text.render.CgTextBatch;
import com.crystalgraphics.text.shadow.CgShadowCell;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;

import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Render-thread glyph cache &mdash; the central hub for atlas allocation,
 * glyph lookup, and generation scheduling.
 *
 * <h3>Pipeline Role</h3>
 * <p>{@code CgFontRegistry} is the <em>supply side</em> of the text rendering
 * pipeline.  The renderer ({@link CgTextBatch})
 * calls into the registry to convert a {@link CgGlyphKey} into an atlas-resident
 * {@link CgGlyphPlacement}. The registry owns atlas textures, generation
 * scheduling, and frame-tick bookkeeping; the renderer only consumes the
 * placement data and texture IDs.</p>
 *
 * <h3>Reading Order</h3>
 * <p>This class is organized in pipeline order.  A reader tracing the glyph
 * resolution path should read top-to-bottom through these sections:</p>
 * <ol>
 *   <li><strong>Construction &amp; lifecycle</strong> &mdash; registry creation, config, disposal</li>
 *   <li><strong>Frame tick &amp; async drain</strong> &mdash; per-frame budget reset and completed-glyph upload</li>
 *   <li><strong>Authoritative glyph path</strong> &mdash; {@link #resolveGlyph}, the renderer's: a miss is asked
 *       of a worker and draws a frame or more late; {@link #ensureGlyph} generates on the calling thread</li>
 *   <li><strong>Key transformation helpers</strong> &mdash; methods that convert a caller-visible
 *       {@link CgGlyphKey} into the internal atlas/cache key used for lookup</li>
 *   <li><strong> bitmap rasterization</strong> &mdash; FreeType bitmap path for  atlases</li>
 *   <li><strong> MSDF generation</strong> &mdash; MSDF path for  atlases (with bitmap fallback)</li>
 *   <li><strong>Async job submission</strong> &mdash; submitting bitmap/MSDF jobs to the background executor</li>
 *   <li><strong>Async commit</strong> &mdash; draining completed results and uploading into atlas pages</li>
 *   <li><strong>Atlas inspection / enumeration</strong> &mdash; diagnostic utilities for the debug harness</li>
 *   <li><strong>Font registration &amp; atlas cleanup</strong> &mdash; dispose listener wiring and release helpers</li>
 *   <li><strong>Low-level utilities</strong> &mdash; bitmap buffer normalization, font state restore</li>
 * </ol>
 *
 * <h3>Physical Raster Space Only</h3>
 * <p>All glyph metrics stored in atlas placements ({@link CgGlyphPlacement}) are in
 * <strong>physical raster space</strong> &mdash; bearings, widths, and heights are
 * captured at the effective raster size, not in logical layout units.  The
 * registry must never normalize these values into logical space; that
 * responsibility belongs exclusively to the renderer boundary
 * ({@code CgTextBatch.appendQuads}).</p>
 *
 * <h3>Effective-Size-Aware Lookup</h3>
 * <p>When text is rendered under a PoseStack transform, the effective physical
 * raster size may differ from the base {@code CgFontKey.targetPx}.  The registry
 * supports this via {@link CgRasterFontKey}-keyed  atlas maps that allow the
 * same logical font to have multiple atlas buckets at different raster sizes.</p>
 *
 * <p>The registry also wires font disposal to atlas cleanup.  <b>Threads:</b> every method that reads or
 * writes an atlas holds the registry's monitor, so several documents recording on their own threads
 * resolve and queue glyphs through it at once, one at a time; the atlas textures are written, and the
 * registry torn down, on the render thread.</p>
 *
 * <h3>Singleton, like every other GPU-resource registry</h3>
 * <p>The default-config registry is a shared singleton, accessed via {@link #get()} —
 * matching {@code CgTextureManager}, {@code CgMaterialRegistry}
 * and every other GPU-resource-owning registry in this codebase. It is torn down by
 * {@code CgEngineLifecycle.shutdown()} calling {@link #releaseAll()}, and
 * remains usable immediately afterward (a fresh GL context can initialize right away —
 * see {@link #releaseAll()}'s javadoc for how the background executor survives that).
 * Consumers needing a non-default atlas page size or {@link CgMsdfAtlasConfig} (e.g.
 * harness scenes testing atlas packing at specific sizes) still construct their own
 * instance via {@link #CgFontRegistry(int, CgMsdfAtlasConfig)} — only the
 * default-config path is a singleton.</p>
 *
 * <p><strong>Resolved:</strong> {@link #tickFrame(long)} still takes a caller-supplied
 * frame number, but {@code CgTextBatch.draw(...)} no longer exposes a {@code frame}
 * parameter — it reads {@code CgFrameClock.frameIndex()} internally, the
 * single authoritative per-real-frame counter incremented by
 * {@code CgGraphicsLifecycle.tickFrame()} (see that class's javadoc). All production
 * draw call sites therefore stamp glyphs from the same clock. {@link #tickFrame(long)}
 * itself remains a public entry point for harness code that intentionally drives a
 * synthetic, faster-than-real-time clock to force MSDF convergence before a screenshot
 * capture (e.g. {@code AtlasDumpScene}, {@code TextScene2D}).</p>
 *
 * <h3>What generating costs</h3>
 * <p>Every colour layer of the shipped 'Twemoji' font: 22,827 distinct glyphs, for 4,009 emoji. Generation alone, no
 * atlas packing or upload, on the workers' own code; 8 logical cores with about 3 busy elsewhere (2026-12).</p>
 * <table>
 *   <caption>The whole emoji font</caption>
 *   <tr><th></th><th>1 thread</th><th>Several threads</th><th>Mean per glyph</th></tr>
 *   <tr><td>bitmap, 24 to 70 px</td><td>0.15 s</td><td>0.05 to 0.1 s on 6</td><td>7 µs</td></tr>
 *   <tr><td>distance field (MTSDF, {@code pxRange} 24)</td><td>195 s</td><td>55 s on 5</td><td>8.5 ms</td></tr>
 * </table>
 * <ul>
 *   <li>A distance field costs about 1,000 times a bitmap, and the slowest takes close to a second alone: make
 *       fields only for text whose size changes.</li>
 *   <li>A bitmap's cost on screen is mostly committing it to the atlas, which these figures leave out.</li>
 * </ul>
 *
 * @see CgRasterFontKey
 * @see CgMsdfAtlasKey
 * @see CgGlyphGenerationExecutor
 */
public class CgFontRegistry {

    private static final Logger LOGGER = Logger.getLogger(CgFontRegistry.class.getName());
    private static final int DEFAULT_BITMAP_ATLAS_SIZE = 1024;

    // ────────────────────────────────────────────────────────────────────
    //  § 1. Construction & lifecycle

    //  atlas maps — the active/authoritative path for new allocations.
    // Two global atlases, one per texture format.
    //
    // Every font shares these. There is exactly one atlas per tier because a CgTexture2DArray has
    // a single internal format across all its layers and the two tiers need different ones (R8 for
    // bitmap coverage, RGBA8 for distance fields). That format split is the ONLY reason there are
    // two atlases rather than one.
    //
    // These used to be keyed per font (CgRasterFontKey / CgMsdfAtlasKey), giving every font its own
    // texture array. A UI font with forty glyphs then owned an entire page and filled a fraction of
    // it, and mixed-font text cost a texture rebind (hence a batch flush) per font. Sharing fixes
    // both: pages fill densely no matter how few glyphs any one font contributes, and a run
    // spanning several faces batches as one.
    //
    // Glyph identity still carries the font -- CgGlyphKey holds the full CgFontKey -- so glyphs
    // from different faces cannot collide inside a shared page.
    //
    // A face gets one of two BANDS, decided once in registerFont. Both share this config's atlas
    // scale and page size and differ only in pxRange, so one atlas holds both -- pxRange rides the
    // placement, not the material.
    private CgGlyphAtlas BITMAP_ATLAS, MSDF_ATLAS;

    private final Set<CgFontKey> registeredFonts = new HashSet<>();

    /** Faces carrying a dense script, which keeps them on the narrow band. @see #resolveMsdfAtlasConfig */
    private final Set<CgFontKey> denseFonts = new HashSet<>();

    /**
     * One ideograph per dense writing system. A face that can draw any of them keeps the narrow
     * range, because eight bits cannot quantise a wider one without merging strokes that touch.
     */
    private static final char[] DENSE_SCRIPT_PROBES = {'鬱', '襲', '뵁'};
    
    private final CgMsdfGenerator msdfGenerator = new CgMsdfGenerator();
    // Not final — releaseAll() replaces this with a fresh instance so the shared
    // singleton stays usable after a GL context is destroyed and recreated (see
    // CgGraphicsLifecycle). CgGlyphGenerationExecutor.shutdown() is permanent —
    // a fresh instance is the only way back to a submittable state.
    private CgGlyphGenerationExecutor glyphGenerationExecutor = new CgGlyphGenerationExecutor();

    private CgEmojiGlyphs emojiGlyphs = new CgEmojiGlyphs();

    /** When speculation is allowed a worker, and in what order. @see CgFontWarmer */
    private final CgFontWarmer warmer = new CgFontWarmer();

    // ────────────────────────────────────────────────────────────────────

    private final int atlasSize;
    private final CgMsdfAtlasConfig msdfAtlasConfig;

    /** The narrow config with the range widened: the band a non-dense face gets. */
    private final CgMsdfAtlasConfig wideAtlasConfig;
    /** What {@link #resolveLargeGlyph} stores, for a face of either band. */
    private final CgMsdfAtlasConfig largeAtlasConfig;

    /**
     * Per-frame async-commit upload budget, in estimated pixel-data bytes rather
     * than a flat glyph count — an MSDF/MTSDF float upload is 3-4x the bytes of
     * a bitmap upload for the same pixel dimensions (see {@link #estimateUploadBytes}),
     * so a count-based budget under- or over-commits depending on glyph mix.
     * ~1 MiB/frame is roughly the old 32-bitmap-glyph budget at a typical ~64x64
     * cell size (32 * 64*64 = 131072 B), sized up to also give MSDF/MTSDF results
     * reasonable per-frame throughput at the same glyph count.
     */
    private static final long MAX_COMMIT_BYTES_PER_FRAME = 1024L * 1024L;

    /**
     * Hard cap on the number of individual GL upload calls per frame tick,
     * independent of the byte budget above — bounds per-frame driver-call
     * overhead even for a queue of many tiny glyphs (e.g. punctuation) that
     * would otherwise pass the byte budget for a very long time.
     *
     * <p>Raised from 256 once the bitmap fallback became asynchronous. That change put thousands of
     * <em>tiny</em> results through this drain — a bitmap glyph uploads ~576 bytes against an MTSDF
     * glyph's ~82 KB — so the count cap, not the byte budget, became what limited convergence: a
     * cold CJK screen needs ~8700 glyphs, and at 256/frame that is 34 frames of visibly incomplete
     * text before the byte budget is anywhere near spent.
     *
     * <p>The byte budget above and the wall-clock budget below still bound the real cost, and both
     * scale with what is actually being uploaded. This cap only exists to bound driver-call count,
     * so it can be generous when the calls are small.
     */
    private static final int MAX_COMMIT_COUNT_PER_FRAME = 2048;

    /**
     * Render-thread time a frame may spend rasterising the bitmap glyphs its draws miss, in nanoseconds; past it they
     * go to the workers and draw a frame or two later. Chromium rasterises a frame's glyphs inside that frame; this
     * keeps that while bounding a cold screen (a new zoom step, a CJK page) to one long frame, not a stall.
     * {@code -Dcrystalgraphics.text.inlineGlyphMs=<ms>} sets it; 0 sends every miss to the workers.
     */
    private static final long INLINE_NANOS_PER_FRAME =
            (long) (CgVar.number("crystalgraphics.text.inlineGlyphMs", 2f, 0f, 100f,
            CgVar.DEV | CgVar.RESTART, "Milliseconds a frame spends generating missing glyphs itself; 0 sends every miss to the workers.").get() * 1_000_000f);

    /** Time spent inline this frame. @see #INLINE_NANOS_PER_FRAME */
    private long inlineNanos;

    /**
     * Wall-clock ceiling for one frame's async-commit drain, in nanoseconds.
     *
     * <p>The byte and count budgets above bound <em>how much</em> is uploaded, but not <em>how
     * long</em> it takes, and those turn out to be only loosely related: measured GL upload
     * throughput for the same ~1 MiB of glyph data varied from 613 MB/s down to 15 MB/s
     * — a 40x spread — depending on whether the driver stalled writing into a texture the
     * previous frame was still sampling. At the low end, a drain that respected every existing
     * budget still blew 30-65 ms, producing exactly the kind of isolated hitch the budgets
     * were introduced to prevent.
     *
     * <p>A time budget bounds the thing that actually matters. It is checked between commits
     * (a single commit is never interrupted), so an unusually expensive individual upload can
     * still overshoot slightly; the remainder simply stays queued for the next frame, which is
     * already the normal steady state during warmup.</p>
     */
    private static final long MAX_COMMIT_NANOS_PER_FRAME = 2_000_000L; // 2ms

    /**
     * TRIED AND REVERTED (2026-07-29): scaling this budget by the frame's remaining headroom.
     *
     * <p>The idea was to give the drain whatever was left of an 8.33 ms frame target after the
     * rest of the frame's work, instead of a flat backlog-scaled tier. A/B in {@code text-3d}:</p>
     * <ul>
     *   <li><b>Cost, consistent:</b> convergence to 7000 committed glyphs went 0.77 s -> 1.42 s,
     *       reproduced at both an 8.33 ms and a 12 ms target. Warmup non-drain work is 7-9 ms on
     *       its own, so headroom is ~0 and the budget pins to its floor every frame — the policy
     *       does not adapt, it just reverts to the base budget.</li>
     *   <li><b>Benefit, not reproducible:</b> frames over 15 ms went 19 -> 10 at an 8.33 ms target
     *       but 19 -> 30 at 12 ms, i.e. noise.</li>
     *   <li><b>The headline "win" was a misattribution.</b> A 89.5 ms drain in the control run
     *       looked like proof a tighter budget was needed. That frame committed <em>3 glyphs with
     *       3 uploads and no atlas growth</em> — 30 ms per upload with no work behind it, the same
     *       external-stall signature that exonerated {@code quadLoop}. No budget can prevent it;
     *       the budget is checked between commits and only three occurred.</li>
     * </ul>
     *
     * <p>Also worth knowing: the problem this was written for had already been fixed elsewhere.
     * "Drain flat at 6.5-7.2 ms across ~13 warmup frames" was measured <em>before</em> the
     * placement-cache {@code markEmpty} fix; afterwards median drain on draining frames is 2.19 ms
     * and those heavy frames are gone. Re-measure before reviving this.
     */
    /**
     * The shared default-config registry, matching every other GPU-resource registry
     * in this codebase ({@code CgTextureManager}, {@code CgMaterialRegistry}, etc.)
     * — accessed via {@link #get()}, torn down via
     * {@code CgEngineLifecycle.shutdown()} calling {@link #releaseAll()}.
     *
     * <p>Consumers that need a <em>differently configured</em> registry (custom atlas
     * page size or {@link CgMsdfAtlasConfig} — used by harness scenes to test atlas
     * packing at specific sizes) should still construct their own instance via
     * {@link #CgFontRegistry(int, CgMsdfAtlasConfig)}; that constructor stays public
     * for exactly that purpose. Only the default-config path is a singleton.</p>
     */
    private static final CgFontRegistry INSTANCE = new CgFontRegistry();

    /** Returns the shared default-config font registry. See {@link #INSTANCE}. */
    public static CgFontRegistry get() {
        return INSTANCE;
    }

    private CgFontRegistry() {
        this(DEFAULT_BITMAP_ATLAS_SIZE, CgMsdfAtlasConfig.defaultConfig());
    }

    public CgFontRegistry(int atlasSize) {
        this(atlasSize, CgMsdfAtlasConfig.defaultConfig());
    }

    public CgFontRegistry(int atlasSize, CgMsdfAtlasConfig msdfAtlasConfig) {
        this.atlasSize = atlasSize;
        if (msdfAtlasConfig == null) {
            throw new IllegalArgumentException("msdfAtlasConfig must not be null");
        }
        this.msdfAtlasConfig = msdfAtlasConfig;
        this.wideAtlasConfig = msdfAtlasConfig.pxRange() >= CgMsdfAtlasConfig.WIDE_PX_RANGE
                ? msdfAtlasConfig
                : msdfAtlasConfig.withPxRange(CgMsdfAtlasConfig.WIDE_PX_RANGE);
        this.largeAtlasConfig = msdfAtlasConfig.withAtlasScalePx(CgMsdfAtlasConfig.LARGE_ATLAS_SCALE_PX)
                .withPxRange(CgMsdfAtlasConfig.LARGE_PX_RANGE);
    }

    // ────────────────────────────────────────────────────────────────────
    //  § 2. Frame tick & async drain
    //
    //  Called once per render frame.  Resets the MSDF per-frame generation
    //  budget, drains completed async glyph results from the executor, and
    //  ticks every atlas's LRU / eviction clock.
    // ────────────────────────────────────────────────────────────────────

    /**
     * Advances all atlas clocks, resets the per-frame MSDF budget, and
     * uploads up to {@value #MAX_COMMIT_BYTES_PER_FRAME} bytes (capped at
     * {@value #MAX_COMMIT_COUNT_PER_FRAME} individual uploads) of completed
     * async glyph results into their target atlases.
     *
     * <p>Must be called exactly once per render frame, before any
     * {@code ensureGlyph*} or {@code queueGlyph*} calls for that frame.</p>
     */
    public synchronized void tickFrame(long frame) {
        // NOTE (profiling): this runs from CgGraphicsLifecycle.onFrameRendered(). Scenes that close
        // their profiler frame from InteractiveSceneLifecycle#onFrameEnd (as TextScene3D does) get
        // these scopes attributed to the correct frame. A scene that instead ends its frame inside
        // render() will see them one frame late, since render() runs earlier in the loop.
        glyphGenerationExecutor.noteFrame(frame);
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "registry.tickFrame")) {
            // 1. Drain completed async results first so they are available
            //    to ensureGlyph* calls later in the same frame.
            try (CgTrace.Zone drain = CgTrace.zone(CgChannels.TEXT, "registry.drainCompletedGlyphs")) {
                    drainCompletedGlyphs(frame, MAX_COMMIT_BYTES_PER_FRAME, MAX_COMMIT_COUNT_PER_FRAME,
                            commitNanosForBacklog(glyphGenerationExecutor.completedBacklog()));
                    // The bitmap atlas is made at the first picture, not at the first tick
                    if (emojiGlyphs.hasFinished()) emojiGlyphs.commit(frame, getBitmapAtlas());
            }

            // 2. Tick every  atlas family.
            try (CgTrace.Zone atlasTick = CgTrace.zone(CgChannels.TEXT, "atlas.tick")) {
                for (CgGlyphAtlas atlas : liveAtlases())
                    atlas.tickFrame(frame);
            }

            // 3. Reset the per-frame budgets: the MSDF generator's and the inline glyphs'.
            msdfGenerator.tickFrame();
            CgTrace.counter(CgChannels.TEXT, "glyph.inline-us", inlineNanos / 1000L);
            inlineNanos = 0L;

            // 4. Only now, with demand already drained above, top the pool up with speculation.
            int msdfQueueDepth = glyphGenerationExecutor.msdfQueueDepth();
            CgTrace.counter(CgChannels.TEXT, "glyph.msdfQueueDepth", msdfQueueDepth);
            CgTrace.counter(CgChannels.TEXT, "glyph.warmPending", warmer.pendingCount());
            warmer.feed(frame, msdfQueueDepth, this::warmGlyph);
        }
    }

    /**
     * Blocks until all pending async glyph jobs have completed, or until
     * {@code timeoutMs} elapses.
     *
     * @return {@code true} if the executor reached idle before the timeout
     */
    public boolean awaitAsyncGlyphs(long timeoutMs) {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (emojiGlyphs.working() > 0) {
            if (System.nanoTime() > deadline) return false;
            Thread.yield();
        }
        return glyphGenerationExecutor.awaitIdle(Math.max(0L, (deadline - System.nanoTime()) / 1_000_000L));
    }

    /** Returns the number of glyph generation jobs currently in-flight. */
    public int getPendingAsyncGlyphCount() {
        return glyphGenerationExecutor.getPendingJobCount() + emojiGlyphs.working();
    }


    /**
     * Sum of every live atlas's {@link CgGlyphAtlas#getContentGeneration()} — bumped
     * whenever <em>any</em> atlas gains a glyph (or records one as empty).
     *
     * <p>This is the invalidation signal for {@code CgGlyphPlacementCache}: a cached resolve
     * that had to fall back to bitmap for some glyphs is potentially stale exactly when new
     * content lands (its MSDF upgrade may have just become available), and is <em>not</em>
     * stale at any other time. It replaces that cache's former {@code REFRESH_FRAMES} timer,
     * which polled on a fixed 300-frame cadence — simultaneously too slow to pick an upgrade
     * up promptly (up to ~5s of stale bitmap-tier text) and expensive enough to cost a full
     * re-resolve of the entire layout every 2.5s forever, even once fully converged.</p>
     *
     * <p>Summing is deliberate and safe: the counters are monotonic, so the sum is monotonic,
     * and any individual bump changes it. It is coarse — a change to an unrelated font's atlas
     * also invalidates — but only ever causes a redundant re-resolve, never a missed one, and
     * it stays completely still once every atlas in play has converged, which is the case that
     * actually matters for steady-state cost.</p>
     *
     * @see #getAtlasEvictionGeneration()
     */
    public synchronized long getAtlasContentGeneration() {
        // Once a draw: no list of the atlases
        CgGlyphAtlas emoji = emojiGlyphs.atlas();
        return (BITMAP_ATLAS == null ? 0 : BITMAP_ATLAS.getContentGeneration())
                + (MSDF_ATLAS == null ? 0 : MSDF_ATLAS.getContentGeneration())
                + (emoji == null ? 0 : emoji.getContentGeneration());
    }

    /**
     * Sum of every live atlas's {@link CgGlyphAtlas#getEvictionGeneration()} — bumped
     * only when a page is actually evicted, which invalidates <em>every</em> placement that
     * referenced it (the freed layer index is immediately reused by a different page).
     *
     * <p>Separate from {@link #getAtlasContentGeneration()} because the two invalidate
     * different populations: new content only concerns a consumer still holding bitmap
     * placements it would like upgraded, whereas an eviction concerns everyone, including a
     * consumer whose placements are already uniformly distance-field. On the default unbounded
     * atlases nothing is ever evicted, so this stays {@code 0} for the process lifetime and
     * fully-converged cache entries need no revalidation at all.</p>
     */
    public synchronized long getAtlasEvictionGeneration() {
        CgGlyphAtlas emoji = emojiGlyphs.atlas();
        return (BITMAP_ATLAS == null ? 0 : BITMAP_ATLAS.getEvictionGeneration())
                + (MSDF_ATLAS == null ? 0 : MSDF_ATLAS.getEvictionGeneration())
                + (emoji == null ? 0 : emoji.getEvictionGeneration());
    }

    // ────────────────────────────────────────────────────────────────────
    //  § 3. Authoritative  glyph path
    //
    //  The renderer calls resolveGlyph() for each visible glyph: a hit returns its placement, a
    //  miss asks a worker and returns null until the result is committed (§ 8). ensureGlyph()
    //  generates on the calling thread, for tooling that must have the glyph now.
    // ────────────────────────────────────────────────────────────────────

    /**
     * Ensures a glyph is available in the  atlas and returns its
     * {@link CgGlyphPlacement}.
     *
     * <p>This is the authoritative path for the multi-page atlas system.
     * MSDF glyphs are generated via {@link CgMsdfGenerator} with upstream-parity
     * layout; bitmap glyphs are rasterized via FreeType.  Falls back from MSDF
     * to bitmap when MSDF generation is skipped or unavailable.</p>
     *
     * <h4>Key transformation</h4>
     * <p>The caller-visible {@link CgGlyphKey} is transformed into an internal
     * atlas key before lookup.  For MSDF, the font key is rewritten to the
     * atlas-scale size ({@code CgMsdfAtlasConfig.atlasScalePx}) because all MSDF
     * glyphs for a font share one atlas regardless of requested render size.
     * For bitmap, the key is rewritten to embed the effective raster size and
     * sub-pixel bucket.  See § 4 (key transformations) for details.</p>
     *
     * <h4>Synchronous — unlike {@link #resolveGlyph}</h4>
     * <p>This is the "make the glyph exist now" entry point: it generates an MSDF inline
     * (within {@code CgMsdfGenerator.MAX_PER_FRAME}) rather than settling for the bitmap
     * fallback and waiting on the async executor. That inline generation costs ~30 ms per
     * glyph, which is exactly why the per-frame render path deliberately does <em>not</em> come
     * through here — see {@link #resolveGlyph}. Use this for deterministic, non-realtime
     * convergence (atlas dumps, prewarm/parity tooling, tests), where a stall does not matter
     * and "the glyph is definitely present when this returns" is the property that does.</p>
     */
    public synchronized CgGlyphPlacement ensureGlyph(CgFont font,
                                      CgGlyphKey key,
                                      int effectiveTargetPx,
                                      int subPixelBucket,
                                      long currentFrame) {
        if (font.isDisposed()) {
            throw new IllegalStateException("Cannot ensureGlyph on disposed font: " + font.getKey());
        }

        registerFont(font);
        CgRasterFontKey rasterFontKey = new CgRasterFontKey(key.getFontKey(), effectiveTargetPx);

        if (key.isMsdf()) {
            CgMsdfAtlasConfig config = resolveMsdfAtlasConfig(key.getFontKey());
            CgMsdfAtlasKey msdfAtlasKey = toMsdfAtlasKey(key.getFontKey(), config);
            CgGlyphKey atlasKey = toMsdfAtlasGlyphKey(key, config);
            return ensureMsdfGlyph(font, atlasKey, msdfAtlasKey, effectiveTargetPx, subPixelBucket, key.getSyntheticSkew(),
                    currentFrame, true);
        } else {
            CgGlyphKey atlasKey = toBitmapAtlasGlyphKey(
                    new CgRasterGlyphKey(rasterFontKey, key.getGlyphId(), false, subPixelBucket,
                            key.isSyntheticBold(), key.getSyntheticSkew()));
            return ensureBitmapGlyph(font, atlasKey, rasterFontKey, effectiveTargetPx, subPixelBucket, currentFrame);
        }
    }

    /**
     * Combined replacement for calling {@link #queueGlyph} and {@link #ensureGlyph}
     * separately for the same glyph in the same frame — which is exactly what
     * {@code CgResolvedGlyphs} used to do, and which meant every visible glyph paid for the
     * atlas-key transformation (font-key rewrite, MSDF config resolution, a fresh
     * {@link CgGlyphKey}/{@link CgMsdfAtlasKey} allocation) <strong>twice</strong> per frame —
     * once in each call — even though both calls need the exact same transformed key. That
     * duplication kept per-frame cost high even after {@code CgGlyphAtlas.get()} became
     * {@code O(1)}: the win from a cheap lookup was being paid right back by doing the (much
     * more expensive) key transformation and allocation twice instead of once.
     *
     * <p>Transforms the key exactly once, checks the atlas exactly once. On a cache hit (the
     * common, steady-state case) returns immediately — no job submission, no generation
     * attempt, just the one transform and the one {@code O(1)} lookup. On a miss a bitmap glyph
     * is rasterised here while the frame's inline budget lasts, else asked of a worker and null
     * until it lands; an MSDF miss asks a worker for the field and draws its bitmap stand-in,
     * under the same budget ({@link #bitmapWithinBudget}).</p>
     *
     * <h4>Never generates MSDF synchronously — that is {@link #ensureGlyph}'s job</h4>
     * <p>On an MSDF miss this submits the async job and then takes the bitmap fallback for
     * <em>this</em> frame, rather than blocking to generate the distance field inline. The
     * inline path costs ~30 ms per glyph and is capped at
     * {@code CgMsdfGenerator.MAX_PER_FRAME} (4), so a frame that has to touch it spends ~120 ms
     * regardless of how few glyphs actually needed it — measured as the entire remaining cost
     * of a warmup refresh once redundant lookups were eliminated. The background executor
     * produces exactly the same glyphs off the render thread and is what converges the atlas in
     * practice anyway; paying for four of them inline only buys those four glyphs a slightly
     * earlier upgrade, at the price of a visible hitch.
     *
     * <p>The bitmap fallback makes this safe: a glyph awaiting its distance field still renders
     * this frame, just on the bitmap tier, and upgrades on a later frame once the async result
     * lands (mixed tiers within one draw are fine — see
     * {@code CgResolvedGlyphs#resolvePlacements}).</p>
     *
     * @return the placement if cached, or a bitmap fallback placement; {@code null} only if the
     *         glyph could not be resolved on either tier
     */
    public synchronized CgGlyphPlacement resolveGlyph(CgFont font,
                                      CgGlyphKey key,
                                      int effectiveTargetPx,
                                      int subPixelBucket,
                                      long currentFrame) {
        if (font.isDisposed()) {
            throw new IllegalStateException("Cannot resolve glyph on disposed font: " + font.getKey());
        }

        registerFont(font);
        CgRasterFontKey rasterFontKey = new CgRasterFontKey(key.getFontKey(), effectiveTargetPx);

        if (key.isMsdf()) {
            CgMsdfAtlasConfig config = resolveMsdfAtlasConfig(key.getFontKey());
            CgMsdfAtlasKey msdfAtlasKey = toMsdfAtlasKey(key.getFontKey(), config);
            CgGlyphKey atlasKey = toMsdfAtlasGlyphKey(key, config);
            CgGlyphAtlas atlas = getMsdfAtlas(msdfAtlasKey.getConfig());

            CgGlyphPlacement cached = atlas.get(atlasKey, currentFrame);
            if (cached != null) {
                return cached;
            }
            submitMsdfGlyphJob(font, atlasKey, msdfAtlasKey, true);
            // A bitmap stand-in is sheared as its key says; the field it stands in for is not
            return ensureMsdfGlyph(font, atlasKey, msdfAtlasKey, effectiveTargetPx, subPixelBucket, key.getSyntheticSkew(),
                    currentFrame, false);
        }

        CgGlyphKey atlasKey = toBitmapAtlasGlyphKey(
                new CgRasterGlyphKey(rasterFontKey, key.getGlyphId(), false, subPixelBucket,
                        key.isSyntheticBold(), key.getSyntheticSkew()));
        return bitmapWithinBudget(font, atlasKey, rasterFontKey, effectiveTargetPx, subPixelBucket, currentFrame);
    }

    /**
     * {@link #resolveGlyph} for very large text that is only filled: the glyph from the finer field, or what
     * {@code resolveGlyph} answers while a worker makes that one.
     *
     * <pre>{@code
     * CgGlyphPlacement p = registry.resolveLargeGlyph(font, key, 256, 0, frame);
     * if (!registry.isLarge(p)) degraded++;     // draw again next frame
     * }</pre>
     *
     * @param key a distance-field key
     */
    public synchronized CgGlyphPlacement resolveLargeGlyph(CgFont font, CgGlyphKey key, int effectiveTargetPx,
                                                           int subPixelBucket, long currentFrame) {
        if (font.isDisposed()) {
            throw new IllegalStateException("Cannot resolve glyph on disposed font: " + font.getKey());
        }
        registerFont(font);
        CgGlyphKey atlasKey = toMsdfAtlasGlyphKey(key, largeAtlasConfig);
        CgGlyphPlacement cached = getMsdfAtlas(largeAtlasConfig).get(atlasKey, currentFrame);
        if (cached != null) return cached;
        submitMsdfGlyphJob(font, atlasKey, toMsdfAtlasKey(key.getFontKey(), largeAtlasConfig), true);
        return resolveGlyph(font, key, effectiveTargetPx, subPixelBucket, currentFrame);
    }

    /** Whether {@code placement} is from the finer field {@link #resolveLargeGlyph} asks for. */
    public boolean isLarge(CgGlyphPlacement placement) {
        return placement.isDistanceField()
                && placement.key().getFontKey().getTargetPx() == largeAtlasConfig.atlasScalePx();
    }

    /**
     * A text-shadow cell of a glyph: its coverage blurred, grown or clipped as {@code cell} says, from the
     * bitmap atlas, or null while a worker builds it.
     *
     * <pre>{@code
     * CgGlyphPlacement cell = registry.resolveShadowCell(font, fontKey, glyphId, bold, italic, effectivePx,
     *         shadowCell, frame);
     * if (cell == null) degraded++;             // asked for; draw again next frame
     * else if (cell.hasGeometry()) draw(cell);  // an empty glyph resolves to no geometry
     * }</pre>
     *
     * <p><b>Never generated on the render thread.</b> A cell costs a raster plus a blur, and for a grown or
     * inset shadow an msdfgen distance field on top. The bitmap tier's fallback moved to the workers for
     * the same reason: a shadow a frame late is invisible, a stalled frame is not. What is visible is a
     * shadow with a gap in it, so meanwhile draw the cell that glyph's shadow last had, from
     * {@link #peekShadowCell}, and keep asking: a cell nobody asks for for two frames is dropped unbuilt.</p>
     *
     * <p>A cell whose job has failed stays null forever and is not retried, like any failed glyph job.</p>
     *
     * @param fontKey           the glyph's own font key, at its base size
     * @param effectiveTargetPx the raster size the glyph is drawn at, which the cell's lengths are pixels of
     */
    public synchronized CgGlyphPlacement resolveShadowCell(CgFont font, CgFontKey fontKey, int glyphId,
                                              boolean syntheticBold,
                                              int effectiveTargetPx, CgShadowCell cell, long currentFrame) {
        if (font.isDisposed()) {
            throw new IllegalStateException("Cannot resolve a shadow cell on disposed font: " + font.getKey());
        }
        registerFont(font);
        CgRasterFontKey rasterFontKey = new CgRasterFontKey(fontKey, effectiveTargetPx);
        CgGlyphKey atlasKey = toBitmapAtlasGlyphKey(
                new CgRasterGlyphKey(rasterFontKey, glyphId, false, 0, syntheticBold, 0))
                .withShadowCell(cell);
        CgGlyphPlacement cached = getBitmapAtlas().get(atlasKey, currentFrame);
        if (cached != null) {
            CgTrace.add(CgChannels.TEXT, "glyph.shadowCell.atlasHit", 1);
            return cached;
        }
        CgGlyphGenerationJob job = CgGlyphGenerationJob.shadowCell(font.getKey(), font.getData(), atlasKey,
                rasterFontKey, effectiveTargetPx);
        if (!glyphGenerationExecutor.hasFailed(job) && glyphGenerationExecutor.submit(job, true)) {
            CgTrace.add(CgChannels.TEXT, "glyph.shadowCell.deferredToWorker", 1);
            if (CgTrace.isEnabled(CgChannels.TEXT)) {
                CgTrace.marker(CgChannels.TEXT, "shadowCell.miss", "px=" + effectiveTargetPx + " " + cell);
            }
        } else {
            CgTrace.add(CgChannels.TEXT, "glyph.shadowCell.refused", 1);
        }
        return null;
    }

    /**
     * A picture glyph at an em of {@code emPx} pixels. While a worker makes that size, the cell of the nearest size
     * made ({@link #isEmojiStandIn}), or null where none is. Its plane bounds are in the pixels of the size its key
     * holds, which is also smaller than {@code emPx} for a small or very large picture.
     *
     * <pre>{@code
     * CgGlyphPicture kek = CgEmojiPacks.find("pakacord", "kek");
     * CgGlyphPlacement p = registry.resolveEmoji(kek, 32, frame);
     * if (p == null || registry.isEmojiStandIn(kek, 32, p)) degraded++;    // draw again next frame
     * if (p != null && p.hasGeometry()) draw(p);  // no geometry: the picture would not decode
     * }</pre>
     */
    public synchronized CgGlyphPlacement resolveEmoji(CgGlyphPicture emoji, int emPx, long currentFrame) {
        return emojiGlyphs.resolve(emoji, emPx, currentFrame, atlasSize);
    }

    /** Whether {@code placement}, from {@link #resolveEmoji} at {@code emPx}, is another size's cell. */
    public boolean isEmojiStandIn(CgGlyphPicture emoji, int emPx, CgGlyphPlacement placement) {
        return CgEmojiGlyphs.isStandIn(emoji, emPx, placement);
    }

    /** {@link #resolveShadowCell} for an emoji's picture: from its alpha, in the bitmap atlas. */
    public synchronized CgGlyphPlacement resolveEmojiShadowCell(CgGlyphPicture emoji, int emPx, CgShadowCell cell,
                                                                long currentFrame) {
        return emojiGlyphs.resolveShadow(emoji, emPx, cell, currentFrame, getBitmapAtlas());
    }

    /**
     * Asks a worker for a glyph not yet in the atlas, as a draw does: ahead of any warm glyph.
     *
     * <pre>{@code
     * registry.queueGlyph(font, new CgGlyphKey(font.getKey(), glyphId, false, 0), 22, 0, frame);
     * }</pre>
     *
     * <p>A draw needs none of this: {@link #resolveGlyph} asks for every glyph it misses. For tooling that
     * fills an atlas without drawing.</p>
     */
    public synchronized void queueGlyph(CgFont font,
                        CgGlyphKey key,
                        int effectiveTargetPx,
                        int subPixelBucket,
                        long currentFrame) {
        queue(font, key, effectiveTargetPx, subPixelBucket, currentFrame, true);
    }

    /** The warmer's sink: as {@link #queueGlyph}, behind everything a draw asked for. */
    private void warmGlyph(CgFont font, CgGlyphKey key, int effectiveTargetPx, int subPixelBucket, long currentFrame) {
        queue(font, key, effectiveTargetPx, subPixelBucket, currentFrame, false);
    }

    private void queue(CgFont font, CgGlyphKey key, int effectiveTargetPx, int subPixelBucket, long currentFrame,
                       boolean drawn) {
        if (font.isDisposed()) {
            throw new IllegalStateException("Cannot queue glyph on disposed font: " + font.getKey());
        }

        registerFont(font);
        CgRasterFontKey rasterFontKey = new CgRasterFontKey(key.getFontKey(), effectiveTargetPx);
        if (key.isMsdf()) {
            CgMsdfAtlasConfig config = resolveMsdfAtlasConfig(key.getFontKey());
            CgMsdfAtlasKey msdfAtlasKey = toMsdfAtlasKey(key.getFontKey(), config);
            CgGlyphKey atlasKey = toMsdfAtlasGlyphKey(key, config);
            CgGlyphAtlas atlas = getMsdfAtlas(msdfAtlasKey.getConfig());
            if (atlas.get(atlasKey, currentFrame) == null) {
                submitMsdfGlyphJob(font, atlasKey, msdfAtlasKey, drawn);
            }
            return;
        }

        CgGlyphKey atlasKey = toBitmapAtlasGlyphKey(
                new CgRasterGlyphKey(rasterFontKey, key.getGlyphId(), false, subPixelBucket,
                        key.isSyntheticBold(), key.getSyntheticSkew()));
        CgGlyphAtlas atlas = getBitmapAtlas();
        if (atlas.get(atlasKey, currentFrame) == null) {
            submitBitmapGlyphJob(font, atlasKey, rasterFontKey, effectiveTargetPx, subPixelBucket, drawn);
        }
    }

    /**
     * Generates printable ASCII for one face ahead of the frame that first draws it.
     *
     * <pre>{@code
     * // when a font family is first resolved, at the sizes it will actually be DRAWN at
     * CgFontRegistry.get().warmAscii(family.getPrimaryFont(), Math.round(cssPx * uiScale));
     * }</pre>
     *
     * <p>Returns having scheduled nothing: the work is offered to the glyph workers a few jobs at a
     * time, and every glyph a draw asks for runs and commits ahead of it, so a warm never delays what
     * is on screen. Best-effort throughout; a glyph it never reaches is generated on demand.</p>
     *
     * <p><b>Distance field once per face, regardless of size.</b> Every size collapses to one atlas
     * entry, and it is warmed even when every size passed is a bitmap size, because the renderer
     * reaches for it anyway: the upgrade during convergence, any rotated or sheared draw, and any
     * zoom past {@code CgTextRaster.MSDF_ENTER}.</p>
     *
     * <p><b>Bitmap once per size below that threshold</b>, at sub-pixel bucket 0 only. A run's glyphs
     * land on all four buckets, so this covers about a quarter of a label; warming all four quadrupled
     * the atlas's packing cost (see {@code drainCompletedGlyphs}) and made every commit slower.</p>
     *
     * <p><b>Pass EFFECTIVE sizes, not the font's own.</b> The renderer rasterises at the CSS size
     * scaled by the pose, so warming {@code font.getTargetPx()} on a host with a UI scale of 2 fills
     * entries nothing ever looks up -- silently: the work happens, and the frame still stalls.</p>
     *
     * @param font              the face to warm; ignored if null or disposed
     * @param effectiveTargetPx the sizes glyphs will actually be rasterised at; may be empty, which
     *                          warms the distance-field tier alone
     */
    public synchronized void warmAscii(CgFont font, int... effectiveTargetPx) {
        warmer.enqueueAscii(font, effectiveTargetPx);
    }

    // ────────────────────────────────────────────────────────────────────
    //  § 4. Key transformation helpers
    //
    //  These methods convert a caller-visible CgGlyphKey (which carries the
    //  logical font key and glyph ID) into the internal atlas/cache key used
    //  for  atlas lookup.  This is one of the most non-obvious
    //  representation changes in the codebase — understanding WHY a single
    //  logical glyph becomes different atlas keys depending on the atlas
    //  family is essential to following the cache pipeline.
    //
    //  MSDF atlas keys:
    //    The font key is rewritten to use atlasScalePx (from CgMsdfAtlasConfig)
    //    instead of the requested targetPx, because all MSDF glyphs for a
    //    given font/config share a single atlas family at a fixed scale.
    //    The sub-pixel bucket is forced to 0 because MSDF rendering does not
    //    use sub-pixel offsets.
    //
    //  Bitmap atlas keys:
    //    The font key is rewritten to use effectiveTargetPx (from the
    //    CgRasterFontKey) because bitmap glyphs are rasterized at the
    //    actual draw-time pixel size.  The sub-pixel bucket is preserved.
    // ────────────────────────────────────────────────────────────────────

    /**
     * Builds the atlas-family key for a  MSDF atlas.
     *
     * <p>Groups all MSDF glyphs that share the same base font identity and
     * generation config into a single atlas family, regardless of requested
     * render size.</p>
     */
    CgMsdfAtlasKey toMsdfAtlasKey(CgFontKey baseFontKey, CgMsdfAtlasConfig config) {
        return new CgMsdfAtlasKey(baseFontKey, config);
    }

    /**
     * Rewrites a caller-visible {@link CgGlyphKey} into the MSDF atlas glyph key.
     *
     * <p>The font key's targetPx is replaced with {@code config.atlasScalePx},
     * and the sub-pixel bucket is zeroed, because MSDF glyphs are resolution-
     * independent and do not use sub-pixel positioning.</p>
     */
    CgGlyphKey toMsdfAtlasGlyphKey(CgGlyphKey requestedKey, CgMsdfAtlasConfig config) {
        CgFontKey atlasFontKey = requestedKey.getFontKey().withTargetPx(config.atlasScalePx());
        return new CgGlyphKey(atlasFontKey, requestedKey.getGlyphId(), true, 0,
                requestedKey.isSyntheticBold(), 0);
    }

    /**
     * Rewrites a {@link CgRasterGlyphKey} into a {@link CgGlyphKey} for
     * bitmap atlas lookup.
     *
     * <p>The font key's targetPx is replaced with the effective raster size
     * from the raster key, preserving the sub-pixel bucket.</p>
     */
    CgGlyphKey toBitmapAtlasGlyphKey(CgRasterGlyphKey rasterGlyphKey) {
        CgFontKey atlasFontKey = rasterGlyphKey.rasterFontKey()
                .getBaseFontKey()
                .withTargetPx(rasterGlyphKey.rasterFontKey().getEffectiveTargetPx());
        return new CgGlyphKey(
                atlasFontKey,
                rasterGlyphKey.glyphId(),
                rasterGlyphKey.msdf(),
                rasterGlyphKey.subPixelBucket(),
                rasterGlyphKey.syntheticBold(),
                rasterGlyphKey.syntheticSkew());
    }

    /**
     * Resolves the MSDF atlas configuration for a given base font key.
     *
     * <p>One of two bands. A face carrying a dense script gets the narrow range this registry was
     * built with; everything else gets {@link CgMsdfAtlasConfig#WIDE_PX_RANGE}, which is worth
     * <b>2.3x the stroke ceiling</b> and costs 1.68x the cell area -- spent on the faces with a few
     * hundred glyphs and withheld from the ones with thousands.</p>
     *
     * <p>An unregistered face answers the narrow band: never wrong, only narrower than it could be,
     * and every real path calls {@link #registerFont} first.</p>
     */
    public synchronized CgMsdfAtlasConfig resolveMsdfAtlasConfig(CgFontKey baseFontKey) {
        return denseFonts.contains(baseFontKey) || !registeredFonts.contains(baseFontKey)
                ? msdfAtlasConfig
                : wideAtlasConfig;
    }

    /**
     * The widest stroke a paragraph in this family can carry, in em.
     *
     * <pre>{@code
     * float ceilingEm = CgFontRegistry.get().maxStrokeWidthEm(family);
     * if (widthEm > ceilingEm) widthEm = ceilingEm;   // clamp and tell the author
     * }</pre>
     *
     * <p>Answered for the PRIMARY font, which is the same rule Blink applies to the ellipsis
     * character: a paragraph that falls back mid-run does not get a second ceiling, and a face
     * narrower than the primary clamps again in the shader rather than drawing wrong.</p>
     */
    public synchronized float maxStrokeWidthEm(CgFontFamily family) {
        return maxStrokeWidthEm(family == null ? null : family.getPrimaryFont());
    }

    /**
     * The widest stroke this face can carry, in em. @see #maxStrokeWidthEm(CgFontFamily)
     *
     * <p>Registers the face if it is new, so the answer does not depend on whether a glyph of it has
     * been drawn yet -- asking before the first paint and after it must not give two numbers.</p>
     */
    public synchronized float maxStrokeWidthEm(CgFont font) {
        if (font == null) {
            return msdfAtlasConfig.maxStrokeWidthEm();
        }
        registerFont(font);
        return resolveMsdfAtlasConfig(font.getKey()).maxStrokeWidthEm();
    }

    /**
     * Public convenience alias for {@link #resolveMsdfAtlasConfig}.
     *
     * <p>Used by the debug harness to inspect the effective MSDF config for
     * a given font key.</p>
     */
    public synchronized CgMsdfAtlasConfig getResolvedMsdfConfig(CgFontKey baseFontKey) {
        return resolveMsdfAtlasConfig(baseFontKey);
    }

    // ────────────────────────────────────────────────────────────────────
    //  § 5.  bitmap rasterization
    //
    //  Rasterizes a glyph via FreeType at the effective target pixel size
    //  and allocates it into the  bitmap atlas. Placement metrics
    //  (bearing, width, height) MUST come from this same effectiveTargetPx
    //  render, matching the bitmap pixels just captured -- CgResolvedGlyphs
    //  #logicalMetricScale expects raw plane bounds in raster-time
    //  (effective-px) units and itself normalizes them back to logical/
    //  base-px space by multiplying by (baseTargetPx / effectiveTargetPx).
    //  This used to re-measure metrics at basePx instead (intended to avoid
    //  hinting-rounding drift), but hinting is a non-linear, per-glyph,
    //  per-size grid-fit -- a glyph hinted at 18px and one hinted at 22px
    //  are not simply scaled versions of each other, so sizing/positioning
    //  the 18px-rendered bitmap's quad using 22px-hinted metrics stretched
    //  or cropped its content inconsistently per glyph (worse for synthetic
    //  bold/italic, whose embolden/shear amplifies the mismatch further) --
    //  visible only when effectiveTargetPx != basePx, i.e. any non-1.0 UI
    //  scale still in the bitmap raster tier.
    // ────────────────────────────────────────────────────────────────────

    private CgGlyphPlacement ensureBitmapGlyph(CgFont font, CgGlyphKey atlasKey,
                                                      CgRasterFontKey rasterFontKey,
                                                      int effectiveTargetPx,
                                                      int subPixelBucket,
                                                      long currentFrame) {
        CgGlyphAtlas atlas = getBitmapAtlas();
        CgGlyphPlacement cached = atlas.get(atlasKey, currentFrame);
        if (cached != null) {
            CgTrace.add(CgChannels.TEXT, "glyph.bitmap.atlasHit", 1);
            return cached;
        }
        // Deliberately uncapped, unlike the MSDF sync path's CgMsdfGenerator.MAX_PER_FRAME budget
        // -- see the glyph.bitmap counters added here specifically to quantify how much
        // render-thread time this uncapped fallback costs during MSDF atlas warmup, when most
        // glyphs land here every frame until their real MSDF result completes asynchronously.
        CgTrace.add(CgChannels.TEXT, "glyph.bitmap.syncRasterized", 1);

        // The face is moved to the raster size and back; shaping on another thread must not see it in between.
        synchronized (font.faceLock()) {
            FTFace face = font.getFtFace();
            boolean synthesize = atlasKey.isSyntheticBold() || atlasKey.getSyntheticSkew() != 0;
            try {
                try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "freetype.rasterize")) {
                    try (CgTrace.Zone ignoredSize = CgTrace.zone(CgChannels.TEXT, "ftRaster.setPixelSizes")) {
                        face.setPixelSizes(0, effectiveTargetPx);
                    }

                    int loadFlags = FTLoadFlags.FT_LOAD_DEFAULT;
                    boolean subBucket = subPixelBucket > 0 && effectiveTargetPx < CgGlyphKey.SUB_PIXEL_BUCKET_MAX_PX;
                    // Embolden/shear operate on FT_Outline — a bitmap-only glyph (e.g. an emoji/color
                    // strike) has no outline to transform, so this is best-effort like real browsers'
                    // synthesis: no outline means no visible faux-style, not a hard failure.
                    if (subBucket || synthesize) loadFlags = FTLoadFlags.FT_LOAD_NO_BITMAP;
                
                    // Bytecode/autohinting grid-fits stems assuming an UPRIGHT glyph; shearing (or even
                    // embolden's point-shift) after that hinting has already snapped stems to whole
                    // pixels breaks the per-height grid-fit consistency, producing broken/jagged stems
                    // at small sizes. Disabling hinting for synthesized glyphs avoids this — the same
                    // reason production font engines skip/reduce hinting for synthetic oblique.
                    if (synthesize) loadFlags |= FTLoadFlags.FT_LOAD_NO_HINTING;
                

                    try (CgTrace.Zone ignoredLoad = CgTrace.zone(CgChannels.TEXT, "ftRaster.loadGlyph")) {
                        loadGlyphOrFallback(face, atlasKey.getGlyphId(), loadFlags);
                    }
                    try (CgTrace.Zone ignoredSynth = CgTrace.zone(CgChannels.TEXT, "ftRaster.synthetic")) {
                        applySyntheticStyle(face, atlasKey.isSyntheticBold(), atlasKey.getSyntheticSkew(), effectiveTargetPx);
                    }

                    if (subBucket) face.outlineTranslate(subPixelBucket * 16L, 0L);
                

                    try (CgTrace.Zone ignoredRender = CgTrace.zone(CgChannels.TEXT, "ftRaster.renderGlyph")) {
                        face.renderGlyph(FTRenderMode.FT_RENDER_MODE_NORMAL);
                    }

                    FTBitmap bitmap;
                    try (CgTrace.Zone ignoredGet = CgTrace.zone(CgChannels.TEXT, "ftRaster.getBitmap")) {
                        bitmap = face.getGlyphBitmap();
                    }
                    int width = bitmap.getWidth();
                    int height = bitmap.getHeight();
                    if (width == 0 || height == 0) {
                        // A space/control/blank glyph. Record the verdict instead of returning a
                        // bare null: null is indistinguishable from "not generated yet", so every
                        // later resolve would re-run this whole MSDF-attempt + FreeType path to
                        // rediscover the same nothing. See CgGlyphAtlas#emptyGlyphs.
                        CgTrace.add(CgChannels.TEXT, "glyph.bitmap.markedEmpty", 1);
                        return atlas.markEmpty(atlasKey);
                    }

                    byte[] pixels;
                    try (CgTrace.Zone ignoredNorm = CgTrace.zone(CgChannels.TEXT, "ftRaster.normalizeBuffer")) {
                        pixels = normalizeBitmapBuffer(bitmap);
                    }
                    // Bearing/size MUST come from this bitmap's own left/top/width/height, NOT from
                    // FTGlyphMetrics (the outline's sub-pixel-precise bounding box) -- see
                    // CgWorkerFontContext#generateBitmap's javadoc-comment for the full explanation.
                    // FreeType hints/grid-fits the outline during rendering (a per-glyph, per-size,
                    // non-linear adjustment) and bakes the result into bitmap.left/top/width/height,
                    // but does not update FT_Glyph_Metrics to match. This used to also re-measure at
                    // basePx when effectiveTargetPx != basePx (matching CgWorkerFontContext's old,
                    // now-fixed bug) -- dead code here specifically, since toBitmapAtlasGlyphKey
                    // already rewrites atlasKey's font key to effectiveTargetPx, so that condition
                    // was always false -- but the FTGlyphMetrics-vs-bitmap mismatch itself was real
                    // and is what this fixes.
                    float bearingX = bitmap.getLeft();
                    float bearingY = bitmap.getTop();
                    float metricsWidth = width;
                    float metricsHeight = height;
                    try (CgTrace.Zone ignoredAlloc = CgTrace.zone(CgChannels.TEXT, "ftRaster.atlasAllocate")) {
                        return atlas.allocateBitmap(atlasKey, pixels, width, height,
                                bearingX, bearingY, metricsWidth, metricsHeight, currentFrame);
                    }
                }
            } catch (FreeTypeException e) {
                LOGGER.log(Level.WARNING, "Failed to rasterize glyph at effective size " + effectiveTargetPx + ": " + atlasKey, e);
                return null;
            } finally {
                restoreFontShapingState(font);
            }
        }
    }

    /**
     * Applies synthetic bold and slant (see {@link CgGlyphKey#isSyntheticBold()}/
     * {@link CgGlyphKey#getSyntheticSkew()}) to the glyph currently loaded on {@code face}, at
     * {@code pixelSizePx}. Must be called after {@code loadGlyphOrFallback} (with
     * {@code FT_LOAD_NO_BITMAP}) and before {@code renderGlyph}/reading metrics. A no-op for a
     * bitmap-only glyph (no outline to transform) — matches how real browsers silently skip
     * synthesis for color/bitmap-strike glyphs rather than failing the whole draw.
     *
     * <p>Shared with the workers' text-shadow cells, so a shadow is cast by the glyph this tier draws.</p>
     *
     * @param skew64      the slant in 64ths of skew. Positive leans right; FreeType's outline is Y-up, so the
     *                    shear's sign is Skia's (Y-down) negated
     * @param pixelSizePx the pixel size {@code face} was just set to — embolden strength is
     *                    derived from this, per Skia's {@code strength = pixelSize26_6 / 24}
     */
    static void applySyntheticStyle(FTFace face, boolean bold, int skew64, int pixelSizePx) {
        if (!bold && skew64 == 0) {
            return;
        }
        try {
            if (bold) {
                long strength = Math.round(pixelSizePx * 64.0 / 24.0);
                face.outlineEmbolden(strength);
            }
            if (skew64 != 0) {
                face.outlineShear(skew64 / 64.0);
            }
        } catch (IllegalStateException e) {
            LOGGER.log(Level.FINE, "Skipping synthetic bold/italic for a glyph with no outline", e);
        }
    }

    // ────────────────────────────────────────────────────────────────────
    //  § 6.  MSDF generation
    //
    //  Generates an MSDF glyph via CgMsdfGenerator and allocates it into
    //  the  MSDF atlas.  Falls back to the bitmap  path when
    //  MSDF generation is unavailable (no msdfFont handle) or skipped
    //  (prepareGlyphWithinBudget returns null).
    // ────────────────────────────────────────────────────────────────────

    private CgGlyphPlacement ensureMsdfGlyph(CgFont font, CgGlyphKey atlasKey,
                                                   CgMsdfAtlasKey msdfAtlasKey,
                                                   int effectiveTargetPx,
                                                   int subPixelBucket,
                                                   int standInSkew,
                                                   long currentFrame,
                                                   boolean allowSyncGeneration) {
        CgGlyphAtlas atlas = getMsdfAtlas(msdfAtlasKey.getConfig());
        CgGlyphPlacement cached = atlas.get(atlasKey, currentFrame);
        if (cached != null) {
            CgTrace.add(CgChannels.TEXT, "glyph.msdf.atlasHit", 1);
            return cached;
        }

        FreeTypeMSDFIntegration.Font msdfFont = font.getMsdfFont();
        // Never duplicate work a background worker already has in flight. Generating a glyph costs
        // 13 ms on average and 32 ms for dense CJK, all of it on the render thread, and
        // commitGeneratedGlyph discards whichever copy arrives second — so the duplicate buys
        // nothing but a dropped frame. Falling through to the bitmap path shows the glyph
        // immediately and lets the worker's result replace it a few frames later.
        if (msdfFont != null && allowSyncGeneration
                && glyphGenerationExecutor.isPending(
                        CgGlyphGenerationJob.msdf(font.getKey(), font.getData(),
                                atlasKey, msdfAtlasKey, msdfAtlasKey.getConfig()))) {
            CgTrace.add(CgChannels.TEXT, "glyph.msdf.syncSkippedAlreadyPending", 1);
            allowSyncGeneration = false;
        }
        if (msdfFont != null && allowSyncGeneration) {
            try {
                CgGlyphGenerationResult generated;
                try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "msdfgen.generate")) {
                    generated = msdfGenerator.prepareGlyphWithinBudget(
                            atlasKey,
                            font.getKey(),
                            msdfFont,
                            msdfAtlasKey);
                }
                if (generated != null) {
                    commitGeneratedGlyph(generated, currentFrame);
                    CgGlyphPlacement placement = atlas.get(atlasKey, currentFrame);
                    if (placement != null) {
                        CgTrace.add(CgChannels.TEXT, "glyph.msdf.syncGenerated", 1);
                        return placement;
                    }
                } else {
                    // CgMsdfGenerator.MAX_PER_FRAME already reached this frame, or a real
                    // generation failure -- either way this glyph falls through to the
                    // uncapped bitmap path below, every frame, until its atlas-committed
                    // MSDF result (async or a future sync attempt) actually lands.
                    CgTrace.add(CgChannels.TEXT, "glyph.msdf.syncBudgetExhaustedOrFailed", 1);
                }
            } finally {
                restoreFontShapingState(font);
            }
        }

        CgTrace.add(CgChannels.TEXT, "glyph.msdf.fellBackToBitmap", 1);
        // Fall back to bitmap via  atlas
        CgRasterFontKey bitmapRasterKey = new CgRasterFontKey(font.getKey(), effectiveTargetPx);
        CgGlyphKey bitmapAtlasKey = toBitmapAtlasGlyphKey(
                new CgRasterGlyphKey(bitmapRasterKey, atlasKey.getGlyphId(), false, subPixelBucket,
                        atlasKey.isSyntheticBold(), standInSkew));
        return bitmapWithinBudget(font, bitmapAtlasKey, bitmapRasterKey, effectiveTargetPx, subPixelBucket,
                currentFrame);
    }

    /**
     * A bitmap glyph from the atlas, else rasterised here, on whichever thread draws, while the frame's
     * {@link #INLINE_NANOS_PER_FRAME} lasts, else asked of a worker: null, and nothing drawn for it this frame. The budget is what keeps a cold first frame (4810
     * glyphs, 387 ms in text-3d's, when every miss was made here) to one long frame. Rasterised here past the budget
     * only when the worker route cannot deliver: a job that failed is refused for good, and a rejected submission means
     * nothing is coming.
     *
     * <p>Off the device's thread its upload queues on the atlas, which lands it before any frame reads the atlas
     * ({@code CgTextureAbstract#rhiTexture}): a recording draws the glyph in the frame it was made for.</p>
     *
     * <p>Null is safe to return: {@code submitBatchedQuads} skips it, and {@code CgResolvedGlyphs} refuses to cache a
     * placement array holding one, so the glyph is asked for again next frame.</p>
     */
    private CgGlyphPlacement bitmapWithinBudget(CgFont font, CgGlyphKey atlasKey, CgRasterFontKey rasterFontKey,
                                                int effectiveTargetPx, int subPixelBucket, long currentFrame) {
        CgGlyphPlacement cached = getBitmapAtlas().get(atlasKey, currentFrame);
        if (cached != null) {
            CgTrace.add(CgChannels.TEXT, "glyph.bitmap.atlasHit", 1);
            return cached;
        }
        if (inlineNanos < INLINE_NANOS_PER_FRAME) {
            long start = System.nanoTime();
            CgGlyphPlacement made = ensureBitmapGlyph(font, atlasKey, rasterFontKey, effectiveTargetPx, subPixelBucket,
                    currentFrame);
            inlineNanos += System.nanoTime() - start;
            CgTrace.add(CgChannels.TEXT, "glyph.bitmap.inline", 1);
            return made;
        }
        CgGlyphGenerationJob job = CgGlyphGenerationJob.bitmap(
                font.getKey(), font.getData(), atlasKey, rasterFontKey, effectiveTargetPx, subPixelBucket);
        if (!glyphGenerationExecutor.hasFailed(job) && glyphGenerationExecutor.submit(job, true)) {
            CgTrace.add(CgChannels.TEXT, "glyph.bitmap.deferredToWorker", 1);
            return null;
        }
        CgTrace.add(CgChannels.TEXT, "glyph.bitmap.syncFallbackAfterAsyncRefused", 1);
        return ensureBitmapGlyph(font, atlasKey, rasterFontKey, effectiveTargetPx, subPixelBucket, currentFrame);
    }

    // ────────────────────────────────────────────────────────────────────
    //  § 7. Async job submission
    //
    //  Submits glyph generation work to the background executor.  These
    //  methods are called by queue() when a glyph is not yet
    //  in the atlas.  Results are collected by drainCompletedGlyphs()
    //  during the next frame tick.
    // ────────────────────────────────────────────────────────────────────

    private void submitBitmapGlyphJob(CgFont font,
                                      CgGlyphKey atlasKey,
                                      CgRasterFontKey rasterFontKey,
                                      int effectiveTargetPx,
                                      int subPixelBucket,
                                      boolean drawn) {
        CgGlyphGenerationJob job = CgGlyphGenerationJob.bitmap(
                font.getKey(),
                font.getData(),
                atlasKey,
                rasterFontKey,
                effectiveTargetPx,
                subPixelBucket);
        glyphGenerationExecutor.submit(job, drawn);
    }

    private void submitMsdfGlyphJob(CgFont font,
                                    CgGlyphKey atlasKey,
                                    CgMsdfAtlasKey msdfAtlasKey,
                                    boolean drawn) {
        CgGlyphGenerationJob job = CgGlyphGenerationJob.msdf(
                font.getKey(),
                font.getData(),
                atlasKey,
                msdfAtlasKey,
                msdfAtlasKey.getConfig());
        glyphGenerationExecutor.submit(job, drawn);
    }

    // ────────────────────────────────────────────────────────────────────
    //  § 8. Async commit — draining completed results
    //
    //  Polls the executor's completed-results queue and uploads each
    //  result's pixel data into the appropriate  atlas.  Called by
    //  tickFrame() at the start of each render frame.
    // ────────────────────────────────────────────────────────────────────

    /**
     * Per-frame commit budget, scaled to the size of the backlog.
     *
     * <p>A flat 2 ms is right in steady state — the queue is empty or nearly so, and the budget is
     * never reached. It is wrong immediately after a cold screen, where thousands of glyphs finish
     * at once: at ~15 us per upload, 2 ms buys ~130 glyphs, so ~8700 of them take ~65 frames and the
     * text visibly fills in over more than a second. Measured directly — {@code timeBudgetHit} fired
     * on every early frame while the count and byte budgets sat at a fraction of their caps.
     *
     * <p>Scaling with the backlog spends more only when there is a visible backlog to clear, and
     * changes nothing once there is not. The ceiling stays well inside a frame so that clearing a
     * backlog never becomes its own stall — the whole point of moving this work off the render
     * thread was to stop trading a smooth frame for a fast one.
     */
    private static long commitNanosForBacklog(int backlog) {
        if (backlog <= COMMIT_BACKLOG_SMALL) return MAX_COMMIT_NANOS_PER_FRAME;
        if (backlog <= COMMIT_BACKLOG_LARGE) return MAX_COMMIT_NANOS_PER_FRAME * 2L;
        return MAX_COMMIT_NANOS_PER_FRAME * 3L;
    }

    /** Backlog below which the steady-state budget applies unchanged. */
    private static final int COMMIT_BACKLOG_SMALL = 256;
    /** Backlog above which the largest budget applies — a cold screen, not a trickle. */
    private static final int COMMIT_BACKLOG_LARGE = 2048;

    /**
     * Commits finished glyph results into their atlases, within the given budgets. Touches no GL: the uploads are
     * queued on the atlas's {@code CgDeferral}, so the bind-sharing below is moot today and the record is kept for its numbers.
     *
     * <h4>Uploads are deliberately NOT batched — built twice, measured, deleted twice</h4>
     * <p>The idea: bind the atlas texture and set {@code GL_UNPACK_ALIGNMENT} once for the whole
     * drain instead of per glyph, since every {@code glTexSubImage3D} then carried a bind, a
     * {@code glGetInteger(GL_UNPACK_ALIGNMENT)}, a {@code glPixelStorei}, a restore and an unbind,
     * none of which change between glyphs going into the same texture. Both attempts are gone:</p>
     * <ol>
     *   <li><b>First — incorrect.</b> Committing a glyph can grow the atlas, and
     *       {@link CgTexture2DArray#growLayers} rebinds and then <em>unbinds</em> the 2D-array
     *       target. Uploads after that skip their own bind, land on texture 0 and vanish; the
     *       glyphs regenerate and convergence went ~1.0s -> ~5s. Silent — nothing throws, the only
     *       symptom is that it gets slower.</li>
     *   <li><b>Second — correct, but not worth having.</b> With growth suspending the batch and
     *       the batch scoped per atlas, an A/B in {@code text-3d} measured {@code texSubImage}
     *       8.08 us -> 6.73 us (1.20x; 1.22x after also grouping commits by tier, since MSDF and
     *       bitmap results interleave and were flipping the batch on nearly every glyph — 3550
     *       switches across 3627 uploads).</li>
     * </ol>
     *
     * <h4>Why it does not pay, and the counter that hid it</h4>
     * <p>The premise was simply false. This drain performs <strong>4.6 texture uploads per frame
     * — median 4, max 37 across an 857-frame run</strong>, not the thousands the optimisation was
     * designed around. The entire {@code texArray.upload.texSubImage} scope totals 24.9 ms across
     * that run, i.e. 0.029 ms/frame, so a 1.22x cut saves roughly <strong>5 microseconds per
     * frame</strong> — in exchange for a bind-lifetime invariant spanning three classes that had
     * already broken once.</p>
     *
     * <p>What made a trickle look like a flood: {@code asyncCommit.glyphsUploaded} counts commits
     * <em>attempted</em>, not uploads <em>performed</em> — {@link #commitGeneratedGlyph}
     * early-returns for a glyph already in the atlas or with empty geometry. In the same run the
     * two differ by ~16x (61787 counted vs 3752 actual {@code glTexSubImage3D} calls). Measure
     * with the {@code texSubImageCalls} column in {@code TextScene3D}'s CSV, never with
     * {@code glyphsUploaded}.</p>
     *
     * <p><b>Before rebuilding it</b>, check that column and confirm the workload actually issues
     * uploads in bulk within a single frame — a cold multi-thousand-glyph screen that is not
     * already spread across frames by the commit budget above. If it does, the shape that works is:
     * partition the polled results by tier, bind once per tier, and suspend the batch around
     * {@code growLayers}.</p>
     */
    private void drainCompletedGlyphs(long frame, long maxBytes, int maxCommits, long maxNanos) {
        long start = System.nanoTime();
        long bytesCommitted = 0;
        int committed = 0;
        // No GL: a commit's upload and any growth it causes are queued, and run before the next frame executes.
        while (committed < maxCommits && bytesCommitted < maxBytes) {
            // Time check before polling, so an already-dequeued result is never dropped and a
            // fully drained queue costs one nanoTime() call, not a wasted poll.
            if (!CgGlyphGenerationExecutor.DETERMINISTIC && System.nanoTime() - start >= maxNanos) {
                CgTrace.add(CgChannels.TEXT, "asyncCommit.timeBudgetHit", 1);
                break;
            }
            CgGlyphGenerationResult result = glyphGenerationExecutor.pollCompleted();
            if (result == null) {
                break;
            }
            commitGeneratedGlyph(result, frame);
            committed++;
            bytesCommitted += estimateUploadBytes(result);
        }
        CgTrace.add(CgChannels.TEXT, "asyncCommit.glyphsUploaded", committed);
        CgTrace.add(CgChannels.TEXT, "asyncCommit.bytesUploaded", bytesCommitted);
    }

    /**
     * Estimates the GPU upload size of a glyph result's pixel data, in bytes.
     * Bitmap uploads are {@code GL_R8} (1 byte/pixel); MSDF/MTSDF uploads are
     * RGBA8 texels (4 bytes/pixel). Used to keep the
     * per-frame commit budget ({@link #MAX_COMMIT_BYTES_PER_FRAME}) meaningful
     * across a mixed bitmap/MSDF/MTSDF workload instead of a flat glyph count
     * that treats every result as the same upload cost.
     */
    private static long estimateUploadBytes(CgGlyphGenerationResult result) {
        long pixels = (long) result.getWidth() * result.getHeight();
        return result.isDistanceField() ? pixels * 4L : pixels;
    }

    /**
     * Uploads a single completed glyph result into the correct  atlas.
     *
     * <p>Skips the upload if the glyph has already been committed (race with
     * synchronous ensure path) or if the result represents an empty geometry
     * glyph (e.g. space character).</p>
     */
    private void commitGeneratedGlyph(CgGlyphGenerationResult result, long frame) {
        if (result.isDistanceField()) {
            CgGlyphAtlas atlas = getMsdfAtlas(result.getMsdfAtlasKey().getConfig());
            if (atlas.get(result.getAtlasKey(), frame) != null) {
                return;
            }
            if (result.isEmptyGeometry()) {
                // Record rather than drop — see the matching case in ensureBitmapGlyph.
                atlas.markEmpty(result.getAtlasKey());
                return;
            }
            atlas.allocateMsdf(
                    result.getAtlasKey(),
                    result.getMsdfTexels(),
                    result.getWidth(),
                    result.getHeight(),
                    result.getBearingX(),
                    result.getBearingY(),
                    result.getPlaneLeft(),
                    result.getPlaneBottom(),
                    result.getPlaneRight(),
                    result.getPlaneTop(),
                    result.getMetricsWidth(),
                    result.getMetricsHeight(),
                    result.getPxRange(),
                    frame);
            return;
        }

        CgGlyphAtlas atlas = getBitmapAtlas();
        if (atlas.get(result.getAtlasKey(), frame) != null) {
            return;
        }
        if (result.isEmptyGeometry()) {
            // Record the verdict, exactly as the MSDF branch above and the synchronous
            // ensureBitmapGlyph already do. Returning without recording leaves the atlas with no
            // entry for this glyph, and a missing entry is indistinguishable from "not generated
            // yet" -- so the glyph is re-requested, re-queued and re-rasterized every frame,
            // forever, and resolveGlyph keeps answering null for it.
            //
            // That null is far more expensive than the wasted rasterize: CgResolvedGlyphs refuses
            // to cache a placement array containing one (see its hasDeferredGlyphs), so a single
            // space character stops an entire layout from ever entering CgGlyphPlacementCache.
            // Measured on text-3d: 2 of 4 draws missed the cache on every frame forever, forcing
            // a re-resolve of 3406 glyphs per frame to draw 45 of them -- 1.68 ms, a third of the
            // steady-state frame.
            //
            // This is why it regressed: the synchronous path has always marked empty (with a
            // comment saying precisely this), but bitmap fallback became asynchronous and the
            // async commit did not, so the correct behaviour stopped being the one that runs.
            CgTrace.add(CgChannels.TEXT, "glyph.bitmap.markedEmptyAsync", 1);
            atlas.markEmpty(result.getAtlasKey());
            return;
        }
        atlas.allocateBitmap(
                result.getAtlasKey(),
                result.getBitmapData(),
                result.getWidth(),
                result.getHeight(),
                result.getBearingX(),
                result.getBearingY(),
                result.getMetricsWidth(),
                result.getMetricsHeight(),
                frame);
    }

    // ────────────────────────────────────────────────────────────────────
    //  § 9.  atlas accessor helpers
    //
    //  Lazily create  atlas instances keyed by raster font key (bitmap)
    //  or MSDF atlas key (MSDF).  These are package-private — only the
    //  registry and tests should call them directly.
    // ────────────────────────────────────────────────────────────────────

    /**
     * Returns the reserved opaque-white texel for whichever atlas would hold glyphs of
     * {@code fontKey} at this raster tier — the same key transformation
     * {@link #ensureGlyph} uses, so a decoration line drawn alongside this font's glyphs
     * samples from the exact atlas/page those glyphs are already on, needing no extra material
     * transition. Used by {@code CgTextBatch} to draw underline/strikethrough quads.
     *
     * @param effectiveTargetPx ignored when {@code msdf} is {@code true} (MSDF atlases are
     *                          keyed by font identity only, not raster size — see
     *                          {@link #toMsdfAtlasKey})
     */
    public synchronized CgGlyphAtlas.WhiteTexel getDecorationWhiteTexel(CgFontKey fontKey, int effectiveTargetPx, boolean msdf) {
        if (msdf) {
            CgMsdfAtlasConfig config = resolveMsdfAtlasConfig(fontKey);
            CgMsdfAtlasKey msdfAtlasKey = toMsdfAtlasKey(fontKey, config);
            return getMsdfAtlas(config).reserveWhiteTexel(config.pxRange());
        }
        CgRasterFontKey rasterFontKey = new CgRasterFontKey(fontKey, effectiveTargetPx);
        // Bitmap CgGlyphPlacements always carry pxRange=0f (unused for that tier) — matching
        // that here is what lets a decoration's batch key equal a bitmap glyph's exactly.
        return getBitmapAtlas().reserveWhiteTexel(0f);
    }

    /**
     * A shadow cell already in the bitmap atlas, or null: never asks for one to be built. For drawing the
     * cell a glyph's shadow last had while its next one builds.
     */
    public synchronized CgGlyphPlacement peekShadowCell(CgGlyphKey cellKey, long currentFrame) {
        if (cellKey.getShadowCell() == null) throw new IllegalArgumentException("not a shadow cell key: " + cellKey);
        return BITMAP_ATLAS == null ? null : BITMAP_ATLAS.get(cellKey, currentFrame);
    }

    /**
     * The widest text-shadow cell the bitmap atlas takes, in pixels: half a page, past which one glyph's
     * cell crowds a page out. A wider cell is downsampled further instead. @see CgShadowCell#forOuterShadow
     */
    public synchronized int maxShadowCellPx() {
        return atlasSize / 2;
    }

    /** The one bitmap atlas, shared by every font at every raster size. Created on first use. */
    CgGlyphAtlas getBitmapAtlas() {
        if (BITMAP_ATLAS == null) {
            BITMAP_ATLAS = CgGlyphAtlas.createForRegistry(atlasSize, atlasSize, CgGlyphAtlas.Type.BITMAP);
        }
        return BITMAP_ATLAS;
    }

    /**
     * The one distance-field atlas, shared by every font. Created on first use from {@code config},
     * which is registry-wide -- see the field declaration for why per-font configs cannot exist
     * once the atlas is shared.
     */
    CgGlyphAtlas getMsdfAtlas(CgMsdfAtlasConfig config) {
        if (MSDF_ATLAS == null) {
            MSDF_ATLAS = CgGlyphAtlas.createForRegistry(config.pageSize(), config.pageSize(), config.resolveAtlasType(),
                    config.spacingPx());
        }
        return MSDF_ATLAS;
    }

    /** Live atlases, for the few operations that apply to both tiers. */
    private List<CgGlyphAtlas> liveAtlases() {
        List<CgGlyphAtlas> live = new ArrayList<>(3);
        if (BITMAP_ATLAS != null) live.add(BITMAP_ATLAS);
        if (MSDF_ATLAS != null) live.add(MSDF_ATLAS);
        if (emojiGlyphs.atlas() != null) live.add(emojiGlyphs.atlas());
        return live;
    }

    // ────────────────────────────────────────────────────────────────────
    //  § 11. Atlas inspection / enumeration
    //
    //  Diagnostic utilities used by the debug harness and integration demo
    //  to enumerate populated atlas pages.  These are NOT part of the main
    //  rendering pipeline — they iterate atlas maps by base font key to
    //  find populated atlases for visualization/debugging.
    // ────────────────────────────────────────────────────────────────────

    // NOTE ON THE FONT-KEY PARAMETERS BELOW
    //
    // These used to filter atlas families by font. With one shared atlas per tier a page holds
    // glyphs from many fonts at once, so "this font's pages" is no longer a thing that exists --
    // the question cannot be answered at page granularity, by construction rather than by
    // omission. The parameters are kept so existing diagnostic callers still compile, and are
    // ignored; every method now reports the whole tier.
    //
    // If a genuinely per-font view is ever needed again it has to come from CgGlyphKey (which
    // still carries the full CgFontKey) by walking a page's slot map, not from atlas identity.

    /**
     * First populated page of the shared bitmap atlas.
     *
     * @param key ignored -- see the note above this method group
     * @return a populated bitmap atlas page, or {@code null} if none exists
     */
    public synchronized CgGlyphAtlasPage findPopulatedBitmapPage(CgFontKey key) {
        return BITMAP_ATLAS == null ? null : BITMAP_ATLAS.getFirstPopulatedPage();
    }

    /**
     * First populated page of the shared distance-field atlas.
     *
     * @param key ignored -- see the note above this method group
     * @return a populated MSDF atlas page, or {@code null} if none exists
     */
    public synchronized CgGlyphAtlasPage findPopulatedMsdfPage(CgFontKey key) {
        return MSDF_ATLAS == null ? null : MSDF_ATLAS.getFirstPopulatedPage();
    }

    /**
     * Every populated page of the shared bitmap atlas.
     *
     * @param key ignored -- see the note above this method group
     */
    public synchronized List<CgGlyphAtlasPage> findAllPopulatedBitmapPages(CgFontKey key) {
        return populatedPagesOf(BITMAP_ATLAS);
    }

    /**
     * Every populated page of the shared distance-field atlas.
     *
     * @param key ignored -- see the note above this method group
     */
    public synchronized List<CgGlyphAtlasPage> findAllPopulatedMsdfPages(CgFontKey key) {
        return populatedPagesOf(MSDF_ATLAS);
    }

    /**
     * Populated bitmap pages, reported under a single bucket.
     *
     * <p>The bucket key is no longer a real raster size. Bitmap glyphs of every size now share one
     * atlas, so a page routinely mixes them and cannot be labelled with one number; the single
     * entry is keyed by {@link #atlasSize} purely so existing dump code has something to group by.
     * Treat the label as "the shared bitmap atlas", not as a pixel size.
     *
     * @param key ignored -- see the note above this method group
     */
    public synchronized Map<Integer, List<CgGlyphAtlasPage>> findAllPopulatedBitmapPagesBySize(CgFontKey key) {
        List<CgGlyphAtlasPage> pages = populatedPagesOf(BITMAP_ATLAS);
        if (pages.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Integer, List<CgGlyphAtlasPage>> result = new LinkedHashMap<>();
        result.put(atlasSize, pages);
        return Collections.unmodifiableMap(result);
    }

    /**
     * Populated distance-field pages, reported under their generation scale.
     *
     * <p>Unlike the bitmap case this label stays truthful: the shared MSDF atlas has exactly one
     * {@link com.crystalgraphics.text.msdf.CgMsdfAtlasConfig#atlasScalePx()} by construction, so
     * every page really was generated at it.
     *
     * @param key ignored -- see the note above this method group
     */
    public synchronized Map<Integer, List<CgGlyphAtlasPage>> findAllPopulatedMSDFPagesBySize(CgFontKey key) {
        List<CgGlyphAtlasPage> pages = populatedPagesOf(MSDF_ATLAS);
        if (pages.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Integer, List<CgGlyphAtlasPage>> result = new LinkedHashMap<>();
        result.put(msdfAtlasConfig.atlasScalePx(), pages);
        return Collections.unmodifiableMap(result);
    }

    private static List<CgGlyphAtlasPage> populatedPagesOf(CgGlyphAtlas atlas) {
        if (atlas == null || atlas.isDeleted()) {
            return Collections.emptyList();
        }
        List<CgGlyphAtlasPage> result = new ArrayList<CgGlyphAtlasPage>();
        for (CgGlyphAtlasPage page : atlas.getPages()) {
            if (page.getSlotCount() > 0 && !page.isDeleted()) {
                result.add(page);
            }
        }
        return Collections.unmodifiableList(result);
    }

    // ────────────────────────────────────────────────────────────────────
    //  § 12. Font registration & atlas cleanup
    //
    //  Manages the lifecycle link between CgFont instances and their atlas
    //  resources.  When a font is disposed, all associated  atlases are
    //  released, and pending async jobs for that font are cleared.
    // ────────────────────────────────────────────────────────────────────

    private void registerFont(final CgFont font) {
        final CgFontKey fontKey = font.getKey();
        if (registeredFonts.add(fontKey)) {
            if (carriesDenseScript(font)) {
                denseFonts.add(fontKey);
            }
            font.setDisposeListener(() -> {
                releaseFontAtlases(fontKey);
                registeredFonts.remove(fontKey);
                denseFonts.remove(fontKey);
            });
        }
    }

    /** Once per face, before any glyph of it is generated. @see #DENSE_SCRIPT_PROBES */
    private static boolean carriesDenseScript(CgFont font) {
        for (char probe : DENSE_SCRIPT_PROBES) {
            if (font.getGlyphIndex(probe) > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Releases all atlas resources associated with the given font key.
     *
     * <p>Clears any pending/failed async jobs for the font, then deletes
     * and removes all  atlases.</p>
     */
    public synchronized void releaseFontAtlases(CgFontKey key) {
        glyphGenerationExecutor.clearFont(key);
        releaseatlasesForFont(key);
    }

    /**
     * Releases all atlas resources across all fonts and resets the registry back to
     * a freshly-constructed, immediately reusable state.
     *
     * <p>Called by {@code CgEngineLifecycle.shutdown()} for the shared
     * {@link #get()} instance. Since that instance is a permanent static singleton
     * (unlike the old per-caller construction model, where a fresh
     * {@code new CgFontRegistry()} naturally came with a fresh executor), this method
     * must leave the registry usable again immediately — a new GL context can be
     * initialized right after {@code destroyContext()} returns. The background
     * generation executor is shut down (permanently — {@code CgGlyphGenerationExecutor}
     * cannot be restarted) and replaced with a fresh instance, matching how
     * {@code CgGraphicsLifecycle} resets other backend caches in place rather than
     * requiring a new object.</p>
     */
    public synchronized void releaseAll() {
        for (CgGlyphAtlas atlas : liveAtlases()) {
            if (!atlas.isDeleted()) {
                atlas.delete();
            }
        }
        BITMAP_ATLAS = null;
        MSDF_ATLAS = null;
        // A new one: a worker still running finishes into the old one's queue
        emojiGlyphs = new CgEmojiGlyphs();

        registeredFonts.clear();
        denseFonts.clear();
        warmer.clear();
        glyphGenerationExecutor.shutdown();
        glyphGenerationExecutor = new CgGlyphGenerationExecutor();
    }

    /**
     * Releasing a single font's atlas storage is <strong>intentionally a no-op</strong> now that
     * atlases are shared.
     *
     * <p>A disposed font's glyphs sit in pages alongside other fonts' glyphs, so there is no
     * texture that belongs to it and no page that is solely its own. Reclaiming its space eagerly
     * would require glyph-granular removal, which in turn requires a packing strategy that can free
     * individual rects -- reintroducing fragmentation for no real benefit.
     *
     * <p>The space is reclaimed lazily instead: the font's glyphs stop being touched, the pages
     * holding them drift to the bottom of the atlas LRU, and they are evicted whole once page
     * pressure arrives. This is the same policy Skia uses for its shared glyph cache, and it is why
     * eviction here is page-granular rather than per-glyph.
     *
     * <p>Note that registry atlases are currently created with
     * {@link CgGlyphAtlas#UNBOUNDED_PAGES}, so nothing is evicted yet and the memory is simply
     * retained. Sharing is what makes enabling eviction later a single decision in one place rather
     * than a per-font policy.
     */
    private void releaseatlasesForFont(CgFontKey baseKey) {
        // Deliberately empty -- see javadoc.
    }

    // ────────────────────────────────────────────────────────────────────
    //  § 13. Low-level utilities
    // ────────────────────────────────────────────────────────────────────

    private void loadGlyphOrFallback(FTFace face, int glyphIndex, int loadFlags) throws FreeTypeException {
        try {
            face.loadGlyph(glyphIndex, loadFlags);
        } catch (FreeTypeException e) {
            LOGGER.fine("Glyph " + glyphIndex + " not found, falling back to .notdef");
            face.loadGlyph(0, loadFlags);
        }
    }

    /**
     * Restores the font's FreeType face to the base size used for text shaping.
     *
     * <p>Glyph rasterization temporarily changes the face's pixel size to the
     * effective target size.  This must be restored before the shaper is used
     * again, because FreeType faces carry mutable size state.</p>
     */
    private void restoreFontShapingState(CgFont font) {
        try {
            font.restoreBaseFontSizeForShaping();
        } catch (FreeTypeException e) {
            throw new IllegalStateException("Failed to restore base font size for shaping: "
                    + font.getKey(), e);
        }
    }

    /**
     * Normalizes FreeType bitmap data into a tightly-packed byte array.
     *
     * <p>FreeType bitmaps may have pitch (row stride) larger than width due to
     * alignment, or negative pitch for bottom-up storage.  This method produces
     * a width×height byte array with no padding, suitable for GL upload.</p>
     */
    private byte[] normalizeBitmapBuffer(FTBitmap bitmap) {
        byte[] source = bitmap.getBuffer();
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int pitch = bitmap.getPitch();
        if (pitch == width) {
            return source;
        }

        byte[] packed = new byte[width * height];
        int absPitch = Math.abs(pitch);
        for (int row = 0; row < height; row++) {
            int srcRow = pitch >= 0 ? row : (height - 1 - row);
            System.arraycopy(source, srcRow * absPitch, packed, row * width, width);
        }
        return packed;
    }
}
