# Assets: the files an effect is made of

Every effect, emitter, material, sequence and camera shake is an **asset**: one YAML file in your mod's resources,
with a kind given by its folder. This page covers the file itself: what it holds, how a child inherits from its
parent, how the engine writes it back, and how Java code reads and edits one. Unreal readers: an asset is a
`UObject` package, a kind its `UClass`, and a child asset an instance whose properties override its archetype's.

## A file

```yaml
# assets/mymod/vfx/systems/kamehameha/charge.yaml  →  the id mymod:kamehameha/charge
_v: 1
delay: 0.5
emitters:
  - { id: h1, name: core, emitter: mymod:kamehameha/core }
  - { id: h2, name: sparks, emitter: mymod:kamehameha/sparks }
```

- **The id is the path.** `assets/<namespace>/<kind folder>/<path>.yaml` is `<namespace>:<path>`.
- **`_v` comes first**: the kind's file version. An older file is upgraded on read, one step a version.
- **Then `parent` and `units`, if any; then the kind's keys in their declared order; `editor` and `remove` last.**
- **`editor`** holds what only tools read: layout, notes, an import's provenance. The engine never reads it, and the
  cooked form drops it. A comment in a file becomes a note there (below).

### The kinds

| Kind | Folder | | Kind | Folder |
|---|---|---|---|---|
| `system` | `vfx/systems` | | `prefab` | `prefabs` |
| `emitter` | `vfx/emitters` | | `skeleton` | `skeletons` |
| `module` | `vfx/modules` | | `springs` | `springs` |
| `effect_type` | `vfx/effect_types` | | `rig` | `rigs` |
| `ending` | `vfx/endings` | | `retargeter` | `retargeters` |
| `material` | `materials` | | `sequence` | `sequences` |
| `texture` | `textures` | | `camera_rig` | `cameras/rigs` |
| `mesh` | `models` | | `shake` | `cameras/shakes` |
| `parameters` | `parameters` | | `field` | `fields` |
| `curve` | `curves` | | `cue` | `cues` |
| `text_style` | `ui/text_styles` | | `stage` | `stages` |
| `effect` | `ui/effects` | | | |
| `actor` | `actors` | | `net_type` | `net_types` |
| `emoji_pack` | `ui/emoji` | | | |

`tools/emoji/` makes a player's pack from a Discord server's emoji ([README](../../tools/emoji/README.md)).

### Shipping them in your mod

Put the files in your mod's jar under `assets/<your namespace>/`, by kind folder, and register nothing. As the game
starts, on the client and on the server, the engine looks at every loaded mod, mounts each namespace that holds
assets of the format, and **loads all of it behind the loading screen**, so a move gameplay plays a minute later is
already compiled.

> **⚠ Important: everything you ship is compiled at startup, and held in memory.** For an ordinary mod that is
> exactly right, and you do nothing: RPG-Core's 997 assets load in 6 s behind the screen, and nothing compiles in game
> time. It only matters when a namespace holds **thousands of assets of which you play a few**: a full export of a
> game's assets, every character's every move: Kakarot's and Sparking! Zero's, 25,000 assets together, retain about
> 4 GB of heap compiled, which can stop Minecraft. **Only a namespace like that needs a
> `preload.yaml`**, saying to load just what it names:
>
> ```yaml
> # assets/mylibrary/preload.yaml
> all: false        # compile only my cues at startup, not every asset I hold
> # ...plus exactly what is played, from this namespace or any other. An id, or a glob over ids:
> # * matches within one folder, ** across folders.
> sequence:
>   # Kakarot: Goku's Kamehameha, one folder and one name stem for the charge, shot, cut and every variant (23)
>   - kakarot_kit:Blueprints/Character/C001A/BTL/SKL/AM_C001A_S_SKL001*
>   # Sparking! Zero: Goku (0000, form 00)'s actSPM2, its montage, pieces, camera and sounds in five folders (26)
>   - spzero_kit:SS/**_0000_00_actSPM2*
> cue:
>   - kakarot_kit:Blueprints/Character/C001A/BTL/SKL/BP_Projectile_C001A_S_SKL001*   # its beam, a cue a variant (12)
> ```

| Your namespace | `preload.yaml` | Compiled behind the loading screen |
|---|---|---|
| A mod's own assets: the moves it plays | **none needed** | everything |
| A mod that also plays another namespace's assets | the globs, no `all:` | everything of its own, and what it names |
| Thousands of assets played in part (a game's full asset export) | `all: false` and the globs | its cues, and what it names |

- **What nothing loads ahead loads at its first play, in game time**: a hitch the first time a move is used. Each is
  counted and logged by id, `asset.unplanned-loads` and `… loaded in play: compiled in game time; declare it in its
  namespace's preload.yaml`. Add what it names to the file.
- **A move is its files' shared name**, which each kit spells its own way: Kakarot's one folder and stem, Sparking!
  Zero's character, form and act code in the middle of names in several folders. Everything those files reference
  (systems, materials, fields) loads with them.
- A kind is named short (`cue`) or whole (`crystalgraphics:cue`); a name that is no kind, or an id or glob that
  matches nothing mounted, warns. The log line `[crystalgraphics] assets ahead: N primaries (...)` says what was loaded.

```
assets/rpgcore/cues/ground_break.yaml           # tag: rpgcore:cue.ground_break (declares it), kind: burst, burst: { shake: ... }
assets/rpgcore/cameras/shakes/ground_break.yaml
```

```java
CgCueManager.server().execute(TAGS.require("rpgcore:cue.ground_break"), new CgCueParameters().at(x, y, z));
```

- **A namespace counts** where it holds `units.yaml`, `content.yaml` or `preload.yaml`, or a kind's folder other than
  `textures` and `models`, which every Minecraft namespace has. A mod with only Minecraft's own assets is left alone.
- **In a dev run** your source folder (`src/main/resources`) is mounted instead of the built copy, so a saved edit
  reloads while the game runs.
- **Ask what is loaded** with `CgModLoader`: `CgModLoader.isLoaded("geckolib")`, `CgModLoader.mod("rpgcore")`, the
  loader's `name()` and `version()`, and `development()` for a dev run.
- The log line `[crystalgraphics] assets: [rpgcore] mounted, 3 assets from 140 roots (0 jars opened) in 90 ms` says
  what was found and what it cost.

### Values

A number is a constant, or a map that names how it varies, so any number can become a range or a curve without its
key changing:

```yaml
size: 1.5                                   # a constant
size: { range: [1.0, 2.0] }                 # rolled per particle
size: { curve: mymod:fade_out }             # over the particle's life
size: { bind: user.charge, scale: 2.0 }     # read from a parameter
tint: { argb: 0xFF1858FF, intensity: 1.6 }  # a colour, HDR by its intensity
```

A key that takes no form (a name, a flag, a list of ids) takes only itself.

### A curve shared by many inputs

A curve used in many places lives in `curves/` and is named by its id, read as if its keys were written inline:

```yaml
# assets/mymod/curves/growth.yaml
_v: 1
type: float                                  # float, vector (three curves) or colour (four)
curves: [ { keys: [[0, 0.2], [0.3, 1.1, cubic_out], [1, 1]] } ]
```

```yaml
scale: { curve: mymod:growth, by: age }                          # any input taking a curve
scale: { curves: [mymod:growth, mymod:grow_y, mymod:growth], by: age }   # one float curve an axis
```

- **One curve fills every axis** of a vector input: `{ curve: c, by: age }` on a vec3 is `{ curves: [c, c, c] }`.
  A `vector` asset named by `curve:` gives each axis its own channel.
- The input's unit converts the asset's values, as it would inline ones.
- The id is a hard reference: the curve loads with the asset naming it, and a missing one fails it at load, by name.

### Curves and their easings

A curve's keys are `[time, value]`, then how the segment starting at that key runs: `constant`, `linear`, `cubic`
(Unreal's curve with its tangents) or an easing, with its argument after it where it takes one:

```yaml
curve: { keys: [[0, 0, back_out, 1.5], [0.4, 10, steps, 4], [1, 2]] }   # overshoots to 10, then down in 4 steps
curve: { keys: [[0, 0, sin_in_out], [1, 1]] }                         # slow at both ends
curve: { keys: [[0, 0, catmull_rom], [1, 4, catmull_rom], [2, 2]] }   # through each key
```

| Easing | Argument |
|---|---|
| `sin_*`, `quad_*`, `cubic_*`, `quart_*`, `quint_*`, `circ_*`, `expo_*`, `expo_unclamped_*` | none |
| `back_*`, `elastic_*`, `bounce_*` | their strength: 1.70158 times it, 1, 0.5 when absent |
| `steps` | how many: 2 when absent, at least 2 |
| `catmull_rom` | none: it passes through the key after its end |

- **`_in`, `_out` and `_in_out` of each family**: `out` is `in` mirrored, `in_out` half of each.
- **They compute GeckoLib's curves**, so a GeckoLib animation plays exactly as GeckoLib plays it: `back`, `elastic` and
  `bounce` are GeckoLib's formulas, not Penner's (`CgEasings`); `expo` is Unreal's, 0 at its start, and
  `expo_unclamped` GeckoLib's. `steps` reaches its key's value only at the segment's end.
- **An interpolation the format does not name fails at load**, naming it.

### Units

An asset's numbers are in its `units:` block, or its namespace's `units.yaml`, so a file exported from another
engine keeps that engine's numbers. The engine converts once, on load. A child's units are its parent's.

```yaml
units: { length: cm, axes: unreal, angles: degrees, rotation: unreal_rotator, time: { seconds: true, frames: 30 } }
```

A binding converts like a constant: everything in it is the asset's numbers, and its result converts by its input.
Here a user parameter in centimetres places particles in blocks:

```yaml
user:
  CylinderLength: { type: vec3, default: [20000, 0, 0] }    # centimetres, as the asset holds them
# a set_position module's input: 600 to 50000 cm along Unreal's x, so 6 to 500 blocks along the host's
position: { bind: user.CylinderLength, remap: { in: [[0, 0, 0], [100000, 0, 0]], out: [[600, 0, 0], [50000, 0, 0]] } }
```

- Only `user.` parameters convert: what the engine binds (`particles.`, `engine.`) is in host units already.
- A bound rotation fails at load: it does not convert yet.

## Inheritance

A file with `parent:` is a child. It writes only what differs from its parent, and everything else comes through:

```yaml
# mymod:kamehameha/charge_big
_v: 1
parent: mymod:kamehameha/charge
delay: 1.0                                                    # overrides the parent's 0.5
emitters:
  - { id: h2, name: big_sparks }                              # overrides one key of the parent's h2
  - { id: r7, after: h1, name: ring, emitter: mymod:ring }    # adds an emitter after the parent's h1
remove: [h3]                                                   # drops the parent's h3
```

- **Maps merge by key**: a child's key replaces its parent's, and a nested map merges the same way.
- **Lists of elements merge by `id`**: a child's element with a parent's id overrides it key by key, a new id is
  added at the end or where `after:` / `before:` puts it, `remove: [id]` drops one, and `enabled: false` keeps it
  but switches it off.
- **Any other list replaces whole**, and so does a value form: a child's `{ range: [...] }` replaces the parent's
  curve, never merges into it.
- **An element's id is permanent.** Renaming one breaks every child that overrides it; change its `name` instead.

Every resolved value knows where it came from (`CgOrigin`): `DEFAULT`, `INHERITED`, `MODIFIED` (inherited, with
something inside it changed), `OVERRIDDEN`, `ADDED`, `DISABLED` or `REMOVED`. That is what an editor greys out, and
what "reset to parent" clears.

### Children in one file

A family of one effect, such as a light, hard and huge ground break, fits in one file. Each child is written inline
under `children:`, in the block it derives from.

**A child inherits everything its parent has.** Write only the fields you want different; every field you leave out
is the parent's, nested ones included, merged as [Inheritance](#inheritance) says. Here `hard` changes `range` and
two of the shake's fields. Its `kind`, the shake asset, `in_world`, `inner` and `falloff` are all `ground_break`'s:

```yaml
# assets/mymod/cues/ground_break.yaml  →  mymod:ground_break, mymod:ground_break/hard, mymod:ground_break/huge
_v: 1
tag: mymod:cue.ground_break
kind: burst
range: 32
burst:
  shake: { shake: mymod:jolt, scale: 1, in_world: true, inner: 0, outer: 32, falloff: 1 }
children:
  hard: { range: 64, burst: { shake: { scale: 2, outer: 64 } } }    # tag mymod:cue.ground_break.hard
  huge:
    range: 128
    burst: { shake: { scale: 4, outer: 128 } }
    children:
      wide: { range: 256 }                                          # mymod:ground_break/huge/wide, from huge
```

So `hard` plays with `range: 64` and `shake: { shake: mymod:jolt, scale: 2, in_world: true, inner: 0, outer: 64,
falloff: 1 }`. `wide` inherits from `huge`, and through it from `ground_break`: it changes `range` alone.

`hard` reads exactly as this file would:

```yaml
# assets/mymod/cues/ground_break/hard.yaml
_v: 1
parent: mymod:ground_break
tag: mymod:cue.ground_break.hard
range: 64
burst: { shake: { scale: 2, outer: 64 } }
```

- **A child is an asset like any other**, with the id `<its block's id>/<name>`. Play it, reference it and load it by
  that id.
- **An empty child (`light: {}`) is an exact copy of its parent** under its own id and tag. To drop an inherited
  element, use `remove: [id]`; a list that is not of elements is replaced whole by the child's.
- **A name** is lower-case letters, digits and `_`, at most 32.
- **A child writes no `_v`, `parent` or `units`**: it takes its file's. Writing one fails at load.
- **Children nest**: a child's own `children` derive from it.
- **A field that names the asset follows its id**: a cue child that writes no `tag` takes its block's plus `.<name>`.
- **One id, one source**: a file and a child with the same id, or two cues with one tag, fail at registration,
  naming both.
- **The file is the unit of loading and hot reload**: saving it re-reads every loaded child it holds. A child added
  or renamed while the game runs is registered at the next start.
- **A child is the same effect.** A different one (a vanish and its reappearance) gets a file of its own, and so does
  a child of a parent in another file, with `parent:`.

## How a file is written

Every writer the engine has goes through one set of rules, so the same tree always gives the same bytes and a diff
shows only what changed:

- keys in declared order, then keys the kind leaves open (a section's channels, your own `user` values) in the
  order they were read;
- a value on one line; a list of elements one element per line; anything else on one line when it fits in 120
  columns, else as a block;
- floats in their shortest form that reads back the same (`0.1`, `1.0e-05`), colours as `0xAARRGGBB`;
- a string unquoted when it is a plain name or id, else JSON-quoted.

A comment is kept as a note: on a line of its own at the top, it becomes the asset's `editor.note`; at an element's
first line, that element's `editor.note`; anywhere else, a note on the key it sits beside, in `editor.notes`. Write a
note there directly and the writer puts it back where it came from.

```java
Object tree = CgAssetYaml.read(text);                    // comments moved into editor
String bytes = CgAssetYaml.write(tree, CgParticleKinds.SYSTEM);
String same = CgAssetYaml.canonical("vfx/systems/charge.yaml", text);   // what the engine would write
```

The cooked form, what a built mod ships, is the same tree in binary without its `editor` blocks:

```java
byte[] cooked = CgAssetBinary.cook((Map<?, ?>) tree);
Map<Object, Object> back = CgAssetBinary.read(cooked);
```

## Reading and editing an asset in Java

`CgAssetData` is a file resolved over its parent. Its `delta()` is always exactly the file, so opening and saving an
asset you did not change writes nothing new.

```java
CgAssetKinds.register();
CgAssetData charge = CgAssetData.of("mymod:kamehameha/charge", CgParticleKinds.SYSTEM, chargeTree, null);
CgAssetData big = CgAssetData.of("mymod:kamehameha/charge_big", CgParticleKinds.SYSTEM, bigTree, charge);

big.resolved();                                // the merged tree: what plays
big.origin("emitters", "h2", "name");          // OVERRIDDEN
big.from("delay");                             // the asset the value came from
CgAssetYaml.write(big.delta(), CgParticleKinds.SYSTEM);   // the child's own file
```

An edit names a property by its path: the asset's id, then each key, with `[id]` for an element.

```java
CgPropertyPath name = CgPropertyPath.parse("mymod:kamehameha/charge_big /emitters[h2]/name");
CgEdit undo = big.apply(CgEdit.set(name, "glow"));   // returns its inverse
big.apply(undo);                                     // back to the same bytes

big.apply(CgEdit.reset(name));                       // drop the override: inherited again
big.apply(CgEdit.remove(CgPropertyPath.of(big.id()).key("emitters").item("h3")));   // writes remove: [h3]
big.apply(CgEdit.insertAfter(CgPropertyPath.of(big.id()).key("emitters"), ring, "h1"));
big.apply(CgEdit.duplicate(CgPropertyPath.of(big.id()).key("emitters").item("h1")));   // a copy before h1, fresh ids
big.apply(CgEdit.clear(CgPropertyPath.of(big.id()).key("emitters")));                 // every emitter dropped
```

A duplicate is Unreal's: the copy goes where the original was and the original moves down one, and the copy and
every element inside it get new ids, so nothing that names the original ends up naming the copy.

A list of edits is one transaction: one change event, and one list of inverses to undo it whole. An edit that fails
leaves the asset as it was.

```java
List<CgEdit> undo = big.apply(Arrays.asList(CgEdit.set(name, "a"), CgEdit.disable(sparks)));
Runnable stop = big.onChanged(e -> {
    if (e.change() == CgChange.STRUCTURAL) rebuild();   // a renderer or module swapped: rebuild what plays it
    else refreshValues();                               // a value changed: update the values only
});
big.apply(undo);
stop.run();
```

- Moving or editing an element of the parent from a child writes an override in the child; the parent's file is
  never touched.
- Every edit re-resolves the asset; a child of it re-resolves when you rebuild its `CgAssetData` over the new parent.

## A system, as a file and in Java

One system, both ways. The file:

```yaml
# assets/mymod/vfx/systems/puff.yaml  →  mymod:puff
_v: 1
user:
  radius: { type: float, quantity: length, default: 0.8 }
  tint: { type: colour, default: { argb: 0xFF2659FF, intensity: 1.6 } }
emitters:
  - id: puff
    emitter:
      properties: { capacity: 40 }
      emitter_update:
        - { id: s0, module: crystalgraphics:emitter_state, inputs: { loop: once, duration: 1 } }
        - { id: s1, module: crystalgraphics:spawn_burst, inputs: { time: 0, count: 20 } }
```

The same system in code:

```java
static final CgVfxSchema SCHEMA = CgVfxSchema.of("mymod:puff");
static final CgVfxParam.Scalar RADIUS = SCHEMA.length("radius", 0.8f);
static final CgVfxParam.Color TINT = SCHEMA.color("tint", 0xFF2659FF, 1.6f);
static final CgVfxEmitter PUFF_EMITTER = CgVfxEmitter.builder("puff").capacity(40)
        .state(CgVfxEmitterState.once(1f)).burst(0f, 20).build();
static final CgVfxSystemDefinition PUFF = CgVfxSystemDefinition.of("mymod:puff",
        CgVfxLook.builder(SCHEMA).with(CgVfxKit.of("mymod:puff").emitter(PUFF_EMITTER).build()).build());
```

Each turns into the other:

```java
Map<String, Object> tree = CgVfxSystemAssets.write(PUFF);                        // code → file
String yaml = CgAssetYaml.write(tree, CgParticleKinds.SYSTEM);
CgVfxSystemDefinition back = CgVfxSystemAssets.compile(                          // file → code
        CgAssetData.of("mymod:puff", CgParticleKinds.SYSTEM, tree, null), (kind, ref) -> null);
```

- **The schema is the system's `user` block**: a parameter on a schema named as the system is written; another
  schema's is not. A system whose `effect` has a contract writes only what differs from the contract's look, plus
  the names the contract requires.
- **Emitters are written inline.** A file may name one by reference instead (`emitter: mymod:puff/core`); written
  back, it is inline.
- Curves, palettes and shakes are not `user` parameters yet: a schema's are kept in code and left out of the file.

### Exporting what you built in Java

`export` writes a system as every file it needs, under a resource root: its system file, and a material file for each
material its renderers made from `shader(...)` in code, at the id that file names.

```java
List<Path> files = CgVfxSystemAssets.export(PUFF, Paths.get("src/main/resources"), null);
// src/main/resources/assets/mymod/vfx/systems/puff.yaml
// src/main/resources/assets/mymod/materials/puff/sparks.yaml        (a renderer's shader(...) material, if it has one)

// With a behaviour: register it first, and pass the same factory constant
CgVfxSystemAssets.effect("mymod:spark", Spark.FACTORY, Spark.CONTRACT);
CgVfxSystemAssets.export(new CgVfxSystemDefinition("mymod:spark/fire", Spark.FIRE, Spark.FACTORY), resources,
        CgVfxAssets.instance().registry());   // materials that already have a file are named, not written again
```

- **One file, by its kind and id**: `CgAssetYaml.save(resources, kind, id, tree)` writes any kind's tree where the
  registry reads it (`CgAssetYaml.file`), through the one writer: a cue's `CgCueDefinition.Builder.tree()`, an
  emitter's `CgVfxEmitterAssets.write`, a prefab's `CgPrefabAssets.write`.
- A behaviour's own slot renderers are its contract's, so neither they nor their materials are written.
- **A texture or mesh made in code has no file form**: the writer refuses it, naming it. Make it a texture or mesh
  asset first.

### What an emitter file carries

Every builder field is written through the format's modules (`CgVfxEmitterAssets`), so an emitter compiled from its
file alone is the one that wrote it:

| Builder | File |
|---|---|
| `capacity`, `local`, `optional` | `properties`: `capacity`, `local_space`, `scalability: [{ tiers: [low], scale_spawn_count: true, spawn_count_scale: 0.5 }]` |
| `state`, `rate` (and its scale curve), `burst`, `ratePerBlock`, `maxStep` | `emitter_update`: `emitter_state`, `spawn_rate { rate, scale: { curve, by: loop } }`, `spawn_burst`, `spawn_per_unit` |
| `life`, `heat`, `size`, `color`, `scale` | `initialize_particle`: `lifetime`, `heat`, `sprite_size`, `color`, `mesh_scale`. A size's skew is `sprite_size` as a curve by a random draw (below) |
| `shape` and its placement, `pointing`, `at`, `mesh`, `entity` | `shape_location`: the shape's own inputs, `surface_only` (with `surface_thickness` for a shell or a ring), `edge_only`, `hemisphere`, `arc`, `ordered`, `rotation` (a quaternion), `offset`. A sweep is the radius as a curve by loop (below) |
| `shapeVelocity(rate, radial)` | `shape_location`'s `add_velocity: { outward, radial }`: Cascade's location `bVelocity`, the birth's place from the shape's middle times `outward` a second (a rate, never converted: a number, a range or a curve by loop), its axis left out where `radial` |
| `outward`, `inward`, `direction`, `speed`, `inherit` | `add_velocity`: `mode` (`outward`, `inward`, `in_cone` with `cone_axis`, `cone_angle` and `inner_cone`, Unreal's apex angles) |
| `size(curve)`, `scaleOverLife`, `colorOverLife`, `opacity`, `intensityOverLife` | `scale_sprite_size`, `scale_mesh_size`, `scale_color { scale, alpha, intensity }`, curves by age |
| `spin`, `rasterize` | `sprite_rotation_rate` (its rate `crystalgraphics:random_sign` of a range), `grid_rasterize { density }` |
| each `module` | its file id: `curl_noise`, `acceleration`, `collision` (by `against`: `shape`, `world`, `depth`, `entities`), `kill_volume`, `point_attractor`, `orbit_axis`, the rest by their own |

- **Curves are `FRichCurve`'s keys**: a linear segment linear; a quad or cubic easing a cubic with its tangents,
  exactly; any other easing 32 cubic pieces at its own slope.
- **The renderer, trail, clip, events and bindings are not in the file yet**: they come from the code-built emitter
  of the same id (`compiler(templates)`), else the builder's defaults.
- An input the format declares and the engine does not take yet reads at its default alone, and fails by name otherwise.
- **A module's input takes the format's forms** (`core.md` § Values), built per particle in the Step kernel each step: a
  range rolled per particle (per channel, locked), a pick, a curve or an array by `age`, `particles.age`, `speed`,
  `random`, `id` or `loop` (the loop's seconds), a function (`crystalgraphics:random_range`, `crystalgraphics:add`)
  whose arguments are forms themselves, and `{ bind: particles.age }`. Its rolls are keyed by its element's `id` and the
  input's name, never by place.

  ```yaml
  particle_update:
    - { id: push, module: crystalgraphics:acceleration, inputs: { acceleration: { range: [[0, 1, 0], [0, 4, 0]] } } }
    - { id: drag, module: crystalgraphics:drag, inputs: { drag: { curve: { keys: [[0, 0.5], [1, 3, linear]] }, by: age } } }
    - { id: gust, module: crystalgraphics:acceleration, inputs: { acceleration: { fn: crystalgraphics:random_range,
        inputs: { min: [0, 0, 0], max: { array: [[1, 0, 0], [0, 2, 0]], by: loop } } } } }
  ```

  Refused by name: a roll per loop or instance (no module input declares one), a lookup by `length` (a trail's), and a
  binding to anything but `particles.age` (a user parameter's is P5's binding, through its system).
- **A spawn value takes them too**: `initialize_particle`'s `lifetime` and `sprite_size`, `add_velocity`'s `speed`, and
  `shape_location`'s radius, each built per spawn in any of those forms whose lookup a newborn has: `random`, `id` or
  `loop` (the loop's seconds as it spawns); a constant or a range is the spawn row's two ends. A radius in a form moves each birth out by its value
  less the shape's radius. The builder's `size(min, max, skew)` and `sweep(speed)` write two such forms.

  ```yaml
  particle_spawn:
    - { id: init, module: crystalgraphics:initialize_particle, inputs: { lifetime: { pick: [1.5, 3] } } }
    - { id: shape, module: crystalgraphics:shape_location, inputs: { shape: sphere, surface_only: true,
        sphere_radius: { curve: { keys: [[0, 9, cubic, break, 0, 33.5], [1.6, 35.8, cubic, break, 0, 0]] }, by: loop } } }
  ```

  A lifetime in a form is booked at its longest, so its emitter finishes no earlier than its last particle.

## Playing an asset, and changing it while it plays

A system played from its ref follows the asset: a newer definition reaches every instance playing it.

```java
static final CgAssetRef<CgVfxSystemDefinition> CHARGE = CgVfxAssets.ref(CgParticleKinds.SYSTEM, "mymod:kamehameha/charge");

CgLoadHandle loading = CgVfxAssets.instance().load(List.of(CHARGE), CgLoadPriority.MOVE);   // ahead of the move
if (loading.ready()) VFX.play(new CgVfxSystemInstance<>(CHARGE, x, y, z));                    // follows CHARGE

VFX.play(new CgVfxSystemInstance<>(CHARGE.get(), x, y, z));   // the definition alone: never changes while it plays
```

A data file of your own names assets by id, and reads them as refs with `CgAssetRef.codec(kind)`: Unreal's soft object
path, saved as its path. Decoding loads nothing; an id naming no asset fails where it is used.

```java
record Rank(int from, CgAssetRef<CgTextStyle> style) {
    static final CgCodec<Rank> CODEC = CgCodecs.record(
        CgCodecs.field("from", CgCodecs.INT, Rank::from),
        CgCodecs.field("style", CgAssetRef.codec(CgLookKinds.TEXT_STYLE), Rank::style),   // style: mymod:hud/gold
        Rank::new);
}
List<Rank> ranks = CgFiles.YAML.read(CgAssetMounts.file("mymod:hud/ranks.yaml"), CgCodecs.listOf(Rank.CODEC));
```

What makes a newer definition: a file saved in a dev run (its source folder is watched), an editor's edit, or
`CgVfxAssets.instance().saved("mymod:vfx/systems/kamehameha/charge.yaml")` from a tool of your own. A saved file is
compared with the one it replaces and turned into the edits an editor would make, so both reach what plays the same way.

| The change | A playing instance |
|---|---|
| A value: a rate, a colour, a module's input | takes it at its next update, its particles and emitters kept |
| Structure: a module, emitter or renderer added or removed, a capacity | plays again from its start up to its age, its emitters and behaviour made anew |

- **A material reaches every system drawing with it**: saving a material's file recompiles the systems that use it,
  and each playing one takes its new values in place.
- **Values set on the instance keep** through either: Unreal keeps a component's user parameters through a reinit.
- **A value that changes what an emitter is** (its capacity, its life, whether it is local) restarts it too.
- **A file that no longer reads, resolves or validates** keeps the last good definition and logs why; save it fixed and
  it takes effect.
- A restart makes the behaviour anew: hold the instance, not `instance.behaviour()`, across a save.

### Spawning from a pool

A system played often (a hit spark, a muzzle flash, a footstep's dust) is spawned rather than made: its system keeps
a pool of idle instances per ref or definition, takes one, and takes it back once it completes and its particles are
gone, as Unreal's component pool does. Playing it again then allocates nothing.

```java
CgVfxSystem vfx = CgVfx.world();
vfx.spawn(SPARK, hitX, hitY, hitZ).ground(floorY);   // taken from SPARK's pool, or made when none is idle
vfx.spawn(SPARK.get(), x, y, z);                     // a definition's pool: never follows the asset
```

```yaml
# assets/mymod/vfx/systems/spark.yaml
pool_prime_size: 4     # made when the asset is ready, before its first play: 0 by default, and the engine makes 1
max_pool_size: 8       # idle ones kept; one past it is dropped: 32 by default
```

```java
CgVfxSystemDefinition.of("mymod:spark", LOOK).withPool(4, 8);   // the same, in code
vfx.pool(SPARK).prime(4);                                         // by hand: what a READY asset does
```

- **Hold nothing of a spawned instance past its completion**: the next spawn may take it again, its age, values,
  seed, emitters and behaviour started over.
- A spawned instance is a fresh one in every other way: set its ground, follow and values after `spawn`.
- `spawn` and `pool` are the render thread's; a pool itself may be primed or taken from on any thread.

### Fixed bounds

A system's bounds fixed about its origin, Unreal's fixed bounds: what a material reading the system's bounds reads
([materials](materials.md), `CG_OBJECT_POSITION`, `CG_OBJECT_RADIUS`).

```yaml
fixed_bounds: [[-400, -400, -400], [400, 400, 400]]   # min and max corners in the namespace's units: 4 blocks in centimetres
```

```java
CgVfxSystemDefinition.of("mymod:orb", LOOK).withFixedBounds(new CgVfxSystemDefinition.FixedBounds(-4, -4, -4, 4, 4, 4));
```

- Absent, its bounds follow its particles, and a material reading them refuses the system when it loads.

### Macro UVs

Where a material's particle macro UVs centre and how far they reach, Cascade's `MacroUVPosition` and
`MacroUVRadius`: what `CG_PARTICLE_MACRO_UV` places on screen ([materials](materials.md)). A renderer may carry its own,
Cascade's required module with its override on.

```yaml
macro_uv: { position: [0, 0, 50], radius: 300 }    # in the namespace's units: half a block up, three blocks
renderers:
  - { id: r1, kind: sprite, material: mymod:materials/aura, macro_uv: { radius: 120 } }
```

```java
CgVfxSystemDefinition aura = CgVfxSystemDefinition.of("mymod:aura", LOOK).withMacroUv(new CgVfxMacroUv(0f, 0.5f, 0f, 3f));
CgVfxRenderers.sprite("r1").material(AURA).macroUv(new CgVfxMacroUv(0f, 0f, 0f, 1.2f)).build();
```

- Absent, it is Cascade's default: the system's origin and 200 cm (2 blocks). A field left out of a map is the
  default's.
- A renderer's override takes its own radius, and its position as a vector turned with the system, so it stands by the
  world's origin: Cascade's own rule. The centre stays the system's.

## Checking an asset

An asset is checked whole, with what it inherits, as Unreal's data validation checks an object: every key one its
type declares, every required key present, every value of its declared shape, enum and form, every element id
well-formed and used once. A type adds its own checks (a module's inputs are its module's, a spawnable is one kind).

```java
CgValidation v = big.validate(CgValidation.Usecase.LOAD);
for (CgIssue i : v.issues()) System.out.println(i);
// ERROR mymod:kamehameha/charge_big /emitters[h2]/emitter/properties/simulation: 'cpu' is not one of [gpu, analytic] (enum)
if (!v.valid()) refuse(big);
```

- **An error refuses the asset at load** and fails a cook; a warning only reports. Each issue has a stable `code`
  (`unknown_key`, `required`, `shape`, `enum`, `form`, `id`, `duplicate_id`, `ref`, `member`, `unsupported`) and the
  path of the node it is about, which an editor selects.
- **`unsupported` entries** (what an importer could not map) warn once and are skipped.

Your type checks its own values with a validator, reporting under the path it is given:

```java
CgTypes.element("mymod:renderer.arc")
        .property("min_width", CgValueType.FLOAT)
        .property("max_width", CgValueType.FLOAT)
        .validator((value, at, into) -> {
            Object min = value.get("min_width"), max = value.get("max_width");
            if (min instanceof Number && max instanceof Number && ((Number) min).doubleValue() > ((Number) max).doubleValue()) {
                into.error(at.key("min_width"), "width_order", "min_width is above max_width");
            }
        })
        .onRegister(t -> CgParticleKinds.RENDERERS.member("mymod:arc", t))
        .register();
```

To hold assets of any kind, yours or another mod's, to a rule of your own, register a `CgAssetValidator`, as Unreal's
editor validators do. It runs only on an asset whose own checks passed, for the use cases it accepts:

```java
CgAssetValidator.register(new CgAssetValidator() {
    public boolean canValidate(CgValidation.Usecase usecase) { return usecase == CgValidation.Usecase.COOK; }
    public boolean canValidate(CgAssetData asset) { return asset.kind() == CgParticleKinds.SYSTEM; }
    public void validate(CgAssetData asset, CgValidation into) {
        Object emitters = asset.resolved().get("emitters");
        if (emitters instanceof List && ((List<?>) emitters).size() > 32) {
            into.warning(CgPropertyPath.of(asset.id()).key("emitters"), "many_emitters", "more than 32 emitters");
        }
    }
});
```

## Your own types

Kinds and their structs are declared once, in Java, and everything (reading, writing, inheritance, the editor)
works from the declaration. A mod adds a member to a family the engine opens to it: a renderer, a field node, a
camera node, a retarget op or a shake pattern.

```java
CgTypes.element("mymod:renderer.arc")
        .property("subdivisions", CgValueType.INT).defaultValue(8)
        .property("width", CgValueType.FLOAT).quantity(CgQuantity.LENGTH)
        .onRegister(t -> CgParticleKinds.RENDERERS.member("mymod:arc", t))
        .register();
```

- Register before `CgTypes.freeze()`, which runs at the end of init.
- Declaration order is file order. An element gets `id` first and `editor` last on its own.
- A family's members are told apart by its key (`kind: mymod:arc` here), which the family writes after the `id`:
  a member never declares it. A mod's member names its namespace.
