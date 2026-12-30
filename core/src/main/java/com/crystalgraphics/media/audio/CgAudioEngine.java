package com.crystalgraphics.media.audio;

import com.crystalgraphics.media.CgMedia;
import com.crystalgraphics.media.audio.active.CgActiveSounds;
import com.crystalgraphics.media.audio.active.CgAudioListener;
import com.crystalgraphics.media.audio.device.CgAudioDevice;
import com.crystalgraphics.media.audio.device.CgAudioQueue;
import com.crystalgraphics.media.audio.library.CgAudioSounds;
import com.crystalgraphics.media.audio.library.CgHostSoundEvents;
import com.crystalgraphics.media.audio.library.CgSoundRef;
import com.crystalgraphics.media.audio.mixer.CgAudioClock;
import com.crystalgraphics.media.audio.mixer.CgAudioSource;
import com.crystalgraphics.media.audio.mixer.CgSoundStream;
import com.crystalgraphics.media.audio.mixer.CgSoundVoice;
import com.crystalgraphics.media.audio.mixer.CgSubmix;
import com.crystalgraphics.media.audio.sound.CgSound;
import com.crystalgraphics.media.audio.sound.CgSoundAttenuation;
import com.crystalgraphics.media.audio.sound.CgSoundClass;
import com.crystalgraphics.media.audio.sound.CgSoundMix;
import com.crystalgraphics.media.audio.subtitle.CgSoundSubtitles;
import com.crystalgraphics.media.audio.subtitle.CgSubtitleOverlay;
import com.crystalgraphics.media.audio.subtitle.CgSubtitles;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongToDoubleFunction;

import javax.annotation.Nullable;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.crystalgraphics.asset.tree.CgAssetException;
import com.crystalgraphics.camera.CgCameraSystem;
import com.crystalgraphics.collision.CgCollisionWorld;
import com.crystalgraphics.frame.CgTickFunction;
import com.crystalgraphics.frame.CgTickGroup;
import com.crystalgraphics.frame.CgWorld;
import com.crystalgraphics.frame.CgWorldSubsystem;
import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.platform.audio.CgAudioDecoder;
import com.crystalgraphics.platform.audio.CgAudioOutput;
import com.crystalgraphics.platform.audio.CgHostDuck;
import com.crystalgraphics.platform.audio.CgHostVolume;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;

/**
 * A client world's sound: what plays in it, weighed for voices and placed around the listener, posted from the frame to
 * the {@link CgAudioDevice} every world shares. Sounds that pause with the game hold while the world is paused.
 *
 * <pre>{@code
 * CgAudioEngine audio = CgWorld.client().add(new CgAudioEngine());   // on the host's CgAudioOutput
 * CgAudioTone tone = new CgAudioTone(440, 0.25f, 0);
 * audio.play(tone, 1f);
 * audio.stop(tone);
 * audio.play(click, 1f, audio.clock().now() + 0.25);              // a quarter second on, to the sample
 * }</pre>
 *
 * A sound from a file, resident or streamed, in its class, weighed for a voice with every other:
 *
 * <pre>{@code
 * CgSound theme = audio.sounds().load("mymod:sounds/theme.ogg", true);
 * long id = audio.play(theme, CgSoundClass.MUSIC, 0.8f);
 * audio.activeSounds().at(id, x, y, z).range(id, 48);
 * audio.activeSounds().stop(id);
 * }</pre>
 *
 * <ul>
 *   <li>Frame thread only for {@link #play}, {@link #stop} and {@link #gain}: they are queued, not applied, and land
 *       within one buffer.</li>
 *   <li>Where the output is {@link CgAudioOutput#NONE} (a dedicated server) it starts no thread and plays nothing.</li>
 *   <li>Constructed with an output of its own, it has a device of its own, closed with it.</li>
 *   <li>A full queue drops the command and counts it ({@link #dropped()}).</li>
 *   <li>A streamed sound decodes on the engine's decode thread, never the frame's or the audio thread's.</li>
 *   <li>A {@code CgAudioSource} played as itself skips the voice limit and the classes: a test tone's way. A sound
 *       goes through {@link #play(CgSound, CgSoundClass, float)}.</li>
 * </ul>
 */
public final class CgAudioEngine extends CgWorldSubsystem {

    private static final Logger LOGGER = LogManager.getLogger("CgAudio");
    /** Sounds that could not be read, each warned of once. */
    private final Set<String> unreadable = ConcurrentHashMap.newKeySet();
    private static final int LOAD_ZONE = CgTrace.name("audio.load"), START_ZONE = CgTrace.name("audio.start");

    /** The device's format. */
    public static final CgAudioOutput.Format FORMAT = CgAudioDevice.FORMAT;
    /** Sounds of one world voiced at once. */
    public static final int MAX_VOICES = 64;

    /** At most this many streams play at once. */
    public static final int MAX_STREAMS = 32;

    @Nullable
    private final CgAudioOutput given;
    @Nullable
    private final CgAudioDecoder givenDecoder;
    private CgAudioSounds sounds;
    private CgActiveSounds activeSounds;
    private final CgSoundVoice[] voices = new CgSoundVoice[MAX_VOICES * 2];
    private final CgAudioListener listener = new CgAudioListener();
    private final CgSubtitles subtitles = new CgSubtitles();
    /** Seconds each sound has played, NaN once it stopped: what a subtitle's cue follows. */
    private final LongToDoubleFunction played = id -> activeSounds.playing(id) ? activeSounds.time(id) : Double.NaN;
    @Nullable
    private CgSubtitleOverlay overlay;
    /** What the host was last told of each category's duck. */
    private final float[] postedDuck = new float[CgHostVolume.Category.values().length];
    private static final CgSoundAttenuation[] MINECRAFT_FALLOFFS = new CgSoundAttenuation[513];
    private CgAudioDecoder decoder = CgAudioDecoder.NONE;
    /** The streams the decode thread keeps filled; the frame thread adds, the decode thread drops. */
    private final CgSoundStream[] streams = new CgSoundStream[MAX_STREAMS];
    @Nullable
    private Thread decodeThread;
    @Nullable
    private CgAudioDevice device;
    /** This world's line into the device. */
    private CgAudioQueue queue;
    private CgTickFunction submit, begin;
    private CgAudioClock clock;
    private volatile boolean running;
    private boolean postedPaused;

    /** On the host's {@link CgAudioOutput} and {@link CgAudioDecoder}. */
    public CgAudioEngine() {
        this(null, null);
    }

    /**
     * {@code world}'s sound, added on the host's output at the first ask: for a caller that plays a sound without
     * running sequences of its own.
     *
     * <pre>{@code
     * CgAudioEngine audio = CgAudioEngine.of(CgWorld.client());
     * if (audio.active()) audio.play(click, CgSoundClass.UI, Double.NaN, Double.NaN, Double.NaN, 1f, 1f, false, Double.NaN, 0L);
     * }</pre>
     */
    public static CgAudioEngine of(CgWorld world) {
        synchronized (world) {
            CgAudioEngine audio = world.subsystem(CgAudioEngine.class);
            return audio != null ? audio : world.add(new CgAudioEngine());
        }
    }

    /**
     * {@code world}'s sound if it plays: the engine added there, else one added at this first ask where the host has an
     * audio output; null on a dedicated server, with no output, or after the output failed. What every caller that
     * plays into a world asks, so the first sound of any kind starts the engine.
     *
     * <pre>{@code
     * CgAudioEngine audio = CgAudioEngine.active(CgWorld.client());
     * if (audio != null) audio.play(click, CgSoundClass.UI, 1f);
     * }</pre>
     */
    @Nullable
    public static CgAudioEngine active(CgWorld world) {
        CgAudioEngine audio = world.subsystem(CgAudioEngine.class);
        if (audio == null) {
            if (!CgPlatform.isProvided(CgAudioOutput.SERVICE)) return null;
            audio = of(world);
        }
        return audio.active() ? audio : null;
    }

    /** On {@code output}, and the host's decoder. */
    public CgAudioEngine(@Nullable CgAudioOutput output) {
        this(output, null);
    }

    /** On {@code output} and {@code decoder}: the harness's device, or a test's. */
    public CgAudioEngine(@Nullable CgAudioOutput output, @Nullable CgAudioDecoder decoder) {
        this.given = output;
        this.givenDecoder = decoder;
    }

    @Override
    protected void initialize() {
        if (given == CgAudioOutput.NONE) return;
        device = given != null ? new CgAudioDevice(given) : CgAudioDevice.shared();
        if (device == null) return;
        queue = device.queue();
        decoder = givenDecoder != null ? givenDecoder : CgPlatform.get(CgAudioDecoder.SERVICE);
        sounds = new CgAudioSounds(decoder);
        for (int i = 0; i < voices.length; i++) voices[i] = new CgSoundVoice();
        activeSounds = new CgActiveSounds(MAX_VOICES, new Sink());
        Arrays.fill(postedDuck, 1f);
        activeSounds.occluder(CgAudioEngine::blocked);
        // Left alone within two buffers of the write head. A frame hears its events at its end, up to a frame after
        // they fell: a lead of the queue keeps their starts ahead of the head for frames up to the queue less the band.
        clock = new CgAudioClock(FORMAT.sampleRate(), (long) FORMAT.buffers() * FORMAT.frames(), 2L * FORMAT.frames(),
                device::rendered);
        begin = world().schedule().add(CgTickGroup.BEGIN, "crystalgraphics:audio.clock", dt -> clock.advance(dt)).whilePaused(true);
        submit = world().schedule().add(CgTickGroup.SUBMIT, "crystalgraphics:audio", this::submit).whilePaused(true);
        running = true;
        overlay = new CgSubtitleOverlay(this);
        // Unreal decodes on audio tasks of its own: a CgJob starts only on a loop thread, which the audio thread is not.
        decodeThread = new Thread(this::decode, "crystalgraphics-audio-decode");
        decodeThread.setDaemon(true);
        decodeThread.start();
    }

    @Override
    protected void deinitialize() {
        // The host's own sounds back as the player set them.
        CgHostDuck host = CgPlatform.get(CgHostDuck.SERVICE);
        for (CgHostVolume.Category c : CATEGORIES) {
            if (postedDuck[c.ordinal()] != 1f) host.duck(c, 1f);
        }
        running = false;
        if (overlay != null) overlay.close();
        if (submit != null) submit.close();
        if (begin != null) begin.close();
        if (decodeThread != null) LockSupport.unpark(decodeThread);
        if (queue != null) queue.close();
        if (given != null && device != null) device.close();
    }

    /** Whether it plays: false on a server, where the host gave no output, or after its device failed. */
    public boolean active() {
        return running && device.active();
    }

    public void play(CgAudioSource source, float gain) {
        play(source, gain, true, CgAudioQueue.NOW, 0);
    }

    /** Plays {@code source} starting at audio time {@code seconds} ({@link #clock()}), on its sample. */
    public void play(CgAudioSource source, float gain, double seconds) {
        play(source, gain, true, clock.frameAt(seconds), 0);
    }

    /** Where sounds are loaded from, decoded by the host's decoder. Null where it is not {@link #active()}. */
    public CgAudioSounds sounds() {
        return sounds;
    }

    /** Plays {@code sound} in {@code soundClass} from the next update; its id, 0 where every slot is taken. */
    public long play(CgSound sound, CgSoundClass soundClass, float gain) {
        return activeSounds.play(sound, soundClass, gain, 1f, false, Double.NaN);
    }

    /** As {@link #play(CgSound, CgSoundClass, float)} at {@code pitch}, looping or not, from audio time {@code at}. */
    public long play(CgSound sound, CgSoundClass soundClass, float gain, float pitch, boolean loop, double at) {
        return activeSounds.play(sound, soundClass, gain, pitch, loop, at);
    }

    /**
     * Plays the host's sound event {@code event} at a point, as the host would: a variant rolled from its
     * {@code sounds.json}, heard linearly to 16 blocks times the larger of 1 and {@code volume}, at {@code pitch}
     * clamped to Minecraft's 0.5 to 2. Its id, 0 where every slot is taken.
     */
    public long playEvent(String event, double x, double y, double z, float volume, float pitch) {
        return playEvent(event, CgSoundClass.SFX, x, y, z, volume, pitch);
    }

    /** As {@link #playEvent(String, double, double, double, float, float)} in {@code soundClass}. */
    public long playEvent(String event, CgSoundClass soundClass, double x, double y, double z, float volume, float pitch) {
        CgHostSoundEvents.Variant v = CgHostSoundEvents.current().pick(event);
        CgSound sound = sounds.load(v.path(), v.stream());
        float p = Math.max(0.5f, Math.min(2f, pitch)) * v.pitch();
        long id = activeSounds.play(sound, soundClass, Math.min(1f, volume) * v.volume(), p, false, Double.NaN);
        activeSounds.at(id, x, y, z).attenuation(id, minecraftAttenuation(v.distance() * Math.max(1f, volume)));
        return id;
    }

    /**
     * Plays {@code ref} at a point (or unplaced, where {@code x} is NaN) at {@code gain} and {@code pitch}, looping or
     * not, from audio time {@code at} (NaN: at once); a pick rolled from {@code seed}. Its id, 0 where every slot is
     * taken or the sound cannot be read (logged once per sound).
     */
    public long play(CgSoundRef ref, CgSoundClass soundClass, double x, double y, double z, float gain, float pitch,
            boolean loop, double at, long seed) {
        CgSoundRef r = ref.pick(seed);
        if (r.kind() == CgSoundRef.Kind.EVENT && !Double.isNaN(x)) {
            long id = playEvent(r.id(), soundClass, x, y, z, gain, pitch);
            return id;
        }
        CgSound sound;
        float volume = r.volume(), p = r.pitch();
        CgSoundAttenuation attenuation = r.attenuation() != null ? r.attenuation() : CgSoundAttenuation.DEFAULT;
        try (CgTrace.Zone loading = CgTrace.zone(CgChannels.MISC, LOAD_ZONE)) {
            switch (r.kind()) {
                case EVENT -> {
                    CgHostSoundEvents.Variant v = CgHostSoundEvents.current().pick(r.id());
                    sound = sounds.load(v.path(), v.stream());
                    volume = v.volume();
                    p = v.pitch();
                }
                case CUE -> sound = sounds.load(r.id(), r.file(), r.stream());
                default -> sound = sounds.load(r.id(), r.stream());
            }
        } catch (CgAssetException e) {
            // What plays it (a sequence, a cue) plays on without it, as Unreal's audio device skips a missing wave
            if (unreadable.add(r.id())) LOGGER.warn("{}; it plays nothing", e.getMessage());
            return 0L;
        }
        long id;
        try (CgTrace.Zone starting = CgTrace.zone(CgChannels.MISC, START_ZONE)) {
            id = activeSounds.play(sound, soundClass, gain * volume, pitch * p, loop, at);
        }
        if (!Double.isNaN(x)) activeSounds.at(id, x, y, z).attenuation(id, attenuation);
        // Its own lines, as USoundWave::HandleStart queues a wave's subtitles.
        r.subtitles().queue(subtitles, id, sound.seconds());
        return id;
    }

    /**
     * Reads and decodes every sound {@code ref} may play now, so its first {@link #play} decodes nothing on the frame.
     * A host event's variants are left to their first pick. Any thread: a worker, ahead of play.
     *
     * <pre>{@code
     * CgJob.executor(CgJobLane.LATENCY).execute(() -> audio.preload(ref));   // at load
     * }</pre>
     */
    public void preload(CgSoundRef ref) {
        CgAudioSounds loader = sounds;
        if (loader == null) return;
        ref.forEachSound(r -> {
            switch (r.kind()) {
                case EVENT -> { }
                case CUE -> loader.load(r.id(), r.file(), r.stream());
                default -> loader.load(r.id(), r.stream());
            }
        });
    }

    /** How long {@code ref} plays, picked from {@code seed} as {@link #play} picks it: a subtitle's open end. */
    public double seconds(CgSoundRef ref, long seed) {
        CgSoundRef r = ref.pick(seed);
        return switch (r.kind()) {
            case EVENT -> {
                CgHostSoundEvents.Variant v = CgHostSoundEvents.current().pick(r.id());
                yield sounds.load(v.path(), v.stream()).seconds() / Math.max(1e-3f, v.pitch());
            }
            case CUE -> sounds.load(r.id(), r.file(), r.stream()).seconds() / Math.max(1e-3f, r.pitch());
            default -> sounds.load(r.id(), r.stream()).seconds() / Math.max(1e-3f, r.pitch());
        };
    }

    /**
     * The sounds' subtitles: a sound that carries its own ({@link CgSoundSubtitles}) queues them as it plays; queue one
     * for any other you play. The engine shows the highest priority at the bottom of the screen while
     * {@code CgGraphicsSettings.SUBTITLES} is on. Minecraft's events queue nothing.
     *
     * <pre>{@code
     * long id = audio.play(line, CgSoundClass.VOICE, 1f);
     * audio.subtitles().queue(id, "Kamehameha!", line.seconds());
     * }</pre>
     */
    public CgSubtitles subtitles() {
        return subtitles;
    }

    /** Frames the subtitle overlay has drawn a line: what a probe asks to know the HUD stage drew it. */
    public int subtitleFramesDrawn() {
        return overlay != null ? overlay.drawn() : 0;
    }

    /** Minecraft's linear falloff to {@code blocks}, one per whole block: a play makes none. */
    private CgSoundAttenuation minecraftAttenuation(float blocks) {
        int b = Math.max(1, Math.min(MINECRAFT_FALLOFFS.length - 1, Math.round(blocks)));
        CgSoundAttenuation a = MINECRAFT_FALLOFFS[b];
        if (a == null) MINECRAFT_FALLOFFS[b] = a = new CgSoundAttenuation().inner(0).falloff(b).reverbSend(false);
        return a;
    }

    /** Every sound playing: what an id is placed, ranged, grouped, adjusted and stopped through. */
    public CgActiveSounds activeSounds() {
        return activeSounds;
    }

    /** Fades {@code mix} in over its classes. */
    public void push(CgSoundMix mix) {
        activeSounds.push(mix);
    }

    /** Fades {@code mix} out. */
    public void pop(CgSoundMix mix) {
        activeSounds.pop(mix);
    }

    /** {@code id}'s submix, on the device: {@link CgAudioDevice#submix}. Null device, where not active, throws. */
    public CgSubmix submix(String id) {
        if (device == null) throw new IllegalStateException("The audio engine is not active");
        return device.submix(id);
    }

    /**
     * Where the sounds are heard from. Each frame at {@code SUBMIT} it takes the camera system's final pose, so a cut
     * moves it on its frame; with no camera system, place it by hand.
     */
    public CgAudioListener listener() {
        return listener;
    }

    /** A block between a sound and the listener, by a ray through the client's level: Unreal's occlusion trace. */
    private static boolean blocked(double sx, double sy, double sz, double lx, double ly, double lz) {
        double dx = lx - sx, dy = ly - sy, dz = lz - sz;
        double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (d < 1e-3) return false;
        return CgCollisionWorld.client(1f).ray().at(sx, sy, sz).along(dx, dy, dz, d).blocksOnly().any();
    }

    /** What the active sounds drive: pooled voices, and the command queue. */
    private final class Sink implements CgActiveSounds.Sink {
        @Override
        public CgAudioSource voice(CgSound sound, float pitch, boolean loop, double offset) {
            if (sound.streamed()) return stream(sound, pitch, loop, offset);
            for (CgSoundVoice v : voices) if (v.idle()) return v.reset(sound, FORMAT.sampleRate(), pitch, loop, offset);
            // Every pooled voice still in the mixer's hands: the limit was passed, a new one made.
            return new CgSoundVoice().reset(sound, FORMAT.sampleRate(), pitch, loop, offset);
        }

        @Override
        public boolean ended(CgAudioSource voice) {
            return voice instanceof CgSoundVoice v ? v.idle() : voice instanceof CgSoundStream s && s.done();
        }

        @Override
        public void start(CgAudioSource voice, float gain, CgSoundClass soundClass, double at) {
            play(voice, gain, soundClass.pausesWithGame(), Double.isNaN(at) ? CgAudioQueue.NOW : clock.frameAt(at),
                    submix(soundClass.submix()).index);
        }

        @Override
        public void gain(CgAudioSource voice, float gain) {
            if (queue != null) queue.gain(voice, gain);
        }

        @Override
        public void stop(CgAudioSource voice) {
            if (queue != null) queue.stop(voice);
        }

        @Override
        public void spatial(CgAudioSource voice, float l, float r, float lowPassHz, float reverbSend) {
            queue.spatial(voice, l, r, lowPassHz, reverbSend);
        }

        @Override
        public void pitch(CgAudioSource voice, float scale) {
            queue.pitch(voice, scale);
        }
    }

    private void play(CgAudioSource source, float gain, boolean pausesWithGame, long frame, int submix) {
        if (queue != null) queue.play(source, gain, pausesWithGame, frame, submix);
    }

    private CgAudioSource stream(CgSound sound, float pitch, boolean loop, double offset) {
        CgSoundStream s = new CgSoundStream(sound, decoder, FORMAT.sampleRate(), pitch, loop, offset);
        synchronized (streams) {
            int free = -1;
            for (int i = 0; i < streams.length && free < 0; i++) if (streams[i] == null) free = i;
            if (free < 0) {
                s.close();
                throw new IllegalStateException("More than " + MAX_STREAMS + " streams at once: " + sound);
            }
            streams[free] = s;
        }
        LockSupport.unpark(decodeThread);
        return s;
    }

    /** Plays a sound the game's pause leaves playing: a menu's. */
    public void playUnpaused(CgAudioSource source, float gain) {
        play(source, gain, false, CgAudioQueue.NOW, 0);
    }

    public void stop(CgAudioSource source) {
        if (queue != null) queue.stop(source);
    }

    public void gain(CgAudioSource source, float gain) {
        if (queue != null) queue.gain(source, gain);
    }

    /** The frame's audio time, what a timed {@link #play} is on. Null where it is not {@link #active()}. */
    public CgAudioClock clock() {
        return clock;
    }

    /** {@link CgAudioDevice#underruns()}. */
    public int underruns() {
        return device == null ? 0 : device.underruns();
    }

    /** {@link CgAudioDevice#buffers()}. */
    public long buffers() {
        return device == null ? 0 : device.buffers();
    }

    /** {@link CgAudioDevice#longestStallMillis()}. */
    public double longestStallMillis() {
        return device == null ? 0 : device.longestStallMillis();
    }

    /** {@link CgAudioDevice#opens()}. */
    public int opens() {
        return device == null ? 0 : device.opens();
    }

    /** {@link CgAudioDevice#main()}. */
    public float main() {
        return device == null ? -1f : device.main();
    }

    /** Commands this world's queue dropped. */
    public int dropped() {
        return queue == null ? 0 : queue.dropped();
    }

    /** {@code SUBMIT}: the world's pause, posted when it changes, and every active sound's update. */
    private void submit(float dt) {
        boolean paused = world().paused();
        if (paused != postedPaused) {
            postedPaused = paused;
            queue.paused(paused);
            CgMedia.gamePaused(paused);
        }
        // After SHAKE: the camera system's pose where it has the camera, else the host's own view of this frame.
        CgCameraSystem cameras = world().subsystem(CgCameraSystem.class);
        if (cameras != null && cameras.controls()) listener.set(cameras.pose(), dt);
        else if (world().view() != null) listener.set(world().view(), dt);
        activeSounds.update(dt, listener, paused, CgPlatform.get(CgHostVolume.SERVICE));
        duckHost();
        subtitles.update(played);
    }

    /** The mixes' hush on the host's own sounds, posted where it moved. */
    private void duckHost() {
        CgHostDuck host = CgPlatform.get(CgHostDuck.SERVICE);
        for (CgHostVolume.Category c : CATEGORIES) {
            float d = activeSounds.hostDuck(c);
            if (Math.abs(d - postedDuck[c.ordinal()]) < 1e-3f && (d != 1f || postedDuck[c.ordinal()] == 1f)) continue;
            postedDuck[c.ordinal()] = d;
            host.duck(c, d);
        }
    }

    private static final CgHostVolume.Category[] CATEGORIES = CgHostVolume.Category.values();

    /** The decode thread: every stream's ring filled ahead of its voice; a finished one closed and dropped. */
    private void decode() {
        // A tenth of the ring a wake: with the ring a second long, a stall of half a second is still covered.
        long wait = TimeUnit.MILLISECONDS.toNanos(20);
        while (running) {
            for (int i = 0; i < streams.length; i++) {
                CgSoundStream s = streams[i];
                if (s == null) continue;
                if (s.done()) {
                    s.close();
                    synchronized (streams) {
                        streams[i] = null;
                    }
                    continue;
                }
                try {
                    if (s.needs()) s.fill(Integer.MAX_VALUE);
                } catch (RuntimeException e) {
                    LOGGER.error("A sound stream failed to decode; it plays no more", e);
                    s.stopDecoding();
                }
            }
            LockSupport.parkNanos(wait);
        }
        synchronized (streams) {
            for (int i = 0; i < streams.length; i++) {
                if (streams[i] != null) streams[i].close();
                streams[i] = null;
            }
        }
    }
}
