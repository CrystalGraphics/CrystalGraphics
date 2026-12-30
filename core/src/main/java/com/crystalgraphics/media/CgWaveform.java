package com.crystalgraphics.media;

import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;
import com.crystalgraphics.job.CgJobLoop;
import com.crystalgraphics.media.demux.CgDemuxer;
import com.crystalgraphics.media.demux.CgFfmpegDemuxer;
import com.crystalgraphics.storage.web.CgByteSource;

import javax.annotation.Nullable;
import java.io.IOException;
import java.util.concurrent.Executor;

/**
 * The lowest and highest sample in each of a track's {@code n} equal stretches, mixed to mono: what a waveform seek
 * bar draws. Read once, off the calling thread; an hour of sound costs the same memory as a second.
 *
 * <pre>{@code
 * CgWaveform wave = CgWaveform.read("mymod:music/theme.ogg", 512);
 * wave.onChange(this::repaint);                        // as it fills, and once when done
 *
 * // drawing
 * for (int i = 0; i < wave.filled(); i++) bar(i, wave.min(i), wave.max(i));
 * ...
 * wave.cancel();                                       // no longer shown
 * }</pre>
 *
 * <pre>{@code
 * CgWaveform held = CgWaveform.read(file.name(), file.bytes(), width);
 * }</pre>
 *
 * <ul>
 *   <li>Buckets fill from the start; where the file does not say how long it is, all at once at the end.</li>
 *   <li>A web address is downloaded whole to be read.</li>
 *   <li>Register {@link #onChange} on the thread that asked, straight after asking.</li>
 * </ul>
 */
public final class CgWaveform {

    private static final int RATE = 8000;
    private static final long CHANGE_NANOS = 100_000_000L;

    private final float[] min, max;
    private final CgJobLoop caller = CgJobLoop.current();
    private volatile int filled;
    private volatile boolean done, cancelled;
    @Nullable
    private volatile String error;
    @Nullable
    private volatile Runnable listener;
    @Nullable
    private volatile CgByteSource source;

    private CgWaveform(int buckets) {
        if (buckets < 1 || buckets > 1 << 16) throw new IllegalArgumentException(buckets + " buckets");
        min = new float[buckets];
        max = new float[buckets];
    }

    public static CgWaveform read(String url, int buckets) {
        return start(() -> CgByteSource.open(url), CgMediaCaps.forPath(url), buckets, CgJob.executor(CgJobLane.BACKGROUND));
    }

    /** As {@link #read(String, int)}, for an address a server's UI names. */
    public static CgWaveform readFromServer(String url, int buckets) {
        return start(() -> CgByteSource.openFromServer(url), CgMediaCaps.strict(), buckets, CgJob.executor(CgJobLane.BACKGROUND));
    }

    /** @param name what an error calls it */
    public static CgWaveform read(String name, byte[] bytes, int buckets) {
        return start(() -> {
            if (bytes.length == 0) throw new IOException(name + " is empty");
            return CgByteSource.of(bytes);
        }, CgMediaCaps.strict(), buckets, CgJob.executor(CgJobLane.BACKGROUND));
    }

    static CgWaveform start(CgMedia.Opener opener, CgMediaCaps caps, int buckets, Executor executor) {
        CgWaveform wave = new CgWaveform(buckets);
        executor.execute(() -> wave.run(opener, caps));
        return wave;
    }

    public int buckets() {
        return min.length;
    }

    /** How many buckets, from the first, can be drawn. */
    public int filled() {
        return filled;
    }

    /** -1 to 0 or so. */
    public float min(int bucket) {
        return min[bucket];
    }

    public float max(int bucket) {
        return max[bucket];
    }

    public boolean done() {
        return done;
    }

    /** Why it could not be read, or null. */
    @Nullable
    public String error() {
        return error;
    }

    /** Called on the thread that asked, as its job loop drains. */
    public CgWaveform onChange(Runnable changed) {
        listener = changed;
        return this;
    }

    public void cancel() {
        cancelled = true;
        listener = null;
        CgByteSource open = source;
        if (open != null) open.close();
    }

    private void run(CgMedia.Opener opener, CgMediaCaps caps) {
        try (CgByteSource bytes = opener.open()) {
            source = bytes;
            if (cancelled) return;
            try (CgDemuxer file = CgFfmpegDemuxer.open(bytes, caps);
                 CgDemuxer.AudioDecoder sound = file.audio(RATE, 1)) {
                if (sound == null) throw new IOException("It has no sound");
                scan(file, sound);
            }
        } catch (IOException | RuntimeException | UnsatisfiedLinkError e) {
            if (!cancelled) error = e.getMessage() == null ? e.toString() : e.getMessage();
        } finally {
            done = true;
            changed();
        }
    }

    private void scan(CgDemuxer file, CgDemuxer.AudioDecoder sound) throws IOException {
        int n = min.length, track = file.info().audioTrack();
        long total = file.info().duration() > 0 ? file.info().duration() * RATE / 1_000_000 : 0;
        // With no length to divide by: stretches that double as they run out
        float[] low = total > 0 ? min : new float[n * 2], high = total > 0 ? max : new float[n * 2];
        long span = total > 0 ? 0 : 1, at = 0, told = System.nanoTime();
        float[] pcm = new float[8192];
        try (CgDemuxer.Packet packet = file.packet()) {
            boolean ending = false;
            while (!cancelled) {
                int frames = sound.decode(pcm);
                if (frames < 0) break;
                if (frames == 0) {
                    if (ending) break;
                    if (!file.read(packet)) {
                        ending = true;
                        sound.send(null);
                    } else if (packet.track() == track) {
                        sound.send(packet);
                    }
                    continue;
                }
                for (int i = 0; i < frames; i++, at++) {
                    int bucket;
                    if (total > 0) {
                        bucket = (int) Math.min(n - 1, at * n / total);
                    } else {
                        if (at == span * low.length) span = halve(low, high, span);
                        bucket = (int) (at / span);
                    }
                    float sample = pcm[i];
                    if (sample < low[bucket]) low[bucket] = sample;
                    if (sample > high[bucket]) high[bucket] = sample;
                }
                if (total > 0) {
                    filled = (int) Math.min(n - 1, at * n / total);
                    if (System.nanoTime() - told >= CHANGE_NANOS) {
                        told = System.nanoTime();
                        changed();
                    }
                }
            }
        }
        if (cancelled) return;
        if (total == 0 && at > 0) {
            int used = (int) ((at + span - 1) / span);
            for (int i = 0; i < n; i++) {
                int from = (int) ((long) i * used / n), to = Math.max(from + 1, (int) ((long) (i + 1) * used / n));
                for (int j = from; j < to; j++) {
                    min[i] = Math.min(min[i], low[j]);
                    max[i] = Math.max(max[i], high[j]);
                }
            }
        }
        filled = n;
    }

    private static long halve(float[] low, float[] high, long span) {
        int half = low.length / 2;
        for (int i = 0; i < half; i++) {
            low[i] = Math.min(low[2 * i], low[2 * i + 1]);
            high[i] = Math.max(high[2 * i], high[2 * i + 1]);
        }
        for (int i = half; i < low.length; i++) low[i] = high[i] = 0;
        return span * 2;
    }

    private void changed() {
        caller.post(() -> {
            Runnable told = listener;
            if (told != null) told.run();
        });
    }
}
