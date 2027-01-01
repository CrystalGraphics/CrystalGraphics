# media

Video and sound playback. `CgMediaPlayer` behaves as an HTML media element: its states, events and commands. **Using it: `docs/MEDIA.md`.**

```java
CgMediaPlayer player = CgMedia.open("mymod:videos/intro.mp4");   // an asset, a file, a URL or a data: URL
player.play();
CgTexture picture = player.frame(recording);                     // each redraw; null until there is one
player.release();
```

## Where things are

| Looking for | Start at |
|---|---|
| Opening, the player, its events and errors | `CgMedia`, `CgMediaPlayer`, `CgMediaEvent`, `CgMediaError` |
| Reading and decoding (FFmpeg) | `demux/CgDemuxer` (the interface), `demux/CgFfmpegDemuxer` |
| HLS streams | `demux/hls` |
| YouTube, through the player's own yt-dlp | `youtube/CgYouTube` |
| The sound half: decoder, stretch, voice, its clock | `CgMediaAudio` |
| Choosing and pooling video frames | `CgMediaVideo`, `video/` |
| What one application plays | `CgMediaHost` |
| One after another: gapless, crossfade, shuffle | `CgMediaQueue` |
| A film on materials, sounding from its speakers | `CgMediaScreen` |
| Watching together | `party/` (has its own guide) |
| Loudness, boost, delay, a visualiser's reading | `CgMediaLevel`, `CgLoudness`, `CgMediaAnalyser` |
| Turning a frame into a texture | `gpu/CgVideoTexture`, `shaders/media/yuv.shader` |
| The clock, speed changes | `clock/`, `CgRateMap`, `CgTimeStretch` |
| Subtitles | `CgMediaText`, `subtitle/` (WebVTT, SRT), `CgMediaAss` (ASS) |
| Snapshots, seek bar pictures, waveforms | `CgMediaPicture`, `CgMediaThumbnails`, `CgWaveform` |
| Size limits on files | `CgMediaCaps` |
| Sound output, mixing, game sounds | `audio/` (has its own guide) |
| Still and animated images | `image/` (has its own guide) |

## Threads

| Thread | Does |
|---|---|
| any | commands and getters, under the player's lock |
| demux, one per player | opens, seeks, reads packets into a bounded queue. The only one a fetch may block |
| `crystalgraphics-media`, one in all | decodes sound into each voice's ring, moves every player's state on |
| `crystalgraphics-media-video`, a few | video decoding, one job per player at a time |
| drawing | picks a frame each redraw (`video/CgVideoFrameChooser`) |
| audio | plays the rings. Never allocates or blocks |

**Lock order: player, then video (`CgMediaVideo`), then picture.** Never take the player's lock under the video's.

## Rules

### Playback and time

- The clock is what the voice has handed over, less the output's latency. A file with no sound plays silence.
- A seek bumps `generation`: the demux thread seeks, then the media thread makes a new ring and voice. Nothing
  flushes a ring.
- A loop is a seek to 0. A change of audio track is a seek too, the new decoder opened by the demux thread.
- `playbackRate`: `CgTimeStretch` (WSOLA) sits between decoder and ring, `CgRateMap` turns the voice's seconds into
  media time. The ring is kept half a second full, so a new rate is heard soon.
- A game pause (`CgMedia.gamePaused`) holds only players that ask for it (`pausesWithGame`).
- With no audio output, `CgMediaSink.Silent` keeps time, so a server and a headless test behave as a client does.
- A decoder that breaks is opened again once, video in software, by a new generation; the next failure is `DECODE`.
  A damaged packet is skipped below that and never gets there.
- Release closes the byte source first, which unblocks a read. Decoders are freed once the demux thread is gone.
- Gapless is the mixer's: a voice told to follow another starts on the frame it ends. A seek, rate change or release of
  the first takes the promise back (`unfollow`) before its new voice is made.
- A queue decides on the media thread but opens files on its owner's, so their events go there.
- A suspend is asked from anywhere and done on the media thread, whose decoders they are (`giveBack`). The demux thread
  reopens the sound's decoder by the change-of-track path. A resume is a seek that tells no events.
- `CgMediaHost` takes its lock before a player's, never after: a player tells its host of its release unlocked.

### Video frames

- Frames are pooled per player: 5, growing to 12 when decoding runs dry (the extra ones from a shared 96 MB).
- The chooser's front frame is on screen. Only a later choice or `clear` may write it, both under `CgMediaVideo`'s lock.
- While the clock stands still, the chooser must hand back passed frames, or a late decode stops for good.
- A player nothing has drawn for a second drops video packets and resumes at a keyframe. Its sound carries on.
- A frame carries how it is shown (`shape`: rotation, pixel aspect, interlaced). Anything laying a picture out uses
  `displayWidth()`/`displayHeight()`; `width()`/`height()` are the stored picture.
- `frame()` uploads the chosen frame's planes and converts them once. Samples over 8 bits are two bytes in `RG8`,
  which filters exactly.
- `CgVideoPixels` (CPU: snapshots, thumbnails) is a port of `yuv.shader`. Change one, change both.

### Zero copy (Windows)

- A GPU-decoded picture stays on the card (`video/CgVideoSurface`; natives' `ffmpeg/shim/d3d_share.c`): split into
  planes there, then copied into ours on the device thread.
- OpenGL copies from the D3D11 planes by texture name. Vulkan imports them by NT handle (`CgRHI.importD3D11`), where
  `d3d11Adapter()` is not 0: the host enabled `VK_KHR_external_memory_win32`.
- Vulkan's copy runs when its frame does, so the surface is held (`hold`, `letGo`) until that frame retires, and the
  decoder takes a spare meanwhile. A loop that ends no frames gets a new surface for every picture.
- The split is waited for on the decoder thread: nothing else orders D3D11's work before Vulkan's.
- Such a frame has no pixels in memory: **check `surface()` before `pixels()`.**
- `-Dcrystalgraphics.media.zeroCopy=false` turns it off.

### Subtitles

- An embedded text track's packets are read as they arrive, shown or not. A view lays out WebVTT and SRT itself,
  from `CgTextCue.spans()` (colours, ruby, italics) and `classes()`.
- A YouTube uploader's captions are fetched as `json3` and turned into styled WebVTT (`CgYouTubeCaptions`): its own
  VTT writes ruby as brackets and repeats a line for each edge effect. Heard captions stay VTT.
- ASS is drawn into the picture by libass. The decode job fills each frame's `overlay()`; the drawing thread redraws
  it only when the track or size changed, or a paused picture got events.
- It is drawn at the size a view passes to `frame(into, width, height)`, where that is larger than the video.
- libass reads its fonts on a background job (`CgMediaAss.start`). Until then no subtitle draws.
- A view with controls over the picture sets `subtitleLift` before `frame()`: ASS moves its unplaced bottom lines up.
  WebVTT and SRT are the view's own to move.

### HLS

- FFmpeg reads a playlist's segments as one forward-only file. A seek opens a new demuxer at the segment holding the
  time, and the decoders live on.
- **A recorded stream's segments are held** (`CgHlsStore`, `crystalgraphics.media.segments` bytes a player): what was
  fetched, and 6 s past what the player has read, once it has played; the
  player then reads its packets no further ahead than a file's. A seek to either reads nothing and keeps the variant it was fetched at.
  Every segment fetch goes through the store; one that reads around it is fetched twice.
- **Quality follows the connection over the web** (`CgHlsAbr`, hls.js's estimator). A stream opens at what the last
  one measured, and changes nothing until it plays: a switch while opening holds back the first picture.
  A height somebody chose is given before it opens (`startingQuality`): set after, it opens one and then another. A switch ends the stream before a
  segment and opens a new demuxer on the other variant; the decoders take its codec setup from its packets
  (`CgFfmpegDemuxer.describe`), so no frame is lost. `info()` reports the largest variant's size throughout.
- **Timestamps start over at a discontinuity**, so each period takes its own demuxer, placed where the playlist says
  (`Segment.period`), and each picture is timed by the packet it was decoded from: the decoder outlives the demuxer.
- Only variants of one video codec are moved between, and not at all with a native library without `FfPacket.setup`.
- `CgHlsDemuxer.stop` must never wait on a fetch.
- Packed audio (plain AAC or MP3 segments, as YouTube's) is counted by FFmpeg from 0: its place comes from the
  segment's ID3 timestamp (`CgHlsStream.packedAt`), on the video's clock. The native libraries need the `aac` demuxer.

- **Opening loads both at once:** the separate audio's playlist and first two segments are fetched into the store
  while the video opens. A URL ending `.m3u8` is not sniffed first.
- **The separate audio's languages are its group's renditions**, numbered from `AUDIO_BASE`; asking for another's decoder
  opens its playlist at the same place. YouTube marks no `DEFAULT`, so the original is read from its name or tag.

### YouTube

- `CgYouTube` runs yt-dlp; nothing of it is shipped or downloaded. Only the 11-character video id reaches the command
  line, and the program is found by absolute path, never in the working folder.
- For a link somebody else chose, only after the player agreed to YouTube (`CgMediaTrust`).
- **The answer is taken as it is printed**, before yt-dlp exits, and the playlist it downloaded is taken from its
  `--dump-pages` output and offered to `CgHlsSource`, so opening the video fetches no master playlist.
- `standBy` keeps one started and waiting on its input, for the whole engine; unused for ten minutes it is ended. One
  waiting as the game closes ends with it, and its temp files are swept next run.
- Look-ups of one video take turns, so the second finds the first's answer kept.
- **The first ask is without yt-dlp's JavaScript** (`--no-js-runtimes`): the same playlist in about half the time, and no
  single file. `lookAgain` asks in full.
- Answers are kept in the game's cache until their addresses near expiry. The file is not trusted: addresses must be
  YouTube's, and the program it names only moves to the front of those found.

### Safety

- **A dedicated server must not load FFmpeg:** nothing outside `CgMedia.open` names `CgFfmpegDemuxer`.
- `CgMediaCaps` depends on where a file is from. The demuxer enforces it at open, and FFmpeg while it probes.

## Testing

| What | How |
|---|---|
| Player logic | step `demuxStep`, `decodeStep`, `update` by hand with a fake `CgDemuxer` and clock. Never sleep |
| What real files and streams do | `CgMediaCorpusTest`, over `headlessTest/resources/media-corpus` (`make.sh`) |
| Sync | `CgMediaSyncTest`: flashes within 20 ms of their beeps at any rate |
| Frames on the GPU | harness `media` scene, on `gl` and `vulkan`, after any change to `CgVideoTexture` or `yuv.shader`; for zero copy add `-Dcrystalgraphics.media.hardware=on` |
| The native shim | `FfmpegFuzzTest` in natives, after any change to it (`FFMPEG_FUZZ=20000` for a long run) |

`CgMedia.open(name, bytes)` opens anything already in memory, such as a server project's file.
