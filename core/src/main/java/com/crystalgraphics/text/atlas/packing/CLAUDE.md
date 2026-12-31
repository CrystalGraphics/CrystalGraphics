# text/atlas/packing — Agent Guide

## Package role

This package owns the **rectangle packing algorithms** used by atlas pages.

It is intentionally algorithmic and low-level.

## Classes

### `CgPackingStrategy`

Strategy interface for page-local packing.

Core contract:

- accept width/height/id inputs
- return a `MaxRectsPacker.PackedRect` or `null`
- optionally accept spacing-aware inserts
- report utilization and packed count
- optionally answer cheap/exact free-space queries (`mayFit`, `countFreeRegionsFitting`,
  `describeFreeRegions`, `totalFreeArea`) — all have safe defaults, so a strategy that cannot
  answer simply opts out

### `CgSkylinePacker`

**Every glyph atlas's.** Skia's skyline rectanizer: a placement costs a walk of the bin's top edge, about a
microsecond however full the page is. MaxRects took 20 us on an empty 2048 page and over 100 us on a busy one, more
than drawing the glyph, so a zoom step could not make a screenful in its frame. Insert only.

### `MaxRectsPacker`

MaxRects with Best Short-Side Fit. Used by `CgHostPictures`, and by tests of its own.

`PackedRect` is nested inside it: the immutable result of one successful insert, carrying the
packed position and the **requested** size — not the allocator's padded footprint.

A guillotine packer used to live here as a second strategy. It was deleted: nothing in production
used it, its msdf-atlas-gen-parity rationale no longer applied, and it never implemented the
free-space query surface, so it was permanently second-class. Tests used to build pages with it
while every real atlas used MaxRects, meaning nothing exercised the packer that actually ships.

## Performance notes

Read these before "optimising" anything here — both were established by measurement, and one of
them was measured only after a plausible-sounding argument turned out to be wrong.

**`pruneContained` must only examine newly created rects.** `freeRects` is mutually
non-contained by invariant, so re-comparing existing rects against each other re-derives a known
fact. Doing so cost **1106 ms of a 1129 ms packing budget** on a real warmup, peaking at 4.4 ms
for a single insert — a quarter of a 60 fps frame, on the render thread. Restricting the prune to
new-vs-new and new-vs-existing made packing **11.3× faster** with page count unchanged and
per-page fill slightly better.

**Glyph pages use the skyline for insert cost.** It trades a little density for speed; judge density by page count.

## Testing

`MaxRectsPackerTest` covers insert/overlap/utilisation plus the free-space query surface. The
`mayFit` contract test matters most: it must never return `false` for something `insert` then
places, because a false negative strands atlas space permanently with no symptom beyond a slowly
growing page count.

`MaxRectsPackerReplayTest` replays a recorded glyph sequence from a real atlas dump and asserts
the page count does not exceed the recorded baseline. It exists because **harness runs cannot
answer "did packing regress"** — distance-field generation is async, so two runs commit different
glyph counts, and a partially-converged atlas looks exactly like a badly-packed one. That
confusion cost a full investigation once; the replay is the answer to it.

## Boundary rules

- This package should stay generic and algorithmic.
- It should not know about fonts, fallback, shaping, or GL draw state.
- It should only know about fitting rectangles into a page-sized bin.
- Tracing (`CgTrace` zones on `CgChannels.TEXT`) is allowed and present — it is a util, not a domain
  dependency, and the zones on `insert`/`pruneContained` are what caught the O(n²).

## Common agent mistakes to avoid

- Do not add text-domain policy here unless the packer truly requires it.
- Keep packers stateful and page-local.
- Treat spacing semantics carefully: allocation spacing is not the same thing as the visible glyph
  box size. `insert` reserves `width + spacing`; the returned rect reports `width`.
- Do not judge a packing change by **mean utilisation**. When page count is already minimal, the
  mean is pinned by `packedArea / (pages × pageArea)` and cannot move however the glyphs are
  distributed. Judge by page count at the margin and by fill of non-final pages.
- Do not reintroduce a `remove()`. Eviction is page-granular — a page's packer is discarded whole —
  so per-rect removal has no caller, and the naive version (re-add the freed rect, prune) does not
  restore the free-space structure a correct implementation would rebuild.
