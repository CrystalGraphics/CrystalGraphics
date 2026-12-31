# text/cache — Agent Guide

## Package role

This package owns the **glyph supply side** of the text pipeline.

Its job is to take a public glyph request and answer with atlas-resident placement data, generating or rasterizing the glyph if needed.

## Reading order

1. `CgFontRegistry`
2. `CgRasterFontKey`
3. `CgRasterGlyphKey`
4. `CgMsdfAtlasKey`
5. `CgGlyphGenerationExecutor`
6. `CgGlyphGenerationJob`
7. `CgGlyphGenerationResult`
8. `CgWorkerFontContext`

## Class-by-class details

### `CgFontRegistry`

The central cache hub and the most important file in this package.

Main responsibilities:

- maintain paged atlas families (the sole storage model — the old single-page
  compatibility paths were removed once nothing called them anymore)
- transform public glyph requests into internal cache keys
- resolve paged glyph placements
- submit async generation work
- drain/commit async results
- own font-disposal → atlas-cleanup wiring

The class is intentionally organized in pipeline order. Read it top-to-bottom.

**Singleton, like every other GPU-resource registry.** `CgFontRegistry.get()` returns
the shared default-config instance — matching `CgTextureManager`, `CgMaterialRegistry`
and every other GPU-resource registry in this codebase. The no-arg
constructor is private; only `get()` and the two public `(atlasSize[, config])`
constructors remain. `CgEngineLifecycle.shutdown()` calls
`CgFontRegistry.get().releaseAll()` to tear it down, exactly like
`CgTextureManager.get().freeAll()`/`CgMaterialRegistry.get().deleteAll()`.

The `(int atlasSize)`/`(int atlasSize, CgMsdfAtlasConfig config)` constructors stay
public and are **not** dead API — `gl-debug-harness`'s `TextScene2D`/`AtlasDumpScene`
deliberately construct their own non-singleton instances via
these to test atlas packing at specific page sizes/configs. Only the parameterless
default-config path is a singleton; do not make the parameterized constructors private
or route them through `get()` — that would break real, intentional test usage.

`releaseAll()` must leave the shared instance immediately reusable, not permanently
dead — `CgGraphicsLifecycle` supports initializing a new GL context right after
`destroyContext()` returns. `CgGlyphGenerationExecutor.shutdown()` is irreversible, so
`releaseAll()` replaces the (non-final) `glyphGenerationExecutor` field with a fresh
instance at the end, rather than leaving the shared singleton stuck with a dead
executor forever after the first context teardown.

**Resolved**: a text draw (`CgTextDraw.submit()` — see `text/render/CLAUDE.md`) never takes a
`frame` parameter — it reads `CgFrameClock.frameIndex()` internally, the single authoritative
per-real-frame counter incremented by `CgGraphicsLifecycle.tickFrame()` (wired via
each host's frame-end hook). Every production draw call site now stamps
glyphs from that same shared clock. `tickFrame(long frame)` itself is still a public,
un-debounced entry point — harness scenes that need a synthetic, faster-than-real-time
clock to force MSDF convergence before a screenshot (`AtlasDumpScene`, `TextScene2D`)
still call it directly with their own frame numbers, independent
of the real per-frame counter. That is intentional, not a bug: those loops need many
synthetic ticks within a single real frame, which the debounced
`CgGraphicsLifecycle.tickFrame()` path cannot provide.

### `CgRasterFontKey`

Internal cache key describing a base font at one effective raster size.

This type exists because the same logical font may need separate atlas buckets at different effective physical sizes.

### `CgRasterGlyphKey`

Internal glyph request key layered on top of `CgRasterFontKey`.

Adds:

- glyph id
- distance-field intent
- sub-pixel bucket

### `CgMsdfAtlasKey`

Internal key describing a shared MSDF/MTSDF atlas family and its generation config.

Unlike bitmap raster keys, this key intentionally does not track every immediate effective draw size; it points at a shared distance-field family.

### `CgGlyphGenerationExecutor`

Runs glyph jobs on the engine's job workers through `CgJob.executor(lane)` (`docs/JOBS.md`), and keeps the
finished results for the render thread's commit. It owns no threads: a drawn bitmap is `INTERACTIVE`, a drawn
shadow cell `LATENCY`, a distance field and anything warmed `BACKGROUND`, which never holds every worker, so no
bitmap queues behind a distance field. Not a job loop: glyphs are asked for from any thread and committed on the
render thread whatever asked. `shutdown` never blocks; the last task running closes the workers' font contexts.

### `CgGlyphGenerationJob`

Async work-item definition.

Encodes everything a worker needs to rasterize or generate one glyph independently.

### `CgGlyphGenerationResult`

Completed async payload ready for render-thread atlas commit.

### `CgWorkerFontContext`

Per-worker font state holder used so async glyph generation does not trample render-thread font objects.

Also builds text-shadow cells: it answers `CgShadowCell.GlyphSource` with an unhinted FreeType raster
(synthetic style through `CgFontRegistry.applySyntheticStyle`, the bitmap tier's own) and
`CgMsdfGenerator.trueDistance`, and hands the key's recipe the result.

### `CgEmojiGlyphs`

Picture glyphs (`api.text.CgGlyphPicture`: a pack's emoji, a colour font's stored strike): decoded and scaled on a
worker for the size drawn, placed in a `COLOUR` atlas of their own, a blurred shadow's cell (from the alpha) in the
bitmap atlas. The registry's, under its monitor. Keyed by the picture's `serial()`, so a reloaded pack's or font's
pictures are new glyphs.

An animated picture owns `serial()`..`serial()+frames()-1` (`api.text.CgGlyphSerials`), a cell per frame, all made by
one job with frame 0 committed last, so a draw that finds frame 0 finds the rest. A draw takes the cell its clock
shows and allocates nothing; a shadow is frame 0's. While a new size is made (a zoom), a draw gets the nearest size
made and counts degraded, never a hole. A batch holding one is not replayed, and counts live while it
plays and playback while held (`CgTextBatch.animatedDraws`/`playbackDraws`).

A face of pictures alone (`CgFont.isPictureOnly()`) never reaches FreeType here: the layout gives its every glyph a
picture (`CgColorFont.BLANK` for none), and the warmer skips it.

### `package-info.java`

Package-level summary of cache/generation ownership.

## Internal flow summary

The authoritative path is:

1. renderer requests glyph placement from `CgFontRegistry`
2. registry transforms the public glyph key into the relevant internal cache key
3. registry looks in the paged atlas family
4. on hit, return placement
5. on a bitmap miss, rasterise it here, on whichever thread draws, while the frame's 4 ms inline budget lasts
   (`INLINE_NANOS_PER_FRAME`, `glyph.inline-us`), from faces of the registry's own: a `CgFont`'s stays at its shaping size. A recording thread's upload queues on the atlas and lands before
   any frame reads it. Past the budget ask a worker and return null; the glyph draws a frame or more later, and the
   picture showing it is held until it does (`CgPictureHold`). An MSDF miss asks a worker for the field and draws its bitmap stand-in,
   under the same budget. Past the budget, generated here only where the worker route cannot deliver (a failed
   job, a full queue), or through `ensureGlyph`, for tooling.
   **Drawn before warm**, by lane: a job a draw waits on runs ahead of every warm (`CgFontWarmer`) job, asking
   for one still queued as warm promotes it, and a drawn result commits first. `glyph.queueWaitUs.<bitmap|msdf>.
   <drawn|warm>` (async channel) is each job's wait for a worker
6. commit results into atlas storage, a per-frame budget of them (`tickFrame`)
7. renderer consumes resulting `CgGlyphPlacement`

## Key invariants

- this package owns glyph supply, not final drawing
- package-private helper/key types are intentionally close to `CgFontRegistry`
- if these helpers move, their owner probably needs to move too
- atlas storage is delegated to `text/atlas`
- MSDF generation math is delegated to `text/msdf`

## Common agent mistakes to avoid

- Do not split internal key/generation helpers away from `CgFontRegistry` in tiny moves.
- Do not let renderer batch/shader concerns creep into this package.
- Keep `CgFontRegistry` readable in pipeline order; it is still the main complexity hub here.
- Do not construct `CgFontRegistry` directly (`new CgFontRegistry()`) for production/game
  code — use `CgFontRegistry.get()`. The parameterized constructors are reserved for
  harness testing of custom atlas sizes/configs.
- Do not call `.releaseAll()` on the shared `get()` instance from an individual consumer's
  dispose/delete method — that would tear down the registry for every other consumer
  still using it. Only `CgEngineLifecycle.shutdown()` should call it on the
  singleton. (Non-singleton test instances constructed via the parameterized
  constructors are fine to release themselves — they're not shared.)
- Do not make `glyphGenerationExecutor` `final` again — `releaseAll()` needs to replace
  it with a fresh instance after `shutdown()`, since the shared singleton must survive
  a GL context destroy/recreate cycle.
