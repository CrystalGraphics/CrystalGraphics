package com.crystalgraphics.media.audio.device;

import com.crystalgraphics.media.audio.mixer.CgAudioMixer;
import com.crystalgraphics.media.audio.mixer.CgAudioSource;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.concurrent.atomic.AtomicInteger;

import javax.annotation.Nullable;

/**
 * One producer's line into a {@link CgAudioDevice}: commands written here are applied by the audio thread before its
 * next buffer. Unreal's {@code AudioRenderThreadCommand} queue. Its voices pause and stop together.
 *
 * <pre>{@code
 * CgAudioQueue queue = CgAudioDevice.shared().queue();
 * queue.play(voice, 1f, false, CgAudioQueue.NOW, device.submix("media").index);
 * queue.gain(voice, 0.5f);
 * queue.close();                        // every voice it started, stopped
 * }</pre>
 *
 * <ul>
 *   <li>One thread posts to a queue. Callers on several threads lock around it, or take a queue each.</li>
 *   <li>A full queue drops the command and counts it ({@link #dropped()}).</li>
 *   <li>A source refused at the voice limit is told it {@link CgAudioSource#ended() ended}.</li>
 * </ul>
 */
public final class CgAudioQueue implements AutoCloseable {

    private static final Logger LOGGER = LogManager.getLogger("CgAudio");

    /** A start with no due frame: the next buffer. */
    public static final long NOW = Long.MIN_VALUE;

    private static final int PLAY = 0, STOP = 1, GAIN = 2, PAUSE = 3, SPATIAL = 4, PITCH = 5;
    private static final int SIZE = 1024;
    private static final int PLAY_AFTER = 6, UNPLACED = 7;

    private final CgAudioDevice device;
    /** The mixer's group its voices are in. */
    final int group;
    private final int[] kinds = new int[SIZE];
    private final CgAudioSource[] sources = new CgAudioSource[SIZE];
    private final float[] values = new float[SIZE];
    /** A spatial command's right gain, low-pass and reverb send. */
    private final float[] right = new float[SIZE], lowPass = new float[SIZE], sends = new float[SIZE];
    private final boolean[] flags = new boolean[SIZE];
    private final CgAudioSource[] previousOf = new CgAudioSource[SIZE];
    private final long[] frames = new long[SIZE];
    private final int[] routes = new int[SIZE];
    /** The producer writes at head, the audio thread reads at tail. */
    private final AtomicInteger head = new AtomicInteger(), tail = new AtomicInteger();
    private volatile boolean closed;
    private int dropped;

    CgAudioQueue(CgAudioDevice device, int group) {
        this.device = device;
        this.group = group;
    }

    /**
     * Plays {@code source} at {@code gain} into submix {@code submix}, from mixer frame {@code frame}
     * ({@link CgAudioDevice#rendered()} counts them) or {@link #NOW}.
     */
    public void play(CgAudioSource source, float gain, boolean pausesWithGame, long frame, int submix) {
        int i = write(PLAY, source, gain, pausesWithGame);
        if (i < 0) return;
        frames[i] = frame;
        routes[i] = submix;
        publish();
    }

    /** As {@link CgAudioMixer#startAfter}. */
    public void playAfter(CgAudioSource source, CgAudioSource previous, float gain, boolean pausesWithGame, int submix) {
        int i = write(PLAY_AFTER, source, gain, pausesWithGame);
        if (i < 0) return;
        previousOf[i] = previous;
        routes[i] = submix;
        publish();
    }

    public void stop(CgAudioSource source) {
        if (write(STOP, source, 0, false) >= 0) publish();
    }

    public void gain(CgAudioSource source, float gain) {
        if (write(GAIN, source, gain, false) >= 0) publish();
    }

    /** As {@link CgAudioMixer#spatial}. */
    public void spatial(CgAudioSource source, float l, float r, float lowPassHz, float reverbSend) {
        int i = write(SPATIAL, source, l, false);
        if (i < 0) return;
        right[i] = r;
        lowPass[i] = lowPassHz;
        sends[i] = reverbSend;
        publish();
    }

    public void unplaced(CgAudioSource source) {
        if (write(UNPLACED, source, 0, false) >= 0) publish();
    }

    public void pitch(CgAudioSource source, float scale) {
        if (write(PITCH, source, scale, false) >= 0) publish();
    }

    /** Holds this queue's voices that pause with the game. */
    public void paused(boolean paused) {
        if (write(PAUSE, null, 0, paused) >= 0) publish();
    }

    /** Commands dropped by a full queue. */
    public int dropped() {
        return dropped;
    }

    /** Stops every voice it started, after what is already queued. */
    @Override
    public void close() {
        closed = true;
    }

    boolean closed() {
        return closed;
    }

    /** Writes a command at the head and answers its slot, or -1 where it is dropped; {@link #publish} hands it over. */
    private int write(int kind, @Nullable CgAudioSource source, float value, boolean flag) {
        if (closed || !device.active()) return -1;
        int h = head.get();
        if (h - tail.get() >= SIZE) {
            if (dropped++ == 0) LOGGER.warn("An audio command queue is full; commands are dropped");
            return -1;
        }
        int i = h & (SIZE - 1);
        kinds[i] = kind;
        sources[i] = source;
        values[i] = value;
        flags[i] = flag;
        return i;
    }

    private void publish() {
        head.lazySet(head.get() + 1);
    }

    /** The audio thread's: every command posted so far, applied to {@code mixer}. */
    void drain(CgAudioMixer mixer) {
        int h = head.get();
        for (int t = tail.get(); t != h; t++) {
            int i = t & (SIZE - 1);
            CgAudioSource s = sources[i];
            sources[i] = null;
            switch (kinds[i]) {
                case PLAY -> {
                    if (!mixer.start(s, values[i], flags[i], frames[i], routes[i], group)) s.ended();
                }
                case PLAY_AFTER -> {
                    if (!mixer.startAfter(s, previousOf[i], values[i], flags[i], routes[i], group)) s.ended();
                    previousOf[i] = null;
                }
                case STOP -> mixer.stop(s);
                case GAIN -> mixer.gain(s, values[i]);
                case SPATIAL -> mixer.spatial(s, values[i], right[i], lowPass[i], sends[i]);
                case PITCH -> mixer.pitch(s, values[i]);
                case UNPLACED -> mixer.unplaced(s);
                case PAUSE -> mixer.paused(group, flags[i]);
                default -> { }
            }
            tail.lazySet(t + 1);
        }
    }
}
