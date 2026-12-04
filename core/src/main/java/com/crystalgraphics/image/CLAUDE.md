# image — pictures, still and animated

Every picture the engine reads from a file: PNG, APNG, GIF, WebP, JPEG, BMP, decoded on workers, headless-safe.

```java
CgImage image = CgImages.of("mymod:textures/emoji/party.gif");   // shared, reference counted
CgImage drawn = image.sized(32, 32);                              // decoded for the size drawn
if (drawn.ready()) { ... drawn.frames() or drawn.stream() ... }
image.release();
```

| File | Owns |
|---|---|
| `CgImages` | The front door: one `CgImageSource` per path, counted; `crystalgraphics.image.residentBytes` |
| `CgImageSource` | One file: header, bytes, reload, its handle at every size |
| `CgImage` | One size of a source: loads on a worker, publishes frames or a stream, `version()` |
| `CgImageStream` | A large animation: a ring of frames decoded ahead, `crystalgraphics.image.ringFrames` |
| `CgImageFrames` | Decoded frames, immutable |
| `cache/CgDecodedCache` | Resident animations' frames on disk, by content hash and size |
| `codec/` | `CgImageCodecs` and one codec per format, `CgImageCaps`, and the WebP encoder and mux |

## Rules

- **Nothing here touches the GPU or the host**: it runs on a dedicated server and in `headlessTest`.
- **A size is a half-octave bucket** of the longer side, never above the file's. A still is resident whatever its size;
  an animation streams past `residentBytes` or 256 frames (a texture array's layers).
- **Every file is untrusted**: sizes checked against `CgImageCaps` before allocating, a cancel checkpoint per frame,
  a broken file gives what it has and says why. A change to a codec or the cache reader runs `CgImageFuzzTest`.
- **Delays of 10 ms or less play as 100 ms** (GIF and APNG, as browsers).
- Fixtures: `src/test/resources/images`, with `manifest.txt`.
