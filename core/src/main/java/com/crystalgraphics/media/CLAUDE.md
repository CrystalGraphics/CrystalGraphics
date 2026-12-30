# media

`CgMedia.open` -> `CgMediaPlayer`, an HTML media element: its states, events and commands. Sound engine: `audio/CLAUDE.md`.

| Thread | Does |
|---|---|
| any | commands and getters, under the player's lock |
| the player's demux thread | opens, seeks, reads packets into a bounded queue; the one thread a fetch blocks |
| `crystalgraphics-media`, one for all | decodes into each voice's ring and moves every state on |
| `crystalgraphics-media-video`, a few | one decode job a player at a time, into its pooled frames |
| the one that draws | chooses a frame each redraw (`video/CgVideoFrameChooser`), from a clock smoothed between the output's steps |
| audio | plays the rings; allocates and blocks on nothing |

Lock order is player, then video (`CgMediaVideo`), then picture: never take the player's lock under the video's.

- A seek bumps `generation`; the demux thread seeks, then the media thread makes a new ring and voice. Nothing flushes a ring.
- The clock is what the voice has handed over less the output's latency. A file with no sound plays silence.
- A release closes the byte source first, which unblocks a read; decoders are freed once the demux thread is gone.
- Frames are pooled per player: 5, up to 12 once a decode runs dry, the added ones from a shared 96 MB. The chooser's
  front frame is the one shown: nothing else writes it until a later choice or a `clear`, both under `CgMediaVideo`'s lock.
- While the clock stands still the chooser gives back passed frames, or a full queue of them stops a late decode for good.- A player nothing has drawn for a second drops video packets and takes up again at a keyframe; its sound goes on.
- With no output, `CgMediaSink.Silent` keeps time, so a headless test and a server behave as a client does.
- Tests step `demuxStep`, `decodeStep` and `update` by hand with a fake `CgDemuxer` and clock. Never sleep for one.
- A dedicated server must not load FFmpeg: nothing outside `CgMedia.open` names `CgFfmpegDemuxer`.
- Windows on OpenGL: a picture the GPU decodes stays on it (`video/CgVideoSurface`, `ffmpeg/shim/d3d_share.c`):
  split into the planes' layout there, then copied into the planes on the device thread. Anything that reads
  `pixels()` checks `surface()` first. `crystalgraphics.media.zeroCopy=false` turns it off.
- `player.frame()` uploads the chosen frame's planes and converts them once (`gpu/CgVideoTexture`, `shaders/media/yuv.shader`).
  A sample of more than 8 bits is two bytes in `RG8`, which filters exactly. Change either and run the harness's `media`
  scene on both devices.
- A project file or anything held in memory opens with `CgMedia.open(name, bytes)`; `CgWaveform` reads its peaks.
- `playbackRate`: `CgTimeStretch` (WSOLA) sits between the decoder and the ring, and `CgRateMap` turns the voice's
  seconds into media time. The ring is kept half a second full, so a new rate is heard soon.
- A loop is a seek to 0, as in a browser. A game pause holds only players that ask (`pausesWithGame`), as told by
  `CgMedia.gamePaused`.
- `CgMediaSyncTest` is the sync gate: a flash-and-beep clip, pictures within 20 ms of their beeps at any rate.
- `CgMediaCaps` by where a file is from, enforced by the demuxer at open and by FFmpeg while it probes. The natives'
  `FfmpegFuzzTest` damages the fixtures; `FFMPEG_FUZZ=20000` for a long run. Change the shim and run it.
- Text tracks: `subtitle/CgSubtitles` reads WebVTT and SRT; an embedded track's packets are read as they arrive,
  shown or not (`CgMediaText`). Layout of those is the view's. A change of audio track is a seek, with the new decoder opened
  by the demux thread.
- Pixels on the CPU (`snapshot()`, `CgMediaThumbnails`) come from `gpu/CgVideoPixels`, a port of `yuv.shader`'s maths:
  change the shader and change it too; the `media` scene compares them.
- HLS: `demux/hls`. FFmpeg reads a playlist's segments as one forward-only file, and a seek opens a new demuxer at the
  segment holding the time; decoders outlive it. `CgHlsDemuxer.stop` must never wait on a fetch.
- ASS is drawn into the picture by libass (`CgMediaAss`): the decode job fills each frame's `overlay()`, and the choosing
  thread redraws it only where the track or size changed or a paused picture got events.
- It is drawn at the size shown where that is larger than the video, which a view tells `frame(into, width, height)`;
  the picture is composed at that size. The renderer is made and its fonts read on a background job (`CgMediaAss.start`):
  until then no subtitle draws, and it never costs the drawing thread.
