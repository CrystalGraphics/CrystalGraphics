# media

`CgMedia.open` -> `CgMediaPlayer`, an HTML media element: its states, events and commands. Sound engine: `audio/CLAUDE.md`.

| Thread | Does |
|---|---|
| any | commands and getters, under the player's lock |
| the player's demux thread | opens, seeks, reads packets into a bounded queue; the one thread a fetch blocks |
| `crystalgraphics-media`, one for all | decodes into each voice's ring and moves every state on |
| audio | plays the rings; allocates and blocks on nothing |

- A seek bumps `generation`; the demux thread seeks, then the media thread makes a new ring and voice. Nothing flushes a ring.
- The clock is what the voice has handed over less the output's latency. A file with no sound plays silence.
- A release closes the byte source first, which unblocks a read; decoders are freed once the demux thread is gone.
- With no output, `CgMediaSink.Silent` keeps time, so a headless test and a server behave as a client does.
- Tests step `demuxStep`, `decodeStep` and `update` by hand with a fake `CgDemuxer` and clock. Never sleep for one.
- A dedicated server must not load FFmpeg: nothing outside `CgMedia.open` names `CgFfmpegDemuxer`.
