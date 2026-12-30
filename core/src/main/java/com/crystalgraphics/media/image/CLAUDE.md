# image — pictures, still and animated

Every picture the engine reads from a file: PNG, APNG, GIF, WebP, AVIF, JPEG, JPEG XL, BMP, ICO, CUR, decoded on workers, headless-safe.

```java
CgImage image = CgImages.of("mymod:textures/emoji/party.gif");   // shared, reference counted
CgImage drawn = image.sized(32, 32);                              // decoded for the size drawn
if (drawn.ready()) { ... drawn.frames() or drawn.stream() ... }
image.release();

CgImages.of("data:image/gif;base64,R0lGOD...");                   // a data: URL is a path too
CgImages.of("https://example.com/banner.webp");                   // and an http(s) one, through CgWeb
CgImages.of("mymod:textures/gui/panel.png").loadNow(1 << 20);     // a small still, there on the first frame
```

| File | Owns |
|---|---|
| `CgImages` | The front door: one `CgImageSource` per path, counted; `crystalgraphics.image.residentBytes` |
| `CgImageSource` | One file: header, bytes, reload, its handle at every size |
| `CgImage` | One size of a source: loads on a worker, publishes frames or a stream, `version()` |
| `frames/CgImageStream` | A large animation: a ring of frames decoded ahead, `crystalgraphics.image.ringFrames` |
| `frames/CgImageFrames` | Decoded frames, immutable |
| `frames/CgImageTimeline`, `frames/CgImagePlayback` | Which frame shows when; one clock per file, from the first frame asked, with pause, restart and seek |
| `gpu/CgImageTexture` | The frames as a 2D array and the frame table materials read, kept on the handle |
| `cache/CgDecodedCache` | Resident animations' frames on disk, by content hash and size |
| `codec/` | `CgImageCodecs` and one codec per format, `CgImageTypes` (every extension and MIME type, for consumers), `CgImageCaps`, and the WebP encoder and mux |

## Rules

- **Nothing outside `gpu/` touches the GPU or the host**: it runs on a dedicated server and in `headlessTest`.
  `gpu/` reaches a handle only through `CgImageAttachment`.
- **A drawing that stops changing is still kept**: `CgMediaTimeline.epoch()` moves with every control and the player's
  `ANIMATE_PICTURES`, and whatever keeps a drawing that counted `CgCanvas.playbackDraws()` redraws it then (paint
  chunks, kept layers, quad components). A new cache of canvas drawing does the same.
- **`loadNow` reads on the caller**: only a still within its pixel cap decodes there; anything else goes to a worker.
  `loaded()` asks for nothing, where `ready()` starts the load.
- **A drawn size waits on the full one**: while a bucket loads, the canvas draws the full size if it is already there.
- **A draw asks for the frame; nothing ticks.** Canvases and materials call `currentFrame()` as they record, so an
  animation nobody draws costs nothing.
- **A held picture** (`CgCanvas.hold(CgFrameHold)`, CSS's `image-animation: paused`/`stopped`) draws one layer, so it is neither live nor counted in `playbackDraws`: what is kept with it is not redrawn when playback moves. A streamed animation (one layer, always the frame now) cannot be held and plays on.
- **Materials** (`env/handed/image.glsl`): the CPU writes the frame showing into the table, so a material matches the
  canvas in any scene; only `CG_IMAGE_FRAME_AT` computes in the shader. Checked by the harness's `animated-pictures`.
- **A large animation must decode faster than it plays.** A reader that can answer at the drawn size does
  (`CgFrameReader.scale`: AVIF, in YUV); the rest are resized per frame by `CgTextureIO.resize`, which is on that budget.
- **A size is a half-octave bucket** of the longer side, never above the file's. A still is resident whatever its size;
  an animation streams past `residentBytes` or 256 frames (a texture array's layers).
- **Every file is untrusted**: sizes checked against `CgImageCaps` before allocating, a cancel checkpoint per frame,
  a broken file gives what it has and says why, and running out of memory is the picture's error too.
- **Who a path is from picks its caps** (`CgImageCaps.forPath`): an app's and this computer's files get Chrome's
  (a frame under 2 GiB); a web address, a mounted namespace and a server's mark get the strict ones. A `data:` URL
  carries no origin, so whatever reads it from someone else's file marks it (`CgWeb.ofServer`), and the mark keys its
  own handle: `SheetUrls`, `UiTemplates` and `SvgDocument.pictureHref` do. A change to a codec or the cache reader runs `CgImageFuzzTest`.
- **A format is declared once**, on `CgImageFormat` with its extensions and MIME types. Anything asking whether a
  name or a type is a picture, which icon or MIME type it has, or what to list in a dialog or an `Accept` header asks
  `CgImageTypes` (every format, and SVG) and keeps no list of its own, here or in a consumer.
- **AVIF and JPEG XL are native** (`media`: libavif and dav1d; libjxl), and their natives ship in the jar. A decode there
  cannot be stopped part way, and a crash in it takes the JVM: fuzz it after raising a library.
- **A web picture** reads nothing until `CgWeb` hands its bytes over: `SOON` for its size, `VISIBLE` for a draw.
  Meanwhile it counts as loading, and its size comes from the web cache's index (`CgWeb.cachedPicture`). Newer
  bytes swap in place, keeping what shows until they decode; asking for a held path again revalidates it. A failure
  is in `error()` and the next `of` retries, within `CgWebFailures`' backoff.
- **Delays of 10 ms or less play as 100 ms** (GIF, APNG, AVIF and JPEG XL, as browsers).
- Fixtures: `src/test/resources/images`, with `manifest.txt`.
