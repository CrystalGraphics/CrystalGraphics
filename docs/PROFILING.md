# CrystalGraphics — profiling

The one document for measuring anything built on CrystalGraphics: how to instrument it with the trace
engine, how to record it, how to read what comes back — and how to do all of that **once**. CrystalGUI
adds its own channels, frame phases, window and harness scenes in
[`docs/CGUI_PROFILING.md`](../../docs/CGUI_PROFILING.md); read this first, then that. The invocable
checklist is the `profiling` skill.

---

## The rule: one run answers the question

The expensive mistake is not a slow profile; it is the **second** one. An agent instruments what it
thinks is slow, runs the harness or the game, finds the time is somewhere it did not zone, adds a zone,
runs again, finds a worker thread it did not know about, runs again. Every one of those gaps was findable
before the first run, from the code. So:

1. **Write the question down** — which frames (steady state, the first open, a hitch, a resize), which
   operation, and which number would answer it (CPU per frame, GPU per frame, calls per frame, a count).
2. **Map the whole path before touching code.** From the host's frame loop down to every leaf the question
   touches, reading the code, and write the list:
   - every **phase** on the frame thread, *including the callers you did not think were involved*: follow
     each call site of the thing you suspect, not just the one you were looking at;
   - every **thread** — worker pools, async generation, uploads, a parse on an executor. A zone on the
     frame thread cannot see work handed off, and a frame that waits for it shows only the wait;
   - **first use versus steady state** — shader compiles, atlas growth, VAO creation, cache misses, class
     loading. They run once and are often the whole of a hitch;
   - the **GPU** as well as the CPU: a frame can be GPU-bound with an idle CPU;
   - the **counts** behind every loop and cache: how many items, how many hits and misses. Time says a
     phase is slow; the count says whether it scales with something;
   - **one-off events** — a resize, a reload, a window opening — as markers, so a spike has a cause beside
     it;
   - work that **crosses frames** (a file open, a search, a load) as spans, since no frame contains it.
3. **Check what is already instrumented** ([§ Instrumented today](#instrumented-today), and
   `grep -rn 'CgTrace\.' <package>`), and which **channel** each zone is on — a zone on a channel you do
   not record is not there.
4. **Instrument every gap from the list in one pass**, down to a leaf you could act on: one operation, one
   call you could make cheaper or skip. A zone you would have to split after reading it is a zone too big.
5. **Set up the run so it cannot come back partial** ([§ Before the run](#before-the-run)).
6. **Run once. Read the coverage before the numbers** ([§ Reading a report](#reading-a-report)): every
   frame states its `unzoned` cpu, its `unexplained` idle, the longest stretch of each with the zones either
   side, and its `GAP`s; the breakdown ranks zones by self time. If any of those is as large as the effect
   you are looking for, the map in step 2 was wrong — **fix everything the report names, together, before
   the next run.**

The report is built so a missing zone shows in the run that lacks it. An agent that reruns to discover a
gap has skipped either the map or the coverage.

**Unknown territory?** When you cannot say where the time goes at all, *sample first*, instrument second:
a JFR recording names the hot methods in one run, and those are what step 2 maps.

```bash
python -I CrystalGraphics/tools/devbuild/harness.py --build --mode=<scene> \
    -Pharness.jvmArgs="-XX:StartFlightRecording=duration=60s,filename=build/scene.jfr"
jfr view hot-methods build/scene.jfr          # JDK 21+; `jfr print --events jdk.ExecutionSample` for stacks
```

Sampling finds *where*; only instrumentation says *which frame* and *how many times* — the two are
complements, and a hitch that happens once in 600 frames is invisible to a sampler.

---

## The engine in five minutes

`com.crystalgraphics.trace`, in the **platform** module — so a dedicated server and a headless test can
record too. It records an event stream into per-thread arenas and a ring of frames; everything else is a
view over that.

```java
private static final CgTraceChannel CH = CgTrace.channel("mymod.render");   // once, owner-first
private static final int DRAW = CgTrace.name("draw");                       // interned once

try (CgTrace.Zone z = CgTrace.zone(CH, DRAW)) {                             // a zone
    draw();
}
CgTrace.add(CH, "drawcalls", 1);                                            // a per-frame count
```

| Primitive | Call | Use for |
|---|---|---|
| **Zone** | `try (CgTrace.Zone z = CgTrace.zone(ch, name))` | a phase inside a frame, on one thread. Nests |
| Split zone | `long t = CgTrace.stamp(ch); ...; CgTrace.zoneDone(ch, name, t)` | a phase whose start and end are in different places, or a bucket that never nested. A 0 stamp (channel off) records nothing |
| Open/close | `long k = CgTrace.begin(ch, id); ...; CgTrace.end(k)` | the same as a zone without a handle |
| **Count** | `CgTrace.add(ch, name, delta)` | an event that fires many times a frame — summed, written once per frame per thread |
| **Reading** | `CgTrace.counter(ch, name, value)` | a value sampled (queue depth, bytes in use); several per frame make a distribution |
| Late count | `CgTrace.counterAt(ch, id, frameIndex, value)` | a total that lands after its frame moved on |
| **Marker** | `CgTrace.marker(ch, name[, detail])` | an instant: a resize, a reload, a compile — with an attribution in `detail` |
| **Span** | `long s = CgTrace.spanBegin(ch, name); ...; CgTrace.spanEnd(s)`, `spanDone(ch, name, t)` | a chain that crosses frames or happens outside one; nests per thread |
| **GPU zone** | `CgGpuTrace.begin(name); ...; CgGpuTrace.end()` | GPU time, GL thread only; lands in the frame 1–4 frames later as `gpuNanos` and a `gpu:<name>` counter |
| **GPU zone on a command list** | `CgGpuTrace.begin(cmd, nameId); ...; CgGpuTrace.end(cmd)` | The same, for work recorded through `CgRHI`: the RHI's timer queries, nesting without pausing |
| **GPU group** | `CgGpuTrace.mark(label)` inside a GPU zone, `markEnd()` to stop; a draw's `gpuGroup(label)` (world renderer, chunk builder) | a zone's time split by label without pausing it: `gpu:<zone>/<label>` counters, which `gpuNanos` leaves out. The report's GPU GROUPS section lists each zone's groups by cost. A run is completion to completion, so a zone's first run takes in work still in flight from before it |
| **Wait** | `static final int SYNC = CgTrace.waitName("frame.sync")`, then an ordinary zone | a zone that is waiting, not working — a sleep holding the rate, a fence, a swap. Reports list it under WAITS and leave it out of every cost table |
| **Frame** | host only: `CgTrace.frameBegin()` / `frameEnd()` | the boundary. A frame closes at the NEXT `frameBegin`; `frameEnd` is the CPU mark. A host frame nothing framed (a Minecraft world with no CrystalGUI screen open) is framed by `CgGraphicsLifecycle.tickFrame`, its CPU mark at the same point, so cpu is the whole host frame |

**A zone or a count?** A zone per item of a loop that runs thousands of times a frame (a glyph, a quad) is
thousands of zones: it floods the arena and costs ~50 ns each. Zone the loop, count the items.

**Where the zone goes.** In the **callee**, so every caller is measured — a zone at one call site misses
the other three. At the call site only when the question is about *that* caller.

### Channels

A channel is what somebody switches on; everything on a channel nobody enabled costs one mask test
(~1 ns). Names are dotted and owner-first; `enable("x")` takes `x` and everything beneath it, including
channels that register later — except a **detail channel**, which only its full name switches on.

| Channel | What is on it | Density |
|---|---|---|
| `crystalgraphics.text` | shaping, line breaking, fonts, glyph generation and placement, one zone per text draw (`glyph.resolveGlyphs`) and per text batch. Counters `placementCache.hit`/`.miss`, a miss by reason (`.miss.absent` a key never cached, `.evicted`, `.targetPx`, `.content` an entry refreshed because the atlas gained glyphs), and `atlas.added.bitmap`/`.msdf`/`.empty` per glyph the atlases took | hundreds a frame on a busy screen |
| `crystalgraphics.gl` | one zone per material bind (`material.doBind`) and per quad and curve flush, the frame ring | about 1,400 a frame on the CrystalGUI desktop |
| `crystalgraphics.gl.detail` | **detail** — the steps inside each: `doBind.*`, stream-buffer `map`/`write`/`commit` | about 9,000 a frame on the desktop |
| `crystalgraphics.image` | zones `image.decode` (workers), `image.encode`, `image.upload` (a texture made, a streamed frame). Counters `image-frames-resident`, `image-bytes-resident`, `image-streamed`, `image-decoded-cache-hits` | a few a frame |
| `crystalgraphics.text.detail` | **detail** — the steps inside each text draw: `placementCache.*`, `glyph.flatten/resolvePlacements/resolveDecorations`, `draw.sortKeys/syncProjection/submitSortedQuads/quadLoop/planShadows` | about 1,400 a frame |
| `crystalgraphics.world` | the 3D world passes and the pipeline's phases | a handful a frame |
| `crystalgraphics.shadergraph` | the shader graph's emitters and preview renderers | a few dozen a frame with a graph open |
| `crystalgraphics.net` | networked objects, four counters per type each server tick (below) | four a type with objects |
| `crystalgraphics.async` | background workers | varies |
| `crystalgraphics.misc` | everything else; the harness's own frame phases | light |
| `crystalgraphics.host` | Minecraft's own profiler sections as zones (`HostProfiler`, NeoForge 26.2), its `incrementCounter`s as counters; while on, the trace frame opens at the top of Minecraft's frame. `frameLimiter` is a wait | a few hundred a frame in a world |
| `gpu` | `CgGpuTrace` timer queries | one per GPU zone |
| `crystalgraphics.gpu.groups` | **detail** — a timed raster pass split by material, `gpu:<zone>/<shader path>`: a timestamp wherever the material changes. Needs `gpu` too. `--mode=gpu-groups` is its gate | one per material change |
| `crystalgraphics.gpu.passes` | **detail** — every raster and compute pass timed on its own, `gpu:<pass> <owner> <width>x<height>`, those of one name summed. The owner is what `CgCanvas.traceOwner` named, so a canvas's many `ui` passes say who drew them. Needs `gpu` too | a pair of timestamps a pass |
| `images` | a small picture of the frame every 30 frames (`CgFrameImages`) | one readback per 30 frames |
| `trace`, `trace.*` | the engine's own events; a viewer's own work | — |

A mod declares its own (`CgTrace.channel("mymod.worldgen")`) — never borrow `misc` for a subsystem. 64
channels at most; a 65th is inert rather than aliased. Steps inside an operation that runs hundreds of
times a frame go on a detail channel (`CgTrace.detailChannel("mymod.worldgen.detail")`), leaving one zone
per operation on the ordinary one; a run that needs them names them, as
`-Dcrystalgraphics.trace.channels=crystalgraphics,crystalgraphics.gl.detail`.

### Cost — why instrumentation stays in

| | |
|---|---|
| A zone on a channel that is off | 0.87–1.1 ns (a volatile read and an AND) |
| A zone on a channel that is on | ~50 ns (two clock reads, four array writes, no allocation) |
| `cgui-desktop` with every channel off | ~0.7 µs a frame, 0.012% — at most 9.3 µs (0.15%) (measured 2026-09-27) |

So a zone added to answer a question is **left in**: the next question is usually about the same code.

---

## Before the run

A run that comes back partial is a second run. Check each of these first:

| Check | How |
|---|---|
| **Every channel the path touches is on** | `-Dcrystalgraphics.trace.channels=crystalgraphics,gpu,<yours>` — applied at launch on any host, and taking channels that register later. The report's header lists what was NOT recording |
| **The ring holds the frames you want** | `-Dcrystalgraphics.trace.frames=<n>` (newest, 600); `-Dcrystalgraphics.trace.firstFrames=<n>` keeps a run's FIRST frames for good — startup, a first open, a cold cache; or `CgTrace.configure(first, newest, zonesPerFrame)` |
| **The arena holds the zones** | `-Dcrystalgraphics.trace.zones=<per thread>` (65,536 — **a dozen frames** with `crystalgraphics` on, which writes ~5,000 zones a frame). Size it as frames × zones per frame, or `CgTrace.configure(first, newest, zonesPerFrame)`; the harness's profile mode does it for you. The report warns on dropped zones and on frames whose zones were overwritten |
| **A rare hitch is kept** | `CgTrace.stopAfterHitch(ns, framesAfter)`: stops recording N frames after a slow one, so the ring does not roll past it |
| **The workload repeats** | a scene or script that does the same thing every run, a fixed delta where the harness offers one, warm-up excluded (the harness drops 30 frames) |
| **The frame is not capped** when the question is headroom | `-Dcrystalgraphics.harness.fps=0` — under the 120 cap every fast frame's wall time is the cap |
| **The run ends by itself** | `-Dcrystalgraphics.harness.profile=<frames>` stops the harness; a scene's own exit flag; a game's gauntlet run ([`GAUNTLET.md`](GAUNTLET.md)) |
| **GPU numbers are possible** | `CgGpuTrace.support()` — a context without timer queries records nothing and says so |

---

## Noise — know what you measured

A frame time is the code *plus* everything else on the machine *plus* whatever the process was still doing
to itself. Three kinds, each with a control and a tell:

| Kind | Tells you it is there | Control |
|---|---|---|
| **The machine** — another harness, a Gradle build (other agents share this machine), IDE indexing, a game client, a browser, power saving | the same run twice gives medians further apart than the effect; `unexplained` idle high in the slow frames **once the host's loop is zoned**; a flat, uniform slowdown across every zone | nothing heavy beside the run (`tasklist \| findstr java`); the performance power plan; **run twice** and state both |
| **The scene still starting** — JIT, class loading, glyph generation, language engines, shader compiles, caches filling | the slowest frames are the first profiled ones; `msdfgen.*`, `registry.*`, `material.recompile` or a `FIRST-DRAW` hint inside the window; a falling trend across frames | a warm-up long enough (`-Dcrystalgraphics.harness.profile.warmup=<frames>`; the desktop needs hundreds); **check the first profiled frames**, and if they are the slow ones the warm-up was too short |
| **The measurement** — the frame cap, vsync, GC, `crystalgui.blame`, `images`, a viewer open | wall pinned at the cap; a `GC` column on the worst frame; a `COLLECTED` hint | `-Dcrystalgraphics.harness.fps=0` for headroom; blame and images off while timing; read the GC column before blaming code |

Rules that follow:

- **Medians and the spread, never one frame or a mean** — unless the question is the hitch itself.
- **Compare inside one process**: two ranges of one ring, or blocks alternating A/B/A/B with the switch
  flipped between them (`TraceCostProbe` in `harness-scenes` is the pattern) — drift cancels.
- Across runs: back to back, on a quiet machine, each at least twice. **A difference smaller than twice the
  run-to-run spread is not a finding** — say so rather than report it.
- **CPU per call across devices wants the JIT done**: the Vulkan device runs far more Java per call than GL's
  few JNI calls, and C2 compiles it only after thousands of calls. `gpu-ops-cost` after 10 frames put Vulkan's
  bounds at 0.48 ms of CPU against GL's 0.04, and after 600 at 0.08 against 0.01
  (`-Dcrystalgraphics.harness.opsCost.warmup=600`).
- **A spike no zone explains is the machine until a bare window says otherwise.** A stall of tens of
  milliseconds to seconds lands in whatever first waits on the driver -- a `glGet` (`glState.adopt`),
  the swap, even `glfwPollEvents` -- so where it shows names no cause. Before any
  engine theory, run a bare GLFW window (clear and swap, nothing of ours) for two minutes with `nvidia-smi`
  sampling beside it: if it stalls too, the machine is part of it -- and readbacks make those stalls worse
  (below, *A readback's time*). The recipe, the script and what it found
  (on 2026-10-01 a background utility froze every OpenGL window on this machine for seconds) are in
  `plan/gl-gpu-stalls-notes.md`, from its line *If the freezes come back, start here*.

---

## Where it runs

### The GL debug harness — the default

Any interactive scene, profiled over a frame count, one folder, no code:

```bash
python -I CrystalGraphics/tools/devbuild/harness.py --build --mode=<scene> \
    -Dcrystalgraphics.harness.profile=300 \
    -Dcrystalgraphics.trace.channels=crystalgraphics,gpu
```

- Drops the warm-up (30 frames, `-Dcrystalgraphics.harness.profile.warmup=<n>`), records the profiled
  frames, writes and stops. `crystalgraphics` is always on in this mode; the property adds the rest.
- **A run that ends early still writes**: `--seconds`, the scene stopping or the window closing. The folder keeps the
  name of the count asked for, and `report.txt` opens with `CUT SHORT` and how many frames it has, or with
  `WARM-UP FRAMES ONLY` when the warm-up never ended. It has no `result.json`, so `bench.py` cannot take it for a
  whole run.
- **Sizes the ring for the run**: every profiled frame keeps its zones (16,384 a thread a frame;
  `-Dcrystalgraphics.harness.profile.zonesPerFrame=<n>`), and a viewer's saved stop-after-hitch is turned
  off. Without that, dense channels wrap a thread's arena within a dozen frames.
- Output in `gl-debug-harness/harness-output/<scene>/profile-harness-<n>f/` — the same path every run, so
  a loop is "run, read `report.txt`, edit, run, diff against `profile-harness-<n>f.prev/`":

| File | Is |
|---|---|
| `report.txt` | **read this first**: `CgTraceReport`'s breakdown — see [Reading a report](#reading-a-report) |
| `tree.txt` | every thread's call tree, workers included: ms and calls per frame, the longest call, the source |
| `trace.json` | only with `-Dcrystalgraphics.harness.profile.json=true`: the frames for `ui.perfetto.dev` (drag the file in) |

  Sources print repository-relative (`core/src/main/java/.../BoxTree.java:333`), found from the outermost
  directory with a `settings.gradle(.kts)`, or `-Dcrystalgraphics.harness.repoRoot`.

- Every `-Dcrystalgraphics.*` on the Gradle line is forwarded into the harness JVM; JVM flags go through
  `-Pharness.jvmArgs="..."`.
- The runner frames each loop itself unless the scene does (a CrystalGUI document does).
- A scene with its own measurement (`text-3d`, `CgTextStressScene`) uses `TraceReport` / `TraceDump` in
  `com.crystalgraphics.harness.trace` — per-frame or since-a-mark readings of the ring.

### Minecraft

Every dev run — modern, legacy and 1.7.10 — forwards `-Dcrystalgraphics.*` and `-Dcrystalgui.*` into
the game:

```bash
./gradlew :runtime:mc:modern:forge:1.20.1:runClient \
    -Dcrystalgraphics.trace.channels=crystalgraphics.world,crystalgraphics.gl,gpu
```

On an installed client, put the same `-D` in the instance's JVM arguments. ModDevGradle and Loom do not forward
Gradle's `-D`: a consumer mod's dev run sets them in its run config (`runs { client { systemProperty ... } }`).

Every run writes `<game>/crystalgraphics/cache/trace/latest/` (`CgTraceRun`, opened by the engine's pre-init; the
previous runs rotate beside it): `trace.log` as it goes, and at shutdown `meta.json`, `report.txt` (the whole run)
and the play alone, from 240 frames past the first world frame: `play-report.txt` and `slow.txt` (its 20 slowest
frames in full). `-Dcrystalgraphics.trace.dir=<path>` moves it; with the cache off and no dir, nothing is written.

**A whole session, hand-played**: size the ring to hold it and read `slow.txt`. Add JFR for the host's own time,
which no zone of ours covers; give it a directory, so each JVM of a Gradle run writes its own file:

```bash
JAVA_TOOL_OPTIONS="-Dcrystalgraphics.trace.channels=crystalgraphics,crystalgraphics.vfx,gpu -Dcrystalgraphics.trace.frames=12000 -Dcrystalgraphics.trace.zones=16777216 -Dcrystalgraphics.trace.report=full -XX:StartFlightRecording=filename=<dir>,settings=profile"
```

**A hitch in a session too long to hold**: `-Dcrystalgraphics.trace.hitchDumpMs=50` writes, off the render thread,
for each frame of play slower than that,
`latest/hitch-<frame>/` with the 240 frames before it: `report.txt` (the breakdown), `report-full.txt` and
`slow.txt` (the 20 slowest, each in full; the hitch is the first). At most `-Dcrystalgraphics.trace.hitchDumps` (5)
a run, one per burst; it sizes the ring itself and records `crystalgraphics` if no channel is named.
`CgTraceRun.dump(label, from, to)` writes any range of one's own. **Profile world rendering in the game**, not the
harness: the world passes only exist there.

Unattended, a demo scene in a world (`CgRenderDemo`): `-Dcrystalgraphics.demo.profile=<frames>` warms up
(`.profile.warmup`, 600 frames on the ground) then writes `<game>/crystalgraphics/profile-<scene>-<n>f/report.txt`
and `report-full.txt`. The gauntlet's `crystalgraphics:play` enters the world and plays it until closed:

```bash
./gradlew :runtime:mc:modern:neoforge:26.2:runClient -PcgAcceptEula \
    -Dcrystalgraphics.gauntlet=crystalgraphics:play -Dcrystalgraphics.gauntlet.play.seconds=0 \
    -Dcrystalgraphics.demo.profile=300 -Dcrystalgraphics.trace.channels=crystalgraphics,gpu \
    -Dcrystalgraphics.trace.zones=4194304 -Dcrystalgraphics.trace.frames=400
```

It does not quit; close the game once the log says `profile written`.

### Tests

The engine runs headless. Drive frames on a synthetic clock so a distribution can be asserted:

```java
CgTrace.resetForTesting();
CgTrace.enable("mymod");
CgTrace.frameBegin(clock);
CgTrace.zoneDone(CH, "work", clock, clock + 5_000_000L);
CgTrace.frameEnd(clock + 6_000_000L);
CgTrace.frameBegin(clock + 8_000_000L);          // commits the frame above
CgTraceReport.of(CgTrace.snapshot()).frame(0);
```

---

## Reading a report

`CgTraceReport` is the surface built for an agent: tiered, deterministic (two runs `diff`), every figure
per frame rather than summed, and every zone line ends in the file and line its name was first used from.

Three times, and the report keeps them apart:

| | Is | Its section |
|---|---|---|
| **cpu** | the frame's `frameBegin` to its `frameEnd` — the work | PHASES, SELF TIME, the frame trees |
| **idle** | wall − cpu: from the cpu mark to the next frame | WAITS; a frame tree's `[after cpu]` rows |
| **unexplained** | idle no zone covers | PER FRAME, every frame headline |

A breakdown (`report.txt`), in order, each section a question:

```
PROFILE   299 frames, #601-#899 over 2.92s, frame thread 'main'
channels  recording: ... |  NOT recording: crystalgui.blame, images
data      zones held for 299/299 frames, counters for 299/299, 0 zones dropped

VERDICT   120 fps median. Over the 16.7ms budget: 9/299 frames by wall, 4 by cpu.
          Slowest by cpu #612 (56.83ms cpu); slowest by wall #612 (56.96ms wall, 56.83ms cpu).
          Over by wall alone: 5 frames. Their idle: scene:workspacePump (after the cpu mark, 95%, max 45.45ms).

PER FRAME   median / p90 / max / the frame of the max, for wall, cpu, idle, unexplained, gpu, unzoned
PHASES      the frame thread's top-level zones: mean, p90, max, calls per frame, source
WAITS       the wait zones, the same columns
SELF TIME   every zone by its own body, all threads, with a kind: GAP, leaf or -
COUNTERS    per counter: median and max of the frame's sum, how many frames wrote it, writes per frame
MARKERS     instants, with the details they carried
HINTS       each rule: how many frames it fired in, and the first
SLOWEST BY CPU / SLOWEST BY WALL   five frame headlines each
FRAME #612 ... -- slowest by cpu     then the slowest by wall and a typical frame, each:
    paint:tree                               54.01  95%   core/src/main/java/com/crystalgui/ui/box/BoxTree.java:333
      glyph.resolveGlyphs x142               35.61  63%   CrystalGraphics/core/.../CgTextBatch.java:604
    scene:workspacePump  [after cpu]         45.74 idle   harness-scenes/.../CgUiDesktopScene.java:420
    frame.sync  [wait]                        8.34 wait   gl-debug-harness/.../InteractiveSceneRunner.java:111
  unzoned   0.31ms of 56.83ms cpu (1%) -- frame-thread time no zone covers
            longest stretch 0.10ms: after scene:readout, before glbegin:frameClear
  GAP       frame:layout: 0.84ms of 0.89ms is in none of its children   core/.../UIDocument.java:478
  counters  those off their median or written in few frames; the rest are at the median
```

A frame tree merges siblings of one name (`x142` is 142 calls, their times summed) and folds rows under 1%
of the frame into a `(+N smaller)` line that says how much they hold.

Read in this order:

1. **The header.** `NOT recording` lists channels that were off — a gap there is not "no work". A
   `WARNING … zones dropped` means the arena overflowed; `WARNING … frames hold no zones` means a
   thread's arena wrapped and older frames lost theirs — those frames print `zones none held` and their
   time is unknown; `WARNING … frames hold no counters` is the same for counters. Any warning means
   **resize and rerun before concluding anything** about the frames it names.
2. **Coverage.** `unzoned` is frame-thread cpu no zone covers, `unexplained` the same for idle, and each
   frame prints the **longest stretch** of either with the zones on both sides — that is where the next
   zone goes. A `GAP` is time inside a zone none of its children name; SELF TIME marks each zone `GAP`
   (instrument inside it), `leaf` (split it if it is large) or `-` (its children hold it). **If any of these
   is as large as the thing you are chasing, instrumentation is missing** — go back to the map, fix all of
   them, then run.
3. **The verdict.** Over budget by cpu is work; over by wall alone is idle, and the verdict names what
   filled it — a zone after the cpu mark (host work outside the frame), a wait, or nothing named.
4. **The frames.** The slowest by cpu is the work question; the slowest by wall is the stall question; the
   typical frame is the steady state. A frame's counters list only what sets it apart from the median.
5. **Counters and hints.** A hint is a rule over counter names, with a link to what explains it.
6. **Wall, cpu and GPU are three questions.** Wall is the frame rate; cpu is headroom; GPU (`gpu:`
   counters, printed in ms) is the other half — a frame can be GPU-bound with an idle cpu. **Absent is not
   zero**: a missing cpu mark or an unlanded GPU figure prints as absent.

The queries, on any snapshot:

```java
CgTraceReport r = CgTraceReport.of(snapshot).budget(1000d / 60d);
r.verdict();                       // ~20 lines
r.breakdown();                     // ~120: slowest frames, zone table, self time
r.render(CgTraceReport.Tier.FULL); // every frame
r.frame(412);  r.worst(5);  r.zone("paint:tree");
r.compare(0, 299, 300, 599);  r.regressions(0, 299, 300, 599);   // two ranges of ONE ring
```

### Allocation, collections and direct memory

Every frame record carries what the frame thread allocated (`allocatedBytes()`, read once a frame) and the JVM's
direct-buffer memory when it committed (`directBytes()`); each is `ABSENT` where the JVM does not report it, and the
report then says `unavailable`, never 0. Collection pauses come from the JVM's notifications, with their cause.
`FRAME #n` prints all three; the world's tick groups report their allocation by group and thread with no code of
yours.

```java
private static final CgTraceChannel TRACE = CgTrace.channel("mymod.render");

long mark = CgTrace.allocationBegin(TRACE);                  // -1 while the channel is off: one mask test
runTheGroup();
CgTrace.allocationEnd(TRACE, "mymod:frame.EFFECTS", mark);   // summed per thread and group, written once a frame

CgFrameRecord frame = CgTrace.frame(index);
CgTrace.allocationsIn(frame);   // [AllocationView(group, thread, bytes)]
CgTrace.gcPausesIn(frame);      // [GcPauseView(collector, action, cause, startNanos, durationNanos)]
```

```
FRAME #4312 ...
  allocation  2.1 MB on the frame thread
    mymod:frame.EFFECTS  [Render thread]  1.9 MB
  direct memory  412.0 MB
  GC  G1 Old Generation  end of major GC  pause 6.0 ms  cause System.gc()  at +3.4 ms
```

Easy to get wrong: begin and end on one thread; a pause is attributed by its time, so one that arrives after its
frame committed still lands on it; the pause's duration has the JVM's millisecond resolution.

### The JVM's compilations, deoptimisations, safepoints and class loads

A hitch with no zone under it is often the JVM's own work. The trace records four kinds against the frame each
started in, from the JVM's flight-recorder stream, and a host's trace starts it with its first frame
(`-Dcrystalgraphics.trace.jvm=false` turns that off).

```java
CgTrace.startJvmEvents();                                  // true: streamed; false: the fallback below. Never throws
// ... frames run; events reach the trace about a second after they happen ...
CgFrameRecord frame = CgTrace.frame(index);
CgTrace.jvmEventCountIn(frame, CgJvmEventKind.DEOPTIMIZATION);   // ABSENT where the source cannot see the kind
for (CgTraceSnapshot.JvmEventView e : CgTrace.jvmEventsIn(frame)) {
    // kind, subject (Type.method, or the class), detail (level 4, unstable_if/reinterpret, id 12), start, duration
}
```

```
FRAME #4312 ...
  jvm   compilations 2  deoptimisations 1  safepoints 1  class loads 3
    deoptimisations  com.mymod.Effects.step  unstable_if/reinterpret  at +3.4 ms
    safepoints  id 12  1.20 ms  at +7.0 ms
```

- **A deoptimisation** is compiled code abandoned for the interpreter: the method runs slowly until it compiles again.
  `unstable_if` is a branch the compiler had pruned because it had never been taken.
- **A safepoint's duration** is the whole stop, begin to end, not the time threads took to reach it.
- **Without the module** (Java 8, a runtime built without `jdk.jfr`) `startJvmEvents()` runs the fallback: class loads
  counted per frame, and every other kind `unavailable` in the report. `startJvmEventsFallback()` forces it.
- Events are kept by their start time on the stream's thread, so the frame thread does nothing per event.

### Hitches: which frames, and what each was

The report's `HITCHES` section lists the frames that were slow *for their run* and what the trace saw in each.

```java
for (CgHitch hitch : CgTrace.snapshot().hitches(16_700_000L)) {          // the frame time the run should hold
    System.out.println(hitch.frame().index() + " " + (hitch.explained() ? hitch.top().detail() : "unexplained"));
}
long p999 = CgHitches.percentile(wallNanos, 999);                          // nearest rank, exact
```

```
HITCHES  1 over max(2 x the rolling median, 16.7 ms + 4.0 ms) in 300 frames   wall p99 9.8 ms  p99.9 41.2 ms
HITCH #4312  41.2 ms wall (median 7.9)   bound: frame thread
   GC_PAUSE        31.00 ms  G1 Young Generation end of minor GC cause G1 Evacuation Pause
   ALLOCATION       0.00 ms  96.0 MiB on the frame thread, 0.0 MiB of it in named groups
   => not ours
```

- **A hitch** is a frame whose wall time is strictly over `max(2 x the median of the previous 120 frames,
  target + 4 ms)`; nothing is judged before 20 frames. A run that stays slow stops hitching once the median catches up.
- **Causes are ranked**: stopping causes (GC pause, safepoint, class load) by overlap with the frame, but only those at
  least a tenth of the frame's excess over its median; then engine waits (`.compile-waits`, `.sync-loads` counters),
  an allocation burst (8 MiB or more on the frame thread), deoptimisations; then the stopping causes under the floor;
  then compilations, which run beside the frame thread and never explain a hitch alone.
- **Ours** is an engine wait, or a burst whose bytes were inside named allocation groups. A collection never is.
- **`=> unexplained`** means the trace saw nothing. With the JVM stream off the report says so; it never guesses.
- **The bound** is the larger of the frame thread's CPU time and the GPU time, a tie going to the frame thread.
- **Percentiles** are nearest rank in integers (`ceil(permille x n / 1000)`), so p99.9 of ten frames is the slowest.

### Result files and baselines

Every profiled harness run writes `result.json` beside its report: the run's numbers as integer nanoseconds and bytes
(`CgTraceResult`, format version 1: median, p99, p99.9, max and sum of wall, cpu, gpu, frame-thread allocation and
direct memory; hitches by `ours` and `unexplained`; collections; the JVM's events; every counter). `bench.py`, beside
the harness, runs a scene and compares that file with a stored baseline.

```bash
python gl-debug-harness/bench.py run vfx-blasts --cell gl-g43 --repeat 3     # median of three runs, then the comparison
python gl-debug-harness/bench.py accept gl-debug-harness/harness-output/vfx-blasts/bench-gl-g43.json     --reason "first baseline"                                                 # a baseline moves only with its why
python gl-debug-harness/bench.py compare <result.json>                        # exit 0 within noise, 1 regression, 2 unusable, 3 no baseline
```

```
  note wall.p99.9: 41.2 ms -> 44.0 ms (not judged)
REGRESSION wall.p99: 9.8 ms -> 12.5 ms (+27.6%)
FAILED: 1 regression
```

- **Noise**: a time is worse only when it is over the baseline by more than 10% *and* by more than 0.25 ms. Only wall
  median and p99 are judged; p99.9 and max are one frame's luck in a run this size. Take a baseline from `--repeat 3`.
- **Also flagged**: frame-thread allocation (median per frame, over by more than 1 KiB), any hitch of ours beyond the
  baseline's, a `.compile-waits`, `.sync-loads` or `.pipeline-creations` counter that rose, and a measure the baseline
  had that the run lost.
- A cell is a label for the matrix coordinates (`-Dcrystalgraphics.harness.cell=`); a result and its baseline must agree
  on scene, cell and version or the comparison refuses, by name. Run by hand on the reference machine, not in CI.

**Comparing a change**: two ranges of one ring are the honest comparison (same process, same JIT). Across
runs, run each build back to back on one machine, twice; differences smaller than run-to-run spread are
not findings.

---

## Conventions

- **Names are constants.** Interned once with their source location; a name built per call re-interns
  and points the report at the wrong line. Hot paths hold the `int` from `CgTrace.name`. Detail that
  varies goes in a counter or a marker's `detail`, never the zone name.
- **CrystalGraphics names are `subsystem.phase`** (`batch.flush`, `glyph.resolvePlacements`,
  `pipeline.forward`); counts are `subsystem.thing` (`gl.flush.count`, `atlas.evictPage.count`).
- **One channel per owner**, split by *price* when one part is far denser than the rest (that is why
  `text` and `gl` are separate from `world`).
- **Never time with `System.nanoTime()` and a log line.** It is invisible to every reader, and a log call
  on the frame thread changes what it measures. Use a zone; the log is `CgTraceLog`, off-thread.
- **Absent, never zero.** A reading that was not taken is not recorded; a viewer draws a gap.
- **Leave it in** unless it is on a path so hot that even the mask test matters (none is today).
- **A zone must close on every path** — try-with-resources, or `zoneDone`. A leaked zone is force-closed
  at the next frame boundary and counted (`NOTE … force-closed`).
- **GPU zones do not nest**: an inner one pauses the outer, which is timed in pieces
  (`gpu.nestedFlattened`). Put them around whole passes.

---

## Instrumented today

CrystalGraphics' zones, by package — **before adding one, look here and in the file**:

| Area | Channel | Zones and counts | Where |
|---|---|---|---|
| Text layout | text | line breaking, shaping, layout cache | `text/layout/CgLineBreaker`, `CgTextShaper`, `CgTextLayoutEngine`, `CgTextLayoutCache` |
| Glyph supply | text, async | `registry.*`, generation, atlas growth and eviction, packing | `text/cache/CgFontRegistry`, `CgWorkerFontContext`, `text/atlas/*`, `text/msdf/CgMsdfGenerator` |
| Text draw | text; text.detail | `glyph.resolveGlyphs`; on text.detail `placementCache.*`, `glyph.flatten/resolvePlacements/resolveDecorations`, `draw.sortKeys/submitSortedQuads/quadLoop/planShadows`; counters `draw.runs`, `draw.replayed`, `text.drawsCulled` | `text/render/CgTextBatch`, `CgResolvedGlyphs` |
| Materials | gl; gl.detail | `material.*`; `doBind.*` on gl.detail; a compile split into `material.read`, `.codegen`, `.preprocess`, `.compileNow` (or `.submit` when deferred; `shader.compile` on the worker), `.depthAutoGen`, `.shadowAutoGen`; a deferred one under `material.submitRecompile`, then `.commit`/`.awaitPending`, and `.lateAutoGen` when a forward-only compile's depth or shadow pass is first asked for; `material.generated.hit/miss` counts | `api/material/CgMaterial`, `material/CgMaterialShader`, `CgMaterialShaderRegistry` |
| Kernels | gl | `compute.compile` (a kernel's program: its GLSL written and compiled) and `compute.compileLowered`, counted by `compute.compiles`; `compute.precache` (a `precache()`: written and submitted), `compute.finishPrecached` (each frame, precached programs the driver has linked made ready and bound once, about 1 ms at most) and `compute.compileWait` (a dispatch waiting for a precached link), counted by `compute.compile-waits`; on a device, inside it, `shader.spirv` (shaderc and reflection) and `shader.computePipeline`; `shader.spirv` covers a graphics program's link too, on the `crystalgraphics-shaderc` thread where the backend compiles in the background, and `shader.spirvWait` is the owner thread waiting for it | `compute/CgCompute`, `platform/gl/tracked/gl/TrackedPrograms` |
| Shader graph | shadergraph, gpu | `shadergraph.emit`, `.previewEmit`; `preview.renderPending/render/draw`, `mainPreview.render/draw` — recording only: the passes execute inside the frame that records them, so their GPU time is that frame's; counters for what drew, was unchanged, is animated or still compiling, and `mainPreview.fallback` for a frame the main preview drew flat white | `shadergraph/CgShaderEmitter`, `CgPreviewEmitter`, `CgPreviewRenderer`, `CgMainPreviewRenderer` |
| Batching | gl; gl.detail | `batch.*`, `frameRing.wait`; on gl.detail stream buffer `map`/`write`/`commit`. The canvas's recording (`api/canvas`, `render/ui`) is not zoned: its cost lands in its caller's zone | `render/graph/*`, `gpu/resource/*` |
| End of a GL frame | gl | waits: `device.present` (the picture copied to the window), `device.fence` (the frame's fence made), `device.fencePoll` (asking which frames the card has finished). With the driver's threaded optimisation on, any of them can block until its thread has caught up, so their time is not always their own: `harness.glSynchronous` finds whose it is | `platform/gl/CgGLDevice` |
| Canvas frames shown | gl | counters `ui-frames-new` and `ui-frames-again`: a canvas painted on its own thread had a new picture for this frame, or its last one was shown again | `api/canvas/CgCanvasPresenter` |
| Texture arrays | gl | uploads, growth | `gpu/resource/CgTexture2DArray` |
| World | world, gpu; gl | a host callback's whole firing as its path (`world.opaque`, `world.transparent`), the scene renderer's recording inside it (`scene.opaque`, `scene.translucent` › `scene.lights`, `scene.media`, `scene.translucentPasses`), `world.opaqueDraws/transparentDraws/emissiveDraws` counts; `gpu:world.opaque/transparent`, and bloom's passes on their own (`gpu:world.emission`, `post.bloom`, the whole chain in one compute pass, `post.composite`, through `CgRasterPass.timed`); `post.surfaces` and `post.record` the post chain's recording | `render/host/CgStageHost`, `render/stage/CgStageFrame`, `render/scene/renderer/CgSceneRenderer` |
| VFX | vfx; world | `vfx.sim` (world) with a `vfx.tick` per tick, `vfx.emitters` inside it (the render thread's share of the emitters, and its wait for the `crystalgraphics-vfx-*` workers, whose time counters land on their own threads); `vfx.submit` › `vfx.warm`, `vfx.effect.submit` per effect (`vfx.particles.meshes` inside it, a mesh draw per particle; `vfx.effect.submit/<namespace>` for an owner's, as `vfx.effect.tick/<namespace>` times its ticks inside `vfx.tick`), `vfx.paths.upload`, `vfx.particles.write` › `vfx.particles.fill` (records filled on the workers), `vfx.particles.light` (each record's `CgSceneLight.at` on the render thread, where there is a level) and `vfx.particles.upload`; `showcase.spheres`. The per-particle loops are time counters, not zones (`CgVfxTrace`): `vfx.sim.spawn/solve/age-ns`, `vfx.module.<kind>-ns` per module kind, `vfx.wave.stream/ground-fill/path-ns`; counts `vfx.ticks`, `vfx.ticks.capped` (a frame that stopped short of the clock, at 12 ticks or `vfx.simBudgetMs`: effects slowed down), `vfx.effects` and `vfx.effects/<namespace>` per owner, `vfx.particles.spawned/ticked/written`, `vfx.wave.path-rings`, `vfx.draws.<kind>`; a `vfx.blast` marker at each blast | `vfx/CgVfxSystem`, `CgVfxFrame`, `particle/CgVfxEmitterInstance`, `effect/beam/CgEnergyWave`, `render/CgVfxTube`, `demo/CgVfxShowcase` |
| Networked objects | net | counters per type each server tick: `net.objects/<type>` live, `net.viewers/<type>` objects seen summed over players, `net.bytes/<type>` frame bytes, `net.refused/<type>` commands and predictions refused that tick. A dedicated server records them only where a trace frame is open; `CgNetObjects.report()` prints the same per type as text | `net/object/CgNetObjects` |
| Culling | gl | frustum tests | `render/CgViewFrustum` |
| Minecraft's objects | pictures | the GUI draw point whole (`pictures.drawPoint`, idle frames too) › `pictures.batch` › a zone per picture kind (`pictures.entity`, `.block`, `.tooltip`, `.custom`) › on immediate GUIs `pictures.setup`, `.minecraft` (Minecraft's draw), `.restore`, on recorded GUIs `pictures.record`, `.clear`, `.render`, and `pictures.copy` (a cell into its page, 1.21.5); counter `pictures-pages`; `pictures.icons`; `pocket.drawPoint` › `pocket.draw` (counter `pocket-draws`); `viewPicture.drawPoint`; `hostWorld.draw` (counter `host-drawn-components`, and `host-drawn-culled`: those the view or Minecraft's range left out). Each draw point's own allocation, Minecraft's host calls left out (`CgHostAllocation`): counters `pictures-our-bytes`, `pocket-our-bytes`, `host-world-our-bytes`. Workloads: the pictures probe's cost phase (`-Dcrystalgraphics.pictures.cost=<run>,...` for some runs alone, `-Dcrystalgraphics.pictures.cost.trace=true` for each run's two sides reported apart: `pictures-cost-<run>-ours` and `-vanilla` in the trace's run folder; `-Dcrystalgraphics.pictures.check=off` to cost what ships: a dev run checks each batch's host state, a `glGet` a frame that waits for the driver to drain, ~0.3 ms on 1.7.10). Zones `pictures.begin`, `.collect` and `.end` split the batch and the gauntlet `crystalgraphics:cost` (`plan/crystalgraphics/renderer/steps/NR10.md`) | `mc/render/CgHostPictures`, `CgHostAllocation`, `item/CgItemIcons`, `world/CgPocketLevel`, `world/CgHostWorld`, `render/view/CgViewPicture`, each era's `PicturesModern` |
| Frame tick | misc; gl | each step of `CgGraphicsLifecycle.tickFrame` after the font registry's: `lifecycle.settings`, `.computeCheck`, `.readback`, `.uploads`, `.budget`, `.listeners`, `.selfTests`, `.frameRing` (the frame's fence, where threaded GL pays for work queued earlier). The owned Vulkan device's frame end on gl: `vulkan.acquire`, `vulkan.submit`, `vulkan.present`, `vulkan.frameFence` (the frame three back), `vulkan.retire`, `vulkan.resetPools`; the first four are waits but `vulkan.submit`. The harness wraps the device's frame end as `frame.trackedEnd` | `lifecycle/CgGraphicsLifecycle`, `vulkan/host/OwnedVulkanHost` |
| World light | world | counters `world.light.queries` (reads the host answered, past the per-frame block cache) and `world.light.uncached` (those past its half: a frame touching more than 2,048 blocks) | `render/scene/renderer/feature/light/CgSceneLight` |
| Resources | gl | `texture.load` (a texture manager miss), `mesh.load` (a mesh file read) | `gpu/resource/CgTextureManager`, `api/mesh/CgMeshLoader` |
| Frame graph | gl; gl.detail | `graph.build`, `graph.execute`, and inside it `graph.deferrals` (deferred texture work, and `graph.trimPools`: the frame's pools), `graph.placeMeshes`, `graph.prepareBindings` (the frame's textures loaded and buffers landed, once an execution), `graph.compileFrame` (`CgFrameCompiler`'s decisions), `graph.computeStep` (a compute pass encoded), `graph.acquire` (a transient's storage from the pool), `graph.makeStorage` (a persistent, history or requested resource's storage made at first use), `graph.writeCommands` (a raster pass's indirect commands), `graph.rasterBegin` (its target bound and cleared), `graph.bufferStep` (a fill, update or copy; on gl.detail `graph.fill`, `graph.update.stage`, `graph.update.copy`), `graph.batchLoop` (a raster pass's batches; on gl.detail each batch's `graph.batch.pipeline`, `.bindings`, `.records` (object records and `buffer()`s bound), `.base` (its instance base), `.join` (a multi-draw run decided), `.draw`, and the pass's `graph.batch.copyFrom`: another target's depth or colour copied) and a zone per compute pass named by the pass (`recording.compute(name)`), with its GPU zone (`gpu:<name>`) on gl.detail, since an enclosing GPU zone is timed around it, not through it; inside one, on gl.detail, each dispatch's `graph.dispatch.program` (its program taken and bound: a first bind is where NVIDIA finishes a program), `.bind` and `.issue`; counters `graph.dispatches`, `.dispatches.lowered`, `.dispatches.cpu` (the form each ran as); counters `graph.passes`, `.batches`, `.draws`, `.snapshots`, `.instances` per build; `graph.batches.skipped` (a pipeline with no program: its draws are missing that frame) and `graph.requested.made` (a requested texture's storage made -- at first use, or again after its picture was lost) per execution; `graph.passes.undamaged` and `graph.damage-kpx` (passes cut to their damage); `graph.again.requested-kept`/`-drawn` (a frame executed again: passes into kept textures skipped, or drawn whole); `graph.multi-draw.binding-breaks` (a run of draws ended only by the next draw's bindings: what bindless would join), `graph.indirect-commands` | `render/graph/CgFrameBuilder`, `CgExecutor` |
| Device raster | gl | each pass on the device: `graph.device.prepare` (what runs outside the render pass first, the host read `graph.readHost` inside it) and `graph.device.pass` (the device section: the render pass, its batches, both hand-overs), counter `graph.device-passes`; on a GL device the section's hand-overs `device.fromHost`, `device.toHost`, and its frame end `device.frameFlush`, `.frameEncoder`, `.frameRetire` (the fence polls and `device.retireActions`, counter `device.retired-items`) and the wait `device.frameFence` | `render/graph/CgExecutor`, `platform/gl/CgGLDevice` |
| Uploads | gl; gl.detail | Leases (`CgUploads`): `upload.leases`/`.lease-bytes`, `upload.lease-misses` (unpack-tier leases served from direct memory), `upload.lease-copy` with `upload.lease-copy-bytes` (a caller's bytes copied into a lease, on the thread that asked), and the reading `upload.pool-bytes`. Deferred GPU work: `deferral.apply` (the render thread running what other threads queued) › `deferral.task` per task. On a device: `tracked.texture-writes`, `.texture-write-bytes` (into the frame's commands), `.texture-buffer-copies` (of those, copied from an unpack buffer with no staging) and `.upload-breaks` (passes they ended). GPU zones on gl.detail: `upload.deferred`, `upload.meshes` (the copies before a frame's first pass). `--mode=upload-stress` is their scene, its draw of what landed timed as `gpu:upload-stress.draw` | `gpu/CgUploads`, `gpu/CgDeferral`, `render/graph/CgExecutor` |
| Readbacks | gl; gl.detail | `CgReadback`'s counters `readback.requests`, `.bytes`, `.delivered` and `.frames` (polls from request to delivery); on gl.detail the GPU zone `readback.copy`, its copies into staging on the frame's queue. Its sinks run inside the frame tick, unzoned: a slow one shows as the host's tick (`frame.onFrameRendered` in the harness) | `gpu/resource/CgReadback` |
| Asset registry | misc | a scan's job (`job.CgAssetRegistry`) › `registry.scan.walk` (the folder listing), `registry.scan.read` (each YAML file read or taken from the cache), `registry.scan.tables` (the kit's tags, sounds, strings, subtitles); `registry.cacheRead` (the cache file, on a worker) and `registry.cacheWait` (a scan waiting for it); on the caller's thread `registry.commit` › `.add`, `.broadcast` | `asset/registry/CgAssetRegistry` |
| Meshes | gl | `mesh.commitRing` (the frame ring's pages unmapped before the first pass; FRAME meshes are written at placement, inside `graph.placeMeshes`); counters `mesh.placed`, `.uploads`, `.upload-bytes`, `.ring-bytes`, `.pool-kb` (every format's two buffers), `.pool-grows` (buffers a pool outgrew, copied into larger ones); the material arenas' `material.arena-slots` (live slots, every shader's) and `material.arena-grows` (arena buffers outgrown, copied into larger ones), `.drawn-vertices`, and `mesh.edited-every-frame` (meshes not FRAME edited 60 frames running); `mesh.multi-draws` and `mesh.multi-draw-commands` (joined calls, and the draws in them) | `render/mesh/CgMeshStore` |

**Not instrumented** — zone these before any question that touches them: the executor's raster passes one by one
(`render/graph/CgExecutor`), blits beyond the depth snapshot, image decoding (`CgTextureIO`) apart from a texture
manager miss, raw `CgShader` compiles outside a material, hot reload (a harness reload's frame is ~50 ms nothing zones), and every host's own hooks
(`runtime/mc/**`) -- in Minecraft, its own world render is the unzoned part of a host frame.

**A readback's time is not always its own either.** A `glGet` waits for the driver's own thread to drain what was
queued, so the first readback of a stage (`glState.adopt`) takes a stall from anywhere: another
process on the GPU, a present still pending. **And the reads make it worse**: a bare GLFW window making the reads a
frame here makes (two sampler parks, 60 more `glGet`s) had three times the frames over 20 ms of the same window
without them, 28-33 against 9-10 in two minutes, up to 96 ms against 41, with the time inside the reads
(`BareGets.java`, `plan/gl-gpu-stalls-notes.md`). So a spike in `glState.adopt` is the
machine's hiccup paid synchronously, at a price these reads set. Compare spike counts over interleaved runs, never
one run.

**Neither is a fence's.** On threaded GL a call costs nothing where it is made; the driver's work for it lands at
the next call that waits for the driver, which on a quiet frame is `lifecycle.frameRing`'s fence. A 9-30 ms frame
end once a run in `text-3d` was the glyph atlas growing: NVIDIA's GL converts a whole array texture at the first
client-memory upload after a GPU copy into it, about 1.4 ms per 4 MB layer, billed to the fence two zones later. Prove
which call it is with a fence wait after each suspect, in a zone of its own, before believing the zone it shows in.

**A GPU zone's time is not always its own.** The first GPU zone of a frame absorbs whatever the GPU was still
finishing: in the shader graph, the main preview's GPU zone once read 9 ms, and with that draw switched off the
same 9 ms moved to the thumbnails'. Switch the suspect off and see where the time goes before believing it.

---

## Flags

| Flag | Does |
|---|---|
| `-Dcrystalgraphics.trace.channels=a,b` | records those channels (and everything beneath each, detail channels apart) from launch, on any host |
| `-Dcrystalgraphics.trace.frames=<n>` | newest frames kept (600) |
| `-Dcrystalgraphics.trace.firstFrames=<n>` | first frames kept for good (0) |
| `-Dcrystalgraphics.trace.zones=<n>` | zones per thread at most (65,536) |
| `-Dcrystalgraphics.trace.countersPerFrame=<n>` | ceiling on counter values a frame may hold before the store wraps (1,024) |
| `-Dcrystalgraphics.trace.report=verdict\|breakdown\|full` | the tier `report.txt` is written at on exit (breakdown) |
| `-Dcrystalgraphics.trace.dir=<path>` | where the runs go (`<game>/crystalgraphics/cache/trace/`) |
| `-Dcrystalgraphics.trace.hitchDumpMs=<ms>` | each frame slower than this: the 240 frames before it to `latest/hitch-<frame>/` (off) |
| `-Dcrystalgraphics.trace.hitchDumps=<n>` | hitch dumps a run at most (5) |
| `-Dcrystalgraphics.trace.frameAt=<marker>[,...]` | on exit, `at-<marker>.txt`: the first 5 frames holding each marker, each in full (a first play: `vfx.cue.arrive`) |
| `-Dcrystalgraphics.harness.profile=<frames>` | harness: warm up, record that many, write `profile-harness-<n>f/`, stop; a run that ends sooner writes what it recorded |
| `-Dcrystalgraphics.harness.profile.json=true` | also write `trace.json` for ui.perfetto.dev |
| `-Dcrystalgraphics.harness.repoRoot=<dir>` | where report sources are made relative to (the outermost Gradle build) |
| `-Dcrystalgraphics.harness.profile.warmup=<n>` | frames dropped first (30); a scene that keeps loading needs hundreds |
| `-Dcrystalgraphics.harness.profile.zonesPerFrame=<n>` | zones a profiled frame may hold per thread (16,384) |
| `-Dcrystalgraphics.harness.profile.splitAt=<marker>` | also write `-before` and `-after` reports, split at the frame of that marker's first appearance: a scene's two phases from one run (`vfx.blast` in `vfx-spheres-stress`) |
| `-Dcrystalgraphics.harness.profile.keepOpen=true` | write the report and keep the scene running, for a profile someone pilots |
| `-Dcrystalgraphics.demo.profile=<frames>` / `.profile.warmup=<n>` | game: `CgRenderDemo` records that many frames after `n` on the ground (600) and writes `<game>/crystalgraphics/profile-<scene>-<frames>f/` |
| `-Dcrystalgraphics.harness.fps=<n>` | harness frame cap (120); `0` takes it off — a headroom measurement wants it off, since a capped frame's wall time is the cap |
| `-Dcrystalgraphics.harness.glSynchronous=true` | a debug context with `GL_DEBUG_OUTPUT_SYNCHRONOUS`, so the driver does each call's work inside the call and its cost lands in the zone that made it. For finding a cost, never for a frame rate: the whole frame is slower |
| `-Pharness.jvmArgs="..."` | JVM flags for the harness — JFR, GC logging |
| `-Dcrystalgraphics.state.verify=true` / `.noDedup=true` | GL state manager diagnosis — not profiling, and very slow |
