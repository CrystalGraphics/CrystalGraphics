package com.crystalgraphics.media.audio.device;

import com.crystalgraphics.lifecycle.CgEngineLifecycle;
import com.crystalgraphics.lifecycle.CgLifecycleListener;
import com.crystalgraphics.media.audio.effect.CgReverb;
import com.crystalgraphics.media.audio.mixer.CgAudioMixer;
import com.crystalgraphics.media.audio.mixer.CgSubmix;
import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.platform.audio.CgAudioOutput;
import com.crystalgraphics.platform.audio.CgAudioStream;
import com.crystalgraphics.platform.audio.CgHostVolume;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

import javax.annotation.Nullable;

/**
 * The process's sound output: a {@link CgAudioMixer} and its submixes, rendered on an audio thread of its own into the
 * host's output stream. Unreal's {@code FMixerDevice}, one for every world. It needs no world, so it sounds on a title
 * screen or in an app; its main gain follows the host's master slider.
 *
 * <pre>{@code
 * CgAudioDevice device = CgAudioDevice.shared();                  // null where there is no output
 * try (CgAudioQueue queue = device.queue()) {
 *     queue.play(new CgAudioTone(440, 0.25f, 0), 1f, false, CgAudioQueue.NOW, device.submix("ui").index);
 *     ...
 * }
 * }</pre>
 *
 * Sounds with classes, voice limits and a place in the world go through {@code CgAudioEngine}, which plays through this.
 *
 * <ul>
 *   <li>A stream that cannot open, or whose device goes, is tried again every second; sounds wait meanwhile.</li>
 *   <li>Submixes are every producer's: an effect added here is heard by all that use it. They reset when the last queue
 *       closes.</li>
 * </ul>
 */
public final class CgAudioDevice implements AutoCloseable {

    private static final Logger LOGGER = LogManager.getLogger("CgAudio");

    /**
     * Stereo at 48 kHz, 512 frames a buffer, 8 queued: 85 ms, longer than a client's G1 pauses, since a
     * stop-the-world pause stops this thread too.
     */
    public static final CgAudioOutput.Format FORMAT = new CgAudioOutput.Format(48000, 2, 512, 8);
    /*
     * -Dcrystalgraphics.audio.channels=6 or 8: 5.1 or 7.1, for a film with that many; everything else stays in the front
     * pair. OpenAL downmixes for a device with fewer speakers
     */
    private static final int SURROUND = Integer.getInteger("crystalgraphics.audio.channels", 2);
    /** Voices mixed at once, over every producer. */
    public static final int MAX_VOICES = 256;

    private static final long RETRY_NANOS = 1_000_000_000L;
    private static final int REVERB = 2;

    @Nullable
    private static CgAudioDevice shared;

    private final CgAudioOutput output;
    private final CgAudioMixer mixer;
    /** Parents before children: {@code main}, {@code world}, {@code reverb}, {@code ui}, {@code music}, {@code media}. */
    private final CgSubmix[] submixes = new CgSubmix[6];
    /** Replaced whole under {@code this}; the audio thread reads it without. */
    private volatile CgAudioQueue[] queues = new CgAudioQueue[0];
    private long groups;
    private final Thread thread;
    private volatile boolean running = true;
    private volatile long rendered;
    private volatile float main = -1f;
    private volatile int underruns, opens;
    private volatile long buffers;
    private volatile long longestStall;
    private volatile double latency;

    private final CgAudioOutput.Format format;

    /** On {@code output}: the harness's, or a test's. The host's is {@link #shared()}. */
    public CgAudioDevice(CgAudioOutput output) {
        this(output, SURROUND);
    }

    /** As {@link #CgAudioDevice(CgAudioOutput)} with 2, 6 or 8 channels. */
    public CgAudioDevice(CgAudioOutput output, int channels) {
        if (channels != 2 && channels != 6 && channels != 8) {
            throw new IllegalArgumentException("2, 6 or 8 channels: " + channels);
        }
        format = new CgAudioOutput.Format(FORMAT.sampleRate(), channels, FORMAT.frames(), FORMAT.buffers());
        this.output = output;
        mixer = new CgAudioMixer(format.sampleRate(), format.channels(), format.frames(), MAX_VOICES);
        submixes[0] = new CgSubmix("main", null, 0);
        submixes[1] = new CgSubmix("world", submixes[0], 1);
        submixes[REVERB] = new CgSubmix("reverb", submixes[1], REVERB);
        submixes[3] = new CgSubmix("ui", submixes[0], 3);
        submixes[4] = new CgSubmix("music", submixes[0], 4);
        submixes[5] = new CgSubmix("media", submixes[0], 5);
        mixer.submixes(submixes);
        mixer.reverb(REVERB);
        submixes[REVERB].effect(new CgReverb(FORMAT.sampleRate()));
        // A thread of its own, as Unreal's render thread: a job worker would wait behind the frame's jobs.
        thread = new Thread(this::run, "crystalgraphics-audio");
        thread.setDaemon(true);
        thread.setPriority(Thread.MAX_PRIORITY - 1);
        thread.start();
    }

    /** On the host's {@link CgAudioOutput}, made at the first ask; null on a dedicated server or with no output. */
    @Nullable
    public static synchronized CgAudioDevice shared() {
        if (shared != null) return shared.active() ? shared : null;
        if (!CgPlatform.isProvided(CgAudioOutput.SERVICE)) return null;
        CgAudioOutput output = CgPlatform.get(CgAudioOutput.SERVICE);
        if (output == CgAudioOutput.NONE) return null;
        shared = new CgAudioDevice(output);
        CgEngineLifecycle.addListener(new CgLifecycleListener() {
            @Override
            public void onShutdown() {
                closeShared();
            }
        });
        return shared;
    }

    private static synchronized void closeShared() {
        if (shared != null) shared.close();
        shared = null;
    }

    /** The speakers it mixes for. */
    public int channels() {
        return format.channels();
    }

    /** Whether it plays: false once closed, or after its thread failed. */
    public boolean active() {
        return running;
    }

    /** A new line into the mixer, for one producing thread. At most 64 are open at once. */
    public synchronized CgAudioQueue queue() {
        int group = Long.numberOfTrailingZeros(~groups);
        if (group == 64) throw new IllegalStateException("More than 64 audio queues open");
        groups |= 1L << group;
        CgAudioQueue queue = new CgAudioQueue(this, group);
        CgAudioQueue[] next = Arrays.copyOf(queues, queues.length + 1);
        next[queues.length] = queue;
        queues = next;
        return queue;
    }

    /** {@code id}'s submix: {@code main}, {@code world}, {@code reverb}, {@code ui}, {@code music} or {@code media}. */
    public CgSubmix submix(String id) {
        for (CgSubmix s : submixes) if (s.id().equals(id)) return s;
        throw new IllegalArgumentException("No submix " + id);
    }

    /** Frames the mixer has rendered: the write head. */
    public long rendered() {
        return rendered;
    }

    /** The main gain: the host's master slider, as last read; -1 before. */
    public float main() {
        return main;
    }

    /** Seconds from a buffer's write to its sound, as the output last told it: what a clock takes off. */
    public double latency() {
        return latency;
    }

    /** Underruns since it was made, over every stream it opened. */
    public int underruns() {
        return underruns;
    }

    /** Buffers written to the output. */
    public long buffers() {
        return buffers;
    }

    /**
     * The longest the audio thread went between two wakes, in milliseconds, past the half buffer it sleeps: what the
     * output's queue must outlast. A stop-the-world GC pause stops it with every other thread.
     */
    public double longestStallMillis() {
        return longestStall / 1.0e6;
    }

    /** Streams opened: 1, unless the device went and came back. */
    public int opens() {
        return opens;
    }

    @Override
    public void close() {
        running = false;
        LockSupport.unpark(thread);
        try {
            thread.join(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The audio thread's: each queue's commands, and a closed queue's voices stopped and the queue dropped. */
    private void drain() {
        for (CgAudioQueue q : queues) {
            // Read before draining, so a command posted just before the close is applied, then released.
            boolean closed = q.closed();
            q.drain(mixer);
            if (closed) {
                mixer.release(q.group);
                detach(q);
            }
        }
    }

    private synchronized void detach(CgAudioQueue queue) {
        CgAudioQueue[] c = queues;
        for (int i = 0; i < c.length; i++) {
            if (c[i] != queue) continue;
            CgAudioQueue[] next = new CgAudioQueue[c.length - 1];
            System.arraycopy(c, 0, next, 0, i);
            System.arraycopy(c, i + 1, next, i, c.length - i - 1);
            queues = next;
            groups &= ~(1L << queue.group);
            break;
        }
        if (queues.length == 0) {
            for (CgSubmix s : submixes) s.reset();
            submixes[REVERB].effect(new CgReverb(FORMAT.sampleRate()));
        }
    }

    private void volume() {
        float master = CgPlatform.get(CgHostVolume.SERVICE).master();
        if (master == main) return;
        main = master;
        mixer.main(master);
    }

    /** {@code RunInternal}: render until the output's queue is full, then wait half a buffer. */
    private void run() {
        float[] buffer = new float[format.frames() * format.channels()];
        long half = (long) (FORMAT.bufferSeconds() * 0.5e9);
        CgAudioStream stream = null;
        int before = 0;
        long retryAt = 0;
        long woke = System.nanoTime();
        try {
            while (running) {
                long now = System.nanoTime();
                if (stream != null && now - woke - half > longestStall) longestStall = now - woke - half;
                woke = now;
                drain();
                volume();
                if (stream == null) {
                    if (System.nanoTime() >= retryAt) {
                        stream = output.open(format);
                        retryAt = System.nanoTime() + RETRY_NANOS;
                        if (stream != null) {
                            opens++;
                            before = underruns;
                            // Opening a device is no stall of play's.
                            woke = System.nanoTime();
                        }
                    }
                    if (stream == null) {
                        LockSupport.parkNanos(half * 4);
                        continue;
                    }
                }
                // free() again before each write: a stream that ran dry and restarted takes back what it had played.
                while (running && stream.free() > 0) {
                    drain();
                    mixer.render(buffer);
                    rendered = mixer.rendered();
                    if (!stream.write(buffer)) {
                        LOGGER.info("The audio output went ({}); opening it again", stream);
                        underruns = before + stream.underruns();
                        stream.close();
                        stream = null;
                        retryAt = System.nanoTime() + RETRY_NANOS;
                        break;
                    }
                    buffers++;
                }
                if (stream != null) {
                    underruns = before + stream.underruns();
                    latency = stream.latency();
                }
                LockSupport.parkNanos(half);
            }
        } catch (RuntimeException e) {
            LOGGER.error("The audio thread stopped", e);
            running = false;
        } finally {
            if (stream != null) stream.close();
        }
    }
}
