# SVG: the engine

CrystalGraphics owns one SVG engine, `com.crystalgraphics.svg`. It parses SVG into a tree of nodes, resolves each node's
style through a **style source**, and paints, hit-tests and measures the tree. Icons, CSS images and window icons use it
through `SvgPicture`; CrystalGUI's `svg` element uses it with its cascade as the style source. Drawing an icon is
`docs/UI.md` § 8; this page is for what is behind it.

## Packages

| Package (under `com.crystalgraphics.svg`) | Holds |
|---|---|
| the root | `SvgDocument`, `SvgNode`, `SvgPicture`, `SvgInfo`, `SvgListener`, `SvgGeometry` |
| `element` | the nodes a document draws: shapes, `g`, `defs`, `symbol`, `use`, nested `svg`, text, image, `foreignObject`, `style` |
| `paint` | what a node refers to: gradients, stops, patterns, clip paths, masks, markers, filters |
| `style` | the style seam (`SvgStyle`, `SvgStyleSource`) and the basic source |
| `anim` | animations and SMIL timing |
| `parse` | the reader, path data, transform lists, remote files |
| `render` | painting and hit testing |

`parse`, `render` and `anim` are public so the packages can reach each other; code outside the engine uses the root,
`element`, `paint` and `style`.

## The pieces

| Piece | Job |
|---|---|
| `SvgNode` and its kinds (`SvgShape`, `SvgGroup`, `SvgViewport`, `SvgUse`, `SvgText`, `SvgGradient`, ...) | the tree: tag, id, classes, presentation attributes as CSS text, `style=""` |
| `SvgDocument` | the root `svg`: `viewBox`, `find(id)`, the animation clock, `parse(text, source)` |
| `SvgStyleSource` → `SvgStyle` | what the painter reads of a node: resolved lengths, colours, references. Two sources: the **basic** one (`SvgBasicStyleSource`: attributes, `style=""` and simple `<style>` rules) and CrystalGUI's cascade |
| `SvgPicture` | the loading facade for files: cache, reload, remote files with their limits, `symbol(id)` |
| `SvgPainter` | draws a document onto a `CgCanvas` |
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
boolean pen  = SvgGeometry.isPointInStroke(track, 12f, 30f);         // width and caps (butt, square, round); joins as round
float[] box  = SvgGeometry.bounds(own.find("group"));               // x, y, width, height in the node's space
float[] there = SvgGeometry.toDocument(track, 5f, 5f);               // through every transform and nested viewport
SvgNode hit  = SvgHit.shapeAt(own, px, py, boxWidth, boxHeight);     // the topmost node under a point
```

Time is the document's: `currentTime()`, `setCurrentTime(seconds)`, `pauseAnimations()`, `dispatchEvent(id, "click")`.

## What it draws

Structure and painting follow Chromium's behaviour where the web has one: nested `svg` as a viewport (position, size,
`viewBox`, `overflow`), `switch` with `systemLanguage`, `use` (a `symbol` or `svg` fitted into the use's size), `mix-blend-mode`
and `isolation`, `context-fill`/`-stroke` in markers and `use`d content, `paint-order` with `markers`, `clip-path` with
`clip-rule` and `use`, masks with region and units, gradients (including radial `fr`) and patterns on fills and strokes, markers,
filters (as one GPU graph), SMIL and text. A document type declaration is read and nothing it names is fetched.

**Not drawn**: `script`; `view` and `svgView()`; a `use`'d element inherits from where it sits, not from the `use`; a radial
`fx`/`fy`; `shape-rendering`; external `use` and `filter` files; `feImage` of an element.

## Limits that the source decides

The basic source skips what needs a UI engine's cascade: `var()`, `calc()`, `attr()`, selectors beyond type, class, id,
descendant and child, at-rules, animation, `foreignObject`, CSS filter functions. Where a UI engine fills
`SvgPictureEngine.SERVICE` (CrystalGUI does), a file that needs any of these is drawn by it, moving, with `@media` asking the
size it is drawn at; otherwise it is skipped with one warning when the file loads. A file from outside the game is always
the basic source's. Anything `currentcolor` paints in the
picture's colour unless a `color` is written at or above the node. `context-fill` and `context-stroke` are read where written as an
attribute or in `style=""`, not from a sheet rule.

## Tests

Under `svg/`: `style/SvgBasicStyleTest`, `SvgGeometryTest`, `SvgPictureLoadTest`, `SvgPictureParseTest`,
`SvgPictureRemoteTest` (headless), `parse/SvgPathDataTest`, `render/SvgPathsTest`, `anim/SvgAnimationTimingTest`. The static pictures of the W3C/WPT `svg/` directory are compared with Chromium's through the
harness scene `cgui-wpt-svg`.
