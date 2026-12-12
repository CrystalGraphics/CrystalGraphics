# Downloads: what the engine fetches at run time, and how to add one

A jar that carries every platform's native library, and JOML beside it for the versions that need none, is twice the
size it has to be. So the engine downloads what a client needs, once, and keeps it. This page is the map: what is
downloaded, when, by what, where it is pinned, what happens offline, and what to do to add one or repair one. The
downloader's own API is [`STORAGE.md`](STORAGE.md) § *Downloading* and § *The locations file*.

## What is downloaded

| What | Why not in the jar | When | By | Kept in `crystalgraphics/cache/` |
|---|---|---|---|---|
| **The text library**, one file for this platform ([`font-natives/<platform>/`](#the-text-library)) | 8 MB for five platforms, of which a client uses one | the first thing a client's start does, on a worker | `CgFontNatives` | `font-natives/<sha1 prefix>/` |
| **JOML 1.10.5** ([`joml/`](#joml)) | Minecraft ships it from 1.19.3; a second copy there is a split package | the first mixin config plugin's `onLoad`, on 1.7.10, legacy Forge and Fabric below 1.19.3 | `JomlSupply` | `joml/<sha1 prefix>/` |
| **The shader toolchain**: LWJGL's core, shaderc and spvc, and this platform's natives (`shader-toolchain/`) | only a host whose own LWJGL ships no shader compiler needs it | in the background, beside the frames | `CgShaderToolchainFiles` | `shader-toolchain/`, or `-Dcrystalgraphics.shaderToolchain.dir` |

CrystalGUI keeps a locations file of its own (`download/locations.json`, explained by its `download/README.md`):
Minecraft's name mappings, the language mod's engine bands and the JDK sources. It uses the same downloader and the same
rules as below.

## How a download works

An artifact has an **id**, never a URL in code. `assets/crystalgraphics/download/locations.json` lists its addresses and
its digest, and `CgDownloads.located(id)` does the rest:

```java
CgDownloads.located("font-natives/windows-x64/freetype_msdfgen_harfbuzz_jni.dll")
        .named("Downloading the text library").reporting(progress).into(target);   // true: a valid file is there
```

- **The jar's pin is the only trust.** Each file is checked against the `sha1:` the jar was built with. A copy of the
  locations file on `master` can add addresses for an id the jar lists, never change a digest, so a dead link is
  repaired for every released jar by editing one file, and a compromised `master` cannot swap a file.
- **A file already in the cache is only checked against its pin.** A launch after the first reads the disk and never
  touches the network.
- **A folder for each pin** (the first twelve digits of the sha1). A loaded library cannot be replaced on Windows, so a
  new release lands beside the old.
- **Retries and resuming** are the downloader's: three attempts, a kept `.part` resumed when the server agrees, an
  unknown host not retried.
- The cache root is `<game directory>/crystalgraphics/cache/`; `-Dcrystalgraphics.cache.dir=<path>` moves it.
  `-Dcrystalgraphics.download.locations=<file>` names an override file, tried first (a pack's mirror, an offline
  machine); `-Dcrystalgraphics.download.remote=false` never reads `master`'s copy.

## The text library

`freetype_msdfgen_harfbuzz_jni`: FreeType, HarfBuzz, msdfgen and OTS in one JNI library per platform, a release of
[`CrystalGraphics/Font-Bindings`](https://github.com/CrystalGraphics/Font-Bindings) (files named
`<platform>-<library file>`, with the licences as `NOTICE.md`). Platforms: `windows-x64`, `linux-x64`, `linux-aarch64`,
`macos-x64`, `macos-aarch64`.

- **Where it runs.** `CgEngineLifecycle.clientStarting` starts the graphics start's GL-free work on a worker, and the
  first thing that worker does is `CgFontNatives.ensure`, ahead of loading the library. Never on a dedicated server.
- **Who waits.** The graphics start's second stage waits for that worker without blocking: it hands its frame back and
  comes again, so on a first launch with a slow network the host's frames go on. The loading screen does not exist yet
  while it waits. A start run whole (a caller that draws next, such as the harness) joins it instead.
- **How it is found.** `ensure` sets `freetype.harfbuzz.native.path` to the pin's folder, the first of the bindings'
  `NativeLoader` search paths. It does nothing when that property is already set, or when the library is on the
  classpath (dev runs, the harness and tests read the natives the bindings build).
- **Offline.** The error names the addresses and the file's path and says to set `-Dfreetype.harfbuzz.native.path` to a
  folder holding the library; the text library then fails at its first use, naming the paths it searched. A modpack
  pre-places the file at `crystalgraphics/cache/font-natives/<sha1 prefix>/<library file>`.
- **A new build** is a new release and a new pin: [`NATIVE_BUILD_PROCESS.md`](NATIVE_BUILD_PROCESS.md).

## JOML

Minecraft ships JOML from 1.19.3. Below that, who provides it depends on whether the loader lets a mod add a jar to
its classpath at run time:

| Loader and versions | JOML comes from |
|---|---|
| 1.7.10, Forge 1.8 to 1.12.2 | `JomlSupply`: the jar is added to `LaunchClassLoader` |
| Fabric 1.14.4 to 1.19.2 | `JomlSupply`: the jar is added through Fabric's launcher |
| Forge 1.13.2 to 1.19.2 (ModLauncher) | the `crystalgraphics-joml` companion mod, installed beside this one |
| 1.19.3 and later | Minecraft |

ModLauncher gives a mod no way to add to the game's classpath. FML takes a `mods/` jar that provides a ModLauncher
service as a service jar and then skips it as a mod, so one jar cannot be both our mod and that hook.

- **Where it runs.** `JomlSupply.ensure()` is the first line of the mixin config plugins' `onLoad` (`VariantMixins`,
  and 1.7.10's own plugin): the first code of ours that runs on those loaders, before anything that needs JOML loads.
- **Is it there?** By the class file as a resource, never by loading the class: `LaunchClassLoader` remembers every
  name it failed to load and refuses it for good, jar added or not.
- **Fetching.** On a miss, the engine's `CgDownloads` by name (its retries and `master`'s repaired addresses), else a
  plain download from the jar's own addresses. Never throws: a failure prints what to install instead.
- **Offline.** Install the companion mod, or place `joml-1.10.5.jar` at `crystalgraphics/cache/joml/<sha1 prefix>/`.

## The shader toolchain

`CgShaderToolchainFiles.fetch` runs on the background lane and hands its jars to `CgShaderToolchain.load`. It is never a
loading-screen task: offline it fails only after its retries and timeouts, and the engine's programs build as fast as
the driver compiles them without it.

## When a link has died

Add a working address to the id's `urls` (or to its repository) in `locations.json` and push it to `master`: a jar
re-reads that copy before its first download of the day, and again once every address it knows has failed. A moved
file keeps its digest; a changed file is a new pin and reaches only jars built after it.

## Adding a download

1. **Pick an id** under a prefix of its own (`thing/<platform>/<file>`: the last segment is the file name it is kept as).
2. **Pin it** in `locations.json`: `urls` or `maven` coordinates with `from`, and a `sha1:` of the exact bytes. Publish
   the file first, then read the digest from the published copy.
3. **Check the file**: `checkDownloadLocations` (https only, pins well-formed), `verifyDownloadLocations` (online:
   every address answers with the pinned bytes). A file a licence lets us redistribute can be mirrored
   (`stageDownloadMirror`).
4. **Fetch it where it cannot hurt a frame**: a worker, never the render thread, and a loading-screen task only
   where the start cannot go on without it and the screen can say so. Say what to do by hand when it fails.
5. **Check the cache first**, with the digest, so a launch after the first touches no network.
6. **Name where it goes when absent**: the failure says which file, at which path, from which address.
7. **Prove it on a real client with an empty cache** (`prodSmoke`, one target per era the download reaches), since a
   dev run reads the library off the classpath and shows none of it.
