# tools/devbuild — building, testing and launching without Gradle

> Loads itself: Claude Code reads this file the first time an agent reads any file in this folder.

The crew's own build stack, for CrystalGraphics and CrystalGUI alike: Gradle stays for release jars and the checks. Run these from CrystalGUI's root, with `python -I`: they build a CrystalGUI checkout and the CrystalGraphics in it.

| Script | Does |
|---|---|
| `harness.py` | starts the GL debug harness with java directly |
| `javac.py` | compiles what changed for `harness.py --build`, without Gradle |
| `mc.py` | starts a Minecraft dev client or server with java directly (`mcbuild.py` compiles for it) |
| `tests.py` | runs JUnit tests (`tests.py ClassName ...`, never the whole suite) |

## `timings.py` — what the builds cost

Every `harness.py`, `mc.py` and `tests.py` run adds a line to the checkout's `.gradle/devbuild-timings.jsonl`.

```bash
python -I CrystalGraphics/tools/devbuild/timings.py --hours 3     # the last three hours
python -I CrystalGraphics/tools/devbuild/timings.py --compare     # beside Gradle before 2027-01-01 19:00
```

## `tests.py` — the way to run tests

```bash
python -I CrystalGraphics/tools/devbuild/tests.py FilePreviewTest CgAnimationTest   # by name
python -I CrystalGraphics/tools/devbuild/tests.py "com.crystalgui.style.*"          # or a pattern
```

Every JUnit set of CrystalGUI, CrystalGraphics and taffy; the last line is `tests: PASSED` or `tests: FAILED`. Gradle's
test tasks only where it fails to run them. After changing it, run `bench_tests.py` (edits and builds beside it) and
`compare_tests.py` (the same classes through Gradle).

## `mc.py` — launching Minecraft

```bash
python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1 --build     # after editing Java: compiles, then launches
python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1             # what is built already
python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1 --check     # does it compile, Minecraft modules included?
python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1 -Dcrystalgui.autotest=true --quickPlaySingleplayer World
```

| | |
|---|---|
| Proven | the **Forge 1.20.1** and **Fabric 1.20.1** clients, the Fabric 1.20.1 **server**, and the NeoForge 1.21.1 client without `--build`. Anything else takes the same path and is untried: say what happened. 1.7.10 and legacy Forge are not taken at all |
| Fabric | its dev mod is one remapped jar holding CrystalGraphics, so recording takes two Gradle passes and `--build` overlays that jar |
| `--build` | compiles what changed in the engine and the Minecraft modules, downgrades it to what the run loads, and puts it and newer resources into the run's own copy. A version other than the active one compiles from copies Gradle generates, so it goes through Gradle |
| Gradle | the first time for a node and side, after a build file changes, and with `--gradle`: it prepares the run and records it in `build/devbuild/mc/` without starting the game (`mc.gradle`) |
| Goes cold | the record, when a build script or `mc.gradle` changes, a jar it names is gone, or `--gradle` asks; compiled and copied files are redone only where their source changed |
| Time, cached | about 5 s to the window, 30-40 s to the title screen, most of it the game's own loading. An edit adds about 10 s |
| Watcher | a launch leaves one running for an hour (`mcwatch.py`): after an edit settles it compiles, downgrades and copies at low priority (`--build --prepare`, which starts no game), so the next launch only starts. `--no-watch` to do without; its log is `build/devbuild/mc/<record>.watch.log` |
| `-P` | as for `runClient`/`runServer`. `cgJoin`, `cgUser`, `cgClientDir`, `cgGameDir`, `cgJvmArgs`, `cgGraphics`, `cgVulkanValidation`, `cgLiveServer`, `cgAcceptEula` and `cgSmokePort` are applied at launch and cost nothing; any other set (`cgExample`, `cgDevMods`, `cgProbe`) is recorded once on its own |
| A server | `mc.py fabric 1.20.1 server -PcgLiveServer -PcgAcceptEula -PcgSmokePort=25611`, and clients with `-PcgJoin=localhost:25611 -PcgUser=Alice`, a second with `-PcgClientDir=runs/client-bob` |
| Stopping | the game is `mc.py`'s child process: stop that, never another session's |

## `harness.py` — the way to launch the harness

```bash
python -I CrystalGraphics/tools/devbuild/harness.py --build --mode=cgui-desktop --rhi=vulkan --seconds=5   # after editing Java
python -I CrystalGraphics/tools/devbuild/harness.py --mode=cgui-desktop --rhi=vulkan --seconds=5           # what is built already
python -I CrystalGraphics/tools/devbuild/harness.py --check                                                # does it compile?
python -I CrystalGraphics/tools/devbuild/harness.py -Dcrystalgraphics.harness.background=true -Xlog:gc --mode=cgui-gallery --seconds=5
```

| | |
|---|---|
| `--build` | only after a **Java** change: javac compiles what changed, and the users of any class whose public shape did. Without it what was last built runs, and a newer source file is named |
| `--check` | the same build, then exit. **Use it instead of `gradlew compileJava`** for the modules the harness loads: not a test source set or anything under `runtime/mc` |
| Gradle | `--build` runs it only the first time, after a build file changes, for a `-P`, or with `--gradle` |
| Shaders, stylesheets, other assets | **no build**: read from the source `resources` folders and hot reloaded, so save while the window is open |
| Arguments | `-D`, `-X` and agents go to the JVM; `-P` (`cgExample`, `harness.assetRoots`) to Gradle, and builds; the rest to the scene |
| Classpath | folders of classes are packed into jars: Java checks every folder ahead of a class on disk, and a dozen of them cost a fifth of the start |
| Class archive | Java's and the libraries' classes are kept ready in `build/devbuild/cds/`, about half a second a start. The first launch after a dependency or JDK change makes it as the game closes; no edit here stales it. Delete the folder if Java misbehaves at start |
| Builds beside it | safe: it runs from its own copy and takes Gradle's output locks while copying |
| Launches and builds at once | a launch never waits for a compile, only for its write. Two builds take turns, and the second compiles only what the first did not |
| VFX kits | the engine's `gokukit` (with its actor prefabs) and the kit folders: mounted only for a scene whose descriptor says `.playsKits()`; `gokukit` alone with `.usesEngineKit()` |
| UI scenes | a descriptor's `.uiOnly()` keeps the loading screen up for the UI alone; the engine's 3D work follows it (`-Dcrystalgraphics.harness.uiOnly=false` to compare) |
| Still `runHarness` | `-Pharness.downlevel=...` with `--no-configuration-cache` only. Any other `runHarness` from an agent is refused; `-Pharness.gradle` lets it through when `harness.py` fails |

An unattended run passes `--seconds=N`. Scenes and their switches: `gl-debug-harness/AGENTS.md`.

`harness.gradle` records, each time Gradle builds, the launch (`build/devbuild/launch.json`) and how each module compiles
(`build/devbuild/modules/`). A step `runHarness` takes only as it runs (a `doFirst`) is not recorded: put it in the
harness itself, or in both.

Under 200 files, `javac` runs with one GC thread, light compiling and a saved warm-up (`build/devbuild/tests/javac-*.aot`,
JDK 25; `tests.py`'s `quick`). Larger builds are slower that way and get none of it.

`javac.py` keeps each module's classes in `build/devbuild/classes/` and never writes Gradle's output. Delete that folder if a run
behaves as its source does not, and say what happened. After changing it, or the compiler in `tests.py`, run
`python -I CrystalGraphics/tools/devbuild/test_javac.py`.
