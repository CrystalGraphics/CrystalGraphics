# render/ui — the UI canvas's backend

The engine behind `api.canvas.CgCanvas` (`docs/UI.md`): its records, recorder, paths, SVG, backdrop and
property trees. `CgCanvasPrimitives` holds its path materials (curves and the coverage rasters).

| Path | Owns |
|---|---|
| `CgUiRecorder` | The canvas's records into a recording's `LOOKBACK` raster passes: elements and a text item's glyph quads, one draw per run of kind, material, state and texture, one chunk per spatial node; its tape is what a `CgPaintChunk` captures |
| `element/CgUiElements` | The 96-byte element record (`CgInstanceKind.ELEMENT`): its field offsets, fill kinds, flags and writers |
| `path/` | A path's geometry and its cache: flattening (Wang's formula), the trapezoid triangulator, the stroker and dasher, the cell records, and the shared coverage atlas with its publication rule (`CgPathCache`) |
| `svg/` | **Only what OpenType-SVG glyphs need** (`text/color/CgSvgGlyphs`, `CgColorFont`): the scanner, resolver, paths, transforms, styles, colours, gradients and stroker that resolve a glyph's artwork to a scene a `CgPaintProgram` compiles. Pictures are `com.crystalgraphics.svg` (`SvgPicture`, drawn by the canvas); nothing here draws one |
| `backdrop/CgBackdrop` | What is behind a pane: the target's pixels under it copied, blurred on the 1/2/4 ladder. The canvas's `backdropFilter` draws over it |
| `CgCanvasTables` | The canvas's tables in one recording (`CgCanvasTables.of(recording)`): the property trees and the gradients, the recording's `CgDrawData`. A build freezes a copy; a raster pass binds it where its pipelines read `palette`, `clip` or `gradient`. The frame graph knows the interface alone |
| `property/` | The property trees (Chromium's `PropertyTrees`): spatial nodes, effect nodes, `CgClipTree` (a rounded clip per node, in its spatial node's space), and the palette a frame resolves them as. Their values per frame, `CgPropertyValues`, are the graph's (`render/graph`) |
| `paint/CgGradientTable` | The gradients a recording's draws name, by index |
| `effect/` | What draws a `CgEffect` outside text (`CgCanvas.pictureEffects`): `CgEffectSteps`, the records of the step settings a quad has no room for, named by `CgQuadRecord.STEP` and read by `text.glsl` (kept for the session; per-glyph values stay on the quad); `CgEffectPaintQuads`, a gradient or picture paint's record and each quad's mapping onto what it spans, for text and pictures; `CgEffectRamps`, their colours, a gradient a row; `CgEffectQuads`, the quad contract `text.glsl` reads for any distance-field shape (kinds, align codes, a step's colour), which `CgTextBatch` shares; `CgPictureEffects`, a step a quad over a picture's field, the first `FILL` being the picture the caller draws between the call for what is under it and the one for what is over; `CgPictureFieldKernels`, every picture's field, built on the GPU from the texture it is drawn from (`shaders/ui/picture_field.compute`: coverage, jump flooding, the signed distance stored into the atlas page's layer), a texture's region, a `CgPicture` and an SVG, at the frame's end (`CgPictureFields.buildQueued`, from `CgGraphicsLifecycle.tickFrame`); `CgAlphaDistanceField`, the same field on the CPU (at the texels the picture is drawn at, enlarged or shrunk, its coverage the picture's as drawn, padded by half the range, the exact Euclidean transform from both sides seeded by each edge texel's coverage, Photocraft's `distance.rs`), the reference the kernels are checked against and nothing that draws. Its public handles are `api.canvas`'s `CgPictureFields` and `CgPictureField`, asked for at the size drawn and the effect's reach on screen (`CgCanvas.deviceSize`, `deviceLength`), a field built again when asked larger: placed in an MTSDF `CgGlyphAtlas` of their own so a picture never takes a glyph's place, null until built or after a failure (logged once), released by `CgGraphicsLifecycle`. A blurred shadow or glow in a colour is a cell beside the field (`CgPictureFields.shadow`, `CgPictureShadow`; `shaders/ui/picture_shadow.compute`: the silhouette grown by the spread, a Gaussian across then down, an inset one cut by the picture's edge), drawn as `text.glsl`'s cell (`-3`), as CSS's `drop-shadow` blurs, so two edges' light adds in a corner; until it is built the step draws from the field's distance (`-1` with a sigma), and the canvas paints again. `CgPictureEffectsTest` checks `write`'s records |

## Rules

- **The record has three mirrors**: `CgInstanceKind.elementFormat()`, `CgUiElements`' offsets and flags, and
  `canvas/primitives/element.glsl` + `Element.primitive`. Change one, change all three; `CgUiElementsTest` pins the size.
- **A zero record must stay neutral**: opacity is stored as its fade and intensity as its boost over 1.
- **Batching is `CgBatcher`'s.** Bound every draw tightly; never merge draws here.
- **An element draw is pulled**: one instance over six vertices a record, from a data-less mesh. The encoder draws
  its submesh 0 with the batch's range; the whole mesh would draw every record after the batch's first.
- **Text lands as glyph quads** (`CgInstanceKind.QUAD`, `CgQuadRecord`) beside elements, through `CgTextBatch.Target`:
  the batch bakes the canvas's transform into each quad, so text takes no spatial node of its own. A chunk keeps both
  kinds; an element's clip is an int's bits, a glyph quad's the int as a float.
- **A path element carries its paint frame in the radii's place** (`CgUiElements.paintFrame`, `FLAG_COVERAGE`): its
  coverage is the texture's alpha at `uv`, so a path takes no corners, no border, and no paint that needs `uv` itself.
- **A path cell is drawn only by its claimer until its build has executed** (`CgPathCache`); anything else that meets
  it pending rasterises its own. Never draw from a cell you did not see ready or claim.
- **An SVG op shares the path cache** under its own key (tier, op, coloured, stroke half-width): a fill in its own colours
  accumulates premultiplied (`colourCoverage`) and draws as a premultiplied texture, every other op white coverage
  under its colour. The tessellation is the reference: change `svg/` and score `steps/UI7/truth.py` before and after.
- **A canvas records with the frame's time** (`CgCanvasRecorder`'s camera, and every layer's lens after it): a UI
  material reading `CG_TIME` animates as a world one does. **What is drawn with a material is never kept**: text's and
  picture effects' material steps and a material box count `CgCanvas.live()`, so a chunk that drew one is refused
  (`Refusal.LIVE`) and a kept layer that drew one walks again next frame.
- **A chunk names only what it made**, besides the clip and node it began under: replay renumbers those alone, so an
  outer clip or node, a one-frame texture or a new pass refuses the capture (`CgPaintChunk.Refusal`).
- **A layer's draws blend by their blend's layer form** (`CgUiRecorder.layered`, `CgBlendState.layered`): a straight-
  alpha draw into a picture composited later must leave its coverage in alpha, not its square. A blend that only scales
  what is there (`MASK`) is its own form; one with none (a multiply) is refused inside a layer. A `PLUS` material keeps
  its own blend: it shares `ADDITIVE`'s state, whose layer form would drop the coverage it exists to add.
- **A layer's pass draws at its picture's origin** (`CgUiRecorder.view`, the pass's view origin) under a fresh identity
  node; the outer clip and nodes apply once, at its composite.
- **A kept walk is a layer over a requested texture** (`api.canvas.CgKeptLayer`): its first pass clears, and on a
  walk that is not whole every pass into the texture takes the damage (`CgRasterPass.damage`), so the clear is cut
  too. A dropped walk invalidates the layer: what it noted never reached the texture.
- **Hot paths allocate nothing**: a canvas reuses its record, its box builder and its tile sink.
