# audio — the engine's sound, as Unreal's AudioMixer

A mixer on an audio thread of its own, fed by command queues, writing to the host's output stream
(`platform.audio.CgAudioOutput`). **Using it: `docs/AUDIO.md`.**

```java
CgAudioEngine audio = CgWorld.client().add(new CgAudioEngine());
audio.play(new CgAudioTone(440, 0.25f, 1.0), 1f);
```

## Where things go

### The top — what a caller uses

| Class | Owns |
|---|---|
| `CgSounds` | the user's shorthand, one call a job, on the client world's engine (`engine()`, made at first use): `play2D`/`playAt`/`playAttached` by name (`UGameplayStatics::PlaySound2D`, `PlaySoundAtLocation`, `SpawnSoundAttached`), `loopAttached`, `load`, `play`/`loop` a loaded sound, `stop`, `preload`, `ref`, `push`/`pop` a mix; each name compiled once; nothing without an audio output |
| `CgMediaHost` (in `media/`) | what one application plays, sounds and players, under one mute and volume and ended with it: `CgSounds` gives it what it plays |
| `CgAudioEngine` | a world's sound: active sounds, the listener, subtitles and the game's pause, posted each `SUBMIT` to its queue |

### `device/` — the one output every world shares

| Class | Owns |
|---|---|
| `CgAudioDevice` | the process's mixer, submixes, audio thread and output stream (`FMixerDevice`), the host's master slider; no world needed |
| `CgAudioQueue` | one producer's commands into the device (`AudioRenderThreadCommand`), and the group its voices pause and stop in |

### `sound/` — what a sound is: the data and its rules

| Class | Owns |
|---|---|
| `CgSound` | a loaded sound (`USoundWave`: resident 16-bit samples, or compressed bytes it streams from) |
| `CgSoundClass`, `CgSoundMix` | the class chain (`USoundClass`), its host slider and submix; mixes that fade class adjustments in and out (`USoundMix`) |
| `CgSoundConcurrency` | a cap per kind and the rule for what goes (`USoundConcurrency`) |
| `CgSoundAttenuation` | what distance does to a placed sound (`FSoundAttenuationSettings`) |

### `library/` — finding and loading sounds by name

| Class | Owns |
|---|---|
| `CgAudioSounds` | the loader: reads and decodes each path once |
| `CgSoundRef`, `CgKitSounds`, `CgHostSoundEvents` | a sound as an asset names it, compiled at load; games' cue names through each kit's `sounds.yaml` and voice lines through its cast's sheets; the host's `sounds.json` merged across packs, each event flattened at its first pick |

### `active/` — what is playing, on the frame thread

| Class | Owns |
|---|---|
| `CgActiveSounds` | every sound playing, on the frame thread (`FActiveSound`s): weighed by priority × volume, culled by group, the top 64 voiced, loops virtual (`FAudioVirtualLoop`), each following its `CgAttachment` where it has one. Talks to the engine only through its `Sink` |
| `CgAudioListener` | the listener, moved to the camera's final pose at `SUBMIT`, and the stereo pan law (`Get3DChannelMap`) |

### `mixer/` — what renders, on the audio thread

| Class | Owns |
|---|---|
| `CgAudioMixer` | one buffer at a time: voices summed, the main gain, the clamp (`OnProcessAudioStream`). Plain Java: tests render it into an array |
| `CgAudioClock` | the frame's audio time (Quartz's clock): a start at a time lands on its sample |
| `CgAudioSource` | what a voice plays: samples added into the buffer, from a frame offset, on the audio thread |
| `CgAudioTone` | a sine: the test signal |
| `CgSoundVoice` | a resident sound playing, resampled linearly (pooled) |
| `CgPcmRing`, `CgPcmVoice` | decoded frames written ahead by one thread, and the voice that plays them; media feeds them |
| `CgSoundStream` | a streamed sound: a `CgPcmVoice` the engine's decode thread keeps a second ahead |
| `CgSubmix` | the submix tree the mixer renders leaf to root, each with its effect chain (`FMixerSubmix`) |

### `effect/` — submix effects

| Class | Owns |
|---|---|
| `CgSubmixEffect`, `CgLowPass`, `CgReverb` | one effect in a chain; a one-pole low-pass; a room reverb (Freeverb) on `reverb` |

### `subtitle/` — subtitles

| Class | Owns |
|---|---|
| `CgSoundSubtitles` | a sound's own lines (`USoundWave::Subtitles`, `SubtitlePriority`): written on a kit's cue or a sound map, their text string ids, queued as it plays (`HandleStart`) |
| `CgSubtitles`, `CgSubtitleOverlay`, `CgSubtitleStyle` | the sounds' subtitles (`FSubtitleManager`): queued per sound id over its duration, or driven by a sequence's section, the highest priority shown; drawn over the HUD stage in its game's subtitle widget (`subtitle_style.yaml` names it, its text blocks and its show and hide sequences; `widget`'s `CgUserWidget`), else Unreal's canvas look |

## Rules

- **Unreal decides behaviour**: each piece cites the `AudioMixer` source it follows.
- **No producer touches the mixer**: it posts to its own queue, one thread to a queue, and the audio thread drains
  them each buffer. A producer that goes closes its queue, which stops its voices.
- **The audio thread allocates nothing and never blocks** on I/O or a lock: what it plays is ready before it asks.
- **Decoding is never on the audio thread or the frame's**: streams fill on the engine's decode thread. A `CgJob`
  starts only on a loop's thread, and the audio thread is none.
- **The master slider is the mixer's main gain**, never a sound's: a class volume multiplies only its own slider.
- **A sound's state is frame-thread arrays**, never an object per play: `CgActiveSounds` is sized once.
- **A dedicated server plays nothing**: with no `CgAudioOutput` the engine starts no thread.
- **Nothing here calls a host's sound engine**: even Minecraft's own sound events play through this mixer, read from
  the packs' `sounds.json` through `CgHostResources`. The host's sliders arrive through `platform.audio.CgHostVolume`;
  a mix's hush on the host's own sounds leaves through `CgHostDuck`, posted only where it moved.
- **Every caller finds the engine with `CgAudioEngine.active(world)`**: `CgSounds`, cues, `CgSequencer.audio()`. The
  first ask adds it where the host has an audio output; nobody adds one by hand.
