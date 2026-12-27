# SVG: the engine

CrystalGraphics owns one SVG engine, `com.crystalgraphics.svg`. It parses SVG into a tree of nodes, resolves each node's
style through a **style source**, and paints, hit-tests and measures the tree. Icons, CSS images and window icons use it
through `SvgPicture`; CrystalGUI's `svg` element uses it with its cascade as the style source. Drawing an icon is
`docs/UI.md` § 8; this page is for what is behind it.

## Packages

| Package (under `com.crystalgraphics.svg`) | Holds |
|---|---|
| the root | `SvgDocument`, `SvgNode`, `SvgPicture`, `SvgPictureEngine`, `SvgInfo`, `SvgListener`, `SvgGeometry` |
| `element` | the nodes a document draws: shapes, `g`, `defs`, `symbol`, `use`, `view`, nested `svg`, text, image, `foreignObject`, `style` |
| `paint` | what a node refers to: gradients, stops, patterns, clip paths, masks, markers, filters |
| `style` | the style seam (`SvgStyle`, `SvgStyleSource`) and the basic source |
| `anim` | animations and SMIL timing |
| `parse` | the reader, path data, transform lists, remote files and what their CSS may name (`SvgOutsideCss`) |
| `render` | painting, text layout and hit testing |

`parse`, `render` and `anim` are public so the packages can reach each other; code outside the engine uses the root,
`element`, `paint` and `style`.

## The pieces

| Piece | Job |
|---|---|
| `SvgNode` and its kinds (`SvgShape`, `SvgGroup`, `SvgViewport`, `SvgUse`, `SvgText`, `SvgGradient`, ...) | the tree: tag, id, classes, presentation attributes as CSS text, `style=""` |
| `SvgDocument` | the root `svg`: `viewBox`, `find(id)`, the animation clock, `parse(text, source)`, `load(path, source)` and `reload()`, which swaps in a saved file's nodes and keeps what Java added |
| `SvgStyleSource` → `SvgStyle` | what the painter reads of a node: resolved lengths, colours, references. Two sources: the **basic** one (`SvgBasicStyleSource`: attributes, `style=""` and simple `<style>` rules) and CrystalGUI's cascade |
| `SvgPicture` | the loading facade for files: cache, reload, remote files with their limits, `symbol(id)` |
| `SvgPictureEngine` | the slot a UI engine fills to draw the files the basic source cannot style |
| `SvgPainter` | draws a document onto a `CgCanvas` |
| `SvgTextLayout` | where each character of a `text` goes: painting, measuring and hit testing all read it |
| `SvgHit`, `SvgGeometry` | pointer hit testing and measuring (`SvgPaths`: a path flattened, walked and tested) |

```java
SvgPicture picture = SvgPicture.parse("<svg viewBox='0 0 24 24'><path d='M3 12 L10 19 L21 5' stroke='gold' fill='none'/></svg>");
SvgDocument doc = picture.document();

// a picture owned by your own tree: nodes in Java, or parsed with a source of your choice
SvgDocument own = SvgDocument.parse(text, new SvgBasicStyleSource());
SvgShape track = (SvgShape) own.find("track");
```

## Measuring, without script

```java
float length = SvgGeometry.totalLength(track);
float[] mid  = SvgGeometry.pointAtLength(track, length / 2f);       // x, y, direction in radians
boolean over = SvgGeometry.isPointInFill(track, 12f, 30f);           // by fill-rule
boolean pen  = SvgGeometry.isPointInStroke(track, 12f, 30f);         // the stroke as drawn: width, caps, joins, dashes
float[] box  = SvgGeometry.bounds(own.find("group"));               // x, y, width, height in the node's space
float[] there = SvgGeometry.toDocument(track, 5f, 5f);               // through every transform and nested viewport
SvgNode hit  = SvgHit.shapeAt(own, px, py, boxWidth, boxHeight);     // the topmost node under a point
```

`SvgGeometry.pointAt(track, 40f)` is a `SvgPoint` (its angle in degrees, as `SvgNode.turn` takes), and `SvgGeometry.box(node)` a
`SvgBounds` in the document's units. `SvgHit.isOn(own, node, x, y)` asks one node, whatever is in front of it.

Text answers character by character: `numberOfChars`, `computedTextLength`, `startPositionOfChar`, `extentOfChar`,
`charNumAtPosition`. `intersectionList` and `enclosureList` find the nodes in a rectangle.

SMIL animates a style property through the style source, and every other attribute a browser animates (a stop's
`offset`, a filter step's numbers, `viewBox`, `href`...) through `anim/SvgAttributeProperty`, which writes the node's own
setters, so it works under any source and everything that uses a gradient or a filter is drawn again. `accessKey()` in
`begin` and `end` is ignored, as in browsers.

Time is the document's: `currentTime()`, `setCurrentTime(seconds)`, `pauseAnimations()`, `dispatchEvent(id, "click")`. So is the
view: `showView(id)` (a `view`, or `svgView(...)`), `view(zoom, x, y)` (part of the drawing, in its own units, whatever the box's
size), `currentScale`, `currentTranslate`, and `target(id)`.

## Building one in Java

```java
SvgDocument own = new SvgDocument().source(new SvgBasicStyleSource()).viewBox(0, 0, 100, 60);
own.append(new SvgDefs().append(SvgGradient.linear().id("hot").stop(0f, 0xFFFF5A4E).stop(1f, 0xFFFFD257)));
own.append(SvgShape.rect(10, 20, 12, 40).id("monday").addClass("bar"));   // a setter gives back its own kind
own.append(SvgShape.path(p -> p.move(0, 50).line(100, 50)).id("floor"));
own.find("monday").moveTo(4, 0).turn(5);                                   // each keeps the other
```

**What a document names and does not have is logged once**, as it is painted: `url(#id)`, `href`, a `begin` or `end`, a filter's `in`.
`document.expect(id, who)` is how a new kind of reference joins them.

## What it draws

Structure and painting follow Chromium's behaviour where the web has one:

- **Structure**: nested `svg` as a viewport (position, size, `viewBox`, `overflow`), `view` and `svgView()`, `switch` with
  `systemLanguage`, `use` (a `symbol` or `svg` fitted into the use's size, inheriting from the `use`, 8 deep at most).
- **Paint**: gradients (radial `fx`, `fy` and `fr`, `gradientTransform`, `spreadMethod`, `color-interpolation`) and patterns on fills
  and strokes; `context-fill`/`-stroke` in markers and `use`d content; `paint-order` with `markers`; `shape-rendering`;
  `mix-blend-mode` and `isolation`.
- **Effects**: `clip-path` with `clip-rule`, `use` and nested clips; masks with region and units; every filter primitive, as one GPU
  graph, `feImage` of a file, a `data:` address or an element.
- **Text**: shaped stretches with kerning, ligatures and right-to-left runs, positions for each character, `textLength`, `textPath`, vertical
  writing, preserved spaces, and fonts by `lang`.
- **SMIL**, with the web's whole timing model.

A document type declaration is read and nothing it names is fetched. `file.svg#id` reaches a symbol, an element or a view of a file;
in a `use` or a `filter` it is read beside the document that names it, never from the web.

**Not drawn**: `script`; an `image` or `feImage` of a web address; what is written inside a `foreignObject` (a UI engine appends its
own elements); `vector-effect` other than `non-scaling-stroke`; `xml:base`. A pattern that would lay over 4,096 tiles draws none
and says so.

## What it costs

A small shape drawn where it was the last few frames comes from the path atlas (`CgPathCache`), so a drawing that stands still opens no
pass of its own. One that moves is rasterised each frame, side by side with the others of its chunk on one sheet
(`CgCanvasPaths`). Past 256 pixels on a side a shape has a pass to itself. CrystalGUI's `cgui-svg-cost` scene measures it.

## Limits that the source decides

The basic source skips what needs a UI engine's cascade: `var()`, `calc()`, `attr()`, selectors beyond type, class, id,
descendant and child, at-rules, animation, `foreignObject`, CSS filter functions and gradients. Where a UI engine fills
`SvgPictureEngine.SERVICE` (CrystalGUI does), a file that needs any of these is drawn by it, moving, with `@media` asking the
size it is drawn at; otherwise it is skipped with one warning when the file loads. Anything `currentcolor` paints in the
picture's colour unless a `color` is written at or above the node.

**A file from outside the game** (a web address, or a `data:` one) is refused over 1 MB, 10,000 elements (a `use`'s copies counted),
64 levels, or 16,000 numbers in one path (400,000 in all). Its CSS reaches nothing: `SvgOutsideCss` leaves `url(#id)`, `@media`,
`@supports`, `@keyframes` and a list of functions, and entities it declares are not expanded. Over 256 KB or 2,000 elements it keeps the basic source, so it stays still.

## Tests

Under `svg/`: `style/SvgBasicStyleTest`, `SvgGeometryTest`, `SvgPictureLoadTest`, `SvgPictureParseTest`, `SvgPictureRevalidateTest`,
`SvgExternalTest`, `SvgPictureRemoteTest` (headless), `parse/SvgPathDataTest`, `render/SvgPathsTest`, `anim/SvgAnimationTimingTest`, `anim/SvgAttributeAnimationTest`. CrystalGUI's
`widget/svg` tests cover the cascade. The static pictures of the W3C/WPT `svg/` directory are compared with Chromium's through the
harness scene `cgui-conformance`.
