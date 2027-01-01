# Media: video and sound

`com.crystalgraphics.media` plays video and sound files, web addresses, HLS streams and bytes in memory, as a browser's
media element does. Sounds by name, in the world or in a mix are [`AUDIO.md`](AUDIO.md).

## Play something

```java
CgMediaPlayer player = CgMedia.open("mymod:videos/intro.mp4");   // an asset, a file, a URL or a data: URL
player.on(CgMediaEvent.ENDED, () -> close());
player.play();

// each redraw
CgTexture picture = player.frame(recording);                     // null until there is one
if (picture != null) canvas.image(picture, x, y, w, h);

player.release();                                                // when you are done with it
```

- Commands and getters are safe from any thread; times are seconds; events arrive on the thread that opened it.
- `openOnPlay(url)` fetches nothing until `play()` or a seek. `openFromServer` is for an address a server names.
- A video nobody has drawn for a second keeps its sound and stops decoding pictures.

## Suspend

A paused player can give back its decoders, their surfaces, its voice and its queued packets, and keep its place, its
tracks and the picture on screen.

```java
if (hidden && player.paused()) player.suspend();
...
player.play();          // takes it up where it was; no seek events are told
```

`suspend()` answers false while it plays, seeks or has not loaded. A seek or `resume` through `play` undoes it.

## One application's media: `CgMediaHost`

Everything an application plays belongs to a host: its players and its `CgSounds`. It has one mute and volume over them,
says whether the application is audible, and ends them together.

```java
CgMediaHost host = new CgMediaHost();
try (CgMediaHost.Running ignored = host.makeCurrent()) {
    CgMedia.open("mymod:videos/intro.mp4").play();               // the host's
    CgSounds.loop(HUM, CgSoundClass.AMBIENT, 0.6f);              // the host's
}
host.muted(true);                                                // both silent, playing on
if (host.audible()) showSpeaker();
host.close();                                                    // both ended
```

A UI toolkit names the host of whatever code is running (`CgMediaHost.resolveWith`), so applications do nothing. In
CrystalGUI that is `UIDocument.media()`, ended when the application closes or crashes.

- A one-shot sound in `CgSoundClass.UI` is not held, so the click that closes an application is heard out.
- Work on another thread takes `CgMediaHost.current()` first and makes it current there, or its media is nobody's.

## How it is put together

| Part | Job |
|---|---|
| `CgMediaPlayer` | the media element's behaviour: commands, states, events, tracks; owns the demux thread |
| `CgMediaAudio` | its sound half: decoder, time stretch, voice, clock |
| `CgMediaVideo` | its picture half: decode jobs, frame pool, choosing a frame |
| `CgMediaHost` | what one application plays |
| `demux/` | reading and decoding (FFmpeg, HLS) |

Threads and locks: `media/CLAUDE.md`.
