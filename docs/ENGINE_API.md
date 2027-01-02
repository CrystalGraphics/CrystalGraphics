# The engine's API — stages, scenes and views, resources, state, lifecycle

Moved from [`AGENTS.md`](../AGENTS.md), which keeps the rules every session needs. Loads itself, imported by the `CLAUDE.md` of the packages it describes: `api`, `gl`, `render`, `gpu` and `util`.

### Render stages — drawing into a frame

`CgRenderStage` is a point in a frame where a renderer records, named for the phase it joins (Unreal's scene view
extension hooks). The world stages run **once per view** of the scenes a registration reaches, at their place in the
scene renderer's order; the GUI stages once a frame, over the host's interface.

| Stage | Runs | What belongs there |
|---|---|---|
| `PREPARE` | per view, before anything of ours draws | compute the view's draws read (a simulation step, counts a kernel writes) |
| `OPAQUE` | per view, after the opaque scene | opaque passes of your own |
| `SURFACES` | per view, on the lit opaque scene, before anything translucent | what reads custom depth, normals or the scene (an outline) |
| `TRANSLUCENT` | per view, after the translucent passes, before post | translucent passes of your own |
| `OVERLAY` | per view, after post | gizmos, debug views, what must not be graded |
| `HUD`, `SCREEN` | once a frame | over the in-game HUD; over a screen once it has drawn |

```java
// Compute what the frame's draws read, before anything of ours draws
CgRenderStage.Registration sim = CgRenderStage.PREPARE.register(frame -> {
    CgComputePass step = frame.recording().compute("mymod.sparks.step");
    step.dispatch(simulate, capacity).bind("IN", sparks).bind("OUT", sparks);
    step.end();
});

// On the lit opaque scene, before anything translucent: an outline from custom depth
static final CgMesh FULL_SCREEN = CgMesh.vertices(3, CgMeshTopology.TRIANGLES);   // one triangle over the target
CgRenderStage.SURFACES.register(frame -> {
    CgRasterPass pass = frame.recording().raster("mymod.outline")
            .color(frame.target(), CgLoad.load())
            .reads(frame.view().textures().customDepth())
            .camera(frame.camera());
    pass.draw(FULL_SCREEN, outlineMaterial);
    pass.end();
});

sim.close();                                                       // unregisters
```

```java
// A lab's pass for its own scene, and a debug view in every scene
CgRenderStage.OVERLAY.register(frame -> drawGizmos(frame)).scene(lab);
CgRenderStage.OVERLAY.register(frame -> drawBounds(frame)).allScenes();

// Over the HUD: a damage number following a point in the world
CgRenderStage.HUD.register(CgRenderStage.WORLD_WIDGETS, frame -> {
    if (frame.project(x, y, z, at)) frame.canvas().text(damage).at(at.x, at.y).submit();
});
```

- **A world stage reaches the client's scene** unless its registration names others (`.scene(s)`, `.allScenes()`): a
  mod's pass reaches the game's views and captures, never an editor's scene unasked. A GUI stage has no scene.
- **Once per view**: a stage registered for the game runs again for an anaglyph's second eye, a portal and a
  capture. Work that must happen once a frame whatever the views (a simulation's step) keeps its own frame stamp
  (`CgFrameRing.frame()`), and skips a rehearsal's passes (`CgRehearsal.active()`).
- Within a stage, ascending `order` (0 by default), ties in registration order. The engine's own work sits between
  stages, never at a number inside one. Any thread may register; renderers run on the render thread.
- **Draw through what the frame hands out**: `frame.camera()` is the view's camera with the frame's time and size, and
  a pass given it (`pass.camera(frame.camera())`) takes the world's sun and fog and the last frame's view too;
  `frame.constants()` is the firing's own, `frame.defaults(new CgPassConstants())` a fresh set filled the same way.
  On a GUI stage the camera is the window's device pixels, origin top left, as Unreal's canvas is;
  `frame.scaled()` draws in the host GUI's pixels instead (`UI.md` § 2 *Where you draw*). A `CgCamera` of your own is for a
  picture of your own (a preview, a thumbnail), outside the stages.
- **Two named orders on a GUI stage**, Unreal's layers: `CgRenderStage.SCREEN_WIDGETS` (0) is the game's interface,
  windows and menus; `CgRenderStage.WORLD_WIDGETS` (-100) is what follows a point in the world (a damage number, a
  name plate), drawn under it as Unreal's screen-space widget components are. `frame.project(x, y, z, out)` puts the
  point on the canvas's pixels by the world's camera.
- A GUI stage fires once a frame from a hook that fires once, never per HUD element; not while the HUD is hidden (F1),
  and never on a server. Fabric below 1.16 has no `SCREEN`. From 26.1 both fire at the frame's end, after the GUI.
- `frame.meshPass(type)` draws a mesh pass of your own over the view's scene (`render/meshpass/CLAUDE.md`).
- **`frame.include(built)` executes a `CgFrame` recorded and built elsewhere** (a UI recording on its own thread) at
  its place in the firing: a step of the firing's one frame (`CgRecording.include`, `CgPass.Include`), ordered by
  what the built frame touches that outlives it (the target, requested and imported textures), and executed there on
  the executor's next depth, so the firing is still built and executed once and the included frame is never built
  again. `includeAgain(built, keepRequested)` executes one again under its values now (a compositor's move). The
  caller keeps the frame and recycles it once the firing has executed.

```java
CgRenderStage.SCREEN.register(CgRenderStage.SCREEN_WIDGETS, frame -> {
    frame.include(ui.built()).timed(GPU_UI).then(ui::executed);        // its passes, timed as gpu:ui
    frame.canvas().box(0, 0, w, h).fill(ui.picture()).premultiplied().region(0, 1, 1, 0).draw();   // then what reads them
});
```

### The host's side — `CgStageHost`

A host fires two world callbacks, which nothing registers on: `CgStageHost.WORLD_OPAQUE` (after its opaque world)
and `WORLD_TRANSPARENT` (after its translucent world). The scene renderer runs inside them, the world stages at their
places. Both share one host frame, filled before the opaque one fires; `fireOverlay` fires a GUI stage.

```java
// A host's world hooks, on the render thread
CgStageHost.frame(CgStageHost.WORLD_OPAQUE).set(partialTick, width, height, mainFramebufferId)
        .camera().set(camX, camY, camZ, viewRotation, projection);
CgStageHost.fire(CgStageHost.WORLD_OPAQUE);
// ... the host's translucent world ...
CgStageHost.fire(CgStageHost.WORLD_TRANSPARENT);
CgStageHost.fireOverlay(CgRenderStage.HUD, width, height, guiScale, mainFramebufferId);

// A stage of your own: fill its frame, then fire it from your hook
public static final CgRenderStage AFTER_SKY = CgStageHost.define("mymod:after_sky");
CgStageHost.frame(AFTER_SKY).set(partialTick, width, height, mainFramebufferId);
CgStageHost.fire(AFTER_SKY);
```

- `fire` is the whole entry: it opens the host section, starts the engine if nothing has, times the firing (trace
  zone and GPU timer, named by the id's path) and does nothing after a teardown.
- The host frame carries the host's camera (`CgCamera`: the absolute position in doubles, and the view and projection
  the host draws with; Minecraft draws its world camera-relative, so the view maps a point minus that position), its
  `CgHostEnvironment` and its `CgHostTextures`. Each era captures Minecraft's camera where that version computes it:
  `HostCamera1710`, `HostCameraLegacy` and `HostCameraModern`, applying `CgCameraManager`'s offsets and holds.
- **The world's facts**: `CgHostEnvironment` (`view.environment()`) — the sun, moon, stars and daylight, weather and
  lightning, the dimension's sky, fog where the host keeps it on the CPU (1.17.1 to 1.21.1), the fluid the camera is
  in, perspective, FOV and render distance, whether a screen is up, the player's sight effects, their particles,
  graphics and accessibility settings (an effect spawns `particleShare()` of its particles), and the game clock, paused
  and `/tick` state. Absent is NaN, -1 and false, never a default. Questions about a *position* — collision and its
  boxes, fluid, light, what a block is made of, tint and biome colours, heightmaps, precipitation — are the
  `CgWorldQuery` slot's, composed into ground scans by `com.crystalgraphics.world.CgWorldQueries` and into rays, casts
  and hitboxes by `collision.CgCollisionWorld`.
- Every era answers the environment, the host textures and the world slots (`CgWorldQuery`, `CgEntityQuery`,
  `CgCameraManager`, `CgWorldEvents`), each in its host's `platform.world` package: `*1710`, `*Legacy` and
  `*Modern`. What a version cannot answer stays absent, and each class's javadoc says what.
- A host drawing the world twice a frame (1.7.10's anaglyph) names a view for the second eye
  (`frame(WORLD_OPAQUE).view(eye)`); a second firing in one frame for the same view draws as `CgView.unkept()`,
  which keeps no history.

### The scene and its views

`CgScene` is a world of primitives kept until removed, Unreal's `FScene`: meshes, instanced and skeletal meshes,
decals and dynamic primitives, each a component made, set up and spawned. `CgView` is one camera's picture of one
scene, frame after frame, Unreal's `FSceneView` with its `FSceneViewState`. The scene renderer (`CgSceneRenderer`,
one per scene) draws a scene through each of its views. Nothing is submitted: each frame, every view takes what it
sees of its scene once.

```java
CgScene scene = CgScene.client();                    // the client world's; cleared with the level

CgMeshComponent rock = scene.mesh(rockMesh, stone).at(x, y, z).spawn();        // kept until removed
rock.at(x, y + 1, z);                                                         // moved
rock.remove();

CgSkeletalMeshComponent goku = scene.skeletal(gokuMesh).materials(skins::get).at(x, y, z).spawn();
CgInstancedMeshComponent grass = scene.instanced(blade, grassMaterial).spawn();
CgDecalComponent crack = scene.decal(crackMaterial).at(x, y, z).size(0.5f, 2f, 2f).spawn();
CgPrefabInstance lantern = scene.spawn(LANTERN).at(x, y, z).spawn();   // a prefab: a root a node, a mesh a part
scene.spawn(WYVERN).at(x, y, z).spawn().effect("breath").play();       // a node may be a skeletal mesh or an effect

// A camera drawing the scene into a render target a material samples: Unreal's USceneCaptureComponent2D
CgSceneCaptureComponent mirror = scene.capture().target(mirrorTarget).at(x, y, z).rotation(facing).everyFrame(true).spawn();
mirror.view().hide(player.root());                                     // a view like any: hidden and show-only lists
frozen.copyCamera(CgView.main()).captureScene();                       // the game's view, copied, captured once

// Lights, haze and height fog: Unreal's light components, local fog volume and exponential height fog (LIGHTS.md)
CgPointLight torch = scene.pointLight().at(x, y + 1.5, z).radius(6f).color(0xFFFF9030).intensity(40f).spawn();
CgHazeComponent haze = scene.haze().box(x - 20, y, z - 20, x + 20, y + 12, z + 20).density(0.03f, 3f).spawn();
CgHeightFogComponent fog = scene.heightFog().at(0, 64, 0).density(0.2f).heightFalloff(10f).spawn();

// The engine's base surface material, for a model with no shader of its own: a texture and Unreal's base properties
CgMaterial cloth = CgSurfaceMaterial.of("mymod:cloth", "mymod:textures/cloth.png").blend(CgBlendMode.ALPHA).twoSided().build();

// UI in the world: paintings of the 2D canvas, glass, a widget; quads drawn with a material; text kept until removed
CgCanvasComponent sign = scene.canvas((canvas, w, h) -> {                              // pixels, 100 a block
    canvas.box(0, 0, w, h).fill(0xC0101418).radius(12).draw();
    canvas.textDraw().text(title).font(font).at(16, 16).submit();
}).size(2f, 1f).at(x, y, z).rotation(facing).spawn();
sign.repaint();                                                                        // what it shows changed
scene.canvas(plate).facing(CgQuadComponent.Facing.CAMERA).size(1.2f, 0.3f).at(x, y, z).spawn();   // turns with the view
scene.canvas(marker).screenSize(96f, 24f).afterPost(true).at(x, y, z).spawn();         // the HUD's pixels and colours
scene.canvas(card).backdropFilter(CgBackdropFilter.FROSTED, 16f).size(2f, 1f).at(x, y, z).spawn();   // glass
scene.canvas(board, 500f, 300f).size(2f, 1.2f).solid().at(x, y, z).spawn();            // a CgUserWidget, as a screen
scene.quad(2f, 1f, signMaterial).at(x, y, z).rotation(facing).spawn();                 // a material: a mesh
CgTextComponent tag = scene.text("Spawn").font(font).height(0.5f).at(x, y + 2, z).spawn();
tag.text("Spawn (3)");                                                                   // captured again next frame

// This frame only, Unreal's debug draw: rows added before the frame's views draw
scene.once().mesh(marker, debugMaterial).at(x, y, z).customData(0, r, g, b, a).add();
scene.textOnce("12").at(x, y + 2, z).height(0.5f).font(font).style(LABEL).submit();   // a CgTextStyle
CgDebugDraw.box(minX, minY, minZ, maxX, maxY, maxZ, 0xFF40FF60, 2f);                   // any thread, two seconds
```

**A canvas component** (`CgCanvasComponent`) draws its painting straight into the scene, on a plane, in painting
pixels: boxes, text, paths and clips stay sharp at any distance. The painter runs when it spawns, on `repaint()` and,
for a widget, when its `changes()` move; the drawing is kept and replayed each frame.

| Call | What it does |
|---|---|
| `size(w, h)`, `pixelsPerBlock(n)` | its size in blocks, and how many pixels the painter gets a block |
| `screenSize(w, h)` | the same pixels on screen at any distance, facing the view |
| `facing(CAMERA \| UPRIGHT)` | turns with each view |
| `foreground(true)` | over everything |
| `once()` | this frame only, in place of `spawn()` |
| `solid(radius)` | writes depth, so glows and translucents behind it are hidden: a screen, a board |
| `afterPost(true)` | drawn after post and temporal anti-aliasing: exact colours, no ghosting; still hidden by solids, but not sorted with translucents, bloomed or fogged |
| `backdropFilter(filter, radius)` | glass of the scene behind it |

A painter that opens a layer, filters a backdrop or blends by a mode is painted into a texture instead, and that is
shown (blank for its first frame). Text that moves under temporal anti-aliasing ghosts unless drawn `afterPost`.
A painter that throws is logged once and draws nothing until `repaint()`.

Glass reads the scene behind it
from a colour copy with its mip chain (`CG_SCENE_COLOR_BLURRED` in any surface material): a pane re-copies where
something drew within its reach since the last copy, so the panes behind it, drawn first in the back-to-front pass,
show through it. A text component's glyphs are kept on the GPU, a matrix a frame while only it moves.

`CgDebugDraw` is Unreal's `DrawDebugLine` family: `line`, `point`, `box`, `sphere`, `arrow`, `text`, each for one
frame, a duration, or `FOREVER` until `clear()`; `foreground()` draws over everything. Text needs a font given once,
`CgDebugDraw.font(font)`: it has no default. Collision's debug drawing goes through the same batches.

```java
// A primitive whose rows each view asks for each frame
CgDynamicComponent trail = scene.dynamic((view, rows) -> {
    rows.mesh(ribbon, trailMaterial).at(x, y, z).add();
    rows.mesh(sphereLods, smoke).at(x, y, z).transform(scale).add();        // a level per screen height
});
trail.remove();                                                              // when it is done
```

**A row's options** (`CgMeshCollector`: `once()`'s rows and a dynamic primitive's):

```java
rows.mesh(model, brass).submesh(1).at(x, y, z).add();                                   // one submesh
rows.mesh(CgMesh.quads(capacity), sparks).indices(0, live * 6).bounds(CgAABBc.UNIT).add(); // part of a mesh
rows.mesh(billow, smoke).transform(scale).pad(0.4f).add();                              // grown for a displacing shader
rows.mesh(pane, glass).layer(CgSortLayer.EFFECTS).sortAt(x, y, z).sortPriority(2).add(); // its place in the sort
rows.mesh(rune, glow).light(15f, sky).emission(2f).halfResolution().add();

// How much draws comes from a count a kernel wrote, or a set of instances in GPU records
rows.mesh(CgMesh.quads(capacity), sparks).count(alive, 0, CgIndirect.INDICES, 6).bounds(box).add();
rows.perRecord(shard, crystal).counts(alive, CgIndirect.INDICES, 6).countAt(4L * band).add();
```

- **Drawing what kernels wrote** (`.count`, `.perRecord`, instanced components' GPU instances) is its own workflow:
  [`GPU_DRIVEN_RENDERING.md`](GPU_DRIVEN_RENDERING.md). A row placed on the GPU is never culled on the CPU.
- **Culled per view** against the row's stated bounds, else its mesh's, either grown by `pad`; a `CgMeshLods` row
  takes the level for the screen height it covers in that view, and none below the last level's.
- **Sorted** (`CgSortKey`): first by `CgSortLayer` (Unity's sorting layers: `BACKGROUND`, `DEFAULT`, `EFFECTS`,
  `OVERLAY`, and any defined `before`/`after` one), then opaque by material, front to back, then mesh; translucent back
  to front, rows given one `.sortAt(x, y, z)` sorting as one at that point (Niagara's system; every VFX effect is one)
  and by their `.sortPriority(0..255)` within it, then by `.batchKey(0..4095)` before distance: rows of one material
  given one key run together and join into one multi-draw. Equal neighbours instance.
- **`indices(first, count)` is a range within a submesh**, as Unreal's mesh element's is: on a mesh of one submesh
  it is that one; on a mesh of several, name it with `.submesh(i)` first, or `add()` refuses.
- **Only `#domain surface` and `#domain decal` materials draw in a scene** (Unreal's material domains): a
  `#domain global` pair is a renderer's own pass or a mesh pass of your own, never a row's material.
- **Labels** (`scene.label`) draw after every translucent row of the view, unsorted among them: a glow in front of a
  label does not cover it. A label is a queued `CgTextDraw` (strokes, shadows, families, paragraphs), drawn under each
  view's camera; `height` is a line's height in blocks. Labels are retained: a label's glyphs are captured when what
  it draws changes and kept on the GPU, and a frame otherwise writes one matrix a label. 10,000 outlined, shadowed
  labels are 3 draws and about 230 ns a label (`--mode=world-labels`). Their text writes depth where it is half
  covered or more, in a pass before the view's translucent rows and glows: a nearer label's text hides a farther
  one's, and a glow behind a label is hidden from bloom too.
- The frame thread's: components are made, changed and gathered there. A component is a handle: keep it to change or
  remove what it made.

#### Views

The game's view is `CgView.main()`. A view of your own draws a scene through a camera of its own, into a target of
its own, whole, with `renderInto`: the world stages, the scene renderer and its post chain, in one call.

```java
// An editor's viewport: its own scene, its own view, kept for its histories
CgScene lab = new CgScene();
CgView viewport = CgView.of(lab);
lab.environment().set(CgView.main().environment());       // its sky and settings: the game's, or its own
lab.tick(dt);                                             // each frame: its clock advances, its primitives are placed
viewport.camera().set(x, y, z, rotation, projection);
CgTexture picture = viewport.renderPicture(w, h, 0xFF3D3D3D);   // drawn now into a picture of its own; v flipped
viewport.renderInto(target);                              // or into a target of yours
frame.canvas().view(viewport, x0, y0, w, h);                            // or as a canvas item

CgPrimitiveComponent<?> clicked = viewport.pick(mouseX, mouseY);       // what is under a pixel: an editor's click

// A second view of the client's world: a portal, a security camera, a capture
static final CgView PORTAL = CgView.create("mymod.portal");
PORTAL.size(256, 256).camera().set(px, py, pz, rotation, projection);
PORTAL.renderInto(portalTarget);
```

```java
// Per view: the renderer's switches, what this frame's stages hand on, and what it keeps across frames
CgView.main().override(CgSceneRenderer.SKIP_UNREADY, false);     // this view alone; flag(var) reads it
viewport.showFlags().post(false).labels(false);                  // Unreal's show flags
CgGraphTexture depth = frame.view().textures().depth();          // CgSceneTextures, this draw's
frame.view().publish(MASK, mask);                                // a stage hands a later stage of the same view a value
CgGraphTexture mask = frame.view().read(MASK);                   // null if none this draw
Kept kept = frame.view().state().get(KEPT);                      // a renderer's record, kept across frames
```

- **Make a view once and keep it**: each holds its own histories (temporal effects, the last frame's camera), and
  one made per frame keeps none.
- `CgView.of(scene)` draws a scene of your own; `CgView.create(name)` another view of the client's. A view of a scene
  of its own blends none of the client's post volumes and runs none of the client world's schedule: evaluate its
  skeletal meshes' `anim()` and call `scene.tick(seconds)` yourself.
- **A scene has its own time and sky**, as an Unreal world does: `scene.clock()` (`CgSceneClock`: seconds, pause, a
  time scale) is what its views' `CG_TIME` reads, and `scene.environment()` what they are lit and fogged under. The
  client scene's are the game's; one of your own starts with no sun and no fog, at time 0, until its owner sets them.
- **`renderPicture(w, h, argb)`** is Unreal's scene capture: the view drawn now into colour and depth of its own, kept
  and remade only on a new size; read the texture each frame, and `releasePicture()` when the view goes.
- **`pick(x, y)`** is the nearest visible primitive whose world box the ray through that pixel meets (Godot's editor
  selection ray): a box, not a triangle. In its picture's pixels, its output size.
- **`screenPercentage(p)`** draws its world at p% of its size on each axis and upscales it into its target (Unreal's
  `r.ScreenPercentage`, 25 to 100, 100 by default); `screenPercentageAuto(true)` picks it from the output's size as
  Unreal's desktop default does (1080 lines at 73%, 2160 at 50%), and `upscaleFilter(CgUpscaleFilter)` how it is
  stretched (Catmull-Rom by default, bilinear, Lanczos, AMD's EASU). `width()`/`height()` are the size its world draws
  at, `outputWidth()`/`outputHeight()` its target's; every scene texture and history is the smaller size, `OVERLAY` the
  full one. A view whose host draws a world of its own (Minecraft's: `CgHostFrame.drawsWorld()`) draws at 100%, warned
  once; the harness and `renderPicture`/`renderInto` views draw at any.
- **`antiAliasing(CgAntiAliasing)`** picks the temporal step under the `temporalAA` show flag: `TSR` (the default)
  rebuilds a world drawn at 25-100% to the full size from its jittered frames (temporal super resolution), and what the
  chain draws after it runs at the output size; `TAA` resolves at the size drawn, and a view below 100% is then
  stretched by its upscale filter. The player's `CgGraphicsSettings.ANTI_ALIASING` sets how much TSR does: Medium adds
  spatial anti-aliasing and history resurrection, High the flicker heuristic and the reprojection field, Ultra a history
  at twice the output size. Its GPU cost at a 1440p output is `temporal-upscale-timing`'s.
- The main view's camera, size and environment are its host's, refilled each frame: read them, never set them.
- `textures()` and `publish`/`read` (`CgViewKey`) reset when the view's draw begins: they hand values within one
  draw, from one stage to a later one. A hand-off across frames goes in `state()` (`CgViewState`).
- **Renderer switches are per view** (`CgVar` defaults, overridden per view): `SKIP_UNREADY`, `HALF_RESOLUTION`,
  `MERGE_EMISSION`, `DISTORTION_SCALE`, `SCENE_EMISSION`, `GRADE_DRAWS` on `CgSceneRenderer`. The engine's
  `CgVar` sets the default every view starts from (`-Dcrystalgraphics.world.halfResolution=false`).

#### How a view is drawn

- The opaque callback draws the opaque scene: `PREPARE`, a prepass (materials with a depth pass, and alpha-tested
  ones), the base pass, `OPAQUE`. The transparent callback draws the rest: the lights, the media, decals, the
  before-translucency post effects, `SURFACES`, late solids, half size and volumes, the bends, the translucent pass,
  separate translucency, `TRANSLUCENT`, the post chain, `OVERLAY`. A translucent row writing depth in its own draw
  (`"Depth" = "Clip"`) sorts first in its group (`docs/SHADERS.md` § *Depth from a translucent material*).
- Shaders see **camera-relative** world space: `CG_CAMERA_WORLD_POS` is the origin, and `CG_ABSOLUTE_WORLD_POS(p)`
  adds `cg_WorldOrigin` back for an effect that must not move with the camera.
- **Lit by the world** (`docs/SHADERS.md` § *Lighting and fog*): each row carries the block and sky light at its
  position, read once a frame per block (`CgSceneLight`); `.light(block, sky)` states it, `.light(15f, 15f)` lights
  it fully. Every pass binds the host's lightmap, and its constants carry the sun and the fog (`CgWorldAtmosphere`,
  from `CgHostEnvironment`).
- **Emission**: a material with an Emissive pass (`docs/SHADERS.md` § *The glow*) glows: its glow is light added into
  the HDR scene (below), hidden by the scene's depth and covered by what draws in front, and the post chain blooms
  the scene's light past white (§ *The post chain*). A row's `.emission(scale)` scales its glow (0 leaves it out),
  and a material's `_EmissionColor`/`_EmissionStrength` its material's, both through `CG_EMISSION`. A translucent row
  whose Emissive pass is codeless on its Forward pass's blend folds its glow into the same draw
  (`CgPipeline.sceneFold`); `MERGE_EMISSION` off draws every Emissive pass on its own.
- **The HDR scene**: the translucent callback draws into a linear RGBA16F scene beside the host's depth instead of
  the host's colour (`view.textures().sceneColor()`). Its first pass decodes the host's colour into it; the post
  stack's composite encodes it back, a pixel nothing changed returning byte for byte. Between the two, raw GL into
  the host's framebuffer is overwritten and `cg_SceneColor` reads linear HDR. Materials' sRGB colour is decoded as it
  is written (`docs/SHADERS.md` § *Lighting and fog*). The opaque scene is linear too, as Unreal's base pass writes
  SceneColor: encoded back into the host's colour after the opaque callback, so what the host draws before the
  transparent one blends over it as before, and kept wherever the host drew nothing over it, so an unlit colour past
  white reaches bloom. Bloom takes the scene's light past `CgPost.client().settings().bloomExcessThreshold(t)` (1). Until its
  programs are built, a view has no scene and draws no glow.
- **Half resolution**: a translucent row marked `.halfResolution()` draws into a half-size target before the
  translucent pass, at a quarter of the pixels. Soft light that adds (`Blend ONE ONE`: a glow) is added over the target
  by a depth-aware upsample. A volume that covers (`Blend ONE ONE_MINUS_SRC_ALPHA`: smoke) is blended with its last
  frame, reprojected by the depth its fragment names (`CG_VOLUME_DEPTH(eye)`) and held to this frame's neighbourhood,
  then laid over the target first in the translucent pass, under every other translucent row: a march can then take
  fewer steps, starting each frame elsewhere (`CG_FRAME_INDEX`), and the frames average out its grain. Its shader
  hides itself behind the scene from `cg_DepthBuffer` with `DepthTest ALWAYS`, since that target has no depth.
  `HALF_RESOLUTION` off draws them at full size.
- **Media: smoke dims what is inside it.** What is drawn over the volumes is dimmed by the smoke in front of it instead
  (`docs/SHADERS.md` § *Dimmed by the smoke in front*): every injector (`scene.media().add(injector)`) adds its
  extinction into a froxel grid over the view (`CgSceneMedia`: 16 pixels across, 128 slices to 256 blocks spaced as
  Unreal's volumetric fog spaces them), which is summed from the eye out into what gets through, bound as `cg_Media`
  to every translucent pass. The fluids and lit grids inject themselves. The world's lights glow in what is there
  (`scene.haze()`, a `CgHazeComponent`, is a box of haze to see them in; `LIGHTS.md` § *In the air*). GPU zones `world.mediaInject`,
  `world.mediaScatter` and `world.mediaIntegrate`; a view with nothing in the air records nothing.

```java
CgScene.client().media().add((pass, media) -> {                 // a volume of your own hiding what is behind it
    if (clouds.isEmpty()) return false;
    media.dispatch(pass, inject).texture("_Clouds", clouds);      // a kernel declaring CgSceneMedia.PROPERTIES
    return true;
});
```

  An injector with rows of its own placed from the view's eye (camera-relative corners, as the fluids') uploads them
  in `Injector.upload(recording, media)`, which runs before the view's pass opens, and binds them in `inject`.
- **Lights** (`scene.pointLight()`, `spotLight()`, `tubeLight()`; `CgSceneLights`): **[`LIGHTS.md`](LIGHTS.md)**.
  Unreal's local lights (points, spots and tubes, with a source radius) as scene components, as one-frame lights
  (`scene.onceLights()`), collected each frame (`scene.dynamicLights(source)`) or appended by kernels
  (`scene.gpuLights(appender)`), binned into Unreal 5's light grid and lit
  **deferred**: one full-screen pass after the level, its G-buffer rebuilt from Minecraft's depth and colour, so no
  draw of Minecraft's changes. They only add light, inverse-squared by default; 30,000 cost 0.43 ms. Blocks and
  entities shadow them (MegaLights' rays, through `CgVoxelWindow` and `CgEntityBoxes`); `castsShadow(false)`
  opts a light out.

```java
CgPointLight torch = scene.pointLight().at(x, y + 1.5, z).radius(6f).color(0xFFFF9030).intensity(40f).spawn();
scene.spotLight().at(x, y + 6, z).direction(0f, -1f, 0f).cone(20f, 35f).radius(12f).intensity(300f).spawn();
scene.tubeLight().between(ax, ay, az, bx, by, bz).radius(24f).color(0xFF60A0FF).intensity(40f).spawn();
scene.pointLight().at(x, y, z).radius(4f).color(0xFFFFC080).intensity(10f).castsShadow(false).spawn();  // no shadow
scene.onceLights().point(x, y, z, 8f, 0xFFFFFFFF, 60f);                            // this frame only: a flash
```
- **Distortion**: a translucent row whose material has a Distortion pass (`docs/SHADERS.md` § *The bend*) adds an
  offset into a layer of an RGBA16F array, `DISTORTION_SCALE` of the view's size, after the translucent pass, hidden
  by the scene's depth; an apply over the hazes' rect then bends the target by it, reading the offsets bilinearly and
  a copy of the scene. A haze bends what sorts before it; a row marked `.afterDistortion()` (or a material in
  `Queue = "AfterDistortion"`) is not bent by the hazes sorted before it: their apply is placed just before it in the
  translucent pass, and nearer hazes bend it after. GPU zones `world.distortion` and `world.distortionApply`; a view
  with no distortion records neither. The field is the view's (`textures().distortion()`, `CgDistortionField.KEY`),
  and a post effect bends a side input by it with `post.distorted(texture)`: bloom bends the emission so the glow
  moves with the scene beneath it.
- **A row whose programs are not built is held** (`SKIP_UNREADY`, on; Unreal's proxy delay): skipped and counted
  (`world.unready-draws`), its programs started, drawn in the frame they finish. A `CgPostMaterial` is held the same
  way, by its view's switch, until every pass is built. A gate that checks pixels from its first frames turns it off
  on its view:

  ```java
  CgView.main().override(CgSceneRenderer.SKIP_UNREADY, false);   // compile at the draw; the frame waits
  ```
- **Built ahead of use: `CgPipelinePrecache`** (Unreal's PSO precaching), the one way to warm pipelines.
  **[`PRECACHE.md`](PRECACHE.md) first**: what the engine precaches for you, what you must, and how to check. What is always
  known registers a collector at load (its global collectors), built at the graphics start, in parallel, inside the
  host's loading screen. What is known later (a scene, a look, an asset bundle) requests at runtime (a component's
  `PrecachePSOs`): started at once and built over frames inside `CgWarmBudget` (`crystalgraphics.warmBudget`, a few
  milliseconds a frame), polled with `ready()`. Both land in one list (`CgPipelineList`) the scene renderer keeps built
  under the switches' defaults: a toggle of the HDR scene, merging or half size rebuilds it before it applies.

  ```java
  CgPipelinePrecache.register("mymod:runes", pipelines -> {             // a mod's constructor
      pipelines.add(RUNE_MATERIAL, false);                              // a material, every pass a scene draws it with
      pipelines.add("mymod:shaders/rune.shader", "GLOW");               // a keyword set a setting switches to
      pipelines.add(CgCompute.load("mymod:shaders/runes.compute").kernel("Step"));
      pipelines.kernels(MyOps::precache);                                // every kernel it precaches
  });

  CgPipelinePrecache.Request scene = CgPipelinePrecache.request(p -> p.add(FLOOR, false));   // when it is known
  if (scene.ready()) draw();                                            // each frame until true

  CgPipelinePrecache.Request move = CgPipelinePrecache.steps("mymod:move")   // too big for one frame
          .ahead(() -> CgKernel.ahead(MyOps::precache))                 // CPU-only work on a worker, first
          .step(p -> p.add(BEAM, true)).step(p -> p.kernels(MyOps::precache))   // each while the budget lasts
          .start();
  ```

  - A material entry covers each pass of its chain, its depth, Emissive and Distortion passes, the multi-draw form of
    each, and the renderer passes it brings in (the distortion apply; with `half` true the upsample and the volume
    resolve and composite). `add(material, half, true)` is a skinned mesh's forms; `CgSkeletalMeshComponent.material` requests
    them itself.
  - `addPass(shader, keywords...)` is a renderer's own full-screen pass: its Forward program alone.
  - Textures, meshes and other files are `CgPreload`'s (`asset.load`): `CgPreload.request(l -> l.texture(t).mesh(path))`,
    read on a worker, `ready()` once read. A scene waits on both; an asset's preparer names both as plan steps
    (`plan.preload`, `plan.pipelines`).
  - A set nothing names compiles at its first draw, counted as `pipeline.missed`
    (`-Dcrystalgraphics.pipeline.logMisses=true` names it), and `material.compile-waits` if the frame waited.
- **GPU time by group**: under `crystalgraphics.gpu.groups` a pass's GPU time lands per material
  (`gpu:world.transparent/<shader path>`), or to the debug label its component carries (`docs/PROFILING.md`).

### Effects — the VFX engine

A mod plays effects through its owner on the client world's system, which the engine updates and draws each world
frame and clears with the level: `CgVfx.owner("mymod").play(effect)`. A system of the caller's own
(`new CgVfxSystem()`, a preview or a test) is driven by its caller: `vfx.update(seconds)` then `vfx.submit()` each
frame, from tick functions of the client world's schedule ([below](#the-world-and-its-schedule)), and drawn in the
scene it names (`vfx.scene(lab)`; the client's by default) by every view of it. Particles simulate on the GPU at every compute tier. Writing effects, emitters,
events and modules: [`VFX.md`](VFX.md).

### The post chain — what runs after the world

A view's post chain (`render/post`, its own guide; Unreal's post-processing passes) runs for each view whose show flags
keep post: effects at `CgPostPoint`s, each given the picture so far and answering the picture after it, with the
engine's bloom, tonemapper and looks between them, its last step writing the host's target. The points, in order:
`SURFACES` (the lit opaque scene, before anything translucent), `TRANSLUCENT` (before separate translucency is laid
over), `SCENE` (the linear scene: what draws here blooms), `HDR` (after bloom is taken, before the tonemap), `DISPLAY`
(the final picture). The client's views share `CgPost.client()`; a view of a scene of its own has its own
(`view.post()`). Looks are post volumes, scene components each view blends at its camera.

```java
CgPost.client().settings().bloomIntensity(1.5f);                            // the chain's base: 1 by default, 0 for none
CgPost.Registration fx = CgPost.client().add(CgPostPoint.DISPLAY, (ctx, input) -> ctx.screen(tint).over(input));
fx.close();

// An effect's look for its moment: a volume, blended by priority and distance, weighed over its life
CgPostVolume burst = scene.postVolume(new CgPostSettings().flash(1.5f).bloom(2f).chromatic(1.2f))
        .priority(10).at(x, y, z).radius(24f).blend(16f).spawn();
burst.weight(1f - age / life);
burst.remove();
scene.postVolume(new CgPostSettings().impact(CgImpact.LINES, 1f)).priority(20).spawn();   // an impact frame, everywhere
```

- The looks: flash (exposure in stops), Unreal's vignette (`VignetteIntensity`), colour fringe toward the focus (Unreal's `SceneFringeIntensity`, in percent), impact frames, Unreal 4.21's tonemapper (`tonemap()`, below), and a fade to a
  colour (`fade(0xFF000000, 1f)`, Unreal's camera fade: the composite's last step, in the target's encoding). Flash and
  impact frames are scaled by the player's `FLASHES` comfort setting; a fade is not.
- **Unreal 4.21's tonemapper** over the HDR scene: bloom added, the exposure and vignette, then its colour table (the legacy
  film curve; `CgFilmLut`, built on the GPU only when the film settings move), already in the target's encoding. Off until a
  volume turns it on, so Minecraft's frames stay byte for byte without one:

  ```java
  scene.postVolume(new CgPostSettings().tonemap().filmHeal(0.18f).vignette(0.5f)).spawn();   // a stage's look
  ```

  Unreal 5.1's is `filmic()`: its ACES-fitted film curve (`filmCurve(slope, toe, shoulder, blackClip, whiteClip)`, at
  5.1's defaults) taken `toneCurve(amount)` of the way, blue correction and expand gamut, a display gamma, and 5.1's
  order (exposure, then bloom). At a tone curve of 0 HDR clips at 1 per channel, a game that switched its curve off. A
  volume's weight fades the tonemapper in over the roll to white rather than switching it:

  ```java
  CgPostVolume look = scene.postVolume(new CgPostSettings().filmic().toneCurve(0f).blueCorrection(0f)
          .expandGamut(0f).displayGamma(2.7f)).priority(5).at(x, y, z).radius(24f).blend(8f).spawn();   // around an effect
  ```
- **Unreal's Gaussian bloom**: `gaussianBloom()` draws Unreal's own six layers and setup in place of the engine's (`CgBloom`'s
  layers, fitted to the chain they replaced, on each channel's excess; `bloomExcess()` gives a look that source too): the scene
  halved to a 64th, each layer a Gaussian `bloomSize(layer)` percent of the screen's width times `bloomSizeScale`,
  tinted, summed from the widest in, times `bloom` over six. Under the HDR scene its source is Unreal's bloom setup at
  `bloomThreshold` (-1, the default, blooms the whole scene, as Unreal runs no setup then):

  ```java
  scene.postVolume(new CgPostSettings().gaussianBloom().bloom(1.25f).bloomSizeScale(4f)
          .bloomLayer(1, 0.3f, 0.3466f, 0.3466f, 0.3466f).bloomLayer(6, 64f, 0.0149f, 0.0149f, 0.0149f)).spawn();
  ```

  A post block says the same with `bloom1` to `bloom6` (`{ size, tint }`), `bloom_size_scale` and `bloom_threshold`
  (`CgPostBlock`).
- **Unreal's colour grading**: saturation, contrast, gamma, gain and offset for the whole picture and for its shadows,
  midtones and highlights, the white balance, and the scene tint, graded in ACEScg as Unreal's combined LUT grades
  (`CgColorGrade`). Without the tonemapper the composite grades before the roll to white; with it, the table holds the
  grade. A neutral grade switches the pass off, so a host's pixels stay byte for byte. Each control is its own field:

  ```java
  scene.postVolume(new CgPostSettings()
          .grade(Region.SHADOWS, Control.GAIN, 0.8f, 0.9f, 1.2f, 1f)      // cool shadows
          .grade(Region.GLOBAL, Control.SATURATION, 1f, 1f, 1f, 0.7f)    // the whole picture less saturated
          .whiteBalance(5500f, 0f).tint(0xFFFFF0E0, 1f)).spawn();
  ```

  ```yaml
  post: { shadows: { gain: [0.8, 0.9, 1.2, 1] }, colour: { saturation: [1, 1, 1, 0.7], tint: [1, 0.94, 0.88] } }
  ```
- **An impact frame is a `CgImpactFrame`**: a look from the picture alone (negative, black and white, focus lines over
  it) or a drawn one: two-tone paper, the subject (what the effect glows with, the view's `scene().subject()`) filled in ink,
  focus lines, hatching off its edge, a flash star with a cross, and a jitter that redraws it per beat. `CgImpact`
  names the presets (`SUBJECT`, `HATCHED`, `FOCUS_LINES`, `WHITE`, ...).
- **It plays as beats, not a fade**: `CgImpactSequence` holds each look for whole frames at 24 a second and cuts, and
  gives each beat a seed; an effect sets the look it returns on a volume at full weight. `fadeOut(n)` holds the last
  beat n frames past the end, stepping its amount down. `CgEnergyWave`'s blast (`BLAST_BEATS`) holds at its ignition
  while its beats play and bursts out of the white at full rate, under its flash held at the peak, on a punched-in shot
  that pulls back (`BLAST_RETURN`); `--mode=vfx-blast-flash` shows it.
- **The subject is the effect's own** when the settings name a key (`subject(key)`) and its draws carry it
  (`Draw.subject(key)`; a VFX effect tags its own): no other effect's smoke can hide it. One impact frame shows at a
  time, the heaviest volume's, so one subject does.

```java
static final CgImpactFrame HIT_FRAME = CgImpactFrame.drawn().paper(CgImpactFrame.Tone.DARK).fillSubject(true)
        .star(0.045f).cross(true).jitter(3f).build();
static final CgImpactSequence HIT = CgImpactSequence.at(24f)
        .beat(HIT_FRAME, 2).beat(CgImpact.SUBJECT_INVERTED, 1).beat(CgImpact.FOCUS_LINES, 4).beat(CgImpact.WHITE, 1)
        .build();
settings.subject(key);                                   // once: fill this effect's draws alone
CgImpactFrame look = HIT.look(sinceHit);                 // each tick; null outside it
impact.weight(look != null ? 1f : 0f);
if (look != null) settings.impact(look, HIT.amount(sinceHit), HIT.seed(sinceHit));
```
- A placed volume's focus is where it stands on screen unless `CgPostSettings.focus(x, y)` says otherwise; a volume
  attaches to a socket as any component does, and a prefab's `post:` node spawns one.
- **A mod's effect** is a `CgPostEffect`, `(ctx, input) -> output`: `ctx.screen(material).over(input)` draws a material
  over the picture, `.into(ctx.texture(name, input))` into a texture of its own the chain carries on; `ctx.recording()`
  records anything else. At `SURFACES` and `TRANSLUCENT` it answers its input. `render/post/CLAUDE.md` § *Writing an
  effect* has the rules; `--mode=post-effects` is one at each point.
- **An effect that is only a material** is a `CgPostMaterial` (Unreal's post-process material): its `.shader` drawn over
  the picture at its `Location`, at a weight its shader reads as `POST_WEIGHT` (`env/material/post.glsl`); 0 draws
  nothing.
- **A post material of several steps** draws them in order: each `Step` but the last (`Target RGBA16_FLOAT  Scale 0.5`)
  draws into a texture of its own, that share of the screen, which every step after reads as `CG_STEP(name, uv)`; the
  last draws over the scene. `MATERIAL_FORMAT.md` § 7.1 and `CgPostMaterial`'s javadoc have the example.
- **A cut's crossfade**: `CgPost.client().crossfade(seconds)` on the old shot's last frame holds what that firing
  draws, and the frames after it show it over theirs, fading out linearly on the frame clock, before the HUD.

```java
CgPostMaterial thermal = CgPost.client().material("mymod:shaders/post/thermal.shader", CgPostPoint.DISPLAY);
thermal.weight(0.8f);
thermal.remove();
CgPost.client().crossfade(0.5f);
```

`--mode=post-transitions` is the gate for all three.

**Object record** (`CgInstanceKind.OBJECT`, STD430, 48 floats): `modelMatrix` 0–15, `normalMatrix` 16–31 (the
shader reads its 3×3; 28–29 the light, `CG_OBJECT_LIGHT`; 30 the emission scale less 1, `CG_OBJECT_EMISSION`;
19, 23, 27 and 31 free for a record's writer, `CG_OBJECT_SPARE`, `(0, 0, 0, 1)` from the scene renderer),
`custom0`–`custom3` 32–47. An OBJECT instance carries `(record, material slot)` (`cg_ObjectIds`, `uvec2`): the record
in the firing's table and its material's slot in its shader's arena (`CgMaterialArena`), which the frame builder writes;
a draw of its own records reads identity ids, `(i, 0)`.

**A draw outside the world** — a preview, a thumbnail, a harness scene — is a raster pass of a recording of your own,
seen through a `CgCamera`, executed now:

```java
CgCamera camera = CgCamera.perspective(60f, w / (float) h, 0.05f, 100f).lookAt(eye, target).time(CgFrameClock.seconds());
CgRecording rec = new CgRecording();
CgRasterPass pass = rec.raster("preview")
        .color(picture, CgLoad.CLEAR)
        .depth(depth, CgLoad.CLEAR_DEPTH, CgDepthAccess.WRITE)
        .camera(camera);
pass.draw(mesh, material).transform(model).customData(0, r, g, b, 1f);   // the engine writes the record
pass.end();
CgRenderer.executeNow(rec);
```

## The world and its schedule

Everything that runs once a frame, in order, is a **tick function** in a **group** of a `CgWorld`'s schedule
(`com.crystalgraphics.frame`). The client's world is `CgWorld.client()`; the client scene's renderer runs it once a
frame, in two parts:

| Part | Where | Groups |
|---|---|---|
| `WORLD_BEGIN` | the host's camera setup (`CgWorldBegin.fire`), before it takes this frame's camera and FOV | `BEGIN` through `SHAKE` |
| the first view's opaque callback of the frame | before any stage records | `LATE_ATTACH`, `SUBMIT` |

So a shake an effect starts this frame moves this frame's camera, terrain included, and a kick lands on its beat. The
first part sees last frame's camera with this frame's partial tick, since the host has not taken this one yet.

```java
CgWorld world = CgWorld.client();
CgTickFunction spawn = world.schedule().add(CgTickGroup.PLAYS, "mymod:spawn", dt -> spawnWaves(dt));
world.schedule().add(CgTickGroup.EFFECTS, "mymod:trail", dt -> moveTrail(dt))
        .after(spawn)                 // runs after spawn, in the later of the two groups
        .whilePaused(true);           // by default a function is skipped while the game is paused
spawn.close();                        // removes it
```

A function that needs state and a lifetime is a `CgWorldSubsystem`, added with `world.add(...)`; it registers its
functions in `initialize()` and closes them in `deinitialize()`:

```java
final class Cutscenes extends CgWorldSubsystem {
    private CgTickFunction evaluate;
    @Override protected void initialize() {
        evaluate = world().schedule().add(CgTickGroup.SEQUENCES, "mymod:cutscenes", this::evaluate);
    }
    @Override protected void deinitialize() { evaluate.close(); }
    private void evaluate(float dt) { /* ... */ }
}
```

- **Groups** run in order. Each frame: `BEGIN, PLAYS, SEQUENCES, POSE, ATTACH, CAMERA, SCALABILITY, EFFECTS, SHAKE,
  LATE_ATTACH, SUBMIT`; a play queued in `SEQUENCES` starts the same frame, in `EFFECTS`. Each game tick, at the
  host's 20 Hz (`world.tick()`): `NET_IN, GAMEPLAY, AUTHORITY, NET_OUT`, with `dt` on the tick clock.
- **A server has a world too**, `CgWorld.serverWorld()`, ticked by its server and ended with the session. It runs only
  the tick groups, and only functions that say `.onServer(true)`:

  ```java
  CgWorld.serverWorld().schedule().add(CgTickGroup.AUTHORITY, "mymod:referee", dt -> referee.tick(dt)).onServer(true);
  ```

  A sequencer or a cue manager added to it evaluates in `AUTHORITY`, headless.
- **Order within a group** follows prerequisites, then name. Never registration order, so a name is
  `"<mod>:<function>"` and unique. A prerequisite in a later group moves the function there (Unreal's tick demotion); a
  cycle is logged and ignored.
- **`dt`** is the seconds since the function last ran (0 on the first run), on the world's time: `CgFrameClock`'s
  step each frame held between 0.0005 and 0.4 s, as Unreal's `FixupDeltaSeconds`, so a stall reaches every function
  as one slow frame. `.interval(s)` runs it
  at most every `s` seconds.
- **A function that throws is disabled** for that world and logged once with its name; the rest run.
- `.onServer(true)` runs it in a dedicated server's world (`new CgWorld(true)`), which skips every other function.
- Each group is a trace zone `frame.<group>`, with a zone per function inside.
- **A frame whose camera hook never ran** (a node with no hook, a mod rendering frames of its own) runs both parts at
  the stage, counted as `frame.begin-late`. A host with no camera at all, the harness, says so with
  `CgWorldBegin.atStage()`, and is not counted.
- **A world of your own** runs every group with `frame(view)`; the client world's split is `begin(view, frame)` then
  `frame(view, frame)`.

Easy to get wrong: `effectiveGroup()` is valid only after the schedule has run; a stage renderer
(`CgRenderStage`) is still the way to draw, a tick function only precaches and submits.

## Core Framework Systems

### Targets

There are no framebuffers. A target is textures of yours a pass draws into — a colour, a depth, or both of one size —
or a host's framebuffer, named once (`CgExternalTarget.host(fbo, w, h)`).

```java
CgTexture2D colour = CgTextures.of("mymod.view", CgTextureDesc.of(w, h, CgFormat.RGBA16_FLOAT));
CgTexture2D depth = CgTextures.of("mymod.view.depth", CgTextureDesc.of(w, h, CgFormat.DEPTH32_FLOAT));
CgExternalTarget view = CgTextures.target("mymod.view", colour, depth);   // make again after a resize
try (CgExecutor.Into ignored = CgExecutor.into(view)) {   // the current target of what executes
    stage.fire();
}
CgRenderer.clear(view, true, 0f, 0f, 0f, 1f, true, 0.0, false, 0);      // outside a graph; in one, a pass's CgLoad
colour.release();
depth.release();
```

- A graph imports one as any texture of its own: `CgGraphTexture.imported("view", view)`.
- A made texture is drawable and writable by a kernel wherever its format allows; nothing marks it a target.
- Read one back by its texture (`CgReadback.texture`, `rec.readback`), never by a framebuffer.

**Package guides**: `api/texture/CLAUDE.md` · `gpu/resource/CLAUDE.md`

### Textures

```java
CgTexture2D tex    = CgTextures.of("mymod:textures/foo.png");                  // shared, lazy; foo.yaml says how it loads
CgTexture2DArray f = CgTextures.frames("mymod:textures/fx/f_%d.png", 4);       // f_0 to f_3, a layer each
CgTexture2D hdr    = CgTextures.of("mymod.hdr", CgTextureDesc.of(512, 512, CgFormat.RGBA16_FLOAT));   // made, yours
CgTexture2D tiles  = CgTextures.of("mymod.tiles", CgTextureDesc.of(64, 64, CgFormat.RGBA8_UNORM)).sampler(CgSampler.NEAREST_CLAMP);
CgTexture3D noise  = CgTextures.volume("mymod.noise", CgTextureDesc.volume(64, 64, 64, CgFormat.R8_UNORM).withMips());
hdr.release();
```

Every texture type is made, filled and deleted from any thread, and takes its bytes from an upload lease a worker
wrote (§ *Async*).

- **A texture from files loads at its first use**: its size, its id, a bind or a write decode it on the thread that
  asks, and a bind uploads it. So a constant in common code costs a dedicated server nothing.
- **`CgTextures` is the front door for every texture**: `of` (2D), `frames` (2D array), `volume` (3D), `cube` (six
  faces, stacked in one `w x 6w` image with +X at the top, or six files). Each takes paths for a texture from files,
  or a name and a `CgTextureDesc` (`of`, `array`, `volume`, `cube`) for an empty one of your own, which you write and
  `release()`. A description of the wrong kind throws.
- **A file loads as its settings file says** (`gpu/resource/CgTextureSettings`: `noise.png`'s `noise.yaml` —
  `colour`, `mips`, `sampler`, `cube`), and plain without one: linear 8-bit colour, one level, bilinear and clamped.
  Code that loads a file its own way passes settings: `CgTexture2D.create(path, CgTextureSettings.PLAIN.withMips(true))`.
- **No factory takes a sampler.** A file's texture is shared by every caller of its path, so its sampling is its
  settings'; a made one samples bilinear (trilinear across levels, nearest for an integer format) unless its maker
  says `.sampler(...)`. Anything else is the binding's (below).
- **A `.hdr` is float colour** (Radiance RGBE, linear past 1, `util/io/CgRadianceHdr`), uploaded as half floats.
- **An `.exr` is half floats kept bit for bit** (uncompressed single-part scanline OpenEXR, `util/io/CgOpenExr`):
  signed values and alpha survive, which a vertex animation texture's offsets need. A compressed, tiled or non-HALF
  image fails at load naming the file and the reason.
- **A material's textures are made as their `texture` asset says** (`CgMaterialRegistry.texture`, `looks.md`
  § Texture): sRGB unless `colour: linear`, mips unless `mips: false`, `cube: true` stacked faces, and
  `sampler: { filter: bilinear, wrap: clamp }` its own filter and wrap (Unreal's `Filter`, `AddressX`/`AddressY`;
  trilinear and repeated without one or without its `wrap`, as Unreal's `TA_Wrap`), which a binding's `sampler` replaces. `compression` picks no format yet: every
  image loads uncompressed.
- **`create` is cached by the paths and the settings.** To sample one image two ways, load it once and give a
  binding a `CgSampler` (below).
- **A file that will not load** is logged and drawn as the 8x8 checkerboard (`CgTexture2D.missing()`), a missing
  array layer as clear; `isMissing()` says so. An array's images of different sizes are each centred on a layer the
  largest one's size.

**A sampler per binding** (`CgSampler`, Unreal's shared sampler source): a binding samples its texture through a
sampler of its own, in place of the texture's filter and wrap, so one upload is clamped by one draw and tiled by
another. GL 3.3's sampler objects, one per distinct sampler for the session; Vulkan's natively.

```java
static final CgTexture2D NOISE = CgTextures.of("mymod:textures/fx/noise.png");
instance.sampler("_Mask", 0, NOISE, CgSampler.BILINEAR_CLAMP);
other.sampler("_Scroll", 0, NOISE, CgSampler.TRILINEAR_WRAP);
CgSampler strip = CgSampler.builder().filter(CgSampler.Filter.TRILINEAR)
        .address(CgSampler.Address.WRAP, CgSampler.Address.CLAMP).anisotropy(8).build();
```

- A binding with none samples as the texture's own `sampler()` says. On a texture with no mips a filter samples its base level.
- Anisotropy is clamped to the device's most. A raw `CgShader`'s bindings take no sampler: a material's do.
- Each execution unbinds what it bound, so a sampler never reaches the host's textures. `--mode=sampler-binding`
  is the gate.

**Cooked textures** (`.cgtex`, `util/io/CgCookedTexture`): BC7 with every mip, cooked once from PNG, so a load reads
blocks and encodes nothing (Unreal's compression settings). A path ending in `.cgtex` loads through the same calls.

```java
static final CgTexture2D SMOKE = CgTextures.of("mymod:cooked/fx/smoke.cgtex");
```

```bash
# CrystalGraphics' task, Windows: every PNG under from, mirrored as .cgtex under to
./gradlew cookTextures -Pcook.from=<mod>/src/main/resources/assets/mymod/textures -Pcook.to=<...>/assets/mymod/cooked
```

- The file decides the format and the levels; its settings, the sampling. Settings' mips are never generated over
  the cooked chain.
- `CgCapabilities.bc7()` (GL 4.2, `ARB_texture_compression_bptc`, or a Vulkan device created with
  `textureCompressionBC`) uploads the blocks as they are; without it (macOS's 4.1) they are decoded to RGBA8 as the
  texture loads, on the loading thread. `-Dcrystalgraphics.texture.bc7=false` forces the decode.
- sRGB by default; a sidecar `<image>.texture.yaml` beside the PNG says `colour: linear`, `mips: false` or
  `compression: none` (no `.cgtex`: load the PNG).
- The cook runs texconv (DirectXTex, MIT), fetched once and pinned. It encodes on the GPU: the 154-texture kit in 6 s,
  32 MB. `-Pcook.cpu` uses its CPU encoder, minutes long and on every core. Mips are 2x2 averages of colour and alpha
  apart, as GL's and Unreal's.
- `--mode=cooked-texture` is the gate: blocks on `gl` and `vulkan`, the decode on `mac41`.

`CgSampler` — how a texture is sampled: filter, address per axis, compare, anisotropy. `CgTextureSettings` — a file's settings. `CgTextureType` — the GL format enum frame buffers' slots still use; new code names a `CgFormat`. Concrete impls: `CgTexture2D`, `CgTexture2DArray`, `CgTexture3D`, `CgTextureCubemap`.

**Package guides**: `api/texture/CLAUDE.md` · `gpu/resource/CLAUDE.md`

### Meshes

**A mesh is data** (`api/mesh/CgMesh`): built and edited on any thread, with no GPU in it. The graph and the world
renderer draw it from `render/mesh/CgMeshStore`, which keeps every mesh's copy in one pool per vertex format (one vertex
buffer and one index buffer, grown by copy), uploads what changed in a frame's prologue, and draws with each draw's bases
in the call, the vertex stage pulling its vertices from the format's words with no vertex input. Where
`CgCapabilities.multiDraw()` holds, a run of draws sharing a pipeline, bindings and a vertex format is one multi-draw call
(`render/graph/CLAUDE.md`, *Multi-draw*). A mesh drawn without being placed in the prologue throws.

```java
CgMesh tri = CgMesh.build(CgVertexFormat.SPATIAL, m -> {
    int a = m.vertex().position(0, 0, 0).normal(0, 1, 0).uv(0, 0).end();
    int b = m.vertex().position(1, 0, 0).normal(0, 1, 0).uv(1, 0).end();
    int c = m.vertex().position(0, 0, 1).normal(0, 1, 0).uv(0, 1).end();
    m.triangle(a, b, c);
});
CgMesh ball = CgMeshShapes.sphere(24, 32);              // shared: one per format and size
CgScene.client().once().mesh(ball, material).at(x, y, z).add();
ball.release();                                          // own meshes only; the GPU copy goes once frames retire

// Rewritten every frame: on the frame ring, nothing to release; reserve() keeps its edits from allocating.
// The GPU reads the ring more slowly than a pool, so a mesh drawn many times a frame stays DYNAMIC.
CgMesh trail = CgMesh.build(CgVertexFormat.SPATIAL, CgMesh.Usage.FRAME, m -> {});
trail.reserve(2 * maxPoints, 0);
trail.edit(points, Trail::write);                        // each frame, before it draws

// No vertex data: a material's vertex() (VertexFactory Procedural) places each vertex from CG_VERTEX_ID
CgMesh sparks = CgMesh.quads(1024);                      // corner CG_VERTEX_ID & 3, quad CG_VERTEX_ID >> 2
CgMesh bolt = CgMesh.vertices(64, CgMeshTopology.TRIANGLE_STRIP);

// From a file: every OBJ material group and glTF primitive is a submesh, with the material it names
CgMeshLoader.Model ship = CgMeshLoader.model("mymod:models/ship.glb", CgVertexFormat.SPATIAL);
CgMeshComponent drawn = CgScene.client().mesh(ship.mesh(), materialNamed(ship.material(0)))
        .materials(i -> materialNamed(ship.material(i)))          // a material per submesh
        .at(x, y, z).spawn();
```

**Package guides**: `api/mesh/CLAUDE.md` · `render/CLAUDE.md` (`mesh/`)

### Vertex Formats

`CgVertexFormat.SPATIAL` — every mesh a material draws, Unreal's local vertex factory in 40 bytes: `cg_Position` (3 floats), `cg_Normal` (snorm16, read as `vec3`), `cg_Color` (4 bytes), `cg_TexCoord0` to `cg_TexCoord3` (halves; a set not written repeats the one before). One format, so one pool and one VAO serve every mesh. It is the format `CgMeshShapes` builds when asked for none and `CgMeshLoader.load(path)` loads into, glTF's `COLOR_0` and `TEXCOORD_1` to `TEXCOORD_3` included. Two formats with identical attribute lists are value-equal.

```java
CgMesh tinted = CgMesh.build(CgVertexFormat.SPATIAL, m ->
        m.vertex().position(0, 0, 0).normal(0, 1, 0).uv(0, 0).color(0xFFFF8000).uv1(0.5f, 0.5f).end());
CgMesh plain = CgMesh.build(CgVertexFormat.SPATIAL, m ->
        m.vertex().position(0, 0, 0).normal(0, 1, 0).uv(0, 0).end());              // white, uv1 = uv
```

- Read its bytes through `CgVertexAttribute.read`, never `getFloat`: the normal and UVs are packed.
- **A skinned mesh** is `CgVertexFormat.SKINNED`: `SPATIAL`, then four bone indices and four weights a vertex, written
  with `CgMeshWriter.bone(index, weight)`; `SKINNED_WIDE` past 256 bones. Drawn with `.bones(base)` from a palette
  `CgBonePalettes.write` answered this frame, by any material on the `Mesh` factory, in its skinned variant. Loading, building
  and drawing one: [`vfx/prefabs.md`](vfx/prefabs.md) § *Skinned meshes*.
- UVs are halves: steps of 1/2048 below 1, 1/16 at 64.

**Per-instance data is never a vertex attribute**: it is an engine buffer's record (`CgInstanceKind` -- `OBJECT`, `QUAD`, `CURVE`), read through `CG_INSTANCE_ID`.

**Package guides**: `api/vertex/CLAUDE.md`

### Shader Buffers

A material reads buffers it declares: `Buffers { }` in its source, bound by name with `material.buffer(name, buffer)`
(`SHADERS.md` § *Reading a kernel's buffers*), or an engine buffer its factory or primitive binds
(`EngineBuffers { <token> }`, `CgEngineBufferRegistry`). Nothing is
injected into a shader at runtime: what a program reads is in its source, so it is compiled and reflected once.

```java
// sparks.shader, at material scope:
//   struct Spark { vec4 positionLife; vec4 velocitySeed; };
//   Buffers { SPARKS ("Sparks", Spark, readonly) }
static final CgBufferLayout SPARK = CgBufferLayout.std430("Spark").vec4("positionLife").vec4("velocitySeed").build();

// Rewritten every frame: uploaded into this frame's memory
CgGraphBuffer sparks = rec.upload("mymod.sparks", SPARK, n, records -> {
    for (Spark s : live) records.next().vec4("positionLife", s.x, s.y, s.z, s.life).vec4("velocitySeed", s.vx, s.vy, s.vz, s.seed);
});
sparkMaterial.buffer("SPARKS", sparks);

// Kept across frames: written when it changes, from any thread
CgBuffer heights = CgBuffers.create("mymod.heights", HEIGHT, cells);
heights.write(0, cells, records -> { for (float h : field) records.next().float_("height", h); });
pass.dispatch(kernel, cells).bind("HEIGHTS", heights);
```

**Two kinds, by lifetime.** A buffer rewritten every frame is uploaded into the frame (`rec.upload`): it allocates
nothing once warm. A `CgBuffer` is kept until released; a write of some records keeps the rest and lands before the
next frame. Either is bound by name, and a `CgBuffer`'s layout is checked against the shader's struct, field by field
(`api/buffer/CLAUDE.md`).

The engine's own blocks (`CgViewBlock`, `CgEnvironmentBlock`, `CgObjectDataBuffer`) are declared in `cg_env.glsl` and wired automatically: never declare them again.

**Package guides**: `api/buffer/CLAUDE.md` · `gpu/resource/CLAUDE.md`

## Async: off the render thread, and beside the frame

GPU work only. CPU work beside the game (a simulation, a search, a parse) handed back to its thread is `CgJob`:
[`JOBS.md`](JOBS.md).

Two kinds, independent of each other:

- **Off the render thread**: the CPU's work (recording, building, decoding, writing bytes) on any thread, leaving the
  render thread only the device calls.
- **Beside the frame's queue**: GPU work on another Vulkan queue (compute, transfer) while the frame draws. GL has one
  queue and runs the same work in order, with the same result.

### What runs where

| Work | Any thread | The render thread | On Vulkan, beside the frame |
|---|---|---|---|
| A frame: `CgRecording` recorded, `CgFrameBuilder` built | yes: one thread per recording at a time, one builder per thread | `CgExecutor.execute` | — |
| Meshes (`CgMesh`): build, edit, release | yes | the store places them and copies their bytes into its pools before the first pass | the copies, on the transfer queue |
| Textures (2D, arrays, 3D, cubemaps): make, fill, grow, delete | yes, through each texture's `CgDeferral` | what was queued lands before the next frame executes | a copy into a texture nothing else has used yet, and a whole upload of 256 KB or more into one the frame has used, on the transfer queue |
| Shader buffers, `RETAINED`: make, write, delete | yes, through each buffer's `CgDeferral` | the upload lands (`glBufferSubData`) before the next frame executes | — (its memory is host-visible: landing is a CPU copy) |
| Shader buffers, `FRAME` | no | written and uploaded by the frame that reads them | — |
| Glyphs | every glyph (bitmap, MSDF field, shadow cell) on the font registry's workers: a new glyph draws a frame or more late | finished glyphs land in the atlas here, a budget of them a frame | a new page's copy, on the transfer queue |
| Compute passes | recorded with the frame | executed with it | an `async()` pass, on the compute queue |
| Readbacks | `CgRecording.readback`, recorded with the frame | `CgReadback` asked for here; every sink runs here, frames later | — |
| `.shader` and `.compute` files | parsed on any thread | — | — |
| Shader compiles | Vulkan: shaderc on a worker where the host turned on `compileInBackground()` | GL: the driver, at the first draw, or started by `precache()`; Vulkan: modules and pipelines | — |
| Framebuffers, materials' programs, kernels' programs | no | yes | — |

### Objects from any thread: `CgDeferral`

A texture or a `RETAINED` shader buffer takes the same calls on any thread. Where the device may not be driven (a
worker, or inside a recording), its work queues, in order, and the executor lands every object's queue before the next
frame executes (`CgDeferral.applyAll`).

```java
// On a worker: made, filled and handed over; drawn by the next frame that executes
CgTexture2D noise = CgTextures.of("mymod.noise", CgTextureDesc.of(256, 256, CgFormat.RGBA8_UNORM));
noise.uploadRegion(0, 0, 0, 256, 256, pixels, GL_RGBA, GL_UNSIGNED_BYTE);   // pixels copied into a lease here

CgBuffer table = CgBuffers.create("mymod.heights", HEIGHT, cells);
table.write(0, cells, records -> { /* ... records ... */ });
```

- **An id is 0 until the work lands.** A texture's `getId()` and a buffer's `bufferId()` land what is queued first, so
  ask on the render thread outside a recording.
- **One owner at a time**: an object's work is asked for from one thread at once.
- **A task that throws is logged and dropped**; the rest of the object's queue still runs.
- `CgTexture2DArray` takes no lease: its CPU mirror needs a source it can read.

### Upload leases: the bytes written once

`CgUploads.lease(bytes)` is memory the GPU copies from, written by whoever makes the bytes; a texture lands it with no
further CPU copy. Passing a `ByteBuffer` instead copies it into a lease on the calling thread.

```java
CgUploadLease lease = CgUploads.lease(4 * w * h);                       // any thread
decoder.decodeInto(lease.bytes());                                       // write exactly size() bytes
texture.uploadRegion(0, x, y, w, h, lease, GL_RGBA, GL_UNSIGNED_BYTE);  // handed to one upload

cube.uploadFace(CgTextureCubemap.POSITIVE_Y, 0, 0, 0, size, size, CgUploads.lease(face.remaining()).put(face),
        GL_RGBA, GL_UNSIGNED_BYTE);
```

| Tier | Where | What landing costs |
|---|---|---|
| `UNPACK` | a persistently mapped unpack buffer, where the context has persistent mapping (every desktop driver) | GL copies it by DMA: 72 MB with no GPU hitch on NVIDIA, 1.5-3 ms of render thread. Vulkan records a device copy from it |
| `DIRECT` | pooled direct memory: macOS's 4.1, a 3.3 context, an upload that converts its format, or a shader buffer's | the driver copies it at the call: the landing frame pays 17-22 ms of GPU per 72 MB on GL |

- Hand a lease to exactly one upload, or `release()` it: one never handed over keeps its block from being reused.
- Its bytes are write-only (unpack memory is slow to read, and the GPU may be reading it already).
- Land it while the context it was leased in is current.

### Vulkan's transfer queue

Where the device has a queue family that only copies, these copies run on it while the frame draws:

- **a copy into a texture only the transfer queue has used**: every new texture's first uploads, glyph pages' growth
  included;
- **the mesh store's copies into its pools**, between `CgCommandList.beginTransfer` and `endTransfer`.

Any other copy into a texture runs on the frame's queue. Copies there one after another share one barrier on each side,
and one call where they share a source and a texture: a burst of glyph cells is a few calls behind one pair of
barriers, not a pair each.

The owned device takes a transfer-only family (family 1 on NVIDIA); Minecraft 26.2 and 26.3's device lends us the
transfer queue Minecraft creates and never uses. The frame's queue waits for a batch at its next pass, compute pass or
async section, at the first work touching an image or buffer the batch wrote, or at the frame's end; mipmaps asked of
such a texture meanwhile are generated after that wait. `-Dcrystalgraphics.vulkan.transfer=false` keeps every copy on
the frame's queue.

A copy of your own goes there through the bracket:

```java
CgCommandList list = CgRHI.get().encoder();
list.beginTransfer();
try {
    list.copyBuffer(from, 0, to, 0, size);   // and more
} finally {
    list.endTransfer();
}
```

- It may not read what the frame's queue writes, nor write what a frame in flight reads.
- One bracket's copies are not ordered among themselves; the next bracket's come after them.
- Copies only: a draw, a dispatch, async work, a host section's end or the frame's end inside it throws.

### Async compute

`CgComputePass.async()` runs a pass on the device's compute queue (`CgCapabilities.asyncCompute()`: the owned Vulkan
device), beside the drawing between it and its first reader, which waits for it. Everywhere else it runs in order,
Minecraft's device included (below). `docs/SHADERS.md` § *Beside the drawing* says which passes to mark.

```java
CgComputePass step = recording.compute("sparks.step").async();
step.dispatch(simulate, capacity).bind("IN", sparks).bind("OUT", sparks);
step.end();
```

- `-Dcrystalgraphics.vulkan.asyncCompute=false|graphics` runs it in order, or on a second queue of the frame's family;
  `-Dcrystalgraphics.graph.asyncAll=true` sends every pass that can go async.

#### On Minecraft's device: in order, for now

Off by default on a hosted device; `-Dcrystalgraphics.vulkan.asyncCompute=true` turns it back on, and then an async
pass may not touch Minecraft's own textures (its main target, the lightmap): it throws.

**Why off.** Minecraft submits once a frame, at its end, and our work reaches the GPU only inside that submit. An
async pass waits for the work recorded before it (the step reads this frame's particle uploads), so it can start only
once Minecraft's whole frame has run; its reader then waits inside the next frame's submit, and that wait holds back
the whole submit, Minecraft's own work included. Nothing overlaps: frame, async pass, frame. In the blasts scene on
26.2 that was 5 ms a frame (16.97 ms with it, 12.06 without), all of it a GPU wait in Minecraft's present. The owned
device submits mid-frame, so there the same pass does overlap.

**What would bring it back.** Two changes together, so the pass never waits on Minecraft's submit:

- Its inputs reach the GPU without the main queue: through the transfer queue, which we submit on our own timeline,
  or from the previous frame. It can then start as soon as it is recorded, beside the frame's drawing.
- Its reader takes the result a frame later (the graph already carries async waits into later executions), so the
  wait lands in a submit the pass has already finished by. The cost is a frame of latency on what it computes.

**When it is worth it.** Only for a large compute pass in a GPU-bound frame. The blasts scene's async pass, the
particle step, is 0.03 to 0.2 ms of GPU, and the frame is CPU-bound (9.87 ms a frame, 2.08 of GPU), so a perfect
overlap would save nothing.

### Readbacks

Nothing reads the GPU back with a stall: a readback copies into memory the CPU maps, and its sink runs on the render
thread once the frame ring has retired the frame it was issued in, about three frames later. Nothing is queried per
readback: a fence query or a map waits for a threaded driver to drain its queue.

```java
CgReadback.buffer(counts, 0, 4, data -> alive = data.getInt(0));                     // render thread
recording.readback(voxels, 0, 0, 0, 40, 128, 96, 2, data -> check(data));            // in a frame graph, ordered
CgReadback.texture(picture, 0, 0, 0, w, h, data -> save(data));                       // a texture of yours, outside a graph
```

- The data is valid only inside the sink, in native order: copy out what you keep.
- On Vulkan, buffers read back are in memory the CPU caches (a `READ` usage hint, or `GL_MAP_READ_BIT` storage).

### What stays synchronous, and why

| Stays | Why (`render-async-uploads` §4) |
|---|---|
| GL's copies run on the render thread's one context | a second context saved the render thread 1-2.5 ms per 72 MB; decided against (2026-10-05) |
| Copies into a texture the frame's queue already uses (a glyph page filling) | at most 0.01 ms a frame, and a transfer copy would need two cross-queue waits |
| Readback copies, on the frame's queue | at most 0.3 ms a frame, for a debug view |
| `FRAME` shader buffers | written by the frame that reads them, by definition |
| A shader variant's compile, at its first draw: 7-110 ms on GL | `render-shader-compile`, proposed. Meanwhile `CgMaterial.precache()` and `CgKernel.precache()` start one early |
| Framebuffers and programs: made on the render thread | — |

Measured by: `deferral.apply`, the workers' `upload.lease-copy`, and the GPU zones `upload.deferred` and `upload.meshes`
(`crystalgraphics.gl.detail`); `--mode=upload-stress` bursts textures from workers and from the render thread, and
`--mode=async-compute` times compute beside drawing.

## Infrastructure

### Capabilities

`CgCapabilities.detect()` — the installed device's, cached until a new one: materials compile to one target, GLSL 4.50 (`CgGlslWriter.VERSION`). It answers `shaderBufferPath()` (GL 4.3 or ARB storage blocks, forceable with `-Dcrystalgraphics.shaderBuffer.tier=<path>`; the TBO path is detected and unhooked, `docs/TBO_PATH.md`), `vertexStreamTier()` (persistent or mapped ring, see `gpu/resource/CLAUDE.md`), `isCopyImageSubDataSupported()`, the limits (`getMaxDrawBuffers()`, `getMaxTextureUnits()`, …). For compute and GPU-driven draws it answers what a consumer needs — `compute()`, `storageImages()`, `subgroups()`, `floatAtomics()`, `drawIndirect()`, `multiDrawIndirect()`, `indirectCount()`, `feedbackCount()`, `asyncCompute()`, `bindless()`, `multiDraw()` (whether the mesh store joins draws; `-Dcrystalgraphics.mesh.multiDraw=false` turns it off) — each joined from a core version, its ARB extension and, on Vulkan, the device; and `computeTier()` (`V` · `G43` · `G40` · `G33` · `CPU`), forceable with `-Dcrystalgraphics.compute.tier=<tier>`, which throws naming what a context lacks.

**`CgGpuReport`** is the full answer, for diagnosis rather than decisions: every feature a compute or draw tier is chosen
from (`core`, the extension that gives it, or `no`) and the limits that bound it, from the driver on GL and from
`CgRHI.describe` on the Vulkan device. Each context logs it once as `[crystalgraphics] gpu …`, `prodSmoke`
gathers every client's into `build/prodSmoke/gpu-report.txt`, and the harness's `--mode=capability-report` prints it
as a table.


### Render State

Pre-defined constants cover the common cases:

```java
CgRenderState.DEFAULT          // blend OFF, depth TEST_WRITE, cull BACK, stencil DISABLED
CgDepthState.TEST_WRITE        // depth test LEQUAL + depth write ON
CgDepthState.TEST_ONLY         // depth test LEQUAL + depth write OFF
CgBlendState.ALPHA             // SRC_ALPHA / ONE_MINUS_SRC_ALPHA
CgBlendState.ADDITIVE          // SRC_ALPHA / ONE: adds nothing where alpha is 0
CgCullState.BACK               // GL_BACK face culling
```

`state.apply()` / `state.clear()` — always bracket render work to prevent GL state leaks.

A material drawn under another blend, cull, depth write or clip than its shader's is a `CgMaterialState`
(`CgMaterial.load(path, state)`): [`SHADERS.md`](SHADERS.md) § *A material's state*.

**Package guide**: `api/state/CLAUDE.md`

### The canvas — 2D on a GUI stage or into a texture

Everything 2D draws into a `CgCanvas` (Skia's canvas): boxes, images, paths, splines, triangles and text, under a
transform, opacity and clip stack, in paint order. A GUI stage's frame hands it out; nothing to begin, end or delete.

```java
CgRenderStage.HUD.register(CgRenderStage.SCREEN_WIDGETS, frame -> {
    CgCanvas canvas = frame.canvas();                                      // window pixels; scaled(): the GUI's
    canvas.box(8, 8, 160, 32).fill(0xC0101418).radius(6).border(1, 0x30FFFFFF).draw();
    canvas.text(LABEL, 16, 14);
});

CgCanvas mine = new CgCanvas();                                            // into a texture of your own
mine.begin(recording, target, CgLoad.CLEAR, CgCamera.screen(w, h), 1f);
mine.image(icon, 0, 0, w, h);
mine.end();
```

- Paints are values (`PAINT.md`): colours, gradients, brushes and sprite sheets, grids, glass looks.
- A world stage has no canvas: what stands in the world is a scene component (`scene.canvas(...)`, `scene.text(...)`).
- The whole guide, for consumers: **[`UI.md`](UI.md)**. Package guides: `api/canvas`, `render/ui/CLAUDE.md`.

### Font/Text System

- **Canonical docs**: `docs/font/README.md` (entry point) · `docs/font/api-guide.md` (usage) · `docs/font/architecture.md` (package boundaries)
- **Public entry points**: `api/font/` · `api/text/`
- **Internal**: `text/layout/` · `text/cache/` · `text/atlas/` · `text/msdf/` · `text/render/` · `text/font/` (font files without natives: `.ttc` faces, names, coverage; the per-script fallback tables)
- **This jar ships two fonts**:
  - `crystalgraphics:ui/fonts/Minecraft.otf` and its bold, `Minecraft-Bold.otf` (the family `Minecraft` in a CrystalGUI `font-family`), Minecraft's letters at its own spacing, sharp at multiples of 10 px;
  - `crystalgraphics:ui/fonts/emoji/Twemoji.ttf` (the family `Twemoji`), Twemoji 17's emoji in their own colours (`CgColorGlyphs`), made by `tools/fonts/twemoji_font.py`. `CgSystemFonts.fallback` draws every emoji a family lacks in it, before any installed font, on every platform; a family naming an installed emoji font draws its emoji there.
- Text a caller's own fonts cannot draw falls back to the installed ones through `CgSystemFonts` / `CgFontFamily.withFallback`; tests read `core/src/test/resources/fonts/`.

Do not rely on older font/text notes outside the `docs/font/` set — that is the current source of truth.

---

### Resource I/O — `CgIO` and `CgTextureIO`

#### `CgIO` — Universal Resource Loader

`util/io/CgIO` is the single entry point for loading any text-based asset (shaders, config). Every part of the engine that reads a file calls it. It resolves paths through a waterfall:

| Priority | Strategy | Condition |
|---|---|---|
| 0 | Absolute filesystem path | Path is an absolute file |
| 1 | Filesystem override roots, in order | `crystalgraphics.resourceOverrideDirs`, then a dev run's own source resource folders (`CgDevResourceRoots`); none in production |
| 2 | Minecraft resource manager | `IResourceManager` available (in-game) |
| 3 | Classpath | Final fallback (always works in harness + tests) |

A namespaced path stays inside its namespace: one whose `..` climbs out answers `null`, and a mounted folder gives
only the files it holds.

**A CrystalGUI editor project's files are read by its name with an `@`**, `@orrery:ui/styles/orrery.css`, wherever
the project is served: single player, a server, the harness. The folder is its `src/main/resources`, mounted under
`CgIO.projectNamespace(id)`. No mod can have such a name, and nothing else answers for one: no resource pack, no
classpath. Everything that takes a path takes it, its materials and emoji packs included.

```java
CgIO.loadSource("@orrery:data/planets.json");          // as the file was last saved, or null
CgIO.mount(CgIO.projectNamespace("orrery"), folder);   // what serving a project does: a tool with a folder can too
CgIO.unmount("@orrery");                               // its assets are dropped, and its files unwatched
```

A web address or a file that came from a server can't name one, so a server never reads a player's own project.

**Accepted path formats** — all normalized to `/assets/{domain}/{rest}` internally:

```
mymod:shaders/terrain.shader         → /assets/mymod/shaders/terrain.shader
crystalgraphics:shaders/lib/math.glsl → /assets/crystalgraphics/shaders/lib/math.glsl
/assets/mymod/shaders/foo.vert       → unchanged
shader/foo.vert                      → /assets/crystalgraphics/shader/foo.vert  (default domain)
```

Key methods:
- `CgIO.loadSource(path)` — returns UTF-8 string or `null` on failure (used by shader preprocessor, material loader)
- `CgIO.openStream(path)` — returns raw `InputStream` or `null`
- `CgIO.normalizePath(path)` — path normalization only, no I/O
- `CgIO.toResourceLocation(path)` — converts any supported format to MC `ResourceLocation`
- `CgIO.recordReads()` — a scope recording every asset path the thread reads, for a loader to know what it compiled from

#### Hot reload

In every dev run, with nothing to set up, an asset edited in its source folder is drawn with at the next frame.
`CgIO`'s override roots default to the run's own source resource folders: `CgDevResourceRoots` reads the folders the
launcher passed (ModDevGradle's `fml.modFolders`, Forge's `MOD_CLASSES`, Loom's `fabric.classPathGroups`, the
classpath), every mod's, and maps each `build/resources/<set>` to `src/<set>/resources`. A folder with no such
source, holding a namespace none of the sources does, is a root itself, after them: rebuilding that mod's resources
reloads them. A production client
loads mods from jars, so it has none. `CgHotReload` watches each root's `assets/` and hands each saved file to `CgAssetReloader.changed`.
Every loaded asset tracks the files it read (`CgAssetReloader.track`), and a change refreshes the assets that read
that file and no others.

**A mounted project reloads the same way in a player's game**, where there are no source folders: `CgHotReload` follows
`CgIO.mounts()` (`CgProjectWatch`), a folder made later and one put in its place too. Code that reads a file itself hears
of it from `CgReloadListener.onChanged("@orrery:data/planets.json")`.

```bash
./gradlew runClient                                         # any consumer's dev run, unchanged
python -I CrystalGraphics/tools/devbuild/harness.py --build --mode=vfx-lab
# edit src/main/resources/assets/<ns>/shaders/..., save: the next frame draws with it
```

```java
CgAssetReloader.changed("mymod:shaders/lib/noise.glsl");   // any thread, from any source of changes: applied next frame

// An asset of your own, found again by what it read
final class Palette implements CgReloadable {
    public void refresh() {                                  // render thread; throw to keep the last good version
        try (CgIO.Reads reads = CgIO.recordReads()) {
            colours = parse(CgIO.loadSource(path));
            CgAssetReloader.track(this, reads.paths());       // replaces what it was tracked with
        }
    }
}

CgAssetReloader.addListener(new CgReloadListener() {        // or a cache keyed by id
    public void onReload() { cache.clear(); }
    public void onChanged(String id) { cache.remove(id); }
});
```

| Tracked | By | Refreshed |
|---|---|---|
| a material shader | its `.shader` and everything its last compile `#include`d | recompiled at its next bind |
| a kernel file, loaded or generated | its `.compute`, its includes, the engine env files its programs read | its compiled programs rebuilt before any is replaced |
| a raw `CgShader` | its `.vert`/`.frag` and their includes | recompiled at its next bind |
| a cached texture (`CgTextureManager`) | its images | reloaded in place |

- **A shader or kernel that no longer compiles keeps its last good version**; the log names the file and the error.
  Fix it and save again.
- **Only what has loaded is tracked**: a change to a file nothing loaded yet does nothing, and the asset reads the new
  file when it loads.
- **What a loader read is recorded** (`CgIO.Reads`), so editing `lib/noise.glsl` reaches exactly the shaders including
  it. A cache answering without reading calls `CgIO.noteRead`, or its files go unrecorded.
- The index holds assets weakly; `untrack` one that is deleted while still held.
- **A file counts once its writes are quiet for 120 ms**: a save is several events. Editors' scratch files are ignored.
- While it is on, the shader preprocessor caches includes again, evicting each edited one; its watchers open on a
  worker, so the first frame never waits for a tree's walk.
- Per frame, with nothing edited, it allocates nothing and makes no system call. On macOS the JDK's watcher polls and
  can miss a change faster than its interval; Ctrl+R (harness) or F3+T reloads everything.
- `-Dcrystalgraphics.hotReload.unwatched=<dirs>` reads those roots without watching them: a tree of thousands of
  folders takes seconds to watch (the harness sets it to the vfx-aaa kit root). Ctrl+R or F3+T reloads them.
- `-Dcrystalgraphics.hotReload=false` keeps the override roots without watching them;
  `-Dcrystalgraphics.resourceOverrideDirs=<dirs>` adds roots ahead of the found ones (a folder the run does not
  load from), and
  `-Dcrystalgraphics.resourceOverrideDirs.auto=false` finds none. `CgDirectoryWatcher` is the
  watcher, reusable for any tree.

#### `CgTextureIO` — Image Loader

`util/io/CgTextureIO` decodes image files into direct `ByteBuffer`s ready for GL upload. Path resolution delegates to `CgIO.openStream()`. Returns `CgImageData(pixels, width, height, channels)` or `null` on failure — never throws. Channel count (1/3/4) is preserved from the source image so callers can derive the correct `GL_RED`/`GL_RGB`/`GL_RGBA` upload format. Rows are top first (`CgTextureIO.FOLLOW_MC_CONVENTION`, Minecraft's convention), as a cooked texture's are.

The checkerboard drawn for a texture that will not load is `CgTexture2D.missing()`.

---

## Lifecycle & Registries

### Hearing the engine's lifecycle — `CgLifecycleListener`

A mod hears the engine's moments by declaring a `CgLifecycleListener` in a file in its jar. The engine finds the file
in every loaded mod and registers the listener for you, as Fabric reads a mod's entrypoints from its
`fabric.mod.json`. No host, loader event or mod constructor calls anything.

**1. The listener**, one class per side it runs on:

```java
package com.example.mymod.client;

public final class MyRenderer implements CgLifecycleListener {
    public static final MyRenderer INSTANCE = new MyRenderer();   // used as is when present

    @Override public void onContextInit(int width, int height) {
        glow = CgTextures.of("mymod:glow", CgTextureDesc.of(width, height, CgFormat.RGBA8_UNORM));
    }
    @Override public void onLoad(CgLoadPlan plan) {                 // built behind the loading screen
        plan.task("mymod:runes").work(ctx -> Runes.bake(ctx)).start();
    }
    @Override public void onContextDestroy() { glow.release(); }
}
```

**2. The file**, `src/main/resources/META-INF/crystalgraphics/listeners`: one `<side> <class>` a line.

```
# mymod's lifecycle listeners
common com.example.mymod.MyModLifecycle
client com.example.mymod.client.MyRenderer
```

**3. Check it was found**: the log names every listener it registered, and the file it came from.

```
[crystalgraphics] listeners: client com.example.mymod.client.MyRenderer (from .../mymod-1.0.jar)
```

| Side | Registered | Runs on |
|---|---|---|
| `common` | at pre-init (`CgEngineLifecycle.preInit`), before any listener hears it | client and dedicated server |
| `client` | as the client starts (`clientStarting`), or at the graphics start where a host does not say so earlier | a client only: never loaded on a server |

Every moment it can hear, in order. Each fires exactly once: a listener registered late hears what it missed at once.

| Moment | When | Thread |
|---|---|---|
| `onPreInit` | every mod discovered, its assets mounted | the loader's |
| `onInit` | the network installed: register ticks (`CgEngineLifecycle.onServerTick`) here | the loader's |
| `onPostInit` | every mod initialised, every tag declared | the loader's |
| `onContextInit(w, h)` | a client's graphics context built: make GPU objects here | render |
| `onLoad(plan)` | what loads behind the loading screen, named as tasks ([`LOADING.md`](LOADING.md)) | render |
| `onFrame(frame)` | each frame, after the engine's own tick | render |
| `onContextDestroy` | before the engine frees anything: free your GPU objects here | render |
| `onShutdown` | the engine stood down, at exit: a report written, nothing drawn (a JVM shutdown hook runs after the loader's classloader closed) | the one shutting down |

- **The class**: a `public static final INSTANCE` of the listener's type is used when it has one, else a public
  no-argument constructor makes it. A class that is no `CgLifecycleListener`, or will not load, is logged and skipped;
  the rest still register.
- **A listener that is also a `CgReloadListener`** hears asset reloads (F3+T, a resource pack change) too.
- **Keep client code behind a `client` line.** A `common` listener loads on a dedicated server, so it must not name a
  class only a client has; split it into two listeners, one a side.
- **Keep a listener's class cheap to load.** It is loaded as the engine starts, before most of the game; heavy work
  goes in its moments, and work behind the loading screen in `onLoad`.
- **One file per jar**, as many lines as you like. A class named twice (a dev run sees its source folder and its jar)
  is one listener.
- **The file is read from each mod's root** (`CgModLoader.roots()`) and from the engine's classpath, which covers a
  dev run and the harness, never through `ServiceLoader`. Its classes load through the engine's classloader, then the
  mod-loading thread's where the engine's cannot see them (NeoForge dev runs put the engine in a layer below the mods).
- **Registering by hand** still works, from code that already runs: `CgEngineLifecycle.addListener(listener)`, which
  delivers the moments already past. Prefer the file: nothing has to remember to call it.

### CgGraphicsLifecycle

The engine's graphics context: what it builds once a context is current, the frame tick, resize, and the teardown.
Its start and stop are issued through `CgEngineLifecycle`, the engine's lifecycle; resize and the frame tick are
called here. **Call these and nothing else** — do not free individual registries manually.

```java
// At each frame's end, and before drawing outside a world pass — a menu, a title screen, any GUI (GL thread):
// the graphics start once, then the engine's post-init; a resize if the viewport moved; nothing after shutdown()
CgEngineLifecycle.ensureGraphicsContext(viewportWidth, viewportHeight);
// Initialises: CgFallbackTextures, and installs the scene renderer

// On window resize (GL thread):
CgGraphicsLifecycle.onResize(newWidth, newHeight);
// The host's targets are forgotten (CgExternalTarget.forgetHosts); a target of yours you make again at the new size

// On GL context destruction (GL thread):
CgEngineLifecycle.shutdown();
// Runs the canonical teardown sequence (see below)
```

> **`ensureGraphicsContext` exists because the engine initialises on the first WORLD render**, which is right
> for anything drawn in a world and wrong for everything else. On a title screen no world pass ever
> runs, so `isInitialized()` stayed false for the life of the process and a UI that politely checked
> before painting drew nothing at all — and because Minecraft only clears the colour buffer when it
> renders a level, the frame still held the previous screen. A screenshot then came back showing the
> main menu, which is indistinguishable from a working UI that was simply not asked to draw. Any
> `Screen` that paints through this engine calls it first; `CgRenderStage.fire` calls the same method, so
> there is one definition rather than two.

**Canonical teardown order** (enforced inside `shutdown()`, on the thread that owns the context):

| Step | What | Why |
|------|------|-----|
| 1 | `CgMeshStore.get().releaseAll()` | The store's pools and their buffers. Meshes keep their data and are placed again by the next context, but for a `GPU_ONLY` one, which needs an edit first |
| 2 | `CgQuadIndexBuffer.freeAll()` | Shared quad IBO |
| 5 | `CgTextureManager.get().freeAll()` | All cached textures + fallback |
| 5c | `CgFontRegistry.get().releaseAll()` | Glyph atlas textures + background generation executor, reset in place (reusable immediately) |
| 6 | `CgMaterialRegistry.get().deleteAll()` | Material instances + GL shader programs |
| 6a | `CgTextMaterials.releaseAll()` | Text's fixed material instances, made again at the next context's first text |
| 6b | `CgCompute.releaseAll()` | Kernel programs and their blocks; the parsed files stay for the next context |
| 6c | `CgStreamBuffer.releaseShared()` | The staging ring retained shader buffers are uploaded through |
| 6d | `CgReadback.releaseAll()` | Pooled staging buffers and the fences of readbacks still in flight; each pending sink is told it failed |
| 7 | `CgShaderBufferRegistry.get().deleteAll()` | User SSBO/UBO resources |
| 8 | `CgSceneRenderer.releaseAll()` | Every scene renderer's targets and depth snapshots; then `CgView.forgetAll()`, every view's kept state, and the client scene's GPU records |
| 8a | `CgPostRenderer.releaseAll()` | Every chain's materials' references (the registry freed them at step 6); its transients are the graph's. Volumes and registered effects stay, for the next context |
| 8b | `CgPreviewPool.deleteAll()` | Shader-graph preview targets, thumbnails and main previews. **Context-owned, not renderer-owned** — their storage is made by the executor outside any registry, so nothing below reaches it. Its targets' textures go with it |

> **The backend closes last, and not in `shutdown()`.** Every deletion above goes through it, and a
> device releases memory when its frames retire, so whoever built a device-backed backend closes it after:
> the harness closes `CgVulkanDevice`, then its `OwnedVulkanHost` (`PlatformServiceHarness.shutdown`). A GL
> context dies with its window.

### Registry Overview

All registries are **singletons accessed via `.get()`**. You normally interact with them through the high-level API (e.g. `CgMaterial.load()`), not directly. Know they exist for debugging and teardown.

| Registry | Singleton | What it owns | When to call directly |
|----------|-----------|-------------|----------------------|
| `CgMaterialRegistry` | `CgMaterialRegistry.get()` | All `CgMaterial` instances (per-instance UBOs) | `reloadAll()` on hot-reload; `deleteAll()` on teardown (via lifecycle) |
| `CgMaterialShaderRegistry` | `CgMaterialShaderRegistry.get()` | Shared `CgMaterialShader` GL program assets | Internal — managed by `CgMaterialRegistry` |
| `CgTextureManager` | `CgTextureManager.get()` | All `CgTexture` instances (2D, array, 3D, cubemap) | `getOrCreate(path)` for cached texture load; `reloadAll()` on F3+T |
| `CgShaderBufferRegistry` | `CgShaderBufferRegistry.get()` | User-attached SSBO/UBO objects | `deleteAll()` on teardown (via lifecycle) |
| `CgFontRegistry` | `CgFontRegistry.get()` | Glyph atlas textures (bitmap/MSDF/MTSDF) + background generation executor | `releaseAll()` on teardown (via lifecycle); parameterized constructors remain public for harness testing of custom atlas sizes/configs — see `text/cache/CLAUDE.md` |
