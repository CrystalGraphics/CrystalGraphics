# Writing materials — the `#domain` format

How to write a `.shader` material: what it looks like, what each part does, and how the engine turns it into
everything that draws it. Read top to bottom the first time; after that, jump to [the reference](#reference).

> **Already know Unreal?** A file here is an Unreal material written as text. `#domain` is the Material Domain,
> `Material { }` the Details panel, `surface()` the outputs of the main material node, `VertexFactory` what Unreal
> picks from the component drawing it, and `Primitive` the Slate element a UI material is drawn on.

---

## 1. The idea in one paragraph

You describe **what a surface looks like**, never **how to draw it**. You write one function, `surface()`, that says
the colour, how see-through it is, whether it glows, whether it bends what is behind it. The engine reads which of
those you wrote and builds every pass the material needs: the colour pass, a glow pass if it glows, a distortion pass
if it bends, a depth pass if it is solid. It lights it, fogs it, shades it with the smoke in front of it, and blends it,
as your `Material { }` block says. You never write `gl_Position`, a blend function or a second pass.

```glsl
// mymod:shaders/glass.shader
#domain surface
Material { BlendMode Translucent }
Properties { _Tint ("Tint", color) = (0.6, 0.8, 1, 0.3) }
void surface(in v2f i, inout CgSurface s) {
    s.baseColor = _Tint.rgb;
    s.opacity = _Tint.a;
}
```

```java
CgMaterial glass = CgMaterial.load("mymod:shaders/glass.shader");
pass.draw(mesh, glass).transform(model);
```

That is a complete, lit, fogged, sorted, translucent glass.

---

## 2. A file, top to bottom

```glsl
#domain surface                                   // 1. what it is: always the first line
#include "crystalgraphics:shaders/lib/noise.glsl" // 2. GLSL libraries you call
Material { BlendMode Masked  Faces Both }         // 3. how it draws
Keywords { MOSS ("Mossy") }                       // 4. compile-time switches
Properties {                                      // 5. the values a material instance sets
    _Albedo ("Albedo", sampler2D) = "white"
    _Moss   ("Moss colour", color) = (0.3, 0.5, 0.2, 1)
}
struct v2f { vec2 uv0; };                         // 6. what reaches the pixel from each vertex
float moss(vec2 uv) { return value_noise(uv * 8.0); }   // 7. helper functions, any you like
void surface(in v2f i, inout CgSurface s) {       // 8. the look
    vec4 albedo = texture(_Albedo, i.uv0);
    s.baseColor = albedo.rgb;
    s.opacityMask = albedo.a;                     //    Masked: cut where this is below 0.5
#ifdef MOSS
    s.baseColor = mix(s.baseColor, _Moss.rgb, moss(i.uv0));
#endif
}
```

Every block is optional except `#domain` and the domain's function. Comments are `//` and `/* */`. There is no
`#pragma`, `Pass`, `Tags` or `Queue`: each has a better-named home below, and writing one fails with a message saying
where it went.

A file that breaks a rule fails to load with the place and the reason, as an editor reads them:

```
mymod:shaders/moss.shader:3:22: 'BlendMode Glassy' is one of [Opaque, Masked, Translucent, AlphaComposite, Additive, Modulate, Subtract]
```

---

## 3. Domains: what the file is

The first line says what kind of thing the file draws, and so which function you write.

| `#domain` | Draws | You write | Section |
|---|---|---|---|
| `surface` | Anything in the world: meshes, particles, beams, volumes | `surface(in v2f i, inout CgSurface s)` | [§ 4](#4-surface-materials) |
| `post` | Over the whole screen, at a point in the frame | `surface(in CgScreen i, inout CgPostSurface s)` | [§ 7](#7-post-materials) |
| `ui` | An element on a canvas: a box, a stroke, text | `surface(in CgUiInput i, inout CgUiSurface s)` | [§ 8](#8-ui-materials) |
| `global` | One of the engine's own passes: raw GLSL | `vertex(out v2f o)` and `fragment(in v2f i, out vec4 c)` | [§ 9](#9-global-the-engines-own) |
| `decal` | Projected onto whatever is behind a box: cracks, scorch marks, blood | `surface(in v2f i, inout CgSurface s)` | [§ 11](#11-decal-materials) |

---

## 4. Surface materials

### 4.1 `surface()`: the look

`s` arrives holding the defaults. **Write only the outputs your material has.** Which ones you write decides which
passes it draws in (§ 4.4), so writing nothing you do not need is also what keeps it cheap.

| Output | Type | Default | What it is |
|---|---|---|---|
| `baseColor` | `vec3` | `(1, 1, 1)` | Its colour, lit: by the world under `WorldLit`, as linear albedo under `DefaultLit` and `Subsurface`. **Not read under `ShadingModel Unlit`**, which refuses it: write `emissive` |
| `metallic` | `float` | `0` | `DefaultLit` and `Subsurface`: 1 a metal, whose base colour is its reflection |
| `specular` | `float` | `0.5` | `DefaultLit` and `Subsurface`: a non-metal's reflectance, 0.08 times this |
| `roughness` | `float` | `0.5` | `DefaultLit` and `Subsurface`: 0 a mirror, 1 matte |
| `ambientOcclusion` | `float` | `1` | `DefaultLit` and `Subsurface`: how much of the sky's light reaches it |
| `subsurfaceColor` | `vec3` | `(1, 1, 1)` | `Subsurface`: the colour light takes through it |
| `opacity` | `float` | `1` | How much it hides what is behind it (translucent blend modes); under `Subsurface`, how much the normal counts in the light through it |
| `opacityMask` | `float` | `1` | Where it is solid: kept at or above `MaskClip` (`Masked`, `ClipDepth`, `DepthPrepass`) |
| `emissive` | `vec3` | `(0, 0, 0)` | Light it gives off, linear and unlit; past 1, it blooms. **Under `ShadingModel Unlit` it is the whole colour drawn** |
| `normal` | `vec3` | the mesh's, or `(0, 1, 0)` | World-space normal, lighting a `DefaultLit` or `Subsurface` surface (the mesh's by default, toward the eye on a back face) or a translucent one (`TranslucencyLighting Surface`) |
| `refraction` | `vec2` | `(0, 0)` | How far it bends what is behind it, in screen UV (0.02 = 2% of the screen) |
| `refractionSplit` | `float` | `0` | The bend split by colour: red bends `1 + split` as far, blue `1 - split` |
| `refractionDepth` | `float` | the pixel's eye depth | Where the bend starts, for a haze traced inside a volume |
| `pixelDepthOffset` | `float` | `0` | Pushes its depth farther, in blocks (never nearer) |
| `customData` | `vec4` | `(0, 0, 0, 0)` | Data a post material reads: an outline's colour and id |
| `shadingModelId` | `uvec2` | `(1, 0)` | A model and type a post material reads |
| `light` | `vec2` | the draw's | The `(block, sky)` light it is lit by: for a particle, its own |
| `volumeDepth` | `float` | `0` | A volume's eye distance, so what draws after it knows where smoke starts |
| `depth` | `float` | the fragment's own | The eye depth it stands at: a volume traced inside its hull writes where the ray enters (`cg_EyeDepth(point)`), nearer or farther |

> **An `Unlit` material's colour is `s.emissive`.** As in Unreal, `ShadingModel Unlit` draws the emissive alone and
> reads no base colour: write the colour there, and how much it covers in `s.opacity`. Naming `s.baseColor` under
> `Unlit` is a compile error, and an unlit surface writing nothing draws black. Past 1 it blooms, as any light does.
>
> ```glsl
> Material { BlendMode Translucent  ShadingModel Unlit }
> void surface(in v2f i, inout CgSurface s) {
>     vec4 c = texture(_MainTex, i.uv0) * _Tint;
>     s.emissive = c.rgb * _Intensity;     // the colour drawn
>     s.opacity = c.a;
> }
> ```

```glsl
// A glass pane that tints, bends a little, and glows where it is cracked
void surface(in v2f i, inout CgSurface s) {
    float crack = texture(_Cracks, i.uv0).r;
    s.baseColor = _Tint.rgb;
    s.opacity = 0.3;
    s.refraction = (texture(_Ripple, i.uv0).rg - 0.5) * 0.01;
    s.emissive = _CrackGlow.rgb * crack * 4.0;      // linear, past 1, so it blooms
}
```

What the engine hands every material, by name:

| Name | Is | Unreal |
|---|---|---|
| `CG_CAMERA_POSITION` | the eye, in the space positions are in (camera-relative world) | Camera Position |
| `cg_PixelRay()` | the unit view ray from the eye through this pixel (`surface()` only) | Camera Vector, reversed |
| `cg_EyeDepth(point)` | a point's eye depth: what `s.depth` takes | |
| `cg_DepthFade(distance)` | 0 where this pixel meets what is behind it, 1 `distance` blocks in front: soft particles | DepthFade |
| `cg_LinearEyeDepth(gl_FragCoord.z)` | this pixel's eye depth | Pixel Depth |
| `gl_FragCoord.xy / CG_RESOLUTION` | this pixel's screen UV | Screen Position |
| `CG_SCENE_COLOR(uv)`, `CG_SCENE_EYE_DEPTH(uv)` | the scene's colour and depth behind it | Scene Color, Scene Depth |
| `CG_TIME` | seconds | Time |
| `CG_IMAGE_FRAME(name)`, `CG_IMAGE_FRAME_AT(name, seconds)` | an animated picture's layer to sample (§ 4, *Animated pictures*) | Flipbook |

Naming a scene read is enough: the engine copies the scene for you. A surface reading `CG_SCENE_COLOR` says how far past itself it reads, `Material {
SceneColorMargin 0.05 }`, so the copy covers it.

### 4.2 `v2f`: what reaches the pixel

`v2f` holds what each vertex hands to the pixel, interpolated across the triangle. **Without a `vertex()` function**,
name its fields after these and the engine fills them:

| Field | Filled with |
|---|---|
| `vec2 uv0` … `uv3` | the vertex's texture coordinates |
| `vec4 color` | the vertex's colour |
| `vec3 normal` | its world-space normal |
| `vec3 world` | its camera-relative world position |
| `vec2 light` | the draw's `(block, sky)` light |

Any other name needs a `vertex()` to fill it. **With a `vertex()`, the engine fills nothing**: it writes every field,
`o.uv0 = v.uv0;` included, or the material fails to load naming the one it leaves out. `flat int id;` passes a value un-interpolated (an integer must be
`flat`); `noperspective vec2 p;` interpolates in screen space.

### 4.3 `vertex()`: moving vertices

```glsl
void vertex(inout CgVertex v, out v2f o);
```

The engine fills `v` from whatever draws the material (§ 5), your `vertex()` runs, then the engine projects `v.world`.
**Move `v.world` to move the vertex**: that is World Position Offset, and because every pass projects the same
`v.world`, the depth pass and the colour pass always agree.

```glsl
// Grass bending in the wind: the top sways, the root stays
void vertex(inout CgVertex v, out v2f o) {
    v.world.x += sin(CG_TIME * 2.0 + v.position.x) * 0.1 * v.uv0.y;
    o.uv0 = v.uv0;
}
```

| `CgVertex` | Is |
|---|---|
| `position` | object space, as the factory read it (a particle's: its offset from the particle's centre) |
| `normal` | world space |
| `color` | white where there is none |
| `uv0` … `uv3` | texture coordinates |
| `world` | camera-relative world position: the one value projected |

### 4.4 Which passes it draws in

Worked out once, when the material loads, from what `surface()` names:

| The material… | Draws in |
|---|---|
| is `Opaque` or `Masked` | the depth pass, the base pass, the world-normals target |
| is translucent and writes its colour (`baseColor`; `emissive` when `Unlit`) or `opacity` | the translucent pass (or the separate one after depth of field, or the overlay, by `TranslucencyPass`) |
| is lit and writes `emissive` | the glow: folded into its colour's draw where it can, or a draw of its own |
| writes `refraction` | the distortion pass |
| is lit and writes only `emissive` | the glow alone, no colour draw |
| writes only `refraction` | the distortion pass alone: a pure heat haze is one draw |
| is `Opaque` or `Masked`, and moved this frame, is skinned, or asks for it | the velocity pass (motion blur and temporal AA read it), made from its Forward pass the first time it draws there |

An `Unlit` material's `emissive` is its colour, not a glow: it draws where a colour does, with no glow of its own.

"Writes" means `surface()` (or a helper it calls) names the output, even under a keyword: a keyword switches a value,
not a pass.

### 4.5 `Material { }`: how it draws

Name–value pairs; every one has a default, so most materials set one or two.

| Property | Values (default first) | What it does |
|---|---|---|
| `BlendMode` | `Opaque`, `Masked`, `Translucent`, `AlphaComposite`, `Additive`, `Modulate`, `Subtract` | How it combines with what is behind it. `Masked` is solid with holes cut by `opacityMask`; `AlphaComposite` is premultiplied; `Additive` and `Subtract` add (or take away) the colour times `opacity`, as Unreal's additive does, and leave what is behind's alpha as it was |
| `ShadingModel` | `WorldLit`, `Unlit`, `DefaultLit`, `Subsurface` | Lit by the world's light as Minecraft's blocks are; drawn as its `emissive` alone (`Unlit`); or lit as Unreal's Default Lit or Subsurface models light it, from `metallic`, `specular`, `roughness`, `ambientOcclusion` and `normal`, in linear light, a solid one after the world's lights (`SHADERS.md` § *Unreal's lit surfaces*) |
| `TranslucencyLighting` | `Volume`, `Surface` | A translucent material lit as a volume, or as a surface by its `normal` |
| `Faces` | `Front`, `Back`, `Both` | Which side of each triangle draws. `Back`: a volume's far wall |
| `TranslucencyPass` | `BeforeDOF` (default), `AfterDOF`, `AfterMotionBlur`, `AfterDistortion`, `Overlay` | When a translucent material draws: in the scene, blurred by depth of field; after everything translucent and laid over after depth of field, or after motion blur; after the bend; or over the world |
| `DepthTest` | `On`, `Off`, `Strict` | Hidden by what is in front. `Strict` keeps a pixel's first fragment only (a beam traced twice) |
| `DepthWrite` | by blend mode | Writes depth: on when solid, off when translucent |
| `DepthPrepass` | `Off`, `On` | A translucent material's solid core drawn into depth first (`opacityMask`): smoke |
| `ClipDepth` | `Off`, `On` | A translucent material writing depth where `opacityMask` passes: ink, debris |
| `MaskClip` | `0.5`, a number or a float property | The `opacityMask` threshold; with `OutputVelocity`, the share a blend must cover to write its velocity |
| `DitherOpacityMask` | `Off`, `On` | `Masked` only: the clip's threshold a noise turning each frame, so temporal anti-aliasing settles the mask to its coverage: a cheap translucency that writes depth (Unreal's) |
| `ResponsiveAA` | `On`, `Off` | Translucent only (Unreal's Responsive AA): where it covers, temporal anti-aliasing keeps a short history, so a blend that moves and writes no velocity (a particle) leaves no trail. `Off` for a blend that holds still, whose history should settle: a wire kept a pixel wide |
| `OutputVelocity` | `Off`, `On` | Translucent only (Unreal's Output Velocity): its velocity and depth written where it covers at least `MaskClip`, so temporal anti-aliasing moves it with itself, not with what is behind it, when the camera moves. `On` for a blend that stands in the world (a wire, a pane); a particle leaves it `Off` |
| `Fog` | `On`, `Off` | Fogged with distance |
| `Media` | `On`, `Off` | Dimmed by the smoke and dust in front of it |
| `ColorSpace` | `sRGB`, `Linear` | What its colours are written in |
| `SceneColorMargin` | a number | How far past its own pixel it samples the scene, as a share of the screen's height: required where it reads `CG_SCENE_COLOR` (0.001 for its own pixel alone) |
| `Sky` | `Off`, `On` | Drawn first, at the far plane behind everything, whatever its mesh's size |
| `PerDrawValues` | `Off`, `On` | Each property may be set per draw, by the draw's row (a VFX look's) |
| `VertexFactory` | `Mesh`, … | What draws it (§ 5) |

A setting that would do nothing is refused, naming the one that would make it work: `opacity` under `Opaque`,
`MaskClip` without a cutting mode, `normal` without `TranslucencyLighting Surface`.

### 4.6 `Keywords { }`: switches

```glsl
Keywords { MOSS ("Mossy")  SHAPE ("Shape") = BOX | CONE }
...
#ifdef MOSS        // on or off
#ifdef SHAPE_BOX   // a one-of: SHAPE_BOX or SHAPE_CONE, never both
```

```java
CgMaterial mossy = stone.keyword("MOSS", true);           // another program, made once and kept
CgMaterial cone = stone.keyword("SHAPE_CONE", true);
```

Each combination is its own program, compiled once: use a keyword for a choice made per material, a property for a
value that changes. A keyword the renderer flips at each draw, rather than a material choosing it once, is marked
`switched` (`DEPTH ("Writes depth", switched)`): every combination of the switched ones is built ahead, so no draw waits
on a compile. A one-of is always built ahead.

### 4.7 `Properties { }` and `Buffers { }`: what it reads

```glsl
Properties {
    _Tint   ("Tint", color, hdr) = (1, 1, 1, 1)          // hdr: an editor lets it past 1
    _Rough  ("Roughness", float, range(0, 1)) = 0.5      // range: an editor's slider
    _Albedo ("Albedo", sampler2D) = "white"
    _Wind   ("Wind", vec4) = (1, 0, 0, 0)
}
```

Types: `float`, `int`, `vec2`, `vec4`, `color`, `sampler2D`, `sampler2DArray`, `sampler3D`, `samplerCube` (no `vec3`:
use `vec4`). A material instance sets them by name (`instance.set1f("_Rough", 0.2f)`).

#### Colours: write them as CSS does

A `color` or `vec4` takes any CSS colour wherever you would write its four numbers.

```glsl
Properties {
    _Hex    ("Hex", color) = #ff3898                      // also #f39, #f39c, #ff3898cc
    _Name   ("Name", color) = gold                        // any CSS name, and transparent
    _Func   ("Function", color) = oklch(0.8 0.2 330 / 50%)
    _Tuple  ("Numbers", color) = (1, 0.22, 0.6, 1)        // still works
    _Glow   ("Glow", color, hdr) = (4, 2, 1, 1)           // past 1: only numbers can say it
    _Bands  ("Bands", color[3]) = #fff, rgb(255 0 0), gold   // one an element, the last repeated
    _Wind   ("Wind", vec4) = rebeccapurple                // a vec4 too
}
```

A material file's `values:` take the same. **Quote them**: unquoted, `#` starts a YAML comment.

```yaml
_v: 1
shader: mymod:shaders/neon.shader
values:
  _Hex: "#ff3898"
  _Name: gold
  _Func: "oklch(0.8 0.2 330 / 50%)"
  _Glow: [4, 2, 1, 1]
  _Bands: ["#fff", "rgb(255 0 0)", [0, 0, 0, 1]]        # a list of colours and tuples; any left out are zero
```

And a material made in code:

```java
CgMaterialDefinition pink = CgMaterialDefinition.of("mymod:materials/pink", "mymod:shaders/neon.shader")
        .value("_Hex", "#ff3898")                        // or .color("_Hex", 0xFFFF3898), alpha first
        .build();
```

- **Alpha is last**, as CSS writes it: `#ff000080` is half-clear red. (A Java `int` colour is `0xAARRGGBB`.)
- **Nothing is converted.** A colour is shorthand for its numbers, 0 to 1 (`gold` is `(1, 0.843, 0, 1)`), whatever
  the material's `ColorSpace`: no sRGB-to-linear step. A shader working in linear light converts them itself, as it
  would the numbers.
- A colour is read to 8 bits a channel, held to 0 to 1. For anything finer or brighter, write numbers.
- It is CSS's `<color>`: hex, names, `rgb()`, `hsl()`, `hwb()`, `lab()`, `lch()`, `oklab()`, `oklch()`, `color()`,
  `color-mix()`. Not `currentColor` or `var()`.
- **What cannot be read fails at load, naming the line or the file.** `= golden`, `= #ff389` and `= (1, 0, 0)` on a
  colour are refused, as is `_Hex: pinkish` in a file. A tuple has exactly as many numbers as its type.

**Animated pictures.** A `sampler2DArray` property takes a picture (GIF, APNG, WebP, or a still), one layer per frame.
Name the property to ask which layer to sample:

```glsl
Properties { _Flames ("Flames", sampler2DArray) = "black" }
...
vec4 c = texture(_Flames, vec3(uv, CG_IMAGE_FRAME(_Flames)));                          // the frame showing now
vec4 p = texture(_Flames, vec3(uv, CG_IMAGE_FRAME_AT(_Flames, CG_TIME - i.birth)));    // so long after its first
```

```java
flames.sampler("_Flames", 0, CgImages.of("mymod:textures/flame.gif"));
```

- `CG_IMAGE_FRAME` is the frame every other drawing of the picture shows, whatever clock the scene runs on, so
  `image.playback()` pauses and seeks it too. `CG_IMAGE_FRAME_AT` has its own time and ignores playback.
- With the player's animation turned off, both answer the first frame.
- `CG_IMAGE_FRAME_AT` works the frame out in the shader, so each pixel or particle can have its own time. It needs
  every frame uploaded: a streamed picture (past `crystalgraphics.image.residentBytes` or 256 frames) is refused.
- A picture still decoding samples clear.

`Buffers { }` reads what a compute kernel wrote:

```glsl
struct Spark { vec4 positionLife; vec4 velocitySeed; };
Buffers { SPARKS ("Sparks", Spark, readonly) }
...
Spark p = SPARKS(CG_VERTEX_ID >> 2);                     // in vertex() or surface()
```

```java
sparks.buffer("SPARKS", kernelOutput);
```

### 4.8 `Layers { }`: a material as a stack

A material built of whole surfaces laid one over another, Unreal's material layers: rock, moss over it where the face
looks up, snow over both above a height. Each **layer** is a function returning a whole `CgSurface`; each **blend**
lays one over the layers below it. An asset swaps a layer for another its shader offers, or hides one, without a
shader of its own.

```glsl
#include "crystalgraphics:shaders/lib/material/blend_material_attributes.glsl"
Material { ShadingModel DefaultLit }

Layers {
    Rock  rock                                  // the base: below everything, never hidden
    Moss  moss | wet_moss  by slope {           // two layers to choose from, laid on by slope
        Tint ("Moss colour", color) = (0.25, 0.45, 0.15, 1)    // this slot's own: Moss_Tint
    }
    Snow  snow  by height {
        Line ("Snow line, blocks", float) = 64.0
    }
}

struct v2f { vec2 uv0; vec3 normal; vec3 world; };

CgSurface rock(in v2f i, CgSurface s) { s.baseColor = texture(_Rock, i.uv0).rgb; s.roughness = 0.85; return s; }
CgSurface moss(in v2f i, CgSurface s) { s.baseColor = Tint.rgb; s.roughness = 0.7; return s; }
CgSurface wet_moss(in v2f i, CgSurface s) { s.baseColor = Tint.rgb * 0.6; s.roughness = 0.25; return s; }
CgSurface snow(in v2f i, CgSurface s) { s.baseColor = vec3(0.92); s.roughness = 0.6; return s; }

CgSurface slope(in v2f i, CgSurface below, CgSurface top) {
    return cg_blend_material_attributes(below, top, smoothstep(0.6, 0.85, normalize(i.normal).y));
}
CgSurface height(in v2f i, CgSurface below, CgSurface top) {
    return cg_blend_material_attributes(below, top, smoothstep(Line - 2.0, Line + 2.0, i.world.y + CG_CAMERA_POSITION.y));
}

void surface(in v2f i, inout CgSurface s) {
    s = cg_MaterialLayers(i, s);                // the stack: each layer from s, each blend over the ones below
}
```

```yaml
# a material asset of it: wet moss, no snow
shader: mymod:shaders/rock.shader
layers: { Moss: wet_moss, Snow: hidden }
values: { Moss_Tint: [0.2, 0.35, 0.1, 1.0] }
```

| Line | Means |
|---|---|
| `Name layer` | the base slot: `CgSurface layer(in v2f i, CgSurface s)` |
| `Name a \| b by blend` | a slot over the ones above it, `a` by default, `b` an asset's choice; `CgSurface blend(in v2f i, CgSurface below, CgSurface top)` |
| `{ properties }` | the slot's own properties, `Name_Property` to an asset, read as `Property` by the slot's functions |

- **Each choice is its own program**, as a keyword's is: a slot is the one-of `LAYER_<SLOT>` of its layers, and
  `HIDDEN` for any slot but the base. Precache builds every stack; keep the choices to what assets pick.
- **One function, several slots**: each slot gets its own copy, so `Tint` in `moss` is `Moss_Tint` in slot `Moss` and
  `Snow_Tint` in a slot `Snow` using it too.
- **Write the layer and blend functions, and what they call, before `surface()`**: the stack is written there.
- A `Layers { }` that `surface()` never calls fails, as does a base with `by`, a slot after it without, or a layer
  that is no function of the file.

---

## 5. Vertex factories: what draws a surface material

### 5.1 What a factory is

A material does not choose where its vertices come from: **the thing that draws it does.** A rock is a mesh; a smoke
puff is a particle turned to face the camera; a beam is a tube bent along a path. The same `surface()` could be
drawn by any of them. A **vertex factory** is that thing, as the material sees it:

- **it fills `CgVertex`** before your `vertex()` runs: the corner of a particle's quad, already faced and flipbooked;
  a mesh's vertex, already placed by its transform; a tube's vertex, already skinned onto its path;
- **it brings what its draws bind**: the particle records, the tube's path texture, the engine buffers they live in;
- **it can hand the material extra values** about what is being drawn, its *parameters*: the particle's age and
  colour (`cg_Particle`), where on the beam's path the vertex is (`cg_Tube`).

You name one in `Material { }`, and the engine compiles your material for it:

```glsl
Material { BlendMode Translucent  VertexFactory Sprites }
```

### 5.2 The engine's factories

| `VertexFactory` | What draws it | It hands you |
|---|---|---|
| `Mesh` (default) | A mesh: `pass.draw(mesh, material)`, static, instanced or skinned | the mesh's vertices; `cg_TangentToWorld` |
| `Procedural` | A draw of a vertex count, no mesh | nothing: your `vertex()` assigns `v.world`, usually from `Buffers { }` and `CG_VERTEX_ID` |
| `Sprites` | A particle renderer's camera-facing quads (`CgVfxRenderers.sprite`); a beam's or ribbon's strips | each corner placed, faced and flipbooked; `cg_Particle` |
| `MeshParticles` | A particle renderer's meshes (`CgVfxRenderers.mesh`) | the mesh's vertices placed by the particle (`v.position` the mesh's own); `cg_Particle`; `cg_TangentToWorld` |
| `VfxMesh` | A VFX mesh slot (`CgVfxFrame.mesh`): a unit sphere or the layer's mesh, placed by the slot | the mesh's vertices; `cg_VfxMesh` |
| `Billboard` | A VFX billboard slot (`CgVfxFrame.billboard`): one camera-facing quad, a lone particle | the quad's corner (`v.position` -1..1); `cg_Billboard` |
| `Ribbons` | A VFX ribbons slot (`CgVfxFrame.ribbons`): stateless strips of 32 segments, placed by the material | nothing: your `vertex()` assigns `v.world` from `cg_Ribbon` |
| `PathRibbons` | A VFX path-ribbons slot (`CgVfxFrame.pathRibbons`): stateless strips riding a beam's path | nothing: your `vertex()` assigns `v.world` from `cg_PathRibbon` and the path's rings |
| `GridVolume` | A VFX grid slot (`CgVfxGrid3D`): the box round a grid's tiles, drawn on its far wall | the box; `cg_Grid`; the grid atlas bound as `_GridView`, `_GridLight`, `_GridPages` |
| `FluidVolume` | A VFX fluid slot (`CgVfxFluid`): the box round a fluid's tiles, drawn on its far wall | the box; `cg_Fluid`; the fluid atlas bound as `_FluidShade`, `_FluidRestA`/`B`, `_FluidPages` |
| `Sequence` | A prefab part a clip plays on a sequence particle (`factories/sequence.glsl`); listed after `VfxMesh` | the part's vertices placed by its node; the material declares `FX_CLIPS` |
| `Tube` | A VFX tube slot: a path drawn as chunks of rings, ends open | the tube's vertices; `cg_Tube`; `uv0` = (blocks along, 0..1 around) |
| `TubeClosed` | A tube slot, its chunks capped | as `Tube`; an end cap's centre has angle -1 |
| `TubeVolume` | A tube slot, each chunk on a sphere round it | the sphere's vertices; `cg_Tube` |

**`cg_TangentToWorld`** (`Mesh`, `MeshParticles`) is the vertex's tangent, bitangent and normal in the world, in
`vertex()`: what a normal map is read in. Every mesh carries a tangent (`cg_Tangent`, its bitangent's sign in `w`):
the file's, or MikkTSpace's made when it loads, as Unreal's mesh build makes them. Pass it to `surface()` through your
`v2f`:

```glsl
struct v2f { vec2 uv0; mat3 tangentToWorld; };
void vertex(inout CgVertex v, out v2f o) {
    o.uv0 = v.uv0;
    o.tangentToWorld = cg_TangentToWorld;
}
void surface(in v2f i, inout CgSurface s) {
    vec3 n = texture(_Normal, i.uv0).xyz * 2.0 - 1.0;          // tangent space: x along u, y along v
    s.normal = normalize(i.tangentToWorld * n);                  // ShadingModel DefaultLit lights by it
}
```

**`CG_OBJECT_POSITION`** is what is drawn's position, camera-relative, under every factory: the mesh's origin, or for
a particle its system's bounds' centre (Unreal's ObjectPositionWS).

**`cg_Particle`** is the particle the vertex belongs to, readable in `vertex()` and `surface()`:

| `cg_Particle.` | Is |
|---|---|
| `color` | its colour, linear; alpha its opacity |
| `relativeTime` | age over lifetime, 0..1 |
| `random` | 0..1, fixed for its life |
| `velocity` | xyz its direction, w its speed (blocks a second) |
| `size`, `positionAndSize`, `spriteRotation` | its width and height; its centre and radius; its turn |
| `subUVCoords0`, `subUVCoords1`, `subUVLerp` | its two flipbook frames and the blend between them |
| `dynamicParameters[4]` | Niagara's dynamic material parameters: `cg_dynamic_parameter(cg_Particle, i, default)` |
| `light` | the world's light where it is: a lit particle is lit by it without you writing `s.light` |
| `opacity`, `heat` | its record's opacity and heat, as its module wrote them |
| `record` | its record: `CG_PARTICLE_SEED(cg_Particle.record)`, `CG_PARTICLE_AGE(...)` and the rest of `particle.glsl` |

`Sprites` also hands `vertex()` **`cg_SpriteAxes`**: the placed vertex's right, up and normal in the world. A strip's
side is its right, so a trail that widens pushes `v.world` along `cg_SpriteAxes[0]`.

**`cg_Vfx`** is the effect drawing it, readable in both functions under any VFX factory: `cg_Vfx.age` (seconds),
`cg_Vfx.seed` (fixed for the effect), `cg_Vfx.row`, and `cg_Vfx.presence`. You never apply `presence`, the
fade of an ending: the VFX factories apply it to all the material adds.

**`cg_VfxMesh`** and **`cg_Billboard`** are the slot's own values, readable in both functions: `.size` (the layer's
size; a billboard's half size in blocks) and `.values`, the four the effect documents for the slot (an intensity, a
progress, a particle's life and seed). `cg_Billboard.right` and `.up` are the camera's axes, for a `vertex()` turning
the quad.

**`cg_Grid`** and **`cg_Fluid`** are the volume to march: `.index` its place in the atlas, `.cell` its cell in
blocks, `.lo` and `.hi` the box, `.corner` the grid's low corner, `.size` the layer's size; a grid's `.extinction`, a
fluid's `.weight` (its first UV grid's). The march is the material's (`fx_scatter_box`, `lib/vfx/sparse.glsl`); it names the
depth its light came from with `s.volumeDepth`.

**`cg_Ribbon`** and **`cg_PathRibbon`** say where the vertex lies on its strip: `.index` the strip, `.along` 0..1 down
it, `.side` -1 or 1 across it. Those three are the vertex stage's: pass what the pixel needs in your `v2f`.
`cg_Ribbon.size` and `.values` are the slot's, as `cg_VfxMesh`'s; `cg_PathRibbon.row`, `.header` and `.origin` find
the path in `_FxPath` (`fx_ring_at`), and `.intensity` is the slot's. Copy it once, `CgPathRibbon r = cg_PathRibbon;`:
its header is a texture read.

```glsl
// A strip down each ribbon, facing the eye
Material { BlendMode Additive  ShadingModel Unlit  Faces Both  VertexFactory Ribbons }
struct v2f { float side; };
void vertex(inout CgVertex v, out v2f o) {
    CgRibbon r = cg_Ribbon;
    vec3 p = (CG_OBJECT_TO_WORLD * vec4(fx_sphere_dir(vec2(r.index * 0.1, 0.3)) * r.along, 1.0)).xyz;
    v.world = fx_ribbon_vertex(p, mat3(CG_OBJECT_TO_WORLD) * vec3(0.0, 0.0, 1.0), CG_CAMERA_POSITION, 0.05, r.side);
    o.side = r.side;
}
void surface(in v2f i, inout CgSurface s) { s.emissive = vec3(1.0 - abs(i.side)); }
```

```glsl
// A puff that fades as it ages
Material { BlendMode Translucent  VertexFactory Sprites }
Properties { _Puff ("Puff", sampler2D) = "white" }
struct v2f { vec2 uv0; };
void surface(in v2f i, inout CgSurface s) {
    s.baseColor = cg_Particle.color.rgb * texture(_Puff, i.uv0).rgb;
    s.opacity = cg_Particle.color.a * (1.0 - cg_Particle.relativeTime);
}
```

**`cg_Tube`** is where on the path the vertex is:

| `cg_Tube.` | Is |
|---|---|
| `ring` | the ring it sits on: `position` (from the origin), `radius`, `tangent`, `arc` (blocks along the path), `normal`, `intensity`. A volume's: its chunk's first |
| `angle`, `cap` | 0..1 around the tube; -1 on the first ring, 1 on the last, 0 between |
| `origin` | the effect's origin, camera-relative: `cg_Tube.origin + cg_Tube.ring.position` is the ring's centre |
| `header` | the path's ring count, length, seed and age |
| `row`, `first`, `owned`, `size` | the path's row in `_FxPath`, the chunk's first ring, how many it owns, the layer's size: what tracing a ray through the rings reads |

```glsl
// A beam's skin, pushed out from its axis where a surge passes
Material { BlendMode Additive  ShadingModel Unlit  Faces Both  VertexFactory Tube }
struct v2f { float along; };
void vertex(inout CgVertex v, out v2f o) {
    v.world += v.normal * 0.1 * cg_Tube.ring.intensity;
    o.along = cg_Tube.ring.arc;
}
void surface(in v2f i, inout CgSurface s) { s.emissive = vec3(fract(i.along)); }
```

**Only what `surface()` names reaches the pixel.** Reading `cg_Particle.color` in `surface()` passes the colour and
nothing else, so naming one field costs one value; `vertex()` reads any of them free.

### 5.3 Writing your own factory

A factory is a file. `VertexFactory mymod:Ribbons` reads **`assets/mymod/shaders/factories/Ribbons.factory`** the
first time a material names it (a bare name, like `Sprites`, is the engine's:
`crystalgraphics:shaders/factories/Sprites.factory`; open those for working examples).

```glsl
// assets/mymod/shaders/factories/Ribbons.factory
Factory { VertexType none  Parameters cg_Ribbon }          // its program's vertex format; its parameters' name
EngineBuffers { myribbons }                                 // the engine buffers its draws bind
Tags { "Ribbon" = "Flat" }                                  // tags its renderer reads (optional)
Properties { _Points ("Points", sampler2D) = "black" }      // values its draws bind: a material may not declare them

Declarations {                                              // GLSL every material drawn by it gets
    #include "mymod:shaders/ribbon.glsl"
    RibbonPoint cg_Ribbon;
}

Parameters {                                                // what a material may read of cg_Ribbon in surface()
    float width;
    flat int segment;                                       // integers are flat
    vec3 frame.normal;                                      // a nested field, dotted
}

void fill(inout CgVertex v) {                               // fills every field of v, world last
    cg_Ribbon = ribbon_point(_Points, CG_VERTEX_ID);
    v.position = cg_Ribbon.local;
    v.normal = cg_Ribbon.frame.normal;
    v.color = vec4(1.0);
    v.uv0 = cg_Ribbon.uv;
    v.uv1 = v.uv0;
    v.uv2 = v.uv0;
    v.uv3 = v.uv0;
    v.world = cg_Ribbon.world;
}
```

| Block | Says |
|---|---|
| `Factory { }` | `VertexType` (required: `spatial` reads a mesh, `none` reads nothing); `PlacesNothing On` if a material must place each vertex itself; `Parameters <name>` |
| `EngineBuffers { }` | engine buffer tokens its draws bind (`CgEngineBufferRegistry`) |
| `Tags { }`, `Properties { }` | added to every material it draws |
| `Keywords { }` | its own switches, as a material's, declared for every material drawn by it (`Sequence`'s `FX_ON_MESH_PARTICLES`, so they serve the mesh particles usage) |
| `Declarations { }` | GLSL at file scope in both stages: includes, the parameters' variable |
| `Parameters { }` | each field a fragment may read: `type name;`, arrays as `vec4 d[4];` |
| `fill(inout CgVertex v)` | runs in the vertex stage with the vertex format's attributes (`cg_Position`, …) in scope |
| `defaults(inout CgSurface s)` | optional, runs in the pixel stage before the material's `surface()`: what it starts from (a particle's own light) |
| `Factory { Fade <expression> }` | optional: fades all the material adds by that value after `surface()`, by its blend mode (an ending's fade: `cg_Vfx.presence`), so no material applies it |
| `Factory { Usage <KEYWORD>, … }` | optional: the keywords its draws compile a material under (`FX_ON_TUBE`), what a material listing it beside another branches on; one a draw kind it serves (`MeshParticles`: `FX_ON_MESH_PARTICLES, FX_ON_SPRITES, FX_ON_RIBBONS`) |

A factory has a pixel side as Unreal's does: `defaults` and `Fade` are where a draw kind's convention lives once, rather
than in every material drawn by it.

**A factory describes what is drawn; something must still draw it.** The file says what the material reads; a renderer
of yours (Java) records the draws that bind those buffers and properties. A factory with no renderer behind it
compiles, and nothing ever draws it.

**One material, several factories.** A material drawn by more than one lists them, the first the base; it is compiled
for each, and its code tells them apart by the others' `Usage` keywords, as Unreal compiles a material once per vertex
factory it is used with:

```glsl
Material { BlendMode AlphaComposite  VertexFactory VfxMesh, Sequence }
void vertex(inout CgVertex v, out v2f o) {
#ifdef FX_ON_SEQUENCE
    o.opacity = FX_SEQUENCE_OPACITY;   // only a sequence's node has one
#else
    o.opacity = 1.0;
#endif
}
```

Factories listed together share a vertex type, and at most one has parameters: read them only under its keywords.
Every factory but `Mesh` and `Procedural` has a `Usage` keyword, so any of them may follow the first; those two are
bases, as Unreal's static mesh takes no usage flag.

**Meshes and particles both** (a game's material marked for static meshes, mesh particles and sprites): list `Mesh`
then `MeshParticles`. Static and skeletal meshes take `Mesh`; every particle draw (a mesh, a sprite, a strip) takes
`MeshParticles` and reads `cg_Particle`:

```glsl
Material { BlendMode Translucent  VertexFactory Mesh, MeshParticles }
void surface(in v2f i, inout CgSurface s) {
    vec4 tint = vec4(1.0);
#if defined(FX_ON_MESH_PARTICLES) || defined(FX_ON_SPRITES) || defined(FX_ON_RIBBONS)
    tint = cg_Particle.color;   // the particle's colour tints the texture
#endif
    s.baseColor = texture(_MainTex, i.uv0).rgb * tint.rgb;
}
```

`Sprites` cannot stand beside `Mesh`: it reads no vertex data (`VertexType none`). `MeshParticles` draws sprites too,
placing each corner itself.

A factory built at run time can be registered instead of written as a file
(`CgVertexFactory.register(CgVertexFactory.builder("Ribbons")...build())`); a registration is found before a file.

---

## 6. Examples (surface)

```glsl
// An opaque mesh, lit
#domain surface
Properties { _Albedo ("Albedo", sampler2D) = "white" }
struct v2f { vec2 uv0; };
void surface(in v2f i, inout CgSurface s) { s.baseColor = texture(_Albedo, i.uv0).rgb; }
```

```glsl
// Leaves: masked, both faces
#domain surface
Material { BlendMode Masked  Faces Both }
Properties { _Leaf ("Leaf", sampler2D) = "white" }
struct v2f { vec2 uv0; };
void surface(in v2f i, inout CgSurface s) {
    vec4 t = texture(_Leaf, i.uv0);
    s.baseColor = t.rgb;
    s.opacityMask = t.a;
}
```

```glsl
// Sparks that bloom: glow only, no colour draw
#domain surface
Material { BlendMode Additive  ShadingModel Unlit  VertexFactory Sprites }
void surface(in v2f i, inout CgSurface s) { s.emissive = cg_Particle.color.rgb * 6.0; }
```

```glsl
// A heat haze: one distortion draw, nothing else
#domain surface
Material { BlendMode Translucent  ShadingModel Unlit }
Properties { _Ripple ("Ripple", sampler2D) = "black" }
struct v2f { vec2 uv0; };
void surface(in v2f i, inout CgSurface s) {
    s.refraction = (texture(_Ripple, i.uv0 + CG_TIME * 0.1).rg - 0.5) * 0.02;
}
```

---

## 7. Post materials

A post material draws **over the whole screen** at a point in the frame: a grade, a fog, a filter. You write the pixel;
the engine draws the screen-covering triangle, holds depth off and blends nothing.

```glsl
// mymod:shaders/post/desaturate.shader
#domain post
Material { Location SCENE }
Properties { _Amount ("How grey", float, range(0, 1)) = 1 }
void surface(in CgScreen i, inout CgPostSurface s) {
    vec3 c = s.color;
    s.color = mix(c, vec3(dot(c, vec3(0.2126, 0.7152, 0.0722))), _Amount * POST_WEIGHT);
}
```

```java
CgPostMaterial grey = CgPost.client().material("mymod:shaders/post/desaturate.shader");   // at its Location
grey.weight(0.5f);                       // POST_WEIGHT in the shader; 0 draws nothing
grey.remove();
```

| `CgScreen` | Is |
|---|---|
| `uv` | 0..1 across the screen, from the bottom left |
| `pixel` | the pixel, `gl_FragCoord.xy` |

| `CgPostSurface` | Starts as | Is |
|---|---|---|
| `color` | the scene's colour, where `surface()` reads it before writing | what the pixel becomes |
| `opacity` | `1` | how much of `color` replaces the scene: naming it mixes over the scene |

**`Location`** is where in the frame it draws (`CgPostPoint`); `CgPost.client().material(path, point)` puts it somewhere
else.

| `Location` | Draws onto |
|---|---|
| `SURFACES` | the lit solid world, before anything see-through: reads custom depth, normals and custom data |
| `TRANSLUCENT` | the world before the separate translucency is laid over it |
| `SCENE` | the finished world, linear HDR, before bloom: what it draws blooms |
| `HDR` | the finished world after bloom is taken, before the tonemap: linear, never bloomed |
| `DISPLAY` | the final picture, in the screen's encoding: an outline, a CRT filter |

`Material { }` takes `Location`, `SceneColorMargin` and `ColorSpace`. `SceneColorMargin` is how far past its own pixel
it samples the scene, 0.001 (its own pixel) by default; a blur reading its neighbours sets more. It reads the scene by
naming it: `CG_SCENE_COLOR(uv)`, `CG_SCENE_EYE_DEPTH(uv)`, `CG_CUSTOM_STENCIL`, `CG_CUSTOM_DATA`,
`CG_SCENE_WORLD_NORMAL`.

**It works in linear light**, as Unreal's do: `s.color` starts as the scene decoded, and what it writes is encoded back
where the screen is stored sRGB. Reading the scene anywhere but its own pixel, decode it the same way:
`cg_PostDecode(CG_SCENE_COLOR(uv).rgb)`. A step into its own `Target` keeps linear.

`ColorSpace Target` works on the values the screen stores instead, nothing decoded or encoded: an effect on the
picture as shown, such as a negative.

```glsl
#domain post
Material { Location DISPLAY  ColorSpace Target }
void surface(in CgScreen i, inout CgPostSurface s) { s.color = mix(s.color, 1.0 - s.color, POST_WEIGHT); }
```

### 7.1 Several steps

A blur, a glow, anything that works at a smaller size first, is a chain of **steps**. Each step but the last draws into
a texture of its own; each later step reads it; the last draws onto the screen.

```glsl
// soft_glow.shader: the bright parts, blurred at half size, added back
#domain post
Material { Location SCENE }
Properties { _Threshold ("Brightness that glows", float) = 1  _Strength ("Glow", float) = 0.5 }

Step bright {
    Target RGBA16_FLOAT  Scale 0.5                   // its own texture: the format, half the screen's size
    void surface(in CgScreen i, inout CgPostSurface s) {
        s.color = max(s.color - _Threshold, 0.0);
    }
}

Step blur {
    Target RGBA16_FLOAT  Scale 0.5
    void surface(in CgScreen i, inout CgPostSurface s) {
        vec2 texel = 1.0 / vec2(CG_STEP_SIZE(bright));     // its size, in texels
        s.color = (CG_STEP(bright, i.uv + vec2(texel.x, 0.0)).rgb + CG_STEP(bright, i.uv - vec2(texel.x, 0.0)).rgb) * 0.5;
    }
}

Step final {                                         // the last: onto the screen
    void surface(in CgScreen i, inout CgPostSurface s) {
        s.color += CG_STEP(blur, i.uv).rgb * _Strength;
    }
}
```

- Steps run in the order written. `CG_STEP(name, uv)` samples an earlier step; `CG_STEP_SIZE(name)` is its size.
- Every step but the last needs a `Target` (a `CgFormat`: `RGBA16_FLOAT`, `RG11B10_UFLOAT`, `RGBA8_UNORM`, …) and may
  set a `Scale` (its share of the screen, above 0 and at most 1).
- Helper functions outside the steps are shared by all of them.

---

## 8. UI materials

### 8.1 What a ui material is

A ui material colours **an element on a canvas** (`docs/UI.md`): a box, a stroke, a piece of text. You say what
colour the element is at a pixel; the engine does everything every UI element needs and every hand-written UI shader
used to repeat: the clip (an element inside a scrolled panel stops at its edge), the item's opacity (a fading window),
the antialiased edge, and premultiplying for the blend.

```glsl
// mymod:shaders/ui/pill.shader: a rounded bar with a gradient
#domain ui
#include "crystalgraphics:shaders/lib/sdf.glsl"
Properties { _Top ("Top", color) = (1, 1, 1, 1)  _Bottom ("Bottom", color) = (0.8, 0.8, 0.8, 1) }
void surface(in CgUiInput i, inout CgUiSurface s) {
    float d = sdf_rounded_box(i.local - i.size * 0.5, i.size * 0.5, vec4(min(i.size.x, i.size.y) * 0.5),
            vec4(min(i.size.x, i.size.y) * 0.5));
    s.color = mix(_Top, _Bottom, i.param.y) * i.color;
    s.premultiplied = false;                         // straight alpha: the primitive premultiplies it
    s.coverage = sdf_coverage(d, 1.0);               // its own edge, instead of the box's
}
```

```java
CgMaterial pill = CgMaterial.load("mymod:shaders/ui/pill.shader");
canvas.box(x, y, 120, 16).fill(0xFF40A0FF).material(pill).draw();
```

| `CgUiInput` | Is |
|---|---|
| `uv` | the element's texture coordinates: a box's image region; a curve's `(t, 0)` along it |
| `param` | 0..1 across the element (past either end on its antialiased edge) |
| `local`, `size` | the pixel's place inside the element and the element's size, in the canvas's units: CSS pixels under CrystalGUI, whatever its UI scale (`fwidth(i.local)` is a screen pixel's size in them) |
| `color` | the element's colour, straight alpha: a box's fill or tint, a curve's along its gradient, a text layer's paint |
| `custom0`, `custom1` | zero on the canvas's elements; a primitive of your own may fill them |
| `radiiX`, `radiiY` | a box's corner radii, across and down, top-left, top-right, bottom-right, bottom-left, as `sdf_rounded_box` takes them, both negative where the corner is cut straight; `cg_ui_corner_radius(i)` is the one at the pixel's corner. `cg_ui_edge_distance(i)` is how far in from the border the pixel is, followed round those corners, with no crease from corner to middle: for light or a line round the box; `(i, radius)` and `(i, radius, soften)` choose a rounder turn. Zero on any other element |
| `distance` | on a `Text` step (a glyph, a picture's silhouette), the shape's distance field, Unreal's Font Signed Distance: `x` its signed distance (the median, + inside), `y` its true distance (round at corners), both in its units (an em of text, a picture's height), `z` screen pixels per unit, `w` the step's own coverage. On a box shadow, § 8.5. `(0, 0, 0, 1)` on any other element (§ 8.4) |

| `CgUiSurface` | Starts as | Is |
|---|---|---|
| `color` | the element's paint: on a box its fill, image, gradient and border, **premultiplied**; elsewhere `i.color` | the colour |
| `coverage` | the element's antialiased edge | how much of the pixel it covers, 0..1 |
| `premultiplied` | `true` on a box (`Element`), `false` on a curve or text | whether `color` is premultiplied: set it `false` when you write straight alpha |

#### Arguments from a stylesheet

Under CrystalGUI, CSS names a material asset (`assets/<namespace>/materials/<name>.yaml`) and may give it values,
as `<name> <value>` pairs after the id:

```css
.badge { background-image: material(mymod:neon, _First #ff4aa8, _Speed 2, GLOW on, SHAPE hard); }
.title { fill-image: material(mymod:neon, _First var(--accent)); }
.card  { background-image: material(mymod:frost, _Noise url(textures/noise.png)); }
```

They draw a **child of the material**, as a material file with `parent:` and those `values:`, `textures:` and
`keywords:` would.

| The name is | The value is |
|---|---|
| a `float` or `int` property | a number; `px` is dropped, `%` is a hundredth |
| a `vec2` or `vec4` property | 2 or 4 numbers with spaces; a `vec4` also takes a colour |
| a `color` property | any CSS colour |
| a `sampler2D` property | `url()` of any picture, as an image property takes one. A PNG, HDR or EXR resource or file loads as a texture asset (its settings file, wrapping by default); anything else shows its first frame, clamped |
| a keyword | `on` or `off` |
| a one-of (`SHAPE = SOFT \| HARD`) | one of its values, any case |

- A name the material does not take, or a value of the wrong kind, is left out with one warning; the rest apply.
- A name given twice, or a comma with no pair, refuses the declaration.
- Switched keywords and one-ofs are built with the material. Any other combination is built the first time it is
  asked for, in the background: the element draws once it is ready. Each is a program kept for the session, so mark a
  keyword CSS switches at runtime `switched`.
- A `transition` mixes numbers, vectors and colours between two sets of one material with the same keywords and
  textures. Changing a `var()` alone starts it.
- Each distinct set of values is its own draw: 100 cards in 100 colours are 100 draws.

### 8.2 Primitives: which element it colours

A **primitive** is the kind of canvas element a ui material is drawn on: the ui domain's vertex factory. It is more
than where the vertices come from, because each kind of element also finishes the pixel its own way: a box's edge is
its quad's border, a stroke's coverage comes from its curve, a glyph's from its distance field. So a primitive wraps
your `surface()` on both sides:

```
the element's record ─▶ primitive's vertex ─▶ primitive fills CgUiInput ─▶ your surface() ─▶ primitive finishes:
                                                                                              coverage, clip, opacity,
                                                                                              premultiply
```

```glsl
Material { Primitive Element }       // Element (default) | Curve | Effect | mymod:Ring
```

| `Primitive` | Drawn with | Before `surface()` | After it |
|---|---|---|---|
| `Element` | the canvas's `box(...).material(m)` (`api.canvas.CgCanvas`): boxes, images, a widget's brush, a layer's material filter | `uv`, `param`, `local`, `size`, `color` the box's tint; `s.color` its paint (colour, image, gradient, border), **premultiplied** | clip, its effect node's opacity, HDR intensity, the blend's write; never depth-tested |
| `Curve` | the canvas's own paths, splines and triangles: lines, Bézier strokes, fills | `color` along the stroke, `uv.x` = `t` along it, `local` the point; `coverage` the stroke's | drops what is invisible, then clip, opacity, the blend's write |
| `Effect` | one step of a `CgEffect`, on text or a picture: a fill, a stroke, a shadow, a glow, a bevel side or a satin (§ 8.4) | `color` the paint, its gradient applied; `distance` to the shape's edge | the shape's coverage (a glyph's or a picture's field), text's gamma, premultiply |

```glsl
// Text that shimmers: the paint only; the glyph's shape is the engine's
#domain ui
Material { Primitive Effect }
void surface(in CgUiInput i, inout CgUiSurface s) {
    s.color.rgb *= 0.8 + 0.2 * sin(i.param.x * 12.0 + CG_TIME * 4.0);
}
```

**Drawn under any blend.** A ui material draws `PREMULTIPLIED` as loaded (`CgMaterial.load(path)`); drawn under another
(`CgMaterial.load(path, CgMaterialState.builder().blend(CgBlendMode.ADDITIVE).build())`), the primitive writes what
that blend wants, as Unreal's simple element shader does: straight alpha under `ALPHA`, weighed by its alpha under
`ADDITIVE` and `SUBTRACT`, toward white where it is transparent under `MODULATE`. Your `surface()` is the same for all.

**Its colour is sRGB**, as the canvas's is: drawn into a linear scene the engine decodes it. `Material { ColorSpace
Target }` says the material converts itself, as glass does over a backdrop already in the target's encoding.

**An image** is `_MainTex`, which `Element` declares: a box's `image(...)` binds it, and `s.color` already holds it
tinted. `Element` also declares `_MainArray`, a `sampler2DArray` a brush over a 2D array binds (`CgBrush.layer`). A material that reads the image itself samples at `i.uv`; the shipped
one that does is `CgUiMaterials.image`:

```glsl
// An image's luminance, tinted by the box's colour
#domain ui
void surface(in CgUiInput i, inout CgUiSurface s) {
    vec4 t = texture(_MainTex, i.uv);
    s.color = vec4(i.color.rgb * dot(t.rgb, vec3(0.2126, 0.7152, 0.0722)), t.a * i.color.a);
    s.premultiplied = false;
}
```

### 8.3 Writing your own primitive

A new way to finish an element is a file, **`assets/mymod/shaders/ui/primitives/Ring.primitive`**, read when a
material says `Primitive mymod:Ring`. It is real GLSL: a `v2f`, a `vertex()`, and a `fragment()` that fills a
`CgUiInput` and a `CgUiSurface`, runs the material at **`CG_SURFACE(input, s)`**, then writes `fragColor`. The engine's
three (`crystalgraphics:shaders/ui/primitives/Element.primitive`, `Curve`, `Effect`) are the examples to start from.

```glsl
// assets/mymod/shaders/ui/primitives/Ring.primitive
Primitive { Queue Transparent }
EngineBuffers { element clip }                      // the canvas's box records, and its clips
Keywords { THICK ("A wider band") }                 // its own switches, as a material's (optional)
Declarations { #include "mymod:shaders/ring.glsl" }   // GLSL every material on it gets
Properties { }                                      // values every material on it gets (optional)

RenderState {
    Blend ONE ONE_MINUS_SRC_ALPHA                   // premultiplied, as a ui material is loaded
    Cull OFF
    DepthTest ALWAYS
    DepthWrite OFF
}

// its own fields: the _cg_in_ prefix keeps them apart from a material's
struct v2f { vec2 _cg_in_param; float _cg_in_index; };

void vertex(out v2f o) {
    int n = CG_ELEMENT_INDEX;                       // six vertices a record, pulled by index
    vec4 r = CG_ELEMENT(n).rect;
    o._cg_in_param = cg_element_corner();
    o._cg_in_index = float(n);
    vec3 p = vec3(mix(r.xy, r.zw, o._cg_in_param), 0.0);
    gl_Position = cg_ProjMatrix * cg_ViewMatrix * vec4(cg_spatial_point(CG_ELEMENT(n).node, p), 1.0);
}

void fragment(in v2f i, out vec4 fragColor) {
    int n = int(i._cg_in_index + 0.5);
    float clip = cg_clip_coverage(float(CG_ELEMENT(n).clip));   // before the material: it takes derivatives
    vec4 r = CG_ELEMENT(n).rect;
    CgUiInput ui;
    ui.param = i._cg_in_param;
    ui.uv = ui.param;
    ui.size = r.zw - r.xy;
    ui.local = ui.param * ui.size;
    ui.color = cg_element_unpack(CG_ELEMENT(n).color);
    ui.custom0 = vec4(0.0);
    ui.custom1 = vec4(0.0);
    ui.distance = vec4(0.0, 0.0, 0.0, 1.0);         // no shape's field: neutral
    ui.radiiX = ui.radiiY = vec4(0.0);              // no corners
    CgUiSurface s;
    s.color = ui.color;
    s.coverage = ring_coverage(ui.param);           // what makes it a ring
    s.premultiplied = false;
    CG_SURFACE(ui, s);                              // the material runs here
    fragColor = cg_UiWrite(s, s.coverage * clip * cg_effect_opacity(CG_ELEMENT(n).node));   // as the blend wants it
}
```

As with a factory, the file is the shader side; the canvas side (recording elements into the buffers it reads) is
Java. A primitive over the canvas's own box records, like this ring, needs none:
`canvas.box(x, y, w, h).fill(argb).material(ringMaterial).draw()` draws it.

---

### 8.4 A material that draws its own edge

On `Primitive Effect`, a material paints one step of a `CgEffect` (`PAINT.md` § *Effects*): a fill, a stroke, a shadow,
a glow, a bevel side or a satin, of text or of a picture. It reads the shape's distance in `i.distance`. By default the step's coverage
multiplies whatever it answers, so it only colours the shape. A **stencil** step
(`CgEffect.Step.stencil(true)`, a file's `stencil: true`, Unreal's `bMaterialIsStencil`) leaves the shape to it:
the quad is filled by the material, and its alpha is the coverage. Pushing the edge in or out is then the material's:

```glsl
#domain ui
#include "crystalgraphics:shaders/lib/noise.glsl"
Material { Primitive Effect }

// Flames off an outer glow: the shape's edge pushed out by noise rising through it
void surface(in CgUiInput i, inout CgUiSurface s) {
    float px = max(i.distance.z, 1e-4);                     // screen pixels per unit (an em)
    float n = fbm4(vec2(i.local.x * 0.1, i.local.y * 0.1 + CG_TIME * 2.5));
    float edge = i.distance.y + 0.12 * n;                   // out by up to 0.12 em
    s.color.a *= clamp(edge * px + 0.5, 0.0, 1.0);          // the coverage of what is inside the new edge
}
```

```java
CgEffect fire = CgEffect.of(
        CgEffect.outerGlow("flames").paint(CgEffectPaint.material(flames)).stencil(true).blend(CgBlendMode.ADDITIVE),
        CgEffect.fill("fill"));
```

- **It reaches as far as the field does.** A glyph's field holds about 0.06 em past its edge (0.13 for a face with no
  dense script), a picture's a quarter of its size: past that the distance stops changing.
- `distance.w` is the step's own coverage, so a stencil material can still start from it, or a plain one ignore it.
- Every kind takes one: a burning fill, a flickering stroke, an inner glow that crawls. `demo/shape_fire.shader` has
  three, and `cgui-picture-effects` draws them on a word and a picture.

### 8.5 A material on a box shadow

A box's shadow takes its own material (`CgShadow.material`), on `Primitive Element`; the box's material never draws
it. The material colours the shadow's shape and the engine keeps its softness: the blur and the clip multiply what
`surface()` answers, so it reaches exactly as far as the shadow's blur and spread do.

```glsl
#domain ui

// An aura: the shadow's colour, banded by the distance from its edge, drifting outwards
void surface(in CgUiInput i, inout CgUiSurface s) {
    float bands = 0.75 + 0.25 * sin(i.distance.x * 1.2 + CG_TIME * 4.0);
    s.color = i.color * bands;
    s.premultiplied = false;
}
```

```java
canvas.box(x, y, 80, 100).fill(card).shadow(CgShadow.of(0, 0, 14, 4, 0xFFFFD166).material(aura)).draw();
```

| It is handed | |
|---|---|
| `s.color`, `i.color` | the shadow's colour; `s.color` premultiplied |
| `i.distance` | `x`, `y`: the signed distance to the shadow's edge, + where it is solid, in the canvas's units; `z`: screen pixels per unit; `w`: the softness at the pixel, 0 to 1 |
| `i.size`, `i.local`, `radiiX/Y` | an outer shadow: its shape, the box moved and grown by the spread. An inset one: the box, with the hole's radii |

In a stylesheet the material stands where the colour does, once: `box-shadow: 0 0 14px 4px material(mymod:aura);`.
A colour beside it refuses the declaration, and `s.color` starts white. A shadow whose material is still loading or has
failed is not drawn.

### 8.6 A material as a filter

`CgFilter.material` runs a material over a canvas layer's picture, on `Primitive Element`: the layer is drawn first,
then the material draws what shows.

```glsl
#domain ui
Material { Reach _Radius }             // how far past the element it draws

Properties { _Radius ("Radius", float) = 6 }

// A soft copy of the element behind itself
void surface(in CgUiInput i, inout CgUiSurface s) {
    vec4 around = vec4(0.0);
    for (int n = 0; n < 8; n++) {
        float turn = float(n) * 0.785398;
        around += texture(_MainTex, cg_ui_uv_offset(i, vec2(cos(turn), sin(turn)) * _Radius));
    }
    s.color += around / 8.0 * (1.0 - s.color.a);      // premultiplied throughout
}
```

```java
try (CgCanvasLayer layer = canvas.layer(x, y, w, h).filter(CgFilter.material(CgMaterial.load("mymod:shaders/ui/halo.shader")))) {
    canvas.fill(x, y, w, h, 0xFF4DE1FF);
}
```

| It is handed | |
|---|---|
| `_MainTex` | the element's picture, after the filter's earlier steps, premultiplied |
| `s.color` | that picture at the pixel |
| `i.uv` | 0 to 1 over the picture, which is the layer grown by the reach |
| `i.size`, `i.local` | the same grown picture, in the canvas's units |

- `Material { Reach }` is a length, or the name of a `float` property so a value can change it. Without it nothing draws
  past the element.
- `cg_ui_uv_offset(i, vec2(right, down))` is where to read that far from the pixel. Adding to `i.uv` gets the direction
  wrong: the picture lies bottom up.
- A material still compiling is left out until it can draw without waiting. One that does not compile, or of another
  primitive, is left out and logged once. The element then shows as without it.
- A layer with a material filter is redrawn every frame.
- `CgFilter.mix(from, to, t)` runs the picture through both chains and cross-fades them: one material becoming
  another, or `CgFilter.NONE` to fade one in.

#### As a backdrop filter

A `CgBackdropFilter` takes materials among its steps, any number, anywhere: each draws over what the steps before it
made of what is behind the pane.

```java
CgFilter rain = CgFilter.material(CgMaterial.load("mymod:shaders/ui/rain.shader"));
canvas.box(x, y, w, h).radius(12f).backdropFilter(CgBackdropFilter.of(CgFilter.blur(2f).then(rain))).draw();
```

The same shader reads the same, with these differences:

| It is handed | |
|---|---|
| `_MainTex` | what is behind the pane, after the earlier steps |
| `s.color` | that at the pixel |
| `i.uv` | where to read `_MainTex` for this pixel: a place on the screen, not 0 to 1 over the box |
| `i.size`, `i.local`, `radiiX`, `radiiY` | the box, in the canvas's units |

- The pane is clipped to the box's rounded corners. `Material { Reach }` is how far outside the box it may read.
- Steps after it work on its output: `ripple` then `blur` blurs the rippled view, and a second material takes the
  first's as its `_MainTex`. Between materials, blurs come before one luminosity, and a blur only merges with others
  in the same run.
- A lens, with its light and grain, goes over what the whole chain made.
- A material with another step after it, or a lens, draws the whole region around the pane, so those can read past
  the box; its `i.local` and `i.size` are still the box's.
- `CgFilter.mix` takes a material's place, its sides materials or `CgFilter.NONE`.
- Cost: a plain pane, and one ending in a single material, are one and two passes. Anything more adds a picture the
  size of the region for each material and each run of steps between.
- A rotated pane reads what is behind it unrotated.
- `CgFilter.material(CgFilter.Source)` is for a material still loading: the step is left out until it is there. A source
  whose values change, such as a transition, answers `moves()` and writes them in `write` before each draw.

#### In a stylesheet

```css
.card:hover { filter: grayscale(1) material(mymod:halo, _Radius 10); }
.panel      { backdrop-filter: blur(4px) material(mymod:rain, _Amount 0.5); }
```

- It takes arguments as every `material()` does, and `var()` works in them.
- A transition between two `material()` of one id, at the same place in the list, blends their arguments, in one
  draw. Where they pick other keywords or pictures, name two materials, or one side has nothing at that place
  (`none`, or a shorter list), each is drawn and the two cross-fade. A material against another function at the same
  place switches halfway through.
- Lengths in the shader are CSS pixels (`i.local`, `Reach`).

### 8.7 A material that changes one picture into another

A canvas layer can hold two pictures and let a material mix them (`CgCanvasLayer.transition`), on
`Primitive Element`.

```glsl
#domain ui

Properties {
    _To       ("To", sampler2D) = "black"
    _Progress ("Progress", float) = 0
}

// A wipe from the left
void surface(in CgUiInput i, inout CgUiSurface s) {
    if (i.uv.x < _Progress) s.color = texture(_To, i.uv);
}
```

```java
try (CgCanvasLayer change = canvas.layer(x, y, w, h).transition(wipe, progress)) {
    drawOld(canvas);
    change.next();
    drawNew(canvas);
}
```

| It is handed | |
|---|---|
| `_MainTex`, `s.color` | the first picture, premultiplied |
| `_To` | the second, premultiplied |
| `_Progress` | the layer's `progress`, as given |
| `i.uv` | 0 to 1 over the layer's rect, whatever of it shows |
| `i.size`, `i.local` | the rect, in the canvas's units |

- Both `_To` and `_Progress` are declared by the shader.
- The layer needs its rect, and takes no filter or mask: put those on a layer around it.
- Nothing is drawn past the rect.
- While the material compiles, or where it cannot draw, the two pictures cross-fade.

#### In a stylesheet

A `transition` item may end with the material that drives the change:

```css
.card {
    background-image: url("front.png");
    transition: background-image 0.6s ease material(mymod:wipe), opacity 0.2s;
}
.card:hover { background-image: url("back.png"); }
```

- It drives `background-image`, `overlay`, `outline` and `mask`. Any other property ignores it.
- `_Progress` is the eased value. Each side is drawn into its picture as the element would draw it, so any image works,
  a `material()` or a list of layers included.
- A change interrupted midway starts from what is on screen.
- While the material is loading, or if it fails, the change cross-fades.

## 9. `global`: the engine's own

For the renderer's own passes and a consumer's own mesh pass: a raw vertex and fragment pair, no outputs, nothing
applied for you. The one domain that writes `gl_Position` and a `RenderState`, and names the engine buffers it reads
(`EngineBuffers { curve clip }`), since nothing else draws it.

`Material { }` takes:

| Setting | Values | Does |
|---|---|---|
| `ColorSpace` | `Target` (default), `sRGB`, `Linear` | `Target`: its colour is written as it means it; `sRGB` is decoded into a linear scene, `Linear` encoded onto an encoded target, as a surface material's |
| `Queue` | `Overlay` (default), `Background`, `Geometry`, `AlphaTest`, `Transparent`, `AfterDistortion` | where a mesh pass of yours sorts among the world's draws |
| `Media` | `Off` (default), `On` | whether the smoke and gas in front of it dim it, as a translucent surface material's |
| `SceneColorMargin` | a number | how far past its pixel it samples the scene |

```glsl
#domain global
RenderState { Blend OFF  DepthTest ALWAYS  DepthWrite OFF  Cull OFF }
Properties { _Source ("Source", sampler2D) = "black" }
struct v2f { vec2 uv; };
void vertex(out v2f o) {
    o.uv = post_fullscreen_uv(CG_VERTEX_ID);
    gl_Position = vec4(o.uv * 2.0 - 1.0, 0.0, 1.0);
}
void fragment(in v2f i, out vec4 color) { color = texture(_Source, i.uv); }
```

Write a `surface`, `post` or `ui` material instead wherever one fits.

---

## 10. What the engine works out for you

| You | The engine |
|---|---|
| write `emissive`, `refraction`, … | draws the passes those need, and none it does not |
| name `CG_SCENE_COLOR`, `CG_SCENE_EYE_DEPTH`, … | copies or binds the scene for you |
| name `CG_GLOBAL_skill_darken` | binds the global parameters |
| name `CG_IMAGE_FRAME`, `CG_IMAGE_FRAME_AT` | keeps and binds a frame table beside each `sampler2DArray` property |
| name `cg_Particle.relativeTime` | passes that field, and only it, to the pixel |
| set `VertexFactory`, `Primitive` | binds what that factory or primitive reads |
| set `PerDrawValues On` | reads each property from the draw's row where its renderer gives one |
| write `#ifdef` on a keyword | compiles that combination once, the first time it is asked for |

---

## 11. Decal materials

A decal is a material projected onto what is already drawn, Unreal's deferred decal: a box in the world, and each
pixel of the scene inside it is painted by `surface()`. You write the same `surface()` a surface material does; the
`v2f` is filled for you from the projection.

```glsl
#domain decal
Material { DecalBlendMode Translucent }
Properties { _Crack ("Crack", sampler2D) = "white" }
struct v2f { vec2 uv0; };                     // uv0 across the box, world the point, normal the decal's facing
void surface(in v2f i, inout CgSurface s) {
    vec4 c = texture(_Crack, i.uv0);
    s.baseColor = c.rgb;
    s.opacity = c.a;
}
```

```java
CgDecalComponent crack = CgScene.client().decal(crackMaterial)
        .at(x, y, z).rotation(new Quaternionf().rotateZ((float) -Math.PI / 2))   // project along -X: here, down
        .size(0.5f, 2f, 2f)                    // half extents: depth 0.5, a 4 x 4 square
        .sortOrder(1)                          // drawn over decals of a lower order
        .fadeOut(5f, 1f, true)                 // after 5 s, fade for 1 s, then remove itself
        .spawn();
```

`Material { }` takes:

| Setting | Means |
|---|---|
| `DecalBlendMode` | `Translucent` (default): lit colour over the scene by `opacity`. `Stain`: multiplies the scene by `baseColor`. `Emissive`: adds `emissive`. `AlphaComposite`: premultiplied colour. `DBufferColor`, `DBufferColorNormal`, `DBufferColorRoughness`, `DBufferColorNormalRoughness`: Unreal's names, accepted so an Unreal decal reads unchanged, and drawn as `Translucent` with the outputs each names |
| `ShadingModel` | `DefaultLit` (default): lit by the scene's lights where it lands. `Unlit`: `emissive` is its colour |
| `Fog` | `On` (default) or `Off` |

- **Each mode writes only some outputs**: `Stain` takes `baseColor` and `opacity`, `Emissive` takes `emissive` and
  `opacity`. Naming another is an error that lists the outputs the mode takes.
- **Modes that would change the lighting of the surface underneath are refused**: `Normal`, `DBufferNormal`,
  `DBufferRoughness`, `DBufferNormalRoughness`, `AmbientOcclusion`, `Volumetric`. They need a deferred renderer's
  G-buffer, which this renderer does not have.
- **No `RenderState`, no `vertex()`**: how a decal blends is its `DecalBlendMode`, and its box is drawn by the engine.
- **The projection runs along the box's -X**: Unreal's convention. `size(x, y, z)` gives half extents, so `x` is how far
  the decal reaches into a surface and `y`, `z` are its half width and half height.
- **Its fade multiplies `opacity`**: `fadeIn`, `fadeOut` (and `removeAfter`), and `fadeScreenSize` to fade a decal
  that has become a few pixels.
- **Where it draws**: in the engine's decal pass, after the opaque scene and before translucency, reading the scene's
  depth. Run it from a render stage with `frame.meshPass(CgEnginePasses.DECAL)`; the world stages do not run it for
  you yet.

---

## Reference

### Things that fail, and why

| You wrote | It says | Because |
|---|---|---|
| `#pragma ...` | `Keywords { }`, `PerDrawValues On`, or a name | every pragma has a named home |
| a default that is no number, tuple or colour (`= golden`, `= (1, 0, 0)` on a `color`) | `'golden' is no default of _Tint, which takes 4 numbers or a CSS colour` | it would draw as clear black |
| `gl_Position` in a surface | move `v.world` | every pass projects the same `v.world` |
| `s.opacity` under `Opaque` | a translucent blend mode | an opaque material hides everything behind it |
| `s.opacityMask` without `Masked`, `ClipDepth` or `DepthPrepass` | one of those | nothing would cut |
| a `v2f` field with no `vertex()` and no auto name | write `vertex()`, or rename it | nothing would fill it |
| `cg_Tube` under `VertexFactory Sprites` | the factories that have it (an undeclared name, where none has been read yet) | a sprite has no tube |
| `_FxPath` declared under a tube factory | remove it | the tube's draw binds it |
| `VertexFactory mymod:X` with no file | the path it looked for | factories are found by name |
| `Location AFTER_WORLD` (or any name not a `CgPostPoint`) | `SURFACES`, `TRANSLUCENT`, `SCENE`, `HDR` or `DISPLAY` | the points are named for the frame's phases |

### Where things live

| What | Where |
|---|---|
| The engine's factories | `crystalgraphics:shaders/factories/*.factory` |
| The engine's ui primitives | `crystalgraphics:shaders/ui/primitives/*.primitive` |
| The structs `vertex()` and `surface()` take | `crystalgraphics:shaders/env/material/surface.glsl` |
| How a format file becomes passes (engine side) | `material/shader/`: `SurfaceDomain`, `GlobalDomain`, `PostDomain`, `UiDomain`, `DecalDomain`, `VelocityPass`, `CgShaderTemplates`; its `CLAUDE.md` |
| Precaching a material you draw | [`PRECACHE.md`](PRECACHE.md) |
