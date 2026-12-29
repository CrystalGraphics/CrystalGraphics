# Native libraries

FreeType, HarfBuzz and msdfgen are compiled into **one** JNI library per platform,
`freetype_msdfgen_harfbuzz_jni`, by the `freetype-msdfgen-harfbuzz-bindings` module — cross-compiled for
every target with Zig, from one machine. The built libraries are committed under that module's
`src/main/resources/natives/`, so nobody needs a C or C++ toolchain to build or run the mod. **The shipped jar
carries none**: they are a release of [`CrystalGraphics/Font-Bindings`](https://github.com/CrystalGraphics/Font-Bindings),
and a client fetches the one for its platform, once, as the first thing its start does (`CgFontNatives`, pinned by
digest under `font-natives/` in `download/locations.json`). Dev runs, the harness and the tests read them off the
classpath and download nothing.

The desktop library (`natives/desktop`, the clipboard and drags) has no release yet, so **its binaries do ship in the
jar**.

## A new build of the natives

A jar only accepts the digests it was built with, so a rebuilt library reaches players as a new release plus a
new pin, never as an edit to the old release:

1. `./gradlew buildNatives`, commit the result and push the module.
2. A release for that commit (`gh release create v1.1.0 <files> --repo CrystalGraphics/Font-Bindings --target <sha>`).
   Name each file `<platform>-<library file>` (`windows-x64-freetype_msdfgen_harfbuzz_jni.dll`), and attach
   `notices/crystalgraphics.md` as `NOTICE.md`: the libraries' licences travel with the binaries.
3. In `locations.json`, the five `font-natives/<platform>/<file>` entries: the new release's URLs and each file's `sha1:`.
4. If the Java API changed, the same commit moves the module pointer: the jar's Java side and the natives are one version.

**Rebuilding them — after changing the C++ or a dependency — is that module's
[`AGENTS.md`](../natives/freetype-msdfgen-harfbuzz/AGENTS.md)**: the Gradle properties, the tasks
(`downloadZig`, `downloadNativeDeps`, `buildNatives`), the target table, and troubleshooting.

```bash
cd natives                                      # a build of its own, with its own wrapper
./gradlew buildNatives                          # every module, every target
./gradlew :freetype-msdfgen-harfbuzz-bindings:buildNatives -PnativeBuild.targets=x86_64-windows
```

The Java side of each API: [`FREETYPE_API.md`](../natives/freetype-msdfgen-harfbuzz/docs/FREETYPE_API.md),
[`HARFBUZZ_API.md`](../natives/freetype-msdfgen-harfbuzz/docs/HARFBUZZ_API.md),
[`MSDFGEN_INTEGRATION_GUIDE.md`](../natives/freetype-msdfgen-harfbuzz/docs/MSDFGEN_INTEGRATION_GUIDE.md).
