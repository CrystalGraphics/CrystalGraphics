# text/layout — Agent Guide

## Package role

This package owns the **internal CPU-side text layout algorithm**.

It is responsible for turning text + font-family information into shaped runs and final line layout, while staying free of atlas, cache, and GL concerns.

## What belongs here

- paragraph splitting
- BiDi run segmentation
- shaping orchestration
- line breaking
- reshaping support for split runs

## What does not belong here

- font file loading
- atlas allocation
- glyph cache ownership
- shader/GL submission

## Reading order

1. `CgTextLayoutEngine`
2. `CgTextShaper`
3. `CgLineBreaker`
4. `RunReshaper`

## Class-by-class details

### `CgTextLayoutEngine`

Concrete, stateless (all-`static`, never instantiated — `final class` with a private constructor)
implementation of the layout pipeline. It is also the public entrypoint: `api.text.CgTextLayout.Request`
calls `shape`/`shapeStyled` directly.

Main responsibilities:

- split input into paragraphs
- order each paragraph with `text.unicode.CgBidi` (UAX #9)
- iterate directional runs
- collect shaped runs and build a reshaper by calling `CgFontFamily#resolveRuns`/
  `#requireShapingFont` directly (both `public` specifically for this)
- call the line breaker
- assemble the final `CgTextLayout`

There used to be an abstract-hooks version of this class with a thin `api/font`-resident subclass
(`CgTextLayoutBuilder`) supplying the two hooks, purely to reach `CgFontFamily`'s then-package-private
shaping seam. That subclass added indirection for zero behavioral benefit once the seam members
were simply made `public` — so the hooks were inlined directly into this class and the subclass
was deleted. Don't reintroduce that split; if a new `CgFontFamily` member is ever needed here,
widen its visibility on `CgFontFamily` instead of adding a bridge class.

### `CgTextShaper`

HarfBuzz shaping wrapper.

It is responsible for turning one concrete directional text slice into a `CgShapedRun`.

Important idea:

- this class shapes a run
- it does not decide fallback fonts
- it does not break lines

### `CgLineBreaker`

Line-breaking implementation over shaped runs.

It owns the decision of where a visual line should break based on run widths and constraints.

Important idea:

- it works on already-shaped runs
- but it still needs `RunReshaper` because a break may cut through a previously shaped run

### `CgShapedRunCache` and `CgTextLayoutCache`

Text laid out each frame costs nothing where it has not changed, and its changed lines only where it has
(Slate's `FShapedTextCache`):

- `CgShapedRunCache`: each paragraph's shaped runs, by its text and the family's declared fonts (by value,
  `familyKey`). `shape` looks every paragraph up first, so a HUD whose clip time changes shapes that line alone.
  Kept only where every run is a declared font's (a discovered fallback can change its answer).
- `CgTextLayoutCache`: whole layouts, behind `Draw.text` and `CgTextLayout.Request.build` (plain text: content,
  family key and knobs). The same text built again is the same layout object, whose glyphs `CgResolvedGlyphs`
  already resolved. A hit whose font is disposed is a miss.

Both are cleared on a font reload. Runs and layouts they hand out are shared: never change one. Skinned-play's HUD
went from 564 to 1,089 fps with them.

### `RunReshaper`

Callback contract for re-shaping a subrange of a run.

This exists so the line breaker can remain layout-focused while still asking the outer bridge layer to re-shape a text fragment correctly.

## End-to-end role in the bigger pipeline

This package sits between:

- `api/font/CgFontFamily` (font-fallback resolution, called directly — see `CgTextLayoutEngine` above)
- and `api/text/CgTextLayout` (public result, produced via `api/text/CgTextLayout.Request`)

It is the purest place in the pipeline to understand:

- how text is segmented
- how runs are shaped
- how line wrapping is computed

## Common agent mistakes to avoid

- Do not move atlas/cache/render concerns into this package.
- Do not remove source-text fields from `CgShapedRun` without preserving reshaping support.
- Do not reintroduce a bridge subclass to reach `CgFontFamily` — its `resolveRuns`/`ResolvedFontRun`/
  `requireShapingFont` are already `public` for exactly that purpose; call them directly.
