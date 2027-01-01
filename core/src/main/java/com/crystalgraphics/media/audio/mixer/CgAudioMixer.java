package com.crystalgraphics.media.audio.mixer;

import com.crystalgraphics.media.audio.CgAudioEngine;
import com.crystalgraphics.media.audio.effect.CgLowPass;
import com.crystalgraphics.media.audio.effect.CgSubmixEffect;
import com.crystalgraphics.media.audio.sound.CgSoundAttenuation;
import java.util.Arrays;

/**
 * Renders the engine's sound, a buffer at a time: every voice summed, the main gain applied, clamped to [-1, 1].
 * Unreal's {@code FMixerDevice::OnProcessAudioStream} into {@code FOutputBuffer::MixNextBuffer}. Plain Java over float
 * buffers, so a test renders it headless into an array.
 *
 * <pre>{@code
 * CgAudioMixer mixer = new CgAudioMixer(48000, 2, 512, 64);
 * mixer.start(new CgAudioTone(440, 0.5f, 1), 1f, true);
 * float[] buffer = new float[512 * 2];
 * mixer.render(buffer);                                  // 512 interleaved stereo frames
 * }</pre>
 *
 * Started on a sample: Quartz's quantized start, the voice beginning part way through the buffer it is due in.
 *
 * <pre>{@code
 * mixer.start(click, 1f, true, mixer.rendered() + 1000);   // 1000 frames after the next buffer starts
 * }</pre>
 *
 * <ul>
 *   <li>One thread renders it: the audio thread, or a test's. {@link CgAudioEngine} posts to it from the frame.</li>
 *   <li>A voice that pauses with the game is silent and holds its place while {@link #paused(boolean)}.</li>
 *   <li>Voices belong to a group, 0 to 63, paused and released on its own: one per producer.</li>
 *   <li>A start past the voice limit is refused and counted ({@link #refused()}).</li>
 *   <li>A start due before the next buffer plays at once and is counted late ({@link #late()}).</li>
 *   <li>A voice waiting for its frame that pauses with the game waits longer while paused: its due frame moves on.</li>
 *   <li>Allocates nothing once made.</li>
 * </ul>
 */
public final class CgAudioMixer {

    private final int sampleRate, channels, frames;
    private final CgAudioSource[] voices;
    private final float[] gains;
    private final boolean[] pausing;
    /** Each voice's submix, by index into {@link #submixes}. */
    private final int[] route;
    /** Parents before children: processed from the last, each into its parent. */
    private CgSubmix[] submixes;
    /** Each voice's due frame; NOW for one that is playing. */
    private final long[] due;
    private final int[] group;
    /** A bit a group. */
    private long pausedGroups;
    /** Per voice: panned by the listener, its left and right gains now and asked, its low-pass and its reverb send. */
    private final boolean[] spatial;
    private final float[] panL, panR, toL, toR, lowPass, send;
    private final float[] filtered;
    /** A voice rendered alone before it is filtered and panned: its format's frames x channels. */
    private final float[] scratch;
    private int reverb = -1;
    private static final long NOW = Long.MIN_VALUE;
    /* What each voice waits for the end of, and the buffer it last played in */
    private final CgAudioSource[] after;
    private final long[] turn;
    private float main = 1f;
    private int refused, late;
    private long rendered;

    public CgAudioMixer(int sampleRate, int channels, int frames, int maxVoices) {
        this.sampleRate = sampleRate;
        this.channels = channels;
        this.frames = frames;
        voices = new CgAudioSource[maxVoices];
        gains = new float[maxVoices];
        pausing = new boolean[maxVoices];
        due = new long[maxVoices];
        route = new int[maxVoices];
        group = new int[maxVoices];
        spatial = new boolean[maxVoices];
        panL = new float[maxVoices];
        panR = new float[maxVoices];
        toL = new float[maxVoices];
        toR = new float[maxVoices];
        lowPass = new float[maxVoices];
        send = new float[maxVoices];
        filtered = new float[maxVoices];
        scratch = new float[frames * channels];
        after = new CgAudioSource[maxVoices];
        turn = new long[maxVoices];
        submixes(new CgSubmix[] {new CgSubmix("main", null, 0)});
    }

    /** Plays {@code source} at {@code gain} from the next buffer; false where every voice is taken. */
    public boolean start(CgAudioSource source, float gain, boolean pausesWithGame) {
        return start(source, gain, pausesWithGame, NOW);
    }

    /**
     * Its submix tree, parents before children, each one's index its place here. Before it renders; a test's or the
     * engine's.
     */
    public void submixes(CgSubmix[] tree) {
        for (int i = 0; i < tree.length; i++) {
            if (tree[i].index != i) throw new IllegalArgumentException(tree[i] + " is not at its index " + tree[i].index);
            tree[i].buffer = new float[frames * channels];
        }
        submixes = tree;
    }

    /** Plays {@code source} at {@code gain} from mixer frame {@code frame} ({@link #rendered()} counts them). */
    public boolean start(CgAudioSource source, float gain, boolean pausesWithGame, long frame) {
        return start(source, gain, pausesWithGame, frame, 0);
    }

    /** As {@link #start(CgAudioSource, float, boolean, long)}, into submix {@code submix}. */
    public boolean start(CgAudioSource source, float gain, boolean pausesWithGame, long frame, int submix) {
        return start(source, gain, pausesWithGame, frame, submix, 0);
    }

    /** As {@link #start(CgAudioSource, float, boolean, long, int)}, in group {@code group}. */
    public boolean start(CgAudioSource source, float gain, boolean pausesWithGame, long frame, int submix, int group) {
        for (int i = 0; i < voices.length; i++) {
            if (voices[i] != null) continue;
            voices[i] = source;
            gains[i] = gain;
            pausing[i] = pausesWithGame;
            if (frame != NOW && frame < rendered) {
                late++;
                frame = NOW;
            }
            due[i] = frame;
            route[i] = submix;
            this.group[i] = group;
            spatial[i] = false;
            after[i] = null;
            turn[i] = -1;
            lowPass[i] = CgSoundAttenuation.MAX_FILTER_HZ;
            send[i] = 0;
            filtered[i] = 0;
            return true;
        }
        refused++;
        return false;
    }

    /**
     * Starts {@code source} on the very frame {@code previous} ends, as one album runs into the next; at once where
     * {@code previous} is not playing.
     */
    public boolean startAfter(CgAudioSource source, CgAudioSource previous, float gain, boolean pausesWithGame, int submix,
                              int group) {
        boolean playing = false;
        for (CgAudioSource v : voices) playing |= v == previous;
        if (!start(source, gain, pausesWithGame, NOW, submix, group)) return false;
        if (playing) {
            for (int i = 0; i < voices.length; i++) if (voices[i] == source) after[i] = previous;
        }
        return true;
    }

    public void stop(CgAudioSource source) {
        for (int i = 0; i < voices.length; i++) if (voices[i] == source) free(i);
    }

    private void free(int i) {
        CgAudioSource v = voices[i];
        voices[i] = null;
        after[i] = null;
        // Whatever waited for it waits no longer
        for (int j = 0; j < voices.length; j++) if (after[j] == v) after[j] = null;
        v.ended();
    }

    public void gain(CgAudioSource source, float gain) {
        for (int i = 0; i < voices.length; i++) if (voices[i] == source) gains[i] = gain;
    }

    /**
     * Pans {@code source} to left and right gains {@code l}, {@code r} (ramped over the next buffer, from the first
     * call at once), low-passes it at {@code lowPassHz} and sends {@code reverbSend} of it to the reverb submix.
     */
    public void spatial(CgAudioSource source, float l, float r, float lowPassHz, float reverbSend) {
        for (int i = 0; i < voices.length; i++) {
            if (voices[i] != source) continue;
            if (!spatial[i]) {
                panL[i] = l;
                panR[i] = r;
            }
            spatial[i] = true;
            toL[i] = l;
            toR[i] = r;
            lowPass[i] = lowPassHz;
            send[i] = reverbSend;
        }
    }

    /** Scales {@code source}'s pitch from the next buffer: doppler. */
    /** Back to playing everywhere, as it did before {@link #spatial}: both channels, unfiltered. */
    public void unplaced(CgAudioSource source) {
        for (int i = 0; i < voices.length; i++) {
            if (voices[i] != source) continue;
            spatial[i] = false;
            filtered[i] = 0;
            lowPass[i] = CgSoundAttenuation.MAX_FILTER_HZ;
            send[i] = 0;
        }
    }

    public void pitch(CgAudioSource source, float scale) {
        for (int i = 0; i < voices.length; i++) if (voices[i] == source) source.pitch(scale);
    }

    /** The submix a voice's reverb send goes to, by index; -1 for none. */
    public void reverb(int submix) {
        reverb = submix;
    }

    /** The main submix's gain: the host's master slider. */
    public void main(float gain) {
        main = gain;
    }

    /** Every group's. */
    public void paused(boolean paused) {
        pausedGroups = paused ? -1L : 0L;
    }

    public void paused(int group, boolean paused) {
        pausedGroups = paused ? pausedGroups | 1L << group : pausedGroups & ~(1L << group);
    }

    /** Stops every voice of {@code group}, and leaves it unpaused. */
    public void release(int group) {
        for (int i = 0; i < voices.length; i++) if (voices[i] != null && this.group[i] == group) free(i);
        paused(group, false);
    }

    /** Fills {@code out} with the next buffer: its format's frames × channels floats. */
    public void render(float[] out) {
        int n = frames * channels;
        for (CgSubmix s : submixes) Arrays.fill(s.buffer, 0, n, 0f);
        for (int i = 0; i < voices.length; i++) voice(i, 0, n);
        // Leaf to root: each submix's chain on its buffer, then into its parent; the root into the output.
        Arrays.fill(out, 0, n, 0f);
        for (int k = submixes.length - 1; k >= 0; k--) {
            CgSubmix s = submixes[k];
            for (CgSubmixEffect e : s.chain()) e.process(s.buffer, frames, channels, sampleRate);
            float[] into = s.parent() == null ? out : s.parent().buffer;
            float v = s.volume();
            for (int i = 0; i < n; i++) into[i] += s.buffer[i] * v;
        }
        for (int i = 0; i < n; i++) {
            float s = out[i] * main;
            out[i] = s > 1f ? 1f : s < -1f ? -1f : s;
        }
        rendered += frames;
    }

    /**
     * Voice {@code i}'s scratch into {@code into} from {@code offset}: folded to mono, low-passed (a one-pole, as
     * {@link CgLowPass}), panned with its gains ramped across the buffer, and sent to the reverb.
     */
    /* One voice's share of this buffer, from frame {@code from} at the earliest */
    private void voice(int i, int from, int n) {
        CgAudioSource v = voices[i];
        if (v == null || after[i] != null || turn[i] == rendered) return;
        if (pausing[i] && (pausedGroups >>> group[i] & 1) != 0) {
            if (due[i] != NOW) due[i] += frames;
            return;
        }
        int offset = from;
        if (due[i] != NOW) {
            // TickInternal: due within this buffer, it starts at its frame there; later, it waits.
            if (due[i] >= rendered + frames) return;
            offset = (int) Math.max(offset, due[i] - rendered);
            due[i] = NOW;
        }
        turn[i] = rendered;
        float[] into = submixes[route[i]].buffer;
        boolean alive;
        if (!spatial[i]) {
            alive = v.render(into, offset, frames - offset, channels, sampleRate, gains[i]);
        } else {
            Arrays.fill(scratch, 0, n, 0f);
            alive = v.render(scratch, offset, frames - offset, channels, sampleRate, gains[i]);
            place(i, into, offset);
        }
        if (alive) return;
        int stopped = v.endedAt();
        int follower = -1;
        for (int j = 0; j < voices.length; j++) if (after[j] == v) follower = j;
        free(i);
        if (follower >= 0 && stopped >= 0) voice(follower, stopped, n);
    }

    private void place(int i, float[] into, int offset) {
        float hz = lowPass[i];
        // 20 kHz is Unreal's open filter: bypassed, not a one-pole that still dulls the highs.
        float a = hz >= CgSoundAttenuation.MAX_FILTER_HZ || hz >= sampleRate * 0.5f ? 0f : (float) Math.exp(-2 * Math.PI * hz / sampleRate);
        float y = filtered[i];
        float l0 = panL[i], r0 = panR[i], dl = toL[i] - l0, dr = toR[i] - r0;
        float s = send[i];
        float[] wet = reverb >= 0 && s > 0 ? submixes[reverb].buffer : null;
        int span = frames - offset;
        for (int f = offset; f < frames; f++) {
            // A placed voice is the front pair of whatever it rendered
            float m = channels == 1 ? scratch[f] : (scratch[f * channels] + scratch[f * channels + 1]) * 0.5f;
            y = (1 - a) * m + a * y;
            float t = (f - offset + 1f) / span;
            float l = y * (l0 + dl * t), r = y * (r0 + dr * t);
            if (channels == 1) {
                into[f] += (l + r) * 0.5f;
                if (wet != null) wet[f] += (l + r) * 0.5f * s;
                continue;
            }
            into[f * channels] += l;
            into[f * channels + 1] += r;
            if (wet != null) {
                wet[f * channels] += l * s;
                wet[f * channels + 1] += r * s;
            }
        }
        filtered[i] = y;
        panL[i] = toL[i];
        panR[i] = toR[i];
    }

    /** Voices playing now. */
    public int voices() {
        int n = 0;
        for (CgAudioSource v : voices) if (v != null) n++;
        return n;
    }

    /** Starts refused at the voice limit. */
    public int refused() {
        return refused;
    }

    /** Starts due before the buffer they reached the mixer in, played at once. */
    public int late() {
        return late;
    }

    /** Frames rendered since it was made. */
    public long rendered() {
        return rendered;
    }
}
