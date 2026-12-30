package com.crystalgraphics.media;

import com.crystalgraphics.media.audio.mixer.CgPcmRing;
import com.crystalgraphics.media.audio.mixer.CgPcmVoice;
import com.crystalgraphics.media.demux.CgDemuxer;
import javax.annotation.Nullable;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Something playing: an HTML media element without the page. Made by {@link CgMedia#open}.
 *
 * <pre>{@code
 * CgMediaPlayer player = CgMedia.open("https://example.com/song.opus");
 * player.on(CgMediaEvent.TIMEUPDATE, () -> bar.value(player.currentTime() / player.duration()));
 * player.on(CgMediaEvent.ENDED, () -> button.text("Play again"));
 * player.play();
 * player.seek(12.5);
 * player.volume(0.5f);
 * player.release();
 * }</pre>
 *
 * <pre>{@code
 * player.onEvent(event -> {                       // every event through one listener
 *     if (event == CgMediaEvent.WAITING) spinner.show();
 *     if (event == CgMediaEvent.PLAYING) spinner.hide();
 * });
 * }</pre>
 *
 * <ul>
 *   <li>Commands and getters are safe from any thread. Times are seconds.</li>
 *   <li>{@link #duration()} is NaN until {@link CgMediaEvent#LOADEDMETADATA}, and where the file does not say.</li>
 *   <li>{@link #play()} on one that ended starts it again.</li>
 *   <li>Video is not decoded yet: a video plays its sound.</li>
 * </ul>
 */
public final class CgMediaPlayer implements AutoCloseable {

    /** How much is ready to play, as the HTML {@code readyState}. */
    public enum ReadyState { HAVE_NOTHING, HAVE_METADATA, HAVE_CURRENT_DATA, HAVE_FUTURE_DATA, HAVE_ENOUGH_DATA }

    private static final int RATE = CgMediaSink.RATE, CHANNELS = CgMediaSink.CHANNELS;
    private static final int RING = RATE * 2;
    /** Sound ready before it starts, grown after each time it runs dry. */
    private static final int FIRST_TARGET = RATE / 10, MOST_TARGET = RATE * 3 / 2, ENOUGH = RATE;
    /** What the packet queue holds: compressed, so seconds of sound. */
    private static final int QUEUE_PACKETS = 256, QUEUE_BYTES = 2 << 20;
    private static final long TIMEUPDATE_NANOS = 250_000_000L;

    /** The file once open, and what to close with it, which also unblocks a read in progress. */
    record Opened(CgDemuxer demuxer, @Nullable Closeable source) {
    }

    /** Hands over what a release must close as soon as it has it, so a slow open can be cut short. */
    interface Opener {
        Opened open(Consumer<Closeable> bytes) throws IOException;
    }

    private final Opener opener;
    private final CgMediaSink sink;
    private final LongSupplier nanos;
    private final Executor events;
    private final Runnable wake;
    private final List<Consumer<CgMediaEvent>> listeners = new CopyOnWriteArrayList<>();

    // All guarded by this, but for what one thread alone uses
    private volatile boolean released;
    private boolean disposed, demuxing, paused = true, ended, seeking, waiting, muted, loop;
    private float volume = 1;
    private ReadyState state = ReadyState.HAVE_NOTHING;
    @Nullable
    private CgMediaError error;
    @Nullable
    private CgDemuxer demuxer;
    @Nullable
    private Closeable source;
    @Nullable
    private CgDemuxer.AudioDecoder decoder;
    @Nullable
    private CgDemuxer.Info info;
    /** Moves with each seek: the demux thread seeks, then the media thread flushes, when theirs is behind. */
    private int generation, demuxGeneration, decodeGeneration = -1;
    private double seekTo;
    private boolean endOfFile;
    private final ArrayDeque<CgDemuxer.Packet> queue = new ArrayDeque<>(), spare = new ArrayDeque<>();
    private int queuedBytes;

    // The media thread's
    private final float[] pcm = new float[8192 * CHANNELS];
    private int pcmFrames, pcmAt;
    private long skipBefore;
    private boolean sentEnd, drained;
    @Nullable
    private CgDemuxer.Packet held;
    private CgPcmVoice voice;
    private boolean voiceStarted;
    private double base;
    private int target = FIRST_TARGET, starved;
    private long silence;
    private long timeupdateAt;
    private boolean canPlayThrough, loadedData;

    CgMediaPlayer(Opener opener, CgMediaSink sink, LongSupplier nanos, Executor events, Runnable wake) {
        this.opener = opener;
        this.sink = sink;
        this.nanos = nanos;
        this.events = events;
        this.wake = wake;
    }

    // -- commands ------------------------------------------------------------------------------------------------

    public CgMediaPlayer play() {
        synchronized (this) {
            if (released || error != null || !paused) return this;
            if (ended) seekLocked(0);
            paused = false;
            emit(CgMediaEvent.PLAY);
            if (state.compareTo(ReadyState.HAVE_FUTURE_DATA) >= 0 && !seeking) begin();
            else emit(CgMediaEvent.WAITING);
        }
        wake.run();
        return this;
    }

    public synchronized CgMediaPlayer pause() {
        if (released || paused) return this;
        paused = true;
        if (voice != null) voice.hold(true);
        emit(CgMediaEvent.TIMEUPDATE);
        emit(CgMediaEvent.PAUSE);
        return this;
    }

    /** To {@code seconds} in, playing or paused as it was. */
    public CgMediaPlayer seek(double seconds) {
        synchronized (this) {
            if (released || error != null) return this;
            double length = duration();
            seekLocked(Double.isNaN(length) ? Math.max(0, seconds) : Math.max(0, Math.min(seconds, length)));
        }
        wake.run();
        return this;
    }

    public synchronized CgMediaPlayer loop(boolean on) {
        loop = on;
        return this;
    }

    /** 0 to 1. */
    public synchronized CgMediaPlayer volume(float level) {
        float next = Math.max(0, Math.min(1, level));
        if (next != volume) {
            volume = next;
            regain();
        }
        return this;
    }

    public synchronized CgMediaPlayer muted(boolean on) {
        if (on != muted) {
            muted = on;
            regain();
        }
        return this;
    }

    /** Stops it and frees everything, soon. Nothing is heard from it afterwards. */
    public void release() {
        Closeable close;
        synchronized (this) {
            if (released) return;
            released = true;
            if (voice != null) sink.stop(voice);
            listeners.clear();
            close = source;
            notifyAll();
        }
        closeQuietly(close);
        wake.run();
    }

    @Override
    public void close() {
        release();
    }

    // -- what it is ----------------------------------------------------------------------------------------------

    public synchronized boolean paused() {
        return paused;
    }

    public synchronized boolean ended() {
        return ended;
    }

    public synchronized boolean seeking() {
        return seeking;
    }

    public synchronized boolean loop() {
        return loop;
    }

    public synchronized float volume() {
        return volume;
    }

    public synchronized boolean muted() {
        return muted;
    }

    public synchronized ReadyState readyState() {
        return state;
    }

    @Nullable
    public synchronized CgMediaError error() {
        return error;
    }

    /** Seconds, or NaN where unknown. */
    public synchronized double duration() {
        return info == null || info.duration() < 0 ? Double.NaN : info.duration() / 1e6;
    }

    /** Where it is, in seconds: what has been heard, or what a seek is going to. */
    public synchronized double currentTime() {
        if (ended) return Double.isNaN(duration()) ? position() : duration();
        return seeking ? seekTo : position();
    }

    /** How far from the start is decoded and ready, in seconds. */
    public synchronized double buffered() {
        double at = currentTime();
        double ahead = voice == null || seeking ? 0 : voice.ring().queued() / (double) RATE;
        return Double.isNaN(duration()) ? at + ahead : Math.min(duration(), at + ahead);
    }

    public synchronized boolean hasAudio() {
        return info != null && info.audioTrack() >= 0;
    }

    public synchronized boolean hasVideo() {
        return info != null && info.videoTrack() >= 0;
    }

    public synchronized int videoWidth() {
        return info == null ? 0 : info.width();
    }

    public synchronized int videoHeight() {
        return info == null ? 0 : info.height();
    }

    /** The file's title tag, empty where it has none. */
    public synchronized String title() {
        return info == null ? "" : info.title();
    }

    // -- listening -----------------------------------------------------------------------------------------------

    /** Every event, on the thread that opened the player. */
    public CgMediaPlayer onEvent(Consumer<CgMediaEvent> listener) {
        listeners.add(listener);
        return this;
    }

    public CgMediaPlayer on(CgMediaEvent event, Runnable listener) {
        return onEvent(happened -> {
            if (happened == event) listener.run();
        });
    }

    private void emit(CgMediaEvent event) {
        events.execute(() -> {
            if (!released) for (Consumer<CgMediaEvent> listener : listeners) listener.accept(event);
        });
    }

    // -- the demux thread ----------------------------------------------------------------------------------------

    void startDemuxing() {
        synchronized (this) {
            demuxing = true;
        }
        Thread thread = new Thread(() -> {
            try {
                while (!released && error() == null) {
                    if (!demuxStep()) {
                        synchronized (this) {
                            // Woken by room in the queue, a seek or a release
                            if (!released) wait(200);
                        }
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                synchronized (this) {
                    demuxing = false;
                }
                wake.run();
            }
        }, "crystalgraphics-media-demux");
        thread.setDaemon(true);
        thread.start();
    }

    /** Opens, seeks or reads one packet; false when there is nothing to do yet. */
    boolean demuxStep() {
        try {
            CgDemuxer file;
            CgDemuxer.Packet packet;
            int mine;
            double to;
            synchronized (this) {
                if (released || error != null) return false;
                file = demuxer;
                mine = generation;
                to = seekTo;
                if (file != null && demuxGeneration == mine) {
                    if (endOfFile || queue.size() >= QUEUE_PACKETS || queuedBytes >= QUEUE_BYTES) return false;
                }
                packet = spare.poll();
            }
            if (file == null) {
                open();
                return true;
            }
            if (demuxGeneration != mine) {
                // A file just opened is already at its start
                if (demuxGeneration >= 0 || to > 0) file.seek((long) (to * 1e6));
                synchronized (this) {
                    demuxGeneration = mine;
                    endOfFile = false;
                    if (packet != null) spare.add(packet);
                }
                wake.run();
                return true;
            }
            if (packet == null) packet = file.packet();
            boolean read = file.read(packet);
            synchronized (this) {
                if (!read) endOfFile = generation == mine;
                if (read && generation == mine && info != null && packet.track() == info.audioTrack()) {
                    queue.add(packet);
                    queuedBytes += packet.size();
                } else {
                    spare.add(packet);
                }
            }
            wake.run();
            return true;
        } catch (IOException e) {
            if (!released) fail(demuxer == null ? CgMediaError.Code.SRC_NOT_SUPPORTED : CgMediaError.Code.NETWORK,
                    e.getMessage());
        } catch (RuntimeException | UnsatisfiedLinkError e) {
            if (!released) fail(CgMediaError.Code.SRC_NOT_SUPPORTED, e.toString());
        }
        return false;
    }

    private void open() throws IOException {
        Opened opened = opener.open(this::opening);
        CgDemuxer.AudioDecoder sound = opened.demuxer().audio(RATE, CHANNELS);
        synchronized (this) {
            demuxer = opened.demuxer();
            source = opened.source();
            decoder = sound;
            info = demuxer.info();
            state = ReadyState.HAVE_METADATA;
            emit(CgMediaEvent.DURATIONCHANGE);
            emit(CgMediaEvent.LOADEDMETADATA);
        }
        wake.run();
    }

    private void opening(Closeable bytes) {
        synchronized (this) {
            source = bytes;
            if (!released) return;
        }
        closeQuietly(bytes);
    }

    // -- the media thread ----------------------------------------------------------------------------------------

    /** Decodes some sound into the ring; false when there is no room or nothing to decode. */
    boolean decodeStep() {
        synchronized (this) {
            if (released || error != null || info == null || demuxGeneration != generation) return false;
            if (decodeGeneration != generation) restart();
        }
        CgPcmRing ring = voice.ring();
        if (ring.ended()) return false;
        try {
            if (pcmAt < pcmFrames) return write(ring);
            if (decoder == null) return silence();
            int frames = decoder.decode(pcm);
            if (frames > 0) {
                pcmFrames = frames;
                pcmAt = 0;
                skip(decoder.time());
                write(ring);
                return true;   // though a seek may have dropped all of it
            }
            if (frames < 0) {
                ring.end();
                drained = true;
                return true;
            }
            return feed();
        } catch (IOException e) {
            fail(CgMediaError.Code.DECODE, e.getMessage());
            return false;
        }
    }

    /** A new ring and voice for where a seek, or the start, goes. */
    private void restart() {
        decodeGeneration = generation;
        if (voice != null) sink.stop(voice);
        if (decoder != null) decoder.flush();
        if (held != null) spare.add(held);
        held = null;
        voice = new CgPcmVoice(new CgPcmRing(CHANNELS, RING), RATE, RATE, 1);
        voiceStarted = false;
        base = seekTo;
        skipBefore = (long) (seekTo * 1e6);
        silence = (long) (seekTo * RATE);
        pcmAt = pcmFrames = 0;
        sentEnd = drained = canPlayThrough = false;
        starved = 0;
    }

    /** Sound before where a seek asked for is decoded and dropped. */
    private void skip(long time) {
        if (time == Long.MIN_VALUE || time >= skipBefore) return;
        pcmAt = (int) Math.min(pcmFrames, (skipBefore - time) * RATE / 1_000_000);
    }

    private boolean write(CgPcmRing ring) {
        int wrote = 0;
        while (pcmAt < pcmFrames) {
            int n = Math.min(pcmFrames - pcmAt, ring.writable());
            if (n == 0) break;
            System.arraycopy(pcm, pcmAt * CHANNELS, ring.data(), ring.writeAt() * CHANNELS, n * CHANNELS);
            ring.wrote(n);
            pcmAt += n;
            wrote += n;
        }
        return wrote > 0;
    }

    /** A file with no sound plays silence as long as it is, which is its clock. */
    private boolean silence() {
        long end = info.duration() < 0 ? Long.MAX_VALUE : info.duration() * RATE / 1_000_000;
        if (silence >= end) {
            voice.ring().end();
            drained = true;
            return true;
        }
        pcmFrames = (int) Math.min(pcm.length / CHANNELS, end - silence);
        Arrays.fill(pcm, 0, pcmFrames * CHANNELS, 0);
        pcmAt = 0;
        silence += pcmFrames;
        return write(voice.ring());
    }

    private boolean feed() throws IOException {
        CgDemuxer.Packet packet = held;
        boolean last = false;
        if (packet == null) {
            synchronized (this) {
                packet = queue.poll();
                if (packet != null) queuedBytes -= packet.size();
                else last = endOfFile && !sentEnd;
                notifyAll();
            }
        }
        if (packet == null) {
            if (!last) return false;
            sentEnd = decoder.send(null);
            return true;
        }
        if (decoder.send(packet)) {
            synchronized (this) {
                spare.add(packet);
            }
            held = null;
        } else {
            held = packet;
        }
        return true;
    }

    /** Moves the state on: ready, waiting, ended, the clock's events. */
    void update() {
        boolean dispose;
        synchronized (this) {
            dispose = released && !demuxing && !disposed;
            if (dispose) disposed = true;
            if (released || error != null || voice == null || decodeGeneration != generation) {
                if (!dispose) return;
            } else {
                advance();
                return;
            }
        }
        dispose();
    }

    private void advance() {
        CgPcmRing ring = voice.ring();
        int queued = ring.queued();
        boolean all = ring.ended();
        if (state == ReadyState.HAVE_METADATA && (queued > 0 || all)) {
            state = ReadyState.HAVE_CURRENT_DATA;
            if (!loadedData) {
                loadedData = true;
                emit(CgMediaEvent.LOADEDDATA);
            }
        }
        if (waiting && voice.starved() == starved && queued <= 1 && !all) return;
        boolean ready = all || queued >= target;
        if (ready && (state.compareTo(ReadyState.HAVE_FUTURE_DATA) < 0 || seeking)) {
            state = ReadyState.HAVE_FUTURE_DATA;
            waiting = false;
            if (seeking) {
                seeking = false;
                emit(CgMediaEvent.TIMEUPDATE);
                emit(CgMediaEvent.SEEKED);
            }
            emit(CgMediaEvent.CANPLAY);
            if (!paused) begin();
        }
        if (seeking) return;
        if (!canPlayThrough && state == ReadyState.HAVE_FUTURE_DATA && (all || queued >= ENOUGH)) {
            canPlayThrough = true;
            state = ReadyState.HAVE_ENOUGH_DATA;
            emit(CgMediaEvent.CANPLAYTHROUGH);
        }
        if (paused) return;
        if (all && (voice.done() || queued <= 1)) {
            finish();
            return;
        }
        if (!waiting && voiceStarted && voice.starved() > starved && !all) {
            starved = voice.starved();
            waiting = true;
            canPlayThrough = false;
            target = Math.min(MOST_TARGET, target * 2);
            state = ReadyState.HAVE_CURRENT_DATA;
            voice.hold(true);
            emit(CgMediaEvent.WAITING);
            return;
        }
        long now = nanos.getAsLong();
        if (voiceStarted && !waiting && now - timeupdateAt >= TIMEUPDATE_NANOS) {
            timeupdateAt = now;
            emit(CgMediaEvent.TIMEUPDATE);
        }
    }

    private void begin() {
        voice.hold(false);
        if (!voiceStarted) {
            voiceStarted = true;
            sink.play(voice, gain());
        }
        timeupdateAt = nanos.getAsLong();
        emit(CgMediaEvent.PLAYING);
    }

    private void finish() {
        if (loop) {
            seekLocked(0);
            return;
        }
        ended = true;
        paused = true;
        emit(CgMediaEvent.TIMEUPDATE);
        emit(CgMediaEvent.PAUSE);
        emit(CgMediaEvent.ENDED);
    }

    private void seekLocked(double seconds) {
        seekTo = seconds;
        generation++;
        ended = false;
        seeking = true;
        waiting = false;
        endOfFile = false;
        if (state.compareTo(ReadyState.HAVE_METADATA) > 0) state = ReadyState.HAVE_METADATA;
        if (voice != null) voice.hold(true);
        spare.addAll(queue);
        queue.clear();
        queuedBytes = 0;
        emit(CgMediaEvent.SEEKING);
        notifyAll();
    }

    private double position() {
        if (voice == null || decodeGeneration != generation) return seekTo;
        double played = voice.played() - (paused || waiting ? 0 : sink.latency());
        double at = base + Math.max(0, played);
        double length = duration();
        return Double.isNaN(length) ? at : Math.min(at, length);
    }

    private float gain() {
        return muted ? 0 : volume;
    }

    private void regain() {
        if (voiceStarted) sink.gain(voice, gain());
        emit(CgMediaEvent.VOLUMECHANGE);
    }

    void fail(CgMediaError.Code code, @Nullable String message) {
        synchronized (this) {
            if (released || error != null) return;
            error = new CgMediaError(code, message == null ? code.name() : message);
            if (voice != null) sink.stop(voice);
            paused = true;
            seeking = false;
            emit(CgMediaEvent.ERROR);
        }
    }

    /** Whether the media thread should come back soon: playing, or not yet ready. */
    synchronized boolean active() {
        return released || error == null && (!paused || seeking || state.compareTo(ReadyState.HAVE_ENOUGH_DATA) < 0);
    }

    /** Whether everything it held is freed. */
    synchronized boolean disposed() {
        return disposed;
    }

    private void dispose() {
        synchronized (this) {
            if (held != null) held.close();
            held = null;
            for (CgDemuxer.Packet packet : queue) packet.close();
            for (CgDemuxer.Packet packet : spare) packet.close();
            queue.clear();
            spare.clear();
        }
        if (decoder != null) decoder.close();
        if (demuxer != null) demuxer.close();
        closeQuietly(source);
    }

    private static void closeQuietly(@Nullable Closeable close) {
        if (close == null) return;
        try {
            close.close();
        } catch (IOException ignored) {
            // Closing is all that was wanted
        }
    }
}
