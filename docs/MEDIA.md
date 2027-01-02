# Media — the guide

CrystalGraphics plays video and sound for you, on every version and loader it runs on. You give it a file, an address
or bytes and get back a **player**: play, pause, seek, and a picture to draw each frame. You never start a process,
write a decode thread, upload a texture or keep sound and pictures in step.

**It is a full playback engine, built the way a browser's and mpv's are.** The picture you draw is the last step of a
pipeline with an audio master clock, cadence-matched frame scheduling, hardware decoding, HDR tone mapping, adaptive
streaming and subtitle rendering behind it ([what is inside](#built-like-a-browsers-player)).

It plays:

- **Files and addresses**: an asset in your mod, a file on disk, `http(s)`, `data:` URLs, bytes in memory.
- **Streams**: HLS playlists, with the quality following the connection.
- **YouTube**, through the `yt-dlp` the player has installed.

Game sounds (by name, in the world, riding an entity, music, mixes) are a different system with its own guide,
[`AUDIO.md`](AUDIO.md). This page is for *media*: something with a length that a person watches or listens to.

This page is written for someone who has never played a video from code. Read sections 1 to 3 first: they give you the
words and the picture that everything else uses. After that, jump to what you need.

## Formats and platforms

| At a glance | |
|:---|:---|
| **Systems** | Windows · Linux · macOS |
| **Video** | H.264 · H.265 · VP8 · VP9 · AV1, 8 and 10 bit, SDR and HDR |
| **Sound** | AAC · MP3 · Opus · Vorbis · FLAC · AC-3 · E-AC-3 · PCM |
| **Files** | MP4 · MKV · WebM · MPEG-TS · Ogg · MP3 · WAV · FLAC · AAC |
| **Streams** | HLS, with quality following the connection |
| **Subtitles** | WebVTT · SubRip · ASS/SSA · MP4 timed text |

### Platforms

| System | x64 | ARM64 | Needs |
|:---|:---:|:---:|:---|
| **Windows** | ✅ | ❌ | |
| **Linux** | ✅ | ✅ | glibc 2.17 or newer |
| **macOS** | ✅ Intel | ✅ Apple silicon | macOS 11 or newer |

On Minecraft that is **Forge 1.7.10 to 26.3**, **NeoForge 1.20.2 to 26.3** and **Fabric 1.14.4 to 26.3**.

> **Not built for** 32-bit systems, Windows on ARM, Linux without glibc (such as Alpine) or Android. There a player
> raises `SRC_NOT_SUPPORTED`, and nothing else in the game is affected.

### Video codecs

**CPU** is software decoding; **GPU** is the graphics card.

| Codec | Windows | Linux | macOS |
|:---|:---:|:---:|:---:|
| **H.264** (AVC) | CPU · GPU | CPU | CPU |
| **H.265** (HEVC) | GPU only | GPU only | GPU only |
| **VP8** | CPU | CPU | CPU |
| **VP9** | CPU · GPU | CPU | CPU |
| **AV1** | CPU · GPU | CPU | CPU |

**H.265 has no software decoder here.** It uses D3D11VA on Windows, VA-API (libva) on Linux and VideoToolbox on macOS,
and fails where that cannot decode it. Everything else plays on any machine.

Limited and full range, 8 and 10 bit, SDR and HDR (PQ and HLG).

### Audio codecs

| Kind | Codecs |
|:---|:---|
| **Lossy** | AAC (LATM too) · MP3 · Opus · Vorbis · AC-3 · E-AC-3 |
| **Lossless** | FLAC · PCM: 8, 16, 24, 32 bit integer and 32, 64 bit float |
| **Telephony** | A-law · µ-law |

Surround sound is mixed down to stereo.

### Containers

| For | Container | Extensions |
|:---|:---|:---|
| **Video** | MP4 and QuickTime | `.mp4` `.m4v` `.mov` `.3gp` |
| | Matroska and WebM | `.mkv` `.webm` |
| | MPEG transport stream | `.ts` `.m2ts` |
| **Sound** | MP4 and Matroska | `.m4a` `.mka` |
| | Ogg | `.ogg` `.oga` `.opus` |
| | MP3 · WAV · FLAC | `.mp3` `.wav` `.flac` |
| | AAC (ADTS) | `.aac` |
| **Streaming** | HLS, with MPEG-TS, fMP4 or AAC/MP3 segments | `.m3u8` |

A file is recognised by what is in it, not by its extension.

### Subtitles

| Format | Added as a file | Built into a video |
|:---|:---:|:---:|
| **WebVTT** | ✅ `.vtt` | ✅ |
| **SubRip** | ✅ `.srt` | ✅ |
| **ASS / SSA** | ✅ `.ass` `.ssa` | ✅ with its fonts |
| **MP4 timed text** | ❌ | ✅ |
| **PGS, VobSub** (Blu-ray, DVD pictures) | ❌ | ❌ |

### Pictures

A media player does not open pictures. The engine's images do (`com.crystalgraphics.media.image`), still and animated:

PNG · APNG · JPEG · GIF · WebP · AVIF · JPEG XL · BMP · ICO · CUR

### Not supported

| Kind | ❌ |
|:---|:---|
| **Containers** | AVI · FLV · WMV/ASF · AIFF |
| **Video** | MPEG-1 · MPEG-2 · MPEG-4 Part 2 (DivX, Xvid) · VC-1 · Theora · ProRes |
| **Sound** | MP2 · ALAC · DTS · TrueHD · WMA · ADPCM |

What you get depends on which part of the file it is:

| Unsupported part | What happens |
|:---|:---|
| The container | `SRC_NOT_SUPPORTED` |
| The picture, and the sound is fine | The sound plays with no picture, as in a browser |
| The picture, and there is no sound | `SRC_NOT_SUPPORTED` |
| One sound track of several | Another is played; with none, the picture plays silently |

`player.unsupportedTracks()` lists what was left out, with its codec.

---

## Built like a browser's player

Chromium, mpv and VLC are not one decoder call. They are a pipeline, and each stage is a solved problem. This engine
uses the same libraries where there are libraries, and ports the same algorithms where there is only source.

### From file to screen

| Stage | What happens here | Shared with |
|---|---|---|
| **Read** | range requests, read-ahead, HLS segments held for seeking back; a server's address is proxied | HTTP and HLS (RFC 8216) |
| **Demux and decode** | FFmpeg 9.1 and dav1d, on their own threads, as many as the picture's size needs | FFmpeg: Chromium, mpv, VLC. dav1d: Chromium, Firefox, VLC. The thread count is Chromium's |
| **Hardware decode** | D3D11VA, VA-API, VideoToolbox; on Windows the picture stays on the card to the screen | the operating system APIs browsers and mpv use |
| **Clock** | the sound is the master clock, less the output's latency | the default of mpv and ffplay |
| **Frame scheduling** | each redraw picks the frame by cadence, else by coverage; late ones are dropped | a port of Chromium's `VideoRendererAlgorithm` and `VideoCadenceEstimator` |
| **Speed changes** | WSOLA time stretching, pitch unchanged | Chromium's window and search; mpv's `scaletempo2` descends from the same code |
| **Colour** | matrix, range, depth and chroma siting per file; PQ and HLG tone mapped | the standards below |
| **Subtitles** | libass for ASS; WebVTT and SubRip with their placement and styling | libass: mpv, VLC |
| **Adaptive streaming** | bandwidth estimated from what arrives; switches between segments without losing a frame | a port of hls.js's estimator and rules |
| **Background** | pictures stop decoding when not drawn; idle players give their decoders back | how Chromium treats hidden and idle players |

### Standards it follows

| Area | Standard |
|---|---|
| Behaviour, names, states and events | HTML media element (WHATWG) |
| Streaming | HLS, RFC 8216: byte ranges, fMP4, alternate audio, AES-128 |
| Colour matrices and range | ITU-R BT.601, BT.709, BT.2020, signalled as ISO/IEC 23091 |
| HDR | SMPTE ST 2084 (PQ), ARIB STD-B67 (HLG, BT.2100), BT.2390's tone curve, SDR white at 203 nits |
| Subtitles | WebVTT (W3C), SubRip, ASS/SSA |

A file that does not say which colours it uses is read as other players read it: HD and up is BT.709, smaller is BT.601.

### What that buys you

- **Lip sync is tested, not assumed**: a clip that flashes and beeps keeps each flash within 20 ms of its beep at
  normal speed, 1.5x and 2x. ITU-R BT.1359 puts the point where viewers notice at about 45 ms early or 125 ms late.
- **Smooth motion**: 24 fps film on a 60 or 144 Hz screen is shown in a steady cadence, not whichever frame is newest.
- **Colours as authored**: 8 and 10 bit, limited and full range, and HDR files that do not look washed out.
- **The game never stalls**: nothing on your thread reads, decodes or waits, and the audio thread never allocates.

What it does not do is listed in [§19](#19-what-it-does-not-do).

## If you have used `<video>` in a browser

The player is the HTML media element without the page. The names, states and events are the same on purpose.

```javascript
const clip = new Audio("song.opus");
clip.addEventListener("ended", () => button.textContent = "Play again");
clip.loop = true;
clip.volume = 0.5;
clip.play();
clip.currentTime = 12.5;
```

```java
CgMediaPlayer clip = CgMedia.open("mymod:music/song.opus");
clip.on(CgMediaEvent.ENDED, () -> button.text("Play again"));
clip.loop(true);
clip.volume(0.5f);
clip.play();
clip.seek(12.5);
```

| HTML | Here |
|---|---|
| `new Audio(url)`, `<video src>` | `CgMedia.open(url)` |
| `preload="none"` | `CgMedia.openOnPlay(url)` |
| `currentTime = t` | `seek(t)`; `currentTime()` reads it |
| `playbackRate = 1.5` | `playbackRate(1.5)`, at the same pitch |
| `readyState`, `error` | `readyState()`, `error()` |
| `textTracks`, `track.mode = "showing"` | `textTracks()`, `textTrack(index)` |
| removing the element | `release()`, which you must call |

The two differences that matter: **you draw the picture yourself** ([§7](#7-drawing-video)), and **nothing frees a
player for you** unless it belongs to a host ([§15](#15-owning-what-an-application-plays)).

### What goes away

| The struggle | Doing it by hand | Here |
|---|---|---|
| **Shipping a decoder** | a native library per platform, or asking players to install one | decoders come with the engine, for five platforms |
| **Keeping sound and pictures together** | a clock, a queue, dropping and repeating frames | the sound is the clock; pictures are chosen to match it |
| **Never stalling the game** | threads for reading, decoding and audio, and their locks | every command returns at once |
| **Getting frames onto the GPU** | colour conversion, upload buffers, formats per driver | `frame()` hands you a texture |
| **Decoding on the graphics card** | a different API per operating system | automatic where it helps, and the picture stays on the card |
| **Network video** | range requests, buffering, playlists, switching quality | the same `open` call |
| **Subtitles** | parsing three formats and styling them | parsed for you, ASS drawn into the picture |
| **Untrusted files** | a server names a file that exhausts the client's memory | size limits by where a file came from |
| **Cleaning up** | a release on every path out of your screen | one host ends everything an application played |

## Contents

1. [The words you need](#1-the-words-you-need)
2. [Quick start](#2-quick-start)
3. [The picture](#3-the-picture)
4. [Opening](#4-opening)
5. [Controlling playback](#5-controlling-playback)
6. [States, events and errors](#6-states-events-and-errors)
7. [Drawing video](#7-drawing-video)
8. [Tracks and qualities](#8-tracks-and-qualities)
9. [Subtitles](#9-subtitles)
10. [Network video](#10-network-video)
11. [YouTube](#11-youtube)
12. [One after another](#12-one-after-another)
13. [Shaping the sound](#13-shaping-the-sound)
14. [In the world](#14-in-the-world)
15. [Owning what an application plays](#15-owning-what-an-application-plays)
16. [Giving resources back: suspend](#16-giving-resources-back-suspend)
17. [Testing without Minecraft](#17-testing-without-minecraft)
18. [Performance and debugging](#18-performance-and-debugging)
19. [What it does not do](#19-what-it-does-not-do)
20. [Questions people ask](#20-questions-people-ask)

---

## 1. The words you need

| Word | What it is | Class |
|---|---|---|
| **Player** | One thing playing: its file, its place, its volume, its tracks. | `CgMediaPlayer` |
| **Source** | Where the bytes come from: an asset, a file, an address, memory. | `CgMedia` opens it |
| **Event** | Something the player tells you: it loaded, it ended, it stalled. | `CgMediaEvent` |
| **Ready state** | How much is ready to play, from nothing to enough to play through. | `CgMediaPlayer.ReadyState` |
| **Track** | One stream inside a file: a picture, a language of sound, a subtitle. | `CgMediaTrack` |
| **Quality** | One size and bit rate a stream is offered in. | `CgMediaQuality` |
| **Cue** | One subtitle, with its times and placement. | `CgTextCue` |
| **Frame** | The picture for this redraw, as a texture. | `CgMediaPlayer.frame` |
| **Host** | Everything one application plays, muted and ended together. | `CgMediaHost` |
| **Suspend** | A paused player giving back its decoders and keeping its place. | `CgMediaPlayer.suspend` |
| **Caps** | How large a file may be before it is refused. | `CgMediaCaps` |

---

## 2. Quick start

### Play a sound file

```java
CgMediaPlayer music = CgMedia.open("mymod:music/theme.ogg");   // assets/mymod/music/theme.ogg
music.loop(true);
music.play();
...
music.release();                                               // when your screen closes
```

### Play a video

```java
CgMediaPlayer video = CgMedia.open("https://example.com/trailer.mp4");
video.play();

// each redraw, on the render thread, inside a frame
CgTexture picture = video.frame();
if (picture != null) canvas.image(picture, x, y, width, height);   // null until the first picture

video.release();
```

### React to what happens

```java
video.on(CgMediaEvent.LOADEDMETADATA, () -> title.text(video.title()));
video.on(CgMediaEvent.ENDED, () -> button.text("Play again"));
video.on(CgMediaEvent.ERROR, () -> status.text(video.error().message()));
```

`title`, `button`, `status` and `canvas` are yours: a player has no interface of its own. Everything else on this page
builds on these three.

---

## 3. The picture

**You give orders; the player does the work somewhere else and tells you what happened.**

```
your code ── play / pause / seek ──▶ CgMediaPlayer
                                       │
        demux thread ── reads the file or the network ──▶ packets
        media thread ── decodes sound ──▶ the mixer ──▶ speakers      (the clock)
        video workers ── decode pictures ──▶ frames
                                       │
your redraw ◀── frame(): the picture that matches what is being heard
your thread ◀── events: loaded, playing, waiting, ended, error
```

So a command never blocks, and a getter right after one shows what you asked, not what has finished: after
`seek(30)`, `currentTime()` answers 30 while `seeking()` is still true.

### Threads

| Call | Thread |
|---|---|
| Commands (`play`, `seek`, `volume`, ...) and getters | any |
| `frame(recording)` | whichever records your draw, one at a time |
| `frame()` | the render thread, inside a frame and outside any recording |
| Events and listeners | the thread that **opened** the player, as its job loop drains (a client's frame thread does) |

Register listeners straight after opening, and open on the thread that should hear them.

---

## 4. Opening

### Where it can come from

```java
CgMedia.open("mymod:videos/intro.mp4");                  // a resource id: an asset of a mod or pack
CgMedia.open("/home/sam/clips/run.mkv");                 // an absolute path to a file
CgMedia.open("https://example.com/clip.webm");           // the web
CgMedia.open("https://example.com/live/index.m3u8");     // an HLS playlist
CgMedia.open("data:audio/wav;base64,UklGR...");          // a data: URL, up to 32 MB
CgMedia.open(file.name(), file.bytes());                 // bytes already in memory; the name is for error messages
```

Opening returns at once. A file that is missing or unreadable raises `ERROR` later; nothing is thrown at you.

Bytes passed to `open(name, bytes)` are not copied, so leave the array as it is while the player lives.

### An address a server gave you

A server can show your players a screen that names a video. Never open such an address directly:

```java
CgMediaPlayer clip = CgMedia.openFromServer(urlFromTheServer);
```

- A web address is fetched **by the server** and sent over the game's connection, so the client never connects to it.
- A file path is refused: a server cannot read a player's disk.
- The strict size limits apply.

An address already marked with `CgWeb.ofServer` behaves the same through plain `open`.

### Only when played

A page of twenty videos should not fetch twenty videos:

```java
CgMediaPlayer trailer = CgMedia.openOnPlay(url);   // nothing is fetched
trailer.play();                                    // now it opens
```

Its duration and size are unknown until then. `deferred()` says whether it is still waiting.

### Warming up

The first file opened waits about a second for the decoding libraries to load. Where something is likely to play, load
them early, on a worker:

```java
CgMedia.warm();   // returns at once; a second call does nothing
```

### Size limits

How large a file may be depends on who it is from, and is decided for you:

| From | Limits | |
|---|---|---|
| your mod, the player's computer | `CgMediaCaps.local()` | up to 8K |
| a server, the web, bytes you passed | `CgMediaCaps.strict()` | 9,437,184 pixels a frame, 48 tracks |

A file over them raises `ERROR`. Length is not limited: a file is read as it plays.

---

## 5. Controlling playback

```java
player.play();              // on one that ended, starts again from the beginning
player.pause();
player.seek(12.5);          // seconds, kept within the file; playing or paused as it was
player.step(1);             // pause and show the next picture; step(-1) the one before
player.playbackRate(1.5);   // 0.25 to 4, at the same pitch; heard within half a second
player.loop(true);
player.volume(0.5f);        // 0 to 1
player.muted(true);
player.pausesWithGame(true);   // held while the game is paused, without paused() becoming true
player.release();           // stops and frees everything; nothing is heard from it afterwards
```

| Reading | Answers |
|---|---|
| `currentTime()` | seconds: what has been heard, or where a seek is going |
| `duration()` | seconds, **NaN** until the metadata is read and where the file does not say |
| `paused()`, `ended()`, `seeking()` | what it says |
| `buffered()` | how far from the start is ready, in seconds, for a seek bar's grey part |
| `videoWidth()`, `videoHeight()`, `frameRate()` | 0 before the metadata, and for sound |
| `hasAudio()`, `hasVideo()`, `title()` | what is in the file |

Check `duration()` before dividing by it:

```java
double length = player.duration();
bar.value(Double.isNaN(length) ? 0 : player.currentTime() / length);
```

### A seek bar that follows the pointer

Dragging should show the picture under the pointer where that costs nothing, and wait for the release where it would
fetch from the network:

```java
if (!dragging || !player.seeking() && player.seeksAtOnce(at)) player.seek(at);
```

`seeksAtOnce` is true for anything not streamed, and for parts of a stream already held.

### Volume

A player's own `volume` sits under the game's **media** volume (`CgSoundClass.MEDIA.volume(level)`) and under its host's
([§15](#15-owning-what-an-application-plays)). Yours is one factor of three.

---

## 6. States, events and errors

### Events

| Event | When |
|---|---|
| `LOADEDMETADATA`, `DURATIONCHANGE` | duration, size and title are known |
| `LOADEDDATA` | the first sound or picture is decoded |
| `CANPLAY` | enough to play for a moment |
| `CANPLAYTHROUGH` | enough to play without stopping, unless the network falls behind |
| `PLAY` / `PAUSE` | somebody asked it to play, or it stopped being asked |
| `PLAYING` | sound and pictures are actually moving |
| `WAITING` | stopped for want of data; `PLAYING` follows |
| `SEEKING` / `SEEKED` | a seek started, and arrived |
| `TIMEUPDATE` | about four times a second while playing, and after a pause or a seek |
| `ENDED` | reached the end without looping |
| `VOLUMECHANGE`, `RATECHANGE` | what it says |
| `CUECHANGE` | `activeCues()` changed |
| `ERROR` | it cannot go on |

`PLAY` is not `PLAYING`. Show a pause button from `PLAY`, and a spinner from `WAITING` until `PLAYING`:

```java
player.onEvent(event -> {                       // every event through one listener
    if (event == CgMediaEvent.WAITING) spinner.show();
    if (event == CgMediaEvent.PLAYING) spinner.hide();
});
```

### Ready state

`readyState()` goes `HAVE_NOTHING` → `HAVE_METADATA` → `HAVE_CURRENT_DATA` → `HAVE_FUTURE_DATA` → `HAVE_ENOUGH_DATA`,
as HTML's does. Use it where you missed the event: a screen reopened over a player that loaded long ago.

### Errors

An error is final. `error()` has a code and a message for a log:

| Code | Means | What to offer |
|---|---|---|
| `NETWORK` | the bytes could not be fetched | try again, with a new player |
| `DECODE` | a decoder failed part way | another quality or source |
| `SRC_NOT_SUPPORTED` | not a media file the engine reads, over its size limits, or no decoder for this platform | open it elsewhere |

```java
player.on(CgMediaEvent.ERROR, () -> {
    CgMediaError why = player.error();
    LOGGER.warn("{}: {}", why.code(), why.message());       // the message is for you, not for the player
    status.text(why.code() == CgMediaError.Code.NETWORK ? "Could not load. Try again" : "This file cannot be played");
});
```

---

## 7. Drawing video

Ask for the picture every time you redraw, and draw what you get. `frame()` is not "the last thing decoded": it is the
frame that belongs on screen for this redraw, matched to the sound being heard, converted from the file's colours.

```java
CgTexture picture = player.frame();                       // render thread, outside any recording
if (picture != null) canvas.image(picture, x, y, w, h);
```

Inside a recorded paint, use the recording form, so the upload is part of the same frame:

```java
CgTexture picture = player.frame(recording);
```

- **It is shown as it was meant to be**: a phone's rotation and non-square pixels are applied, and interlaced
  pictures are deinterlaced. `videoWidth()` and `videoHeight()` are the shown size.
- **`null` is normal**: before the first picture, and always for sound.
- **Asking is what keeps pictures decoding.** A video nothing has drawn for a second stops decoding pictures and keeps
  its sound, so an off-screen video costs little without you doing anything.
- **Keep its shape.** Use `videoWidth()` and `videoHeight()` to letterbox.
- The texture is the player's. Do not keep it past the redraw, and do not delete it.

### The picture as pixels

To copy or save the frame on screen:

```java
player.snapshot()
        .then(picture -> CgClipboard.write(Collections.singletonMap(CgClipboard.BITMAP, picture.bitmap())))
        .onError(e -> toast("Nothing to copy"));          // none has been drawn yet

player.snapshot().then(picture -> save(picture.png()));
```

`picture.fitted(320)` makes a smaller one first. The conversion runs off your thread; `png()` compresses on the thread
that calls it.

### Hover pictures for a seek bar

```java
CgMediaThumbnails previews = player.thumbnails();
CgTexture preview = previews.at(hoveredSeconds);          // every redraw while hovered
if (preview != null) canvas.image(preview, x, y, previews.width(), previews.height());
```

A file gets up to a hundred pictures along it; a stream gets one every two seconds. They are made as they are asked
for and released with the player. Ask once `duration()` is known.

### A waveform for sound

```java
CgWaveform wave = CgWaveform.read("mymod:music/theme.ogg", 512);   // 512 bars
wave.onChange(this::repaint);                                      // as it fills, and once when done

for (int i = 0; i < wave.filled(); i++) bar(i, wave.min(i), wave.max(i));   // -1 to 1
...
wave.cancel();                                                     // no longer shown
```

It reads the file once, off your thread, and an hour of sound costs the same memory as a second. It needs no player.

---

## 8. Tracks and qualities

### Chapters, tags and cover art

```java
for (CgMediaChapter chapter : player.chapters()) menu.item(chapter.title(), () -> player.seek(chapter.start()));
String artist = player.tags().getOrDefault("artist", "");
byte[] cover = player.artwork();      // a PNG or JPEG file, or null
```

Ask once the metadata has loaded.

### Languages of sound

```java
for (int i = 0; i < player.audioTracks().size(); i++) {
    CgMediaTrack track = player.audioTracks().get(i);
    int index = i;
    menu.item(track.label() + " (" + track.language() + ")", () -> player.audioTrack(index));
}
```

The player carries on from where it was.

### Qualities of a stream

`qualities()` is empty for a plain file, and lowest first for a stream that offers several:

```java
menu.item("Auto", () -> player.quality(-1));
for (int i = 0; i < player.qualities().size(); i++) {
    int index = i;
    menu.item(player.qualities().get(i).height() + "p", () -> player.quality(index));
}
```

| Call | Answers |
|---|---|
| `quality()` | the one you kept, or -1 for Auto |
| `playingQuality()` | the one being fetched now; seen once what came before it has played |
| `connectionSpeed()` | bits a second, as Auto goes by it |

**Know the height you want before it opens?** Say so, or it opens one quality and then another:

```java
CgMediaPlayer player = CgMedia.openOnPlay(url);
player.startingQuality(480);   // the tallest no taller than 480
player.play();
```

---

## 9. Subtitles

Tracks inside the file and ones you add are the same list. **None shows until you ask.**

```java
player.on(CgMediaEvent.CUECHANGE, () -> caption.text(join(player.activeCues())));
player.addTextTrack("https://example.com/en.vtt", "en", "English");
player.textTrack(0);     // show it; textTrack(-1) hides
```

| Format | Who draws it |
|---|---|
| WebVTT, SubRip | **you**, from `activeCues()` |
| ASS / SSA | the player, into the video's picture, styled as written. `activeCues()` stays empty |

### Drawing cues

A cue knows when it shows, where it was placed, and how its words look:

```java
for (CgTextCue cue : player.activeCues()) {
    for (CgCueSpan run : cue.spans()) draw(run.text(), run.color(), run.italic(), run.bold());
}
```

`cue.plain()` is the words alone. `spans()` also carries ruby text and colour classes; `color()` is ARGB, and 0 where
the cue names none.

### Adding tracks

| Call | For |
|---|---|
| `addTextTrack(url, language, label)` | a file or address, read now; it appears with a `CUECHANGE` |
| `addTextTrack(bytes, language, label)` | a file already in memory |
| `addTextTrackFromServer(url, language, label)` | an address a server named |
| `addTextTrackOnDemand(callable, language, label)` | listed at once, read when first shown: for a site with forty languages |

### Timing and files beside a film

- `player.subtitleDelay(1.5)` shows them that much later; negative is sooner.
- Opening a file on this computer lists the subtitle files beside it: `film.srt`, `film.fr.ass` and the like.

### Keeping ASS clear of your controls

ASS is part of the picture, so you cannot move it yourself. Say how much your controls cover:

```java
player.subtitleLift(barShown ? barOverPicture / pictureHeight : 0);   // before frame(), each redraw
```

And pass the size you draw at, so ASS stays sharp when your view is larger than the video:

```java
CgTexture picture = player.frame(recording, devicePixelsWide, devicePixelsHigh);
```

---

## 10. Network video

The same `open` call, and it behaves the way a video in a browser tab does: it starts at a quality your connection can
hold, changes quality without a hiccup, and seeking to somewhere you have been costs nothing.

```java
CgMediaPlayer film = CgMedia.openOnPlay("https://example.com/film.mp4");    // a file
CgMediaPlayer show = CgMedia.openOnPlay("https://example.com/index.m3u8");  // a stream
```

### What is supported

| Source | |
|:---|:---:|
| **A single file over HTTP or HTTPS**, in any [container above](#containers) | ✅ |
| **HLS, on demand** | ✅ |
| **HLS, live** | ✅ from the live edge, no rewind |
| **Several qualities** (a master playlist), switched automatically or by hand | ✅ |
| **Sound in several languages** (alternate audio) | ✅ |
| **Segments** as MPEG-TS, fMP4 or packed AAC/MP3, and byte ranges | ✅ |
| **AES-128 encrypted** segments | ✅ |
| **SAMPLE-AES and DRM** | ❌ |
| **Subtitles listed in the playlist** (WebVTT, recorded streams) | ✅ listed in `textTracks()` |
| **Timestamps that restart at a discontinuity**, as ad insertion does | ✅ |
| **Headers, cookies and authorisation** of your own | ✅ [signed-in addresses](#signed-in-addresses) |
| **DASH**, and feeding your own segments (Media Source Extensions) | ❌ |
| **RTMP, RTSP, WebRTC** | ❌ |

### How it behaves

| You do | What happens |
|:---|:---|
| Show a page with ten videos | with `openOnPlay`, nothing is fetched until one is played |
| Press play | a stream opens **once**, at the quality you kept or the speed last measured, picture and sound loading side by side |
| Watch | it reads some 15 seconds ahead, no more, so leaving early wastes little |
| Your connection drops in speed | it moves down a quality between segments, **without losing a frame**; a segment that will not arrive in time is given up |
| Your connection recovers | it moves back up, once there is room to spare |
| Pick a quality | it fetches again from where you are |
| Seek to somewhere already fetched | **instant, nothing is downloaded** |
| Seek somewhere new | it fetches that segment at a quality that arrives quickly, then climbs again |
| Drag the seek bar | the picture follows wherever that costs nothing (`seeksAtOnce`) |
| Hover the seek bar | pictures from the stream itself ([§7](#hover-pictures-for-a-seek-bar)) |
| Scroll the video out of view | pictures stop decoding after a second; sound plays on |
| The connection drops | it plays what it holds, shows `WAITING`, and tries again with longer waits for some fifteen seconds before `ERROR` |
| The server says no (401, 404) | `ERROR` at once: a refusal is not retried |

The rules for switching quality are **hls.js's**, the library most websites play HLS with: two running averages of
the speed, a step up only with room to spare, a step down before it stalls.

### Signed-in addresses

```java
CgMedia.open(url, Map.of("Authorization", "Bearer " + token, "Referer", "https://example.com/"));
```

They go with every request to that address's own origin, a stream's segments included, and to no other. Only for your
application's own addresses: `openFromServer` takes none.

### Beside a browser

| | A browser | Here |
|:---|:---:|:---:|
| Adaptive quality, manual quality | ✅ | ✅ |
| Seek within what is fetched, instantly | ✅ | ✅ |
| Buffered bar, seek preview, speed control | ✅ | ✅ |
| Keeps playing while out of view | ✅ | ✅ |
| DRM services (Netflix and the like) | ✅ | ❌ |
| DASH sites | ✅ with a library | ❌ |
| Keeps video on disk between visits | ✅ | ❌ nothing is written to disk |

### Drawing it so it feels right

A network video needs three things on screen that a local one does not:

```java
bar.buffered(player.buffered() / player.duration());            // the grey part of the seek bar
spinner.visible(!player.paused()                                // a spinner while it catches up
        && player.readyState().compareTo(CgMediaPlayer.ReadyState.HAVE_FUTURE_DATA) < 0);
if (!player.seeking() && player.seeksAtOnce(at)) player.seek(at);   // scrub only where it is free
```

For a live stream `duration()` is NaN: hide the seek bar.

### Memory and settings

| `-Dcrystalgraphics.media.…` | Default | |
|:---|:---:|:---|
| `hls.height` | `1080` | the tallest quality that is ever picked |
| `segments` | 96 MB | fetched segments kept to seek back over, a player |
| `cacheMb` | 32 | the same for a single file |

Web requests obey the player's web settings and the engine's web policy. **Nothing is written to disk.**

---

## 11. YouTube

A YouTube link plays **inside the game**, in HD, with quality switching, languages and captions: no browser, no embedded
web page. It is an ordinary player, so everything on this page applies to it.

### What you need

The player's own **[yt-dlp](https://github.com/yt-dlp/yt-dlp)**. The engine ships nothing of YouTube's and downloads
nothing for it: it asks yt-dlp where a video plays from, and plays that. `CgYouTube.INSTALL` is the command that
installs it on the player's system.

### Which links work

| Link | |
|:---|:---:|
| `youtube.com/watch?v=…`, including `m.` and `music.` | ✅ |
| `youtu.be/…` | ✅ |
| `youtube.com/shorts/…`, `/live/…`, `/embed/…` | ✅ |
| `youtube-nocookie.com/embed/…` | ✅ |
| A playlist or channel page | ❌ a watch link inside a playlist plays that one video |

`CgYouTube.plays(link)` answers this for you.

### What you get

| Feature | On youtube.com | Here |
|:---|:---:|:---:|
| HD video | ✅ | ✅ up to 1080p unless `hls.height` is raised |
| Auto quality and picking one | ✅ | ✅ |
| Other audio languages | ✅ | ✅ the original plays first |
| The uploader's captions, **with their styling** (colours, places, ruby, vertical text) | ✅ | ✅ |
| Auto-generated captions | ✅ | ✅ in the spoken language |
| Auto-translated captions | ✅ | ❌ |
| Live streams | ✅ | ✅ from the live edge, no rewind |
| Private, members-only, age-restricted, region-locked | ✅ signed in | ❌ nothing signs in |
| Chapters, comments, recommendations | ✅ | ❌ it is a player, not the site |

The captions' styling reaches you on each cue (`classes()`, `spans()`); drawing it is your view's part.

### Using it

```java
if (CgYouTube.plays(link) && CgYouTube.installed()) {
    CgYouTube.standBy();                 // once a play button is in sight: the press skips yt-dlp's start-up
    CgYouTube.look(link)                 // at the press
            .then(found -> {
                CgMediaPlayer player = CgMedia.open(found.best());
                for (CgYouTubeVideo.Caption caption : found.captions()) {
                    player.addTextTrackOnDemand(() -> CgYouTube.captions(caption), caption.language(), caption.label());
                }
                player.play();
            })
            .onError(e -> status.text(e.detail()));
}
```

`found` also carries the `title()` and whether it is `live()`.

### How starting feels

| | |
|:---|:---|
| **First press on a video** | a few seconds: yt-dlp asks YouTube, then the stream opens. Show a spinner |
| **The same video again** | much quicker: the answer is kept for some hours, across restarts |
| **Once it plays** | as any stream: instant seeks in what is fetched, quality that follows the connection |

The website starts sooner, because it is already talking to YouTube. Two things shorten the wait here: call
`standBy()` as soon as a play button shows, so yt-dlp is already running at the press, and use `openOnPlay` for cards
the user may never press.

### When it does not play

| You see | Do |
|:---|:---|
| `installed()` is false | show `CgYouTube.INSTALL`, or open the link in a browser |
| `look` fails | `e.detail()` is what yt-dlp said. Try updating yt-dlp: YouTube changes often, and old versions stop working |
| It looked fine and will not play | `CgYouTube.lookAgain(link)` asks afresh and in full |

- The addresses in an answer expire after some hours and work only from the machine that asked. **Keep the link, not
  the answer.**
- A link somebody else named runs a program on the player's computer and tells YouTube who they are: ask first, as
  watch parties do (`CgMediaTrust`).

| `-Dcrystalgraphics.media.youtube.…` | |
|:---|:---|
| `ytdlp` | the path to yt-dlp where it is not found, or `off` |
| `standbySeconds` | how long a waiting yt-dlp is kept, 600 by default |

---

## 12. One after another

A **queue** plays a list. The next file is opened before it is needed, so it starts on the very sample the last one ends
on.

```java
CgMediaQueue queue = new CgMediaQueue(CgMedia::open)
        .add("mymod:music/one.ogg")
        .add("mymod:music/two.ogg")
        .repeat(CgMediaQueue.Repeat.ALL);
queue.onChange(player -> title.text(player.title()));   // each new player, the first included
queue.play();
...
queue.release();
```

| Call | Does |
|---|---|
| `next()`, `previous()`, `jump(index)` | moves. `previous()` past the first seconds starts the same one again |
| `shuffle(true)` | what is playing stays; the rest follow in a new order |
| `repeat(NONE, ONE or ALL)` | what happens at the end |
| `crossfade(4)` | four seconds of both, fading, instead of gapless; 0 to 12 |
| `unload()` | gives back the players and keeps the place |

- The players are the queue's: ask it with `player()`, and never release one yourself.
- A queue opens files and calls `onChange` on the thread that made it, which must drain its job loop, as the game's
  threads do.
- A file that will not play is skipped.

To practise a passage of one file, repeat it:

```java
player.repeatBetween(62.5, 71);        // seconds; NaN ends it
```

---

## 13. Shaping the sound

```java
player.normaliseLoudness(true);        // every file as loud as the next
player.boost(2);                       // louder than volume 1 goes, up to 4, peaks held under full scale
player.audioDelay(0.15);               // heard later, for speakers out of step; negative is sooner
```

- **Loudness** is taken from a file's ReplayGain or Opus R 128 tags, and measured as it plays where there are none.
- All three cost nothing while off.

### A visualiser

```java
CgMediaAnalyser analyser = new CgMediaAnalyser(player, 2048);
float[] bars = new float[analyser.bins()];
analyser.spectrum(bars);               // each redraw: 0 to 1, low pitches first
```

`waveform(samples)` gives the sound itself. It is what the player is sounding now, before its volume.

### An equaliser

Ten bands, on the submix every player sounds through:

```java
CgEqualiser eq = new CgEqualiser().gain(0, 6).gain(9, -3);     // more bass, less top; dB
CgAudioDevice.shared().submix("media").effect(eq);
```

Put a `CgLimiter` after it where you boost.

### Devices and speakers

- Sound follows the system's default output when it changes, about a second later.
- `-Dcrystalgraphics.audio.channels=6` (or `8`) mixes 5.1 (or 7.1). A film with those channels keeps them; everything
  else plays from the front pair.

---

## 14. In the world

### A screen

`CgMediaScreen` puts one player on paintings and materials, decoded once, and sounds it from where its speakers stand:

```java
CgMediaScreen screen = CgMediaScreen.of(player);
CgCanvasComponent wall = CgScene.client().canvas(screen.painter())
        .size(8f, 4.5f).solid().at(124, 68, 40).spawn();
screen.show(wall)                            // painted by the canvas: sharp, anti-aliased edges
        .speaker(120, 66, 40)                // blocks
        .speaker(128, 66, 40);
player.play();
...
screen.close();                              // the player is still yours to release
```

- **Use a canvas painting for a flat screen.** Make it with `screen.painter()`, then `show` it: it is black until the
  first picture, and repainted only when the picture changes. `solid()` keeps glows behind it from showing through.
- The picture holds a mip chain, so a far screen does not shimmer.
- With no speaker the sound is heard everywhere. With several, each ear takes the loudest.
- `attenuation(...)` changes how distance takes it down; unset, it is full within 4 blocks and gone by 36.

On a surface of your own (a model, or a screen the world's light falls on), give a material the picture instead, with
the hard edges of any mesh:

```java
screen.show(tvGlass, "_MainTex");
```

The picture arrives upside down there unless the shader flips it, because a mesh's `v` runs bottom to top and a
picture's rows run top to bottom. A screen that glows like a TV:

```glsl
#domain surface
Material { ShadingModel Unlit }

Properties {
    _MainTex ("The film", sampler2D) = "black"
}

struct v2f { vec2 uv; };

void vertex(inout CgVertex v, out v2f o) {
    o.uv = vec2(cg_TexCoord0.x, 1.0 - cg_TexCoord0.y);   // the flip
}

void surface(in v2f i, inout CgSurface s) {
    s.emissive = texture(_MainTex, i.uv).rgb;
}
```

The scene's own quad (`CgScene.quad`) already runs its `v` downwards, so a material drawn on one takes `cg_TexCoord0.xy`
unflipped. For one the world lights, use `ShadingModel WorldLit` and write `s.baseColor` instead of `s.emissive`. On a mesh you
build yourself you can flip its texture coordinates instead.

### Watching together

A **watch party** is a screen in the world that everyone sees in step. The server says what plays and where it is;
each player's own machine fetches the video, once that player agrees. Server code is all a mod needs:

```java
CgWatchParty party = CgWatchParty.create(CgAnchor.at(level, x, y, z))
        .owner(player)                                                  // may drive it
        .screen(CgScreenSpec.wall(CgScreenSpec.Facing.NORTH, 8, 4.5f))  // 8 by 4.5 blocks, drawn by the engine
        .spawn();

party.play(CgMediaRef.parse("https://youtu.be/dQw4w9WgXcQ"));
party.queue(CgMediaRef.web("https://example.com/next.mp4"));
party.pause();
party.play();
party.seek(90);
party.skip();
party.queue(0, CgMediaRef.web("https://example.com/first.mp4"));  // plays next
party.move(1, 0);                                                // the second in the queue goes first
party.jump(2);                                                   // plays the third now, dropping the two ahead
party.remove(0);                                                 // the next one is taken out
```

Without a mod, an operator types the same:

```
/cgmedia create 8 4 north
/cgmedia play https://youtu.be/dQw4w9WgXcQ
/cgmedia queue hosted:movies/trailer.mp4
/cgmedia pause | resume | skip | seek 90 | remove
```

### What can play

| `CgMediaRef` | Who fetches it | The player is asked |
|---|---|---|
| `asset("mymod:videos/intro.mp4")` | nobody: it is in the mod or a resource pack | never |
| `web("https://…")` | each player, from the site | once per site |
| `youtube("dQw4w9WgXcQ")` | each player's own yt-dlp ([section 11](#11-youtube)) | once, for YouTube |
| `hosted("movies/x.mp4")` | the server's media folder, or its mirror | never, unless a mirror is set |
| `relayed("https://…")` | the server, which passes it on. Off unless `relay` is on | never |
| `custom("twitch", "name")` | what `CgMediaResolvers` looks it up as | once per site |

`CgMediaRef.parse(text)` reads what a person types: a link, `hosted:path`, `relayed:link`, `mymod:path`.

### Playing your own files: use a mirror

A file that only the server has can be streamed to players, but **every viewer costs the server's upload the whole
bitrate of the video**. At 50 Mbit/s of upload, leaving room for the game:

| Video | Per viewer | Viewers |
|---|---|---|
| 1080p H.264, high quality | 8 Mbit/s | 5 |
| 1080p H.264, modest | 5 Mbit/s | 8 |
| 1080p H.265 | 3 Mbit/s | 13 |
| 720p H.264 | 2.5 Mbit/s | 16 |

**So put the folder on a web host or CDN and name it as a mirror.** Players then fetch from there, the server sends no
video at all, and no code changes:

```toml
# config/crystalgraphics/media.toml, on the server
mirror = "https://media.example.com/wolfserver/"   # hosted:movies/x.mp4 plays from <mirror>movies/x.mp4
```

- The host must answer range requests, as web servers and CDNs do, and hold the same paths as the folder.
- Each player is asked about the mirror's site once.

Without a mirror the server streams from `folder` (`media` in the game's directory) as the video plays: a player never
holds the whole file and nothing is written to their disk. `upload_mbit` (20 unless set) caps what streaming may use;
a viewer it cannot serve is told the upload is full, and the log names the number a file fits.

### What the player decides

Nothing is loaded from a site until the player agrees, on the screen that asks: the **Allow Video** key (J), or
`/cgmediac allow [once|server|always]`. A link a server named is only ever fetched from a public address, so it cannot
reach the player's own network.

```
/cgmediac allow always | deny        answers the nearest screen
/cgmediac volume 40 | hide | show    this player's alone
/cgmediac quality 1080 | auto        the tallest quality this player fetches, saved
```

The most screens that load at once is a video setting of the player's (4 unless changed); the nearest win.

### Who may drive it, and what it accepts

```java
CgWatchParty.create(anchor)
        .control(CgPartyControl.EVERYONE)        // OWNER (the default), OPERATORS, EVERYONE, or a lambda
        .accepts((player, ref) -> ref.kind() == CgMediaRef.Kind.YOUTUBE)
        .startTogether(Duration.ofSeconds(8))    // wait, that long at most, for everyone to have it ready
        .persisted()                             // saved with the world; comes back paused
        .spawn();

party.onFinished(ref -> reward(party));
party.onRefused((player, why) -> log(player, why));

// A saved party keeps its control, but not your lambdas: give them back as it returns
CgWatchParty.onRestored(back -> back.accepts(myRule));
```

The permission `crystalgraphics:media.party` (operators unless a permission mod says otherwise) may drive any party.
`config/crystalgraphics/media.toml` settles what the whole server allows:

| Key | Default | |
|---|---|---|
| `web`, `youtube`, `hosted` | `true` | each kind on or off |
| `relay` | `false` | whether the server fetches and passes on links |
| `hosts` | empty | the sites a link may name; empty for any |
| `folder`, `mirror`, `upload_mbit` | `media`, empty, `20` | hosted files, above |
| `parties_per_player` | `4` | screens a player may create by command |

### A look or a source of your own

```java
// client: your own screen shape; the engine still syncs it
CgWatchParties.onJoin(view -> view.show(curvedScreenMaterial, "_MainTex"));

// both sides: a kind of link of yours. The lookup runs on a worker, after the player agreed to twitch.tv
CgMediaResolvers.register("twitch", "twitch.tv", ref -> playlistOf(ref.value()));

// client: ask for consent with a dialog of your own
CgMediaTrust.prompt(question -> myDialog(question.host(),
        yes -> question.answer(yes, CgMediaTrust.Scope.SERVER)));
```

How close players are kept: within 40 ms nothing changes; to a second the speed shifts 5% with the pitch kept; past
that it seeks. A player who stalls catches up alone, and a live stream simply follows its live edge.

---

## 15. Owning what an application plays

A player holds decoders, threads and sound. Forget one `release()` on one way out of your screen, a crash included, and
it plays on with nothing to stop it. A **host** is the safety net: everything an application plays belongs to one.

```java
CgMediaHost host = new CgMediaHost();
try (CgMediaHost.Running ignored = host.makeCurrent()) {
    CgMedia.open("mymod:videos/intro.mp4").play();               // the host's
    CgSounds.loop(HUM, CgSoundClass.AMBIENT, 0.6f);              // so is this
}
host.muted(true);                                                // both silent, playing on
if (host.audible()) showSpeaker(host.muted());
host.close();                                                    // both ended, the player released
```

A UI toolkit makes the right host current whenever your code runs (`CgMediaHost.resolveWith`), so applications do
nothing at all.

| Call | Does |
|---|---|
| `muted(true)`, `volume(0.5f)` | over everything held, and whatever is given later |
| `audible()` | whether it is making sound, or would be but for being muted: for a speaker mark. Ask a few times a second |
| `stopAll()` | releases every player, stops every sound, pops every mix |
| `close()` | `stopAll`, and anything given afterwards ends at once |

Three things to know:

- **A one-off interface sound** (`CgSoundClass.UI`) is not held, so the click that closes your window is heard out.
- **Work on another thread** must carry its host, or what it plays belongs to nobody:

  ```java
  CgMediaHost mine = CgMediaHost.current();          // while your application's code runs
  CgJob.executor(CgJobLane.LATENCY).execute(() -> {
      try (CgMediaHost.Running ignored = mine.makeCurrent()) {
          CgSounds.play2D("mymod:sounds/done.ogg", CgSoundClass.SFX, 1f, 1f);
      }
  });
  ```

- **`release()` is still yours** for a player you are done with while the application runs on.

---

## 16. Giving resources back: suspend

A paused video still holds a decoder, its GPU surfaces, a voice and queued data. `suspend` gives them back and keeps
the place, the tracks and the picture on screen.

```java
if (hidden && player.paused()) player.suspend();
...
player.play();          // takes it up where it was; no seek events are told
```

- It answers `false`, and does nothing, while the player plays, seeks or has not loaded.
- `play()` or a seek undoes it. `suspended()` says which state it is in.
- Do it after a while, not on every pause: coming back costs about what a seek does. Fifteen seconds of being paused
  is a reasonable wait.

---

## 17. Testing without Minecraft

With no audio output a player runs silently and keeps time, so ordinary JUnit tests work. Two things to do yourself:
hand it bytes, and drain the job loop, which is what delivers events.

```java
@Test
public void aShortSoundEnds() throws Exception {
    CgMediaPlayer player = CgMedia.open("beep.wav", halfASecondOfSilence());   // WAV bytes your test builds
    AtomicBoolean ended = new AtomicBoolean();
    player.on(CgMediaEvent.ENDED, () -> ended.set(true));
    player.play();

    for (int i = 0; i < 500 && !ended.get(); i++) {
        CgJobLoop.current().drain();      // events arrive here
        Thread.sleep(10);
    }

    assertTrue(ended.get());
    player.release();
}
```

The decoding libraries are needed here too, as they are in the game. WAV is the easiest format to build by hand.

---

## 18. Performance and debugging

### What it costs

- **Out of sight**: pictures stop decoding after a second without `frame()`. Sound carries on.
- **Paused**: almost nothing decodes, but memory is held until you suspend it.
- **Many at once**: frames are pooled per player (5, growing to 12 while decoding runs dry).
- **Network**: up to `crystalgraphics.media.cacheMb` (32 MB) kept to seek back over.

### Measured

CPU milliseconds per second of playback, eight videos at once, RTX 4070 SUPER:

| Eight of | CPU decode | GPU decode |
|---|---|---|
| 480p H.264, OpenGL / Vulkan | 1141 / 1187 | 708 / 545 |
| 720p H.264, OpenGL / Vulkan | 1809 / 1427 | 628 / 648 |
| 1080p60 AV1 | about 5000 | about 900 |

For a single player the difference is within noise, and the first picture arrives 60 to 80 ms later on the GPU.

### Decoding on the graphics card

General GPU decoding is on Windows: H.264, VP9, AV1 and H.265. It is automatic: used from 720p where the picture can
stay on the card, and from 1080p where it has to be copied back, because below that it costs more than it saves. Where
the card refuses a file, the CPU decodes it. `hardwareDecoding()` says which happened.

H.265 is the exception: it has no software decoder here, so it needs the operating system or the card, and fails where
neither can.

### What is it doing?

| Question | Ask |
|---|---|
| Is the GPU decoding? | `hardwareDecoding()` |
| Is it keeping up? | `droppedFrames()`: pictures that came too late to be shown |
| Why is the colour off? | `colourSpace()`, such as `bt709 / bt709` or `pq / bt2020` |
| Why is the quality low? | `connectionSpeed()`, `playingQuality()` |
| Why does it not play? | `readyState()`, `error()` |

### Flags

| `-Dcrystalgraphics.media.…` | Default | |
|---|---|---|
| `hardware` = `auto`, `on`, `off` | `auto` | decode video on the GPU |
| `zeroCopy` | `true` | Windows: a GPU-decoded picture stays on the card |
| `hls.height` | `1080` | the tallest variant of a stream that is picked |
| `cacheMb` | `32` | memory kept to seek back over |
| `maxPixels`, `maxStreams` | `9437184`, `48` | the limits for files from a server or the web |

Every flag is in [`DEBUG_FLAGS.md`](DEBUG_FLAGS.md).

### When nothing plays

| You see | Usually |
|---|---|
| no events at all | opened on a thread whose job loop never drains |
| `frame()` is always `null` | it is sound, or `play()` was never called on a deferred player |
| picture but silence | muted, volume 0, the host muted, or the media volume at 0 |
| `SRC_NOT_SUPPORTED` | the codec is outside the list, or the file is over its limits |
| it keeps playing after your screen closed | no `release()` and no host |

---

## 19. What it does not do

Check this before you promise a feature.

| Not supported | What happens |
|---|---|
| DRM (encrypted media such as Netflix's) and SAMPLE-AES | it raises `ERROR` |
| DASH, and pushing your own segments (Media Source Extensions) | HLS is the streaming format |
| HDR output | HDR is tone mapped to SDR |
| Recording and encoding | it only plays |

---

## 20. Questions people ask

### A media player or `CgSounds`?

| You want | Use |
|---|---|
| A click, a hit, footsteps, a hum at a point in the world | `CgSounds` ([`AUDIO.md`](AUDIO.md)) |
| The game's music, ducking, reverb, subtitles for sounds | `CgSounds` |
| A video | a player |
| A long recording with a seek bar, or a file a person picked | a player |
| A GIF or an animated picture | neither: the engine's images (`com.crystalgraphics.media.image`) |

### Does it work on a dedicated server?

A server has nothing to show or hear, so do not open players there. A server that wants its players to watch something
names an address, and each client opens it with `openFromServer`.

### Can I play two things at once?

Yes. Each has its own decoders, so suspend or release what nobody is watching.

### Does pausing the game stop my video?

Only if you asked: `pausesWithGame(true)`. An interface opened from the pause menu usually should keep playing.

### How do I keep the last position?

Read `currentTime()` before `release()`, and `seek` to it after opening the next one. You may seek straight away,
before the file has loaded.

### Where is the code?

`com.crystalgraphics.media`: `CgMedia`, `CgMediaPlayer` and what is around them, each with examples in its javadoc.
`demux` reads and decodes, `gpu` turns frames into textures, `subtitle` parses, `youtube` asks yt-dlp. Threads, locks
and the rules for working on it are in that package's `CLAUDE.md`.
