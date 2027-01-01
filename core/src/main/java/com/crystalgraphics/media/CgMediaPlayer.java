package com.crystalgraphics.media;

import com.crystalgraphics.media.audio.mixer.CgPcmRing;
import com.crystalgraphics.media.audio.mixer.CgPcmVoice;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.media.demux.CgDemuxer;
import com.crystalgraphics.media.audio.sound.CgSoundClass;
import com.crystalgraphics.media.gpu.CgVideoPixels;
import com.crystalgraphics.media.gpu.CgVideoTexture;
import com.crystalgraphics.job.reply.CgReply;
import com.crystalgraphics.media.video.CgVideoFrame;
import com.crystalgraphics.render.CgRenderer;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;
import com.crystalgraphics.media.subtitle.CgSubtitles;
import com.crystalgraphics.media.subtitle.CgTextCue;
import com.crystalgraphics.storage.web.CgByteSource;
import java.util.ArrayList;
import java.util.Collections;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;
import com.crystalgraphics.variable.CgVar;
import javax.annotation.Nullable;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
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
 * player.playbackRate(1.5);    // at the same pitch
 * player.release();
 * }</pre>
 *
 * <pre>{@code
 * // video: each redraw, on the render thread; frame(recording) from a paint that records
 * CgTexture picture = player.frame();
 * if (picture != null) canvas.image(picture, x, y, w, h);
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
 *   <li>A new {@link #playbackRate} is heard within half a second.</li>
 *   <li>A game pause stops only those that asked for it ({@link #pausesWithGame(boolean)}).</li>
 *   <li>{@code CgSoundClass.MEDIA.volume} is over every player's.</li>
 *   <li>A video nothing has drawn for a second keeps its sound and stops decoding pictures.</li>
 * </ul>
 */
public final class CgMediaPlayer implements AutoCloseable {

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    /** How much is ready to play, as the HTML {@code readyState}. */
    public enum ReadyState { HAVE_NOTHING, HAVE_METADATA, HAVE_CURRENT_DATA, HAVE_FUTURE_DATA, HAVE_ENOUGH_DATA }

    /* Whose it is, set by the host that takes it */
    @Nullable
    private volatile CgMediaHost host;

    private static final int RATE = CgMediaSink.RATE, CHANNELS = CgMediaSink.CHANNELS;
    private static final int RING = RATE * 2;
    /** Sound ready before it starts, grown after each time it runs dry. */
    private static final int FIRST_TARGET = RATE / 10, MOST_TARGET = RATE * 3 / 2, ENOUGH = RATE * 2 / 5;
    /** As far ahead as it writes, so that a new rate is soon heard. */
    private static final int AHEAD = RATE / 2;
    /** What each packet queue reads ahead to; both may run over while the other still wants more, to the cap. */
    private static final int AUDIO_PACKETS = 256, VIDEO_PACKETS = 60, AUDIO_BYTES = 2 << 20, QUEUE_CAP = 48 << 20, QUEUE_FLOOR = 8 << 20;
    /** How many times as far ahead a network's packets are read: some 15 s, inside the same bytes. */
    private static final int FAR = 3;
    private static final int QUEUE_BUDGET = CgVar.integer("crystalgraphics.media.buffer", 192 << 20, QUEUE_FLOOR, 1 << 30,
            "Bytes of packets every open player may queue between them; no player queues less than 8 MB.").get();
    private static final AtomicInteger PLAYERS = new AtomicInteger();
    /** Unseen this long, a player gives back what it can make again. */
    private static final long IDLE_NANOS = 10_000_000_000L;
    private static final long UNSEEN_NANOS = 1_000_000_000L, MAX_PIXELS = 8192L * 4352;
    private static final long TIMEUPDATE_NANOS = 250_000_000L;

    /** The file once open, and what to close with it, which also unblocks a read in progress. */
    record Opened(CgDemuxer demuxer, @Nullable Closeable source, boolean far) {
        Opened(CgDemuxer demuxer, @Nullable Closeable source) {
            this(demuxer, source, false);
        }
    }

    /** Hands over what a release must close as soon as it has it, so a slow open can be cut short. */
    interface Opener {
        Opened open(Consumer<Closeable> bytes) throws IOException;

        /** As {@link #open(Consumer)}, a stream opening at {@code lines} tall, or as it chooses for 0. */
        default Opened open(Consumer<Closeable> bytes, int lines) throws IOException {
            return open(bytes);
        }

        /** A second reader to look through, apart from the one that plays: as small as the source offers. */
        default Opened openForPictures(Consumer<Closeable> bytes) throws IOException {
            return open(bytes);
        }
    }

    private final Opener opener;
    private final CgMediaSink sink;
    private final LongSupplier nanos;
    private final Executor events;
    private final Runnable wake;
    private final Executor pictures;
    private final List<Consumer<CgMediaEvent>> listeners = new CopyOnWriteArrayList<>();

    // All guarded by this, but for what one thread alone uses
    private volatile boolean released;
    private boolean disposed, demuxing, paused = true, ended, seeking, waiting, muted, loop;
    private boolean far;
    private float volume = 1;
    private double playbackRate = 1;
    private boolean pausesWithGame, gameHeld;
    private float sentGain;
    private final CgRateMap timeline = new CgRateMap();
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
    private int generation, decodeGeneration = -1;
    private volatile int demuxGeneration;
    private double seekTo;
    /** The last time told while the voice was not being mixed. */
    private double heldAt;
    private volatile boolean endOfFile;
    private final CgMediaPackets sound = new CgMediaPackets(), picture = new CgMediaPackets();
    private final ArrayDeque<CgDemuxer.Packet> spare = new ArrayDeque<>();
    @Nullable
    private volatile CgMediaVideo video;
    /** Nothing has drawn it lately: pictures are dropped until it has, then taken up at a keyframe. */
    private boolean needKey;
    private long lastSeen, lastChosen;
    private final CgMediaText text = new CgMediaText();
    private long cuesShown;
    private boolean resumeBySeek;
    /** Its decoders and output are given back until it is played or sought. */
    private boolean suspended;
    /** The seek under way is a resume's, which nobody asked for: it tells no seek events. */
    private boolean quietSeek;
    /** Where a step among decoded pictures went, with no seek; NaN otherwise. */
    private double steppedTo = Double.NaN;
    private boolean stepSeek;
    private List<CgMediaTrack> pictured = Collections.emptyList();
    @Nullable
    private CgMediaThumbnails thumbnails;
    /** The audio stream played, or being changed to; {@code decoderStream} is the one {@code decoder} reads. */
    private int audioStream = -1, decoderStream = -1;
    /** Opened by the demux thread for a change of track, taken at the next restart. */
    @Nullable
    private CgDemuxer.AudioDecoder nextDecoder;
    private List<CgMediaTrack> audio = List.of();

    /** Device pixels the picture is shown at, as last told; 0 for the video's own. */
    private volatile int shownWidth, shownHeight;
    private volatile float subtitleLift;
    // The drawing thread's
    @Nullable
    private volatile CgVideoTexture screen;
    private Consumer<CgVideoFrame> show;
    @Nullable
    private CgRecording into, own;
    private double videoRead, clockMedia;
    private long clockNanos;

    // The media thread's
    private final float[] pcm = new float[8192 * CHANNELS];
    private int pcmFrames, pcmAt;
    private long skipBefore;
    private boolean sentEnd, soundDone;
    @Nullable
    private CgDemuxer.Packet held;
    private CgPcmVoice voice;
    private boolean voiceStarted;
    /** Made the first time the rate is not 1. */
    @Nullable
    private CgTimeStretch stretch;
    @Nullable
    private float[] raw;
    private int target = FIRST_TARGET, starved;
    /** Frames written into the voice's ring. */
    private long written;
    private long timeupdateAt;
    private boolean canPlayThrough, loadedData;

    CgMediaPlayer(Opener opener, CgMediaSink sink, LongSupplier nanos, Executor events, Runnable wake,
                  Executor pictures) {
        PLAYERS.incrementAndGet();
        this.pictures = pictures;
        this.opener = opener;
        this.sink = sink;
        this.nanos = nanos;
        this.events = events;
        this.wake = wake;
    }

    private volatile int startingLines;

    /**
     * Before it opens: a stream of several qualities opens at its tallest one no taller than {@code lines} and keeps
     * it, as {@link #quality} would, without first opening another. 0 leaves it to the connection. Only a player that
     * has not opened yet hears it, such as one from {@link CgMedia#openOnPlay}.
     *
     * <pre>{@code
     * CgMediaPlayer player = CgMedia.openOnPlay(url);
     * player.startingQuality(480);
     * player.play();
     * }</pre>
     */
    public CgMediaPlayer startingQuality(int lines) {
        startingLines = Math.max(0, lines);
        return this;
    }

    /* Set for a player that opens nothing until it is asked to play or seek */
    private boolean deferred;

    /** Before {@link #startDemuxing}. */
    void deferOpening() {
        synchronized (this) {
            deferred = true;
        }
    }

    /** Whether it waits for {@link #play} or a seek before opening its source: nothing has been fetched. */
    public synchronized boolean deferred() {
        return deferred;
    }

    // -- commands ------------------------------------------------------------------------------------------------

    public CgMediaPlayer play() {
        synchronized (this) {
            if (released || error != null || !paused) return this;
            if (ended) seekLocked(0);
            else if (suspended) resumeLocked();
            else if (resumeBySeek) seekLocked(currentTime());
            paused = false;
            if (deferred) {
                deferred = false;
                notifyAll();   // the demux thread, at once rather than at its next look
            }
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

    /**
     * Gives back what a paused player can make again: its decoders, their surfaces, its voice and what it had queued.
     * The place, the tracks and the picture on screen are kept, and {@link #play}, a seek or {@link #resume} takes it up
     * there. False where it is playing, seeking or not yet loaded.
     *
     * <pre>{@code
     * if (hidden && player.paused()) player.suspend();   // play() undoes it
     * }</pre>
     */
    public boolean suspend() {
        synchronized (this) {
            if (suspended) return true;
            if (released || error != null || !paused || seeking || info == null) return false;
            seekTo = currentTime();
            steppedTo = Double.NaN;
            resumeBySeek = false;
            suspended = true;
        }
        wake.run();
        return true;
    }

    /** Makes a suspended player ready to play again, paused where it was; no seek is told. */
    void resume() {
        synchronized (this) {
            if (released || !suspended) return;
            resumeLocked();
        }
        wake.run();
    }

    /** Whether it has given its decoders back: {@link #suspend}. */
    public synchronized boolean suspended() {
        return suspended;
    }

    private void resumeLocked() {
        seekLocked(currentTime());
        quietSeek = true;
    }

    /* The media thread's, under the lock: the decoders are its own */
    private void giveBack() {
        if (voice != null) sink.stop(voice);
        voice = null;
        voiceStarted = false;
        if (decoder != null) decoder.close();
        if (nextDecoder != null) nextDecoder.close();
        decoder = nextDecoder = null;
        decoderStream = -1;   // opened again by the demux thread's change of track
        stretch = null;
        raw = null;
        if (held != null) held.close();
        held = null;
        for (CgDemuxer.Packet packet; (packet = sound.take()) != null; ) packet.close();
        for (CgDemuxer.Packet packet; (packet = picture.take()) != null; ) packet.close();
        for (CgDemuxer.Packet packet : spare) packet.close();
        spare.clear();
        if (video != null) {
            video.suspended = true;
            if (screen != null) video.trim(screen);
        }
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

    /**
     * Pauses and moves {@code frames} pictures on, or back where negative, as {@code .} and {@code ,} do in a video
     * player. Nothing for sound, or where the rate is unknown.
     *
     * <pre>{@code
     * player.step(1);    // the next picture
     * player.step(-1);
     * }</pre>
     */
    public CgMediaPlayer step(int frames) {
        synchronized (this) {
            double rate = frameRate();
            CgMediaVideo pictures = video;
            if (released || error != null || pictures == null || rate <= 0) return this;
            pause();
            // One at a time: a held key waits for the picture rather than cancelling the seek for it
            if (seeking && stepSeek) return this;
            long held = seeking ? -1 : pictures.stepBy(frames);
            // A quarter into the picture, so that steps add up exactly
            double into = 0.25 / rate;
            if (held >= 0) {
                steppedTo = held / 1e6 + into;
                // Sound and the queued packets are where they were
                resumeBySeek = true;
                ended = false;
                lastSeen = nanos.getAsLong();
                emit(CgMediaEvent.TIMEUPDATE);
            } else {
                long shown = pictures.shownAt();
                double at = seeking ? seekTo : !Double.isNaN(steppedTo) ? steppedTo : shown < 0 ? currentTime() : shown / 1e6 + into;
                double length = duration(), target = Math.max(0, at + frames / rate);
                seekLocked(Double.isNaN(length) ? target : Math.min(target, length));
                stepSeek = true;
            }
        }
        wake.run();
        return this;
    }

    /** Whether the seek under way is a step's, whose pictures are kept to step among. */
    synchronized boolean seekingForStep() {
        return stepSeek;
    }

    /** Pictures a second, averaged over the file; 0 before its metadata, for sound, or where it does not say. */
    public synchronized double frameRate() {
        return info == null ? 0 : info.frameRate();
    }

    public synchronized CgMediaPlayer loop(boolean on) {
        loop = on;
        return this;
    }

    /** Held while the game is paused, without being {@link #paused()}. Off unless asked. */
    public synchronized CgMediaPlayer pausesWithGame(boolean on) {
        pausesWithGame = on;
        return this;
    }

    /** 0.25 to 4, at the same pitch. */
    public CgMediaPlayer playbackRate(double times) {
        synchronized (this) {
            double next = Math.max(0.25, Math.min(4, times));
            if (next != playbackRate) {
                playbackRate = next;
                emit(CgMediaEvent.RATECHANGE);
            }
        }
        wake.run();
        return this;
    }

    public synchronized double playbackRate() {
        return playbackRate;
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
            PLAYERS.decrementAndGet();
            if (thumbnails != null) thumbnails.release();
            if (voice != null) sink.stop(voice);
            listeners.clear();
            close = source;
            notifyAll();
        }
        closeQuietly(close);
        wake.run();
        // Outside the lock: a host takes its own before a player's
        CgMediaHost mine = host;
        if (mine != null) mine.forget(this);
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
        if (!Double.isNaN(steppedTo)) return steppedTo;
        if (ended) return Double.isNaN(duration()) ? position() : duration();
        return seeking ? seekTo : position();
    }

    /**
     * Whether a seek to {@code seconds} would fetch nothing, so it can follow a pointer as it drags. True for what is
     * not streamed.
     *
     * <pre>{@code
     * if (!dragging || !player.seeking() && player.seeksAtOnce(at)) player.seek(at);
     * }</pre>
     */
    public synchronized boolean seeksAtOnce(double seconds) {
        return demuxer == null || demuxer.holds((long) (seconds * 1e6));
    }

    /* What the demuxer held last it was asked, and when: asked a few times a second, not each redraw */
    private long heldUntil, heldAsked;

    /**
     * How far from the start is ready, in seconds: what a stream has fetched past where it is, else what is decoded.
     */
    public synchronized double buffered() {
        double at = currentTime();
        double ahead = voice == null || seeking ? 0 : voice.ring().queued() / (double) RATE * playbackRate;
        double to = at + ahead;
        if (demuxer != null) {
            long now = nanos.getAsLong();
            if (heldAsked == 0 || now - heldAsked > 200_000_000L) {
                heldUntil = demuxer.heldUntil((long) (at * 1e6));
                heldAsked = now;
            }
            to = Math.max(to, heldUntil / 1e6);
        }
        return Double.isNaN(duration()) ? to : Math.min(duration(), to);
    }

    public synchronized boolean hasAudio() {
        return audioStream >= 0;
    }

    // -- tracks --------------------------------------------------------------------------------------------------

    /** The file's audio tracks; empty before its metadata. */
    /** The picture's track, for what it says about it ({@code codec()}): empty for sound alone or until metadata. */
    public synchronized List<CgMediaTrack> videoTracks() {
        return pictured;
    }

    /** 0, or -1 with no picture: there is nothing to choose between. */
    public synchronized int videoTrack() {
        return pictured.isEmpty() ? -1 : 0;
    }

    /**
     * The picture on screen as pixels, converted off-thread; fails where none has been drawn yet. Delivered on this
     * thread's job loop.
     *
     * <pre>{@code
     * player.snapshot().then(picture -> CgClipboard.write(CgClipboard.BITMAP, picture.bitmap()))
     *         .onError(e -> toast("Nothing to copy"));
     * }</pre>
     */
    public CgReply<CgMediaPicture> snapshot() {
        CgMediaVideo frames = video;
        CgVideoFrame shown = frames == null ? null : frames.copyShown();
        return CgJob.run(() -> {
            if (shown == null) throw new IllegalStateException("no picture has shown yet");
            int width = shown.width(), height = shown.height();
            return new CgMediaPicture(width, height, CgVideoPixels.rgba(shown, width, height));
        });
    }

    /**
     * A seek bar's hover pictures: the same object each time, released with the player. Ask once {@code duration()} is
     * known; before that it is made again.
     */
    public synchronized CgMediaThumbnails thumbnails() {
        if (thumbnails != null) return thumbnails;
        CgMediaThumbnails made = new CgMediaThumbnails(opener, duration(),
                demuxer != null && !demuxer.cheapSeeks());
        if (released) made.release();
        if (duration() > 0 || released) thumbnails = made;
        return made;
    }

    public synchronized List<CgMediaTrack> audioTracks() {
        return audio;
    }

    /** Which of {@link #audioTracks} plays, -1 for none. */
    public synchronized int audioTrack() {
        for (int i = 0; i < audio.size(); i++) if (audio.get(i).stream() == audioStream) return i;
        return -1;
    }

    /** Plays another of {@link #audioTracks}, from where it is. */
    public CgMediaPlayer audioTrack(int index) {
        synchronized (this) {
            if (released || error != null || index < 0 || index >= audio.size()) return this;
            int stream = audio.get(index).stream();
            if (stream == audioStream) return this;
            double at = currentTime();
            audioStream = stream;
            seekLocked(at);
        }
        wake.run();
        return this;
    }

    /**
     * The qualities a stream is offered in, the lowest first, for a menu; empty for a file, or where there is one.
     *
     * <pre>{@code
     * menu.item("Auto", () -> player.quality(-1));
     * for (int i = 0; i < player.qualities().size(); i++) {
     *     int index = i;
     *     menu.item(player.qualities().get(i).height() + "p", () -> player.quality(index));
     * }
     * }</pre>
     */
    public synchronized List<CgMediaQuality> qualities() {
        return demuxer == null ? List.of() : demuxer.qualities();
    }

    /** Which of {@link #qualities} is kept, -1 for Auto: the connection decides. */
    public synchronized int quality() {
        return demuxer == null ? -1 : demuxer.quality();
    }

    /** Which of {@link #qualities} is being fetched; it is seen once what was fetched before it has played. */
    public synchronized int playingQuality() {
        return demuxer == null ? -1 : demuxer.playingQuality();
    }

    /**
     * How fast a stream has been arriving, in bits a second, as Auto quality goes by it; 0 for a file, and before
     * anything has arrived.
     */
    public synchronized long connectionSpeed() {
        return demuxer == null ? 0 : demuxer.connectionSpeed();
    }

    /** Keeps one of {@link #qualities}, fetching again from where it is; -1 returns to Auto from the next segment. */
    public CgMediaPlayer quality(int index) {
        synchronized (this) {
            if (released || error != null || demuxer == null || index == demuxer.quality()) return this;
            demuxer.quality(index);
            boolean live = info.duration() < 0;
            if (!live && index >= 0 && index != demuxer.playingQuality()) seekLocked(currentTime());
        }
        wake.run();
        return this;
    }

    /**
     * The file's text tracks, then those added. None shows until asked. An ASS track is drawn into the video's
     * picture by libass, styled as written, and has no {@link #activeCues}.
     *
     * <pre>{@code
     * player.on(CgMediaEvent.CUECHANGE, () -> caption.text(join(player.activeCues())));
     * player.addTextTrack("https://example.com/en.vtt", "en", "English");
     * player.textTrack(0);
     * }</pre>
     */
    public synchronized List<CgMediaTrack> textTracks() {
        return text.tracks();
    }

    /** Which of {@link #textTracks} shows, -1 for none. */
    public synchronized int textTrack() {
        return text.showing();
    }

    public synchronized CgMediaPlayer textTrack(int index) {
        CgMediaAss before = text.ass();
        text.show(index);
        CgMediaAss ass = text.ass();
        if (ass != null && ass != before) {
            // Its fonts are read off this thread; a paused picture is drawn again once they are
            CgJob.executor(CgJobLane.BACKGROUND).execute(() -> {
                ass.start();
                emit(CgMediaEvent.CUECHANGE);
            });
        }
        cuesChanged();
        Callable<byte[]> unread = text.reading(index);
        if (unread != null) {
            CgJob.executor(CgJobLane.BACKGROUND).execute(() -> readTrack(index, unread));
        }
        return this;
    }

    private void readTrack(int index, Callable<byte[]> unread) {
        List<CgTextCue> cues = null;
        try {
            cues = CgSubtitles.parse(unread.call());
        } catch (Exception e) {
            LOG.warn("No subtitles for that track: {}", e.toString());
        }
        synchronized (this) {
            if (released) return;
            text.read(index, cues, unread);
            cuesShown = -1;
            cuesChanged();
        }
    }

    /**
     * Adds a WebVTT or SubRip text track that is listed at once and read only when first shown: for many to choose
     * from, such as a site's captions in every language.
     *
     * <pre>{@code
     * player.addTextTrackOnDemand(() -> download(address), "en", "English");
     * }</pre>
     */
    public synchronized CgMediaPlayer addTextTrackOnDemand(Callable<byte[]> file, String language, String label) {
        text.add(new CgMediaTrack(-1, CgMediaTrack.Kind.TEXT, "", language, label, false), file);
        cuesShown = -1;
        cuesChanged();
        return this;
    }

    /**
     * Adds a WebVTT, SubRip or ASS file as a text track, once it is read: it appears in {@link #textTracks} with a
     * {@link CgMediaEvent#CUECHANGE}. A file that will not read adds nothing.
     */
    public CgMediaPlayer addTextTrack(String url, String language, String label) {
        return addTextTrack(() -> CgByteSource.open(url), language, label);
    }

    /** As {@link #addTextTrack(String, String, String)}, for an address a server's UI names. */
    public CgMediaPlayer addTextTrackFromServer(String url, String language, String label) {
        return addTextTrack(() -> CgByteSource.openFromServer(url), language, label);
    }

    /** A text track from a file already in memory. */
    public synchronized CgMediaPlayer addTextTrack(byte[] file, String language, String label) {
        boolean styled = CgMediaText.isAss(file);
        CgMediaTrack track = new CgMediaTrack(-1, CgMediaTrack.Kind.TEXT, styled ? "ass" : "", language, label, false);
        if (styled) text.add(track, file);
        else text.add(track, CgSubtitles.parse(file));
        // The list of tracks changed, whatever shows
        cuesShown = -1;
        cuesChanged();
        return this;
    }

    private CgMediaPlayer addTextTrack(CgMedia.Opener opener, String language, String label) {
        CgJob.executor(CgJobLane.BACKGROUND).execute(() -> {
            try (CgByteSource from = opener.open()) {
                byte[] file = CgMediaText.read(from);
                if (!released) addTextTrack(file, language, label);
            } catch (IOException | RuntimeException e) {
                LOG.warn("No subtitles from {}: {}", label, e.toString());
            }
        });
        return this;
    }

    /** The shown track's cues at {@link #currentTime}, earliest first. */
    public synchronized List<CgTextCue> activeCues() {
        List<CgTextCue> cues = new ArrayList<>();
        text.active(currentTime(), cues);
        return cues;
    }

    /** The shown ASS track's renderer, or null. */
    CgMediaAss ass() {
        return text.ass();
    }

    private void cuesChanged() {
        long now = text.active(currentTime(), null);
        if (now == cuesShown) return;
        cuesShown = now;
        emit(CgMediaEvent.CUECHANGE);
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
        int asked = -1;
        try {
            CgDemuxer file;
            CgDemuxer.Packet packet;
            int mine;
            double to;
            boolean step;
            long at = 0;
            synchronized (this) {
                if (released || error != null || deferred || suspended) return false;
                file = demuxer;
                mine = asked = generation;
                to = seekTo;
                step = stepSeek;
                if (file != null) at = (long) (position() * 1e6);
                if (file != null && demuxGeneration == mine) {
                    if (!wantsPackets()) return false;
                }
                packet = spare.poll();
            }
            if (file == null) {
                open();
                return true;
            }
            if (demuxGeneration != mine) {
                changeTrack(file);
                // A file just opened is already at its start
                if (demuxGeneration >= 0 || to > 0) {
                    if (step) file.seekPrecisely((long) (to * 1e6));
                    else file.seek((long) (to * 1e6));
                }
                synchronized (this) {
                    demuxGeneration = mine;
                    endOfFile = false;
                    if (packet != null) spare.add(packet);
                }
                wake.run();
                return true;
            }
            file.playingAt(at);
            if (packet == null) packet = file.packet();
            boolean read = file.read(packet);
            synchronized (this) {
                if (!read) endOfFile = generation == mine;
                if (read && generation == mine) route(packet);
                else spare.add(packet);
            }
            wake.run();
            return true;
        } catch (IOException e) {
            if (soughtSince(asked)) return true;
            if (!released) fail(demuxer == null ? CgMediaError.Code.SRC_NOT_SUPPORTED : CgMediaError.Code.NETWORK,
                    e.getMessage());
        } catch (RuntimeException | UnsatisfiedLinkError e) {
            if (soughtSince(asked)) return true;
            if (!released) fail(CgMediaError.Code.SRC_NOT_SUPPORTED, e.toString());
        }
        return false;
    }

    /* A read a seek cut short failed for nothing wrong with the media */
    private synchronized boolean soughtSince(int asked) {
        return !released && demuxer != null && asked != generation;
    }

    /** Opens the decoder a change of audio track asked for: the demuxer is this thread's. */
    private void changeTrack(CgDemuxer file) {
        int wanted;
        synchronized (this) {
            wanted = audioStream;
            if (wanted == decoderStream) return;
        }
        try {
            CgDemuxer.AudioDecoder next = file.audio(wanted, RATE, CHANNELS);
            synchronized (this) {
                if (nextDecoder != null) nextDecoder.close();
                nextDecoder = next;
                decoderStream = wanted;
            }
        } catch (IOException e) {
            LOG.warn("That audio track will not play: {}", e.getMessage());
            synchronized (this) {
                audioStream = decoderStream;
            }
        }
    }

    /** Chromium's count: three threads for each 1080p of pixels and at least two, at most half the cores. */
    static int decodeThreads(int width, int height, int cores) {
        long wanted = width * (long) height * 3 / (1920 * 1080);
        return (int) Math.max(1, Math.min(Math.max(2, wanted), cores / 2));
    }

    private void open() throws IOException {
        Opened opened = opener.open(this::opening, startingLines);
        CgDemuxer.AudioDecoder sounds = opened.demuxer().audio(RATE, CHANNELS);
        CgDemuxer.VideoDecoder images = null;
        int threads = 1;
        try {
            CgDemuxer.Info file = opened.demuxer().info();
            threads = decodeThreads(file.width(), file.height(), Runtime.getRuntime().availableProcessors());
            images = opened.demuxer().video(threads, MAX_PIXELS);
        } catch (IOException e) {
            // H.265 where no device decodes it: the sound still plays, as a browser does
            if (sounds == null) throw e;
            LOG.warn("The picture will not play: {}", e.getMessage());
        }
        synchronized (this) {
            demuxer = opened.demuxer();
            source = opened.source();
            far = opened.far();
            decoder = sounds;
            if (images != null) {
                int count = threads;
                video = new CgMediaVideo(this, images, () -> opened.demuxer().video(count, MAX_PIXELS), pictures);
            }
            lastSeen = nanos.getAsLong();
            info = demuxer.info();
            audioStream = decoderStream = info.audioTrack();
            List<CgMediaTrack> heard = new ArrayList<>(), seen = new ArrayList<>(1);
            for (CgMediaTrack track : demuxer.tracks()) {
                if (track.kind() == CgMediaTrack.Kind.AUDIO) heard.add(track);
                else if (track.kind() != CgMediaTrack.Kind.TEXT) seen.add(track);
                else if (track.codec().equals("ass")) text.add(track, demuxer.codecData(track.stream()), demuxer::fonts);
                else text.add(track);
            }
            pictured = Collections.unmodifiableList(seen);
            audio = Collections.unmodifiableList(heard);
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

    private boolean wantsPackets() {
        int cap = Math.max(QUEUE_FLOOR, Math.min(QUEUE_CAP, QUEUE_BUDGET / Math.max(1, PLAYERS.get())));
        if (endOfFile || sound.bytes() + picture.bytes() >= cap) return false;
        boolean audio = audioStream >= 0;
        int ahead = far && (demuxer == null || !demuxer.buffersAhead()) ? FAR : 1;
        if (audio && sound.size() < AUDIO_PACKETS * ahead && sound.bytes() < (long) AUDIO_BYTES * ahead) return true;
        if (video == null) return false;
        // Unseen with no sound, packets are read at the clock's pace, to be dropped
        if (unseen()) return !audio && videoRead < currentTime() + 1;
        return picture.size() < VIDEO_PACKETS * ahead;
    }

    private void route(CgDemuxer.Packet packet) {
        if (audioStream >= 0 && packet.track() == audioStream) {
            sound.add(packet);
            return;
        }
        // Every text track is read as it comes, so that one turned on mid-way has its words
        if (text.takes(packet.track())) text.packet(packet.track(), packet.time(), packet.duration(), packet.bytes());
        if (video != null && packet.track() == info.videoTrack()) {
            if (audioStream < 0) videoRead += 1.0 / 30;
            if (unseen()) needKey = true;
            else if (!needKey || packet.key()) {
                needKey = false;
                picture.add(packet);
                return;
            }
        }
        spare.add(packet);
    }

    private boolean unseen() {
        return !paused && nanos.getAsLong() - lastSeen > UNSEEN_NANOS;
    }

    // -- the video job's -----------------------------------------------------------------------------------------

    /** A new seek is taken up once the demuxer is there. Takes no lock: {@link CgMediaVideo} asks under its own. */
    int videoGeneration() {
        return demuxGeneration;
    }

    boolean videoStopped() {
        return released || error() != null;
    }

    /** Where the last seek went, in microseconds. */
    synchronized long videoFrom() {
        return (long) (seekTo * 1e6);
    }

    /** Media time, in microseconds, before which a picture just decoded is already late. */
    synchronized long lateBefore(double slack) {
        return paused || seeking ? Long.MIN_VALUE : (long) ((position() - slack) * 1e6);
    }

    synchronized boolean hasVideoPacket() {
        return picture.size() > 0 || endOfFile;
    }

    boolean atEndOfFile() {
        return endOfFile;
    }

    synchronized CgDemuxer.Packet takeVideoPacket() {
        CgDemuxer.Packet packet = picture.take();
        notifyAll();
        return packet;
    }

    synchronized void recycle(CgDemuxer.Packet packet) {
        spare.add(packet);
    }

    void wake() {
        wake.run();
    }

    // -- the drawing thread --------------------------------------------------------------------------------------

    /**
     * Shows this redraw's picture to {@code show}, which copies it before returning; false where there is none yet.
     * Drawing it is also what keeps its pictures decoding.
     */
    boolean picture(Consumer<CgVideoFrame> show) {
        CgMediaVideo frames;
        long now, interval, media;
        boolean moving;
        double rate;
        synchronized (this) {
            frames = video;
            if (frames == null || released) return false;
            now = lastSeen = nanos.getAsLong();
            if (video.suspended && !suspended) {
                if (resumeBySeek) seekLocked(currentTime());
                video.suspended = false;
                wake.run();
            }
            // Asked twice in one redraw, it answers the same frame
            interval = lastChosen == 0 ? 16_666_667 : Math.max(2_000_000, Math.min(50_000_000, now - lastChosen));
            moving = !paused && !waiting && !seeking && !ended && !gameHeld && now - lastChosen >= 2_000_000;
            lastChosen = now;
            media = (long) (clock(now) * 1e6);
            rate = playbackRate;
        }
        boolean shown = frames.choose(now / 1000, interval / 1000, media, rate, moving, show);
        wake.run();
        return shown;
    }

    /**
     * The picture for this redraw, or null before there is one and for sound, with its upload recorded into
     * {@code into}: draw it after that. Any recording thread, one at a time; asking is what keeps pictures decoding,
     * and the last one stays while paused or seeking.
     *
     * <pre>{@code
     * ctx.passes(recording -> picture = player.frame(recording));   // CrystalGUI, in a paint
     * if (picture != null) ctx.canvas().image(picture, x, y, w, h);
     * }</pre>
     */
    @Nullable
    public CgTexture frame(CgRecording into) {
        return frame(into, 0, 0);
    }

    /**
     * {@link #frame(CgRecording)} for a picture shown {@code width} by {@code height} device pixels: ASS subtitles
     * are drawn at that size where it is larger than the video, and the texture is that size while a track shows.
     * Zero for the video's own.
     */
    @Nullable
    public CgTexture frame(CgRecording into, int width, int height) {
        if (video == null || released) return null;
        shownWidth = width;
        shownHeight = height;
        if (screen == null) {
            screen = new CgVideoTexture();
            show = frame -> screen.show(frame, this.into);
        }
        this.into = into;
        video.staging = true;
        picture(show);
        this.into = null;
        return screen.texture();
    }

    /**
     * Draws the ASS lines a script leaves at the bottom higher up, clear of controls over the picture: the share of the
     * picture's height they cover, 0 where nothing does. Signs a script places itself stay put.
     *
     * <pre>{@code
     * player.subtitleLift(barShown ? barOverPicture / pictureHeight : 0);   // before frame(), each redraw
     * }</pre>
     *
     * <p>WebVTT and SubRip are the view's to move: it lays {@link #activeCues} out.</p>
     */
    public void subtitleLift(float fraction) {
        subtitleLift = Math.max(0, Math.min(1, fraction));
    }

    public float subtitleLift() {
        return subtitleLift;
    }

    int shownWidth() {
        return shownWidth;
    }

    int shownHeight() {
        return shownHeight;
    }

    /** {@link #frame(CgRecording)} drawn at once: the render thread, inside a frame and outside any recording. */
    @Nullable
    public CgTexture frame() {
        if (own == null) own = new CgRecording();
        own.reset();
        CgTexture picture = frame(own);
        CgRenderer.executeNow(own);
        return picture;
    }

    /** Whether the GPU decoded the last picture; false before the first. */
    public boolean hardwareDecoding() {
        CgMediaVideo frames = video;
        return frames != null && frames.onGpu;
    }

    /**
     * The film's colours, as its transfer and primaries: {@code "bt709 / bt709"}, {@code "pq / bt2020"}. Empty before
     * the first picture, or where the file says neither.
     */
    public String colourSpace() {
        CgMediaVideo frames = video;
        if (frames == null) return "";
        String transfer = switch (frames.transfer) {
            case 1, 6, 14, 15 -> "bt709";
            case 13 -> "srgb";
            case 16 -> "pq";
            case 18 -> "hlg";
            default -> "";
        };
        String primaries = switch (frames.primaries) {
            case 1 -> "bt709";
            case 5, 6, 7 -> "bt601";
            case 9 -> "bt2020";
            case 11, 12 -> "p3";
            default -> "";
        };
        if (transfer.isEmpty() && primaries.isEmpty()) return "";
        return (transfer.isEmpty() ? "unstated" : transfer) + " / " + (primaries.isEmpty() ? "unstated" : primaries);
    }

    /** Pictures that came too late to be shown. */
    public long droppedFrames() {
        CgMediaVideo frames = video;
        return frames == null ? 0 : frames.dropped();
    }

    /** {@link #position()} between the output's steps: it runs with the wall clock and is drawn towards it. */
    private double clock(long now) {
        double target = currentTime();
        double predicted = clockMedia + (now - clockNanos) / 1e9 * playbackRate;
        if (paused || waiting || seeking || ended || gameHeld || Math.abs(target - predicted) > 0.05) predicted = target;
        else predicted += (target - predicted) * 0.1;
        clockMedia = predicted;
        clockNanos = now;
        return predicted;
    }

    // -- the media thread ----------------------------------------------------------------------------------------

    /** Decodes some sound into the ring; false when there is no room or nothing to decode. */
    boolean decodeStep() {
        boolean idle;
        synchronized (this) {
            if (released || error != null || info == null) return false;
            idle = suspended;
            if (idle) {
                giveBack();
            } else {
                if (demuxGeneration != generation) return false;
                if (decodeGeneration != generation) restart();
            }
        }
        // The video's job closes its decoder
        if (idle) return video != null && video.pump();
        CgMediaVideo frames = video;
        boolean pumped = frames != null && frames.pump();
        if (stretch == null && playbackRate() != 1) {
            stretch = new CgTimeStretch();
            raw = new float[pcm.length];
        }
        CgPcmRing ring = voice.ring();
        if (ring.ended()) return pumped;
        try {
            if (pcmAt < pcmFrames) return write(ring) || pumped;
            if (stretch != null && stretched(ring)) return true;
            if (decoder == null || soundDone) return silence() || pumped;
            if (stretch != null && stretch.writable() < raw.length / CHANNELS) return pumped;
            float[] into = stretch == null ? pcm : raw;
            int count = decoder.decode(into);
            if (count > 0) {
                int from = skipped(decoder.time(), count);
                if (stretch == null) {
                    pcmFrames = count;
                    pcmAt = from;
                    write(ring);
                } else {
                    stretch.write(raw, from, count - from);
                }
                return true;   // though a seek may have dropped all of it
            }
            if (count < 0) {
                // A track shorter than the pictures goes on as silence
                if (video != null && info.duration() >= 0 && writtenTo() < endSample()) soundDone = true;
                else end(ring);
                return true;
            }
            return feed() || pumped;
        } catch (IOException e) {
            fail(CgMediaError.Code.DECODE, e.getMessage());
            return false;
        }
    }

    /** A hop at the current rate, if the stretcher holds enough. */
    private boolean stretched(CgPcmRing ring) {
        double rate;
        synchronized (this) {
            rate = playbackRate;
            if (rate != timeline.rate()) timeline.change(written / (double) RATE, rate);
        }
        if (!stretch.hop(pcm, rate)) return false;
        pcmFrames = CgTimeStretch.HOP;
        pcmAt = 0;
        write(ring);
        return true;
    }

    /** No more sound: the ring ends once the stretcher has given up what it holds. */
    private void end(CgPcmRing ring) {
        if (stretch == null) {
            ring.end();
            return;
        }
        stretch.finish();
        if (!stretched(ring)) ring.end();
    }

    /** The media sample written up to. */
    private synchronized long writtenTo() {
        return (long) (timeline.media(written / (double) RATE) * RATE);
    }

    /** A new ring and voice for where a seek, or the start, goes. */
    private void restart() {
        decodeGeneration = generation;
        if (voice != null) sink.stop(voice);
        if (nextDecoder != null) {
            if (decoder != null) decoder.close();
            decoder = nextDecoder;
            nextDecoder = null;
        }
        if (decoder != null) decoder.flush();
        if (held != null) spare.add(held);
        held = null;
        voice = new CgPcmVoice(new CgPcmRing(CHANNELS, RING), RATE, RATE, 1);
        voiceStarted = false;
        timeline.reset(seekTo, 1);
        if (stretch != null) stretch.reset();
        skipBefore = (long) (seekTo * 1e6);
        written = 0;
        pcmAt = pcmFrames = 0;
        sentEnd = soundDone = canPlayThrough = false;
        starved = 0;
    }

    /** Sound before where a seek asked for is decoded and dropped. */
    private int skipped(long time, int frames) {
        if (time == Long.MIN_VALUE || time >= skipBefore) return 0;
        return (int) Math.min(frames, (skipBefore - time) * RATE / 1_000_000);
    }

    private boolean write(CgPcmRing ring) {
        int wrote = 0;
        while (pcmAt < pcmFrames) {
            int n = Math.min(Math.min(pcmFrames - pcmAt, ring.writable()), Math.max(AHEAD, target + AHEAD / 2) - ring.queued());
            if (n <= 0) break;
            System.arraycopy(pcm, pcmAt * CHANNELS, ring.data(), ring.writeAt() * CHANNELS, n * CHANNELS);
            ring.wrote(n);
            pcmAt += n;
            wrote += n;
        }
        written += wrote;
        return wrote > 0;
    }

    private long endSample() {
        return info.duration() < 0 ? Long.MAX_VALUE : info.duration() * RATE / 1_000_000;
    }

    /** A file with no sound plays silence, which is its clock; never far ahead of pictures that are being watched. */
    private boolean silence() {
        long end = endSample();
        long at = writtenTo();
        if (at >= end) {
            end(voice.ring());
            return true;
        }
        CgMediaVideo frames = video;
        long limit = end;
        if (frames != null && !unseen() && frames.decodedUpTo() != Long.MAX_VALUE) {
            limit = Math.min(end, frames.decodedUpTo() * RATE / 1_000_000 + RATE / 4);
        }
        float[] into = stretch == null ? pcm : raw;
        int room = stretch == null ? pcm.length / CHANNELS : Math.min(raw.length / CHANNELS, stretch.writable());
        int quiet = (int) Math.max(0, Math.min(room, limit - at));
        if (quiet == 0) return false;
        Arrays.fill(into, 0, quiet * CHANNELS, 0);
        if (stretch != null) {
            stretch.write(raw, 0, quiet);
            return true;
        }
        pcmFrames = quiet;
        pcmAt = 0;
        return write(voice.ring());
    }

    private boolean feed() throws IOException {
        CgDemuxer.Packet packet = held;
        boolean last = false;
        if (packet == null) {
            synchronized (this) {
                packet = sound.take();
                if (packet == null) last = endOfFile && !sentEnd;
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
            dispose = released && !demuxing && !disposed && (video == null || video.idle());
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
        cuesChanged();
        if (video != null && !video.suspended && !seeking && nanos.getAsLong() - lastSeen > IDLE_NANOS) {
            video.suspended = true;
            // Paused, the queued packets start mid-way through a group: coming back is a seek to where it is
            resumeBySeek = paused;
            if (screen != null) video.trim(screen);
        }
        boolean held = pausesWithGame && CgMedia.gamePaused();
        if (held != gameHeld) {
            gameHeld = held;
            voice.hold(held || paused || waiting || seeking);
        }
        if (voiceStarted && gain() != sentGain) sink.gain(voice, sentGain = gain());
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
        // Silence goes only a little past the pictures decoded, which wait on this clock: a target grown by stalls
        // could never be reached
        int wanted = decoder == null || soundDone ? FIRST_TARGET : target;
        boolean ready = (all || queued >= wanted) && (video == null || unseen() || video.ready());
        if (ready && (state.compareTo(ReadyState.HAVE_FUTURE_DATA) < 0 || seeking)) {
            state = ReadyState.HAVE_FUTURE_DATA;
            waiting = false;
            if (seeking) {
                seeking = false;
                if (!quietSeek) {
                    emit(CgMediaEvent.TIMEUPDATE);
                    emit(CgMediaEvent.SEEKED);
                }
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
        if (paused || gameHeld) return;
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
        voice.hold(gameHeld);
        if (!voiceStarted) {
            voiceStarted = true;
            sink.play(voice, sentGain = gain());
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
        heldAt = 0;
        seekTo = seconds;
        heldAsked = 0;
        deferred = false;
        steppedTo = Double.NaN;
        stepSeek = false;
        generation++;
        // A stream's fetch for where it was is a second or more the new place would wait for
        if (demuxer != null) demuxer.interrupt();
        ended = false;
        seeking = true;
        waiting = false;
        resumeBySeek = false;
        boolean quiet = suspended;
        suspended = false;
        quietSeek = false;
        if (video != null) video.suspended = false;
        endOfFile = false;
        if (state.compareTo(ReadyState.HAVE_METADATA) > 0) state = ReadyState.HAVE_METADATA;
        if (voice != null) voice.hold(true);
        for (CgDemuxer.Packet packet; (packet = sound.take()) != null; ) spare.add(packet);
        for (CgDemuxer.Packet packet; (packet = picture.take()) != null; ) spare.add(packet);
        needKey = false;
        videoRead = seconds;
        lastSeen = nanos.getAsLong();
        // A resume is not a seek to anybody listening
        if (!quiet) emit(CgMediaEvent.SEEKING);
        notifyAll();
    }

    private double position() {
        if (suspended || voice == null || decodeGeneration != generation) return seekTo;
        boolean held = paused || waiting || gameHeld;
        double played = voice.played() - (held ? 0 : sink.latency());
        double at = timeline.media(Math.max(0, played));
        // A held time counts what the device still had to play, so taking the delay off again must not step back
        // over it: a caption from before the pause would show for a frame. A loop goes back by far more
        if (held) heldAt = at;
        else if (at < heldAt && heldAt - at < 1) at = heldAt;
        double length = duration();
        return Double.isNaN(length) ? at : Math.min(at, length);
    }

    @Nullable
    CgMediaHost host() {
        return host;
    }

    void host(CgMediaHost to) {
        host = to;
        wake.run();
    }

    /** Playing with sound its own settings let be heard, whatever its host does. */
    synchronized boolean audible() {
        return !released && !paused && !muted && volume > 0 && audioStream >= 0;
    }

    private float gain() {
        CgMediaHost mine = host;
        return muted ? 0 : volume * CgSoundClass.MEDIA.volume() * (mine == null ? 1 : mine.level());
    }

    private void regain() {
        if (voiceStarted) sink.gain(voice, sentGain = gain());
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
            for (CgDemuxer.Packet packet; (packet = sound.take()) != null; ) packet.close();
            for (CgDemuxer.Packet packet; (packet = picture.take()) != null; ) packet.close();
            for (CgDemuxer.Packet packet : spare) packet.close();
            spare.clear();
        }
        if (decoder != null) decoder.close();
        if (nextDecoder != null) nextDecoder.close();
        if (video != null) video.close();
        synchronized (this) {
            text.close();
        }
        if (screen != null) screen.release();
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
