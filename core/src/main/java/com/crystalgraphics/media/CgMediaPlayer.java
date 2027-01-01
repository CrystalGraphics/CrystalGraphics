package com.crystalgraphics.media;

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
import java.util.List;
import java.util.Objects;
import java.util.Map;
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

    private static final int RATE = CgMediaSink.RATE;
    private static final int ENOUGH = RATE * 2 / 5;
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
    private ReadyState state = ReadyState.HAVE_NOTHING;
    @Nullable
    private CgMediaError error;
    @Nullable
    private CgDemuxer demuxer;
    @Nullable
    private Closeable source;
    private final CgMediaAudio output;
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
    /** When {@link #updatePicture} last chose: while it does, a draw redraws its choice. */
    private long updatedAt = Long.MIN_VALUE / 2;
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
    private boolean soundRecovered;
    private List<CgMediaTrack> unsupported = Collections.emptyList();
    /** Opened by the demux thread for a change of track, taken at the next restart. */
    @Nullable
    private CgDemuxer.AudioDecoder nextDecoder;
    private List<CgMediaTrack> audio = List.of();

    /** Device pixels the picture is shown at, as last told; 0 for the video's own. */
    private volatile int shownWidth, shownHeight;
    private volatile float subtitleLift;
    // Held while a frame is drawn: one drawing thread at a time
    private final Object drawing = new Object();
    @Nullable
    private volatile CgVideoTexture screen;
    private volatile boolean mipmapped;
    private double repeatFrom = Double.NaN, repeatTo = Double.NaN;
    private volatile double subtitleDelay;
    @Nullable
    private volatile Runnable eachUpdate;
    private float fade = 1;
    /* Gapless: what this started after, and what waits for this one's end */
    @Nullable
    private volatile CgMediaPlayer follows, follower;
    private Consumer<CgVideoFrame> show;
    @Nullable
    private CgRecording into, own;
    private double videoRead, clockMedia;
    private long clockNanos;

    // The media thread's
    private long timeupdateAt;
    private boolean canPlayThrough, loadedData;

    CgMediaPlayer(Opener opener, CgMediaSink sink, LongSupplier nanos, Executor events, Runnable wake,
                  Executor pictures) {
        PLAYERS.incrementAndGet();
        this.pictures = pictures;
        this.opener = opener;
        this.sink = sink;
        this.output = new CgMediaAudio(this, sink);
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
    private String called = "", by = "", face = "", still = "";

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
        output.hold(true);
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
        output.release();
        if (nextDecoder != null) nextDecoder.close();
        nextDecoder = null;
        decoderStream = -1;   // opened again by the demux thread's change of track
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
            output.stop();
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
        double ahead = !output.ready() || seeking ? 0 : output.queued() / (double) RATE * playbackRate;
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
     * player.snapshot().then(picture -> CgClipboard.write(Collections.singletonMap(CgClipboard.BITMAP, picture.bitmap())))
     *         .onError(e -> toast("Nothing to copy"));
     * }</pre>
     */
    public CgReply<CgMediaPicture> snapshot() {
        CgMediaVideo frames = video;
        CgVideoFrame shown = frames == null ? null : frames.copyShown();
        return CgJob.run(() -> {
            if (shown == null) throw new IllegalStateException("no picture has shown yet");
            int width = shown.displayWidth(), height = shown.displayHeight();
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

    /**
     * What the file holds that will not play, for saying why something is missing: a codec the engine has no decoder
     * for. The rest of the file plays; where nothing would, the player raises {@code error} instead.
     *
     * <pre>{@code
     * for (CgMediaTrack track : player.unsupportedTracks()) note(track.kind() + " " + track.codec() + " is not played");
     * }</pre>
     */
    public synchronized List<CgMediaTrack> unsupportedTracks() {
        return unsupported;
    }

    /** The file's chapters, in order; empty where it has none. */
    public synchronized List<CgMediaChapter> chapters() {
        return demuxer == null || released ? Collections.emptyList() : demuxer.chapters();
    }

    /**
     * What the file says of itself: {@code title}, {@code artist}, {@code album}, {@code album_artist}, {@code composer},
     * {@code genre}, {@code date}, {@code track}, {@code disc}, {@code comment}, those it has.
     */
    public synchronized Map<String, String> tags() {
        return demuxer == null || released ? Collections.emptyMap() : demuxer.tags();
    }

    /** The cover a sound file carries, as the picture file it is (PNG or JPEG); null where it has none. */
    @Nullable
    public synchronized byte[] artwork() {
        return demuxer == null || released ? null : demuxer.artwork();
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
        text.active(currentTime() - subtitleDelay, cues);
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

    /** The file's title tag, else the name {@link #title(String)} gave it; empty with neither. */
    public synchronized String title() {
        String own = info == null ? "" : info.title();
        return own == null || own.isEmpty() ? called : own;
    }

    /**
     * What to call it where the file says nothing, as a page knows a stream's name.
     *
     * <pre>{@code
     * player.title("Big Buck Bunny");
     * }</pre>
     */
    public synchronized CgMediaPlayer title(String name) {
        called = Objects.requireNonNull(name, "name");
        return this;
    }

    /** Who made it, as {@link #author(String)} gave it; empty until then. */
    public synchronized String author() {
        return by;
    }

    /**
     * Who made it, where a page knows: a video's channel.
     *
     * <pre>{@code
     * player.author("Blender Foundation");
     * }</pre>
     */
    public synchronized CgMediaPlayer author(String name) {
        by = Objects.requireNonNull(name, "name");
        return this;
    }

    /** The address of the author's picture; empty until {@link #authorPicture(String)} gives one. */
    public synchronized String authorPicture() {
        return face;
    }

    /** The picture to show before it is started, as HTML's {@code poster}; empty where nothing gave one. */
    public synchronized String poster() {
        return still;
    }

    /**
     * The address of a picture to show before it is started.
     *
     * <pre>{@code
     * player.poster("https://i.ytimg.com/vi/aqz-KE-bpKQ/maxresdefault.jpg");
     * }</pre>
     */
    public synchronized CgMediaPlayer poster(String address) {
        still = Objects.requireNonNull(address, "address");
        return this;
    }

    /**
     * Where a page has a picture of who made it: a channel's.
     *
     * <pre>{@code
     * player.authorPicture("https://yt3.ggpht.com/...");
     * }</pre>
     */
    public synchronized CgMediaPlayer authorPicture(String address) {
        face = Objects.requireNonNull(address, "address");
        return this;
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

    /**
     * Brings every file to one loudness, by its ReplayGain or R 128 tags where it has them and by measuring as it plays
     * where not. Off unless asked.
     */
    public CgMediaPlayer normaliseLoudness(boolean on) {
        output.level.normalise = on;
        return this;
    }

    public boolean normalisesLoudness() {
        return output.level.normalise;
    }

    /** Louder than {@link #volume} goes, 1 to 4, peaks held under full scale. 1 leaves the sound as it is. */
    public CgMediaPlayer boost(double times) {
        output.level.boost = (float) Math.max(1, Math.min(4, times));
        return this;
    }

    public double boost() {
        return output.level.boost;
    }

    /**
     * Moves the sound against the picture: positive is heard later, for a speaker or a file out of step. Up to 5
     * seconds either way.
     */
    public CgMediaPlayer audioDelay(double seconds) {
        synchronized (this) {
            double by = Math.max(-5, Math.min(5, seconds));
            if (released || by == output.delay) return this;
            output.delay = by;
            // Heard from where it is now; before it has loaded, the first start takes it
            if (demuxer != null && error == null && !suspended) {
                boolean told = seeking && !quietSeek;
                seekLocked(seeking ? seekTo : currentTime());
                quietSeek = !told;
            }
        }
        wake.run();
        return this;
    }

    public double audioDelay() {
        return output.delay;
    }

    /* A visualiser's: what is being heard */
    synchronized void heard(float[] out) {
        output.heard(out);
    }

    /**
     * Plays from {@code from} to {@code to} over and over, for practising a passage or looking at a moment again;
     * NaN for either ends it. Seconds.
     */
    public synchronized CgMediaPlayer repeatBetween(double from, double to) {
        boolean on = from >= 0 && to > from;
        repeatFrom = on ? from : Double.NaN;
        repeatTo = on ? to : Double.NaN;
        return this;
    }

    /** Shows subtitles this many seconds later than the file times them; negative is sooner. */
    public CgMediaPlayer subtitleDelay(double seconds) {
        synchronized (this) {
            subtitleDelay = Math.max(-60, Math.min(60, seconds));
        }
        wake.run();
        return this;
    }

    public double subtitleDelay() {
        return subtitleDelay;
    }

    /* A queue's: told after each of the media thread's passes over this player, with no lock held */
    void eachUpdate(@Nullable Runnable listener) {
        eachUpdate = listener;
    }

    /* A queue's: how much of its volume is heard, as one file fades into the next */
    synchronized void fade(float share) {
        fade = share;
    }

    /* Seconds of sound and picture left, or NaN where the length is unknown */
    synchronized double remaining() {
        double length = duration();
        return length > 0 ? length - position() : Double.NaN;
    }

    /* Whether the last of its sound is in the ring, so what follows can be told where to start */
    synchronized boolean soundComplete() {
        return output.ready() && output.started() && !paused && !seeking && output.complete();
    }

    /*
     * Gapless: starts on the sample {@code previous}'s sound ends on. False until this is prepared: paused, loaded and
     * with sound in hand. Called from the media thread with neither player's lock held.
     */
    boolean startAfter(CgMediaPlayer previous) {
        synchronized (this) {
            if (released || error != null || !paused || seeking || !output.ready() || decodeGeneration != generation
                    || state.compareTo(ReadyState.HAVE_FUTURE_DATA) < 0) return false;
            paused = false;
            output.hold(false);
            output.startAfter(previous.output, sentGain = gain());
            follows = previous;
            previous.follower = this;
            emit(CgMediaEvent.PLAY);
            emit(CgMediaEvent.PLAYING);
        }
        wake.run();
        return true;
    }

    /* What this was to follow has moved: back to waiting at its start */
    private synchronized void unfollow() {
        if (follows == null || released) return;
        follows = null;
        output.unstart();
        paused = true;
        emit(CgMediaEvent.PAUSE);
        seekLocked(0);
    }

    /* A screen's: where its sound is heard from */
    synchronized void unplace() {
        output.unplace();
    }

    synchronized void place(float left, float right, float lowPass, float send) {
        output.place(left, right, lowPass, send);
    }

    /* A screen's: its texture is drawn small and aslant */
    void mipmapped() {
        mipmapped = true;
    }

    /** Starts again where it is, after a decoder broke: a new generation, for the demux thread to act on. */
    void recover() {
        synchronized (this) {
            // A suspended player has no decoders, and opens them anew when resumed
            if (released || error != null || suspended) return;
            // A seek somebody is waiting for is still told when it lands
            boolean told = seeking && !quietSeek;
            seekLocked(seeking ? seekTo : currentTime());
            quietSeek = !told;
        }
        wake.run();
    }

    /** Opens the decoder a change of audio track asked for: the demuxer is this thread's. */
    private void changeTrack(CgDemuxer file) {
        int wanted;
        synchronized (this) {
            wanted = audioStream;
            if (wanted == decoderStream) return;
        }
        try {
            CgDemuxer.AudioDecoder next = file.audio(wanted, RATE, sink.channels());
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
        CgDemuxer.AudioDecoder sounds = null;
        int playing = -1;
        IOException refused = null;
        try {
            sounds = opened.demuxer().audio(RATE, sink.channels());
            playing = opened.demuxer().info().audioTrack();
        } catch (IOException e) {
            refused = e;
            // The file's other sound, or none: the silent clock carries the picture
            for (CgMediaTrack track : opened.demuxer().tracks()) {
                if (sounds != null || track.kind() != CgMediaTrack.Kind.AUDIO) continue;
                if (track.stream() == opened.demuxer().info().audioTrack()) continue;
                try {
                    sounds = opened.demuxer().audio(track.stream(), RATE, sink.channels());
                    playing = track.stream();
                } catch (IOException other) {
                    LOG.warn("Audio track {} will not play: {}", track.stream(), other.getMessage());
                }
            }
            LOG.warn("The sound will not play as chosen: {}", e.getMessage());
        }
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
        if (sounds == null && images == null && refused != null) throw refused;
        synchronized (this) {
            demuxer = opened.demuxer();
            source = opened.source();
            far = opened.far();
            output.decoder(sounds);
            if (images != null) {
                int count = threads;
                video = new CgMediaVideo(this, images, software -> software
                        ? opened.demuxer().softwareVideo(count, MAX_PIXELS) : opened.demuxer().video(count, MAX_PIXELS), pictures);
            }
            lastSeen = nanos.getAsLong();
            info = demuxer.info();
            output.level.file(demuxer.tags());
            audioStream = decoderStream = playing;
            List<CgMediaTrack> heard = new ArrayList<>(), seen = new ArrayList<>(1);
            for (CgMediaTrack track : demuxer.tracks()) {
                if (track.kind() == CgMediaTrack.Kind.AUDIO) heard.add(track);
                else if (track.kind() != CgMediaTrack.Kind.TEXT) seen.add(track);
                else if (track.codec().equals("ass")) text.add(track, demuxer.codecData(track.stream()), demuxer::fonts);
                else text.add(track);
            }
            unsupported = demuxer.refused();
            pictured = Collections.unmodifiableList(seen);
            audio = Collections.unmodifiableList(heard);
            for (CgDemuxer.Subtitles beside : demuxer.subtitles()) {
                addTextTrackOnDemand(beside.file(), beside.language(), beside.label());
            }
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

    private static final Consumer<CgVideoFrame> NOT_DRAWN = frame -> { };

    /**
     * Chooses the picture for now and answers its number, which changes only when the picture does: a view that calls
     * this every frame redraws at the video's rate, not its own.
     *
     * <pre>{@code
     * long now = player.updatePicture();      // every UI frame, drawn or not
     * if (now != drawn) {
     *     drawn = now;
     *     element.repaint();                  // its frame() draws this choice
     * }
     * }</pre>
     *
     * <ul>
     *   <li>It does not count as drawing: a player nobody draws still stops decoding.</li>
     *   <li>Without it, each {@link #frame} chooses for itself, as before.</li>
     * </ul>
     */
    public long updatePicture() {
        CgMediaVideo frames;
        long now, interval, media;
        boolean moving;
        double rate;
        synchronized (this) {
            frames = video;
            if (frames == null || released) return 0;
            now = updatedAt = nanos.getAsLong();
            // Another view of this player asked in this frame already
            if (frames.suspended || now - lastChosen < 2_000_000) return frames.serial();
            interval = lastChosen == 0 ? 16_666_667 : Math.min(50_000_000, now - lastChosen);
            moving = !paused && !waiting && !seeking && !ended && !gameHeld;
            lastChosen = now;
            media = (long) (clock(now) * 1e6);
            rate = playbackRate;
        }
        frames.choose(now / 1000, interval / 1000, media, rate, moving, NOT_DRAWN);
        wake.run();
        return frames.serial();
    }

    /**
     * Shows this redraw's picture to {@code show}, which copies it before returning; false where there is none yet.
     * Drawing it is also what keeps its pictures decoding.
     */
    boolean picture(Consumer<CgVideoFrame> show) {
        CgMediaVideo frames;
        long now, interval, media;
        boolean moving, updated;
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
            updated = now - updatedAt < 100_000_000;
            // Asked twice in one redraw, it answers the same frame
            interval = lastChosen == 0 ? 16_666_667 : Math.max(2_000_000, Math.min(50_000_000, now - lastChosen));
            moving = !paused && !waiting && !seeking && !ended && !gameHeld && now - lastChosen >= 2_000_000;
            if (!updated) lastChosen = now;
            media = (long) (clock(now) * 1e6);
            rate = playbackRate;
        }
        // A second choice in one frame would upset the chooser's cadence
        boolean shown = updated && frames.redraw(show)
                || frames.choose(now / 1000, interval / 1000, media, rate, moving, show);
        wake.run();
        return shown;
    }

    /**
     * The picture for this redraw, or null before there is one and for sound, with its upload recorded into
     * {@code into}: draw it after that. Any recording thread, several views included; asking is what keeps pictures
     * decoding, and the last one stays while paused or seeking.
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
        // A window and a screen in the world draw one player from their own threads, and `into` is a field
        synchronized (drawing) {
            shownWidth = width;
            shownHeight = height;
            if (screen == null) {
                screen = new CgVideoTexture();
                show = frame -> screen.show(frame, this.into);
            }
            this.into = into;
            screen.mipmapped(mipmapped);
            video.staging = true;
            picture(show);
            this.into = null;
            return screen.texture();
        }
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

    /* Its textures are gone */
    boolean isReleased() {
        return released;
    }

    /* Moves with each new picture frame() draws */
    long pictureVersion() {
        return screen == null ? 0 : screen.version();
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
        // Before this makes its new voice, so that the old one's going does not start what waited for it
        CgMediaPlayer moved = null;
        synchronized (this) {
            if (follower != null && (released || suspended || decodeGeneration != generation)) {
                moved = follower;
                follower = null;
            }
        }
        if (moved != null) moved.unfollow();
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
        try {
            return output.pump(info.duration(), video != null) || pumped;
        } catch (IOException e) {
            if (soundRecovered) {
                fail(CgMediaError.Code.DECODE, e.getMessage());
            } else {
                soundRecovered = true;
                LOG.warn("The sound decoder failed and is opened again: {}", e.getMessage());
                synchronized (this) {
                    decoderStream = -1;   // opened again by the demux thread's change of track
                }
                recover();
            }
            return false;
        }
    }

    /* A new voice for where a seek, or the start, goes */
    private void restart() {
        decodeGeneration = generation;
        output.restart(seekTo, nextDecoder);
        nextDecoder = null;
        canPlayThrough = false;
    }

    /** The sound sample silence may be written up to: a little past the pictures decoded, while they are watched. */
    synchronized long silenceLimit() {
        CgMediaVideo frames = video;
        if (frames == null || unseen() || frames.decodedUpTo() == Long.MAX_VALUE) return Long.MAX_VALUE;
        return frames.decodedUpTo() * RATE / 1_000_000 + RATE / 4;
    }

    /** The next packet of sound, or null; room in the queue wakes the demux thread. */
    synchronized CgDemuxer.Packet takeSoundPacket() {
        CgDemuxer.Packet packet = sound.take();
        notifyAll();
        return packet;
    }

    /** Moves the state on: ready, waiting, ended, the clock's events. */
    void update() {
        boolean dispose;
        // Released with something waiting on it: decoding has stopped, so it is told from here
        CgMediaPlayer moved = null;
        synchronized (this) {
            dispose = released && !demuxing && !disposed && (video == null || video.idle());
            if (dispose) disposed = true;
            if (released && follower != null) {
                moved = follower;
                follower = null;
            }
        }
        if (moved != null) moved.unfollow();
        synchronized (this) {
            if (released || error != null || !output.ready() || decodeGeneration != generation) {
                // A queue still hears of one that failed, to move past it
                if (!dispose && error == null) return;
            } else {
                advance();
            }
        }
        Runnable listener = eachUpdate;
        if (listener != null && !released) listener.run();
        if (!dispose) return;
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
            output.hold(held || paused || waiting || seeking);
        }
        if (output.started() && gain() != sentGain) output.gain(sentGain = gain());
        int queued = output.queued();
        boolean all = output.complete();
        if (state == ReadyState.HAVE_METADATA && (queued > 0 || all)) {
            state = ReadyState.HAVE_CURRENT_DATA;
            if (!loadedData) {
                loadedData = true;
                emit(CgMediaEvent.LOADEDDATA);
            }
        }
        if (waiting && output.stillDry() && queued <= 1 && !all) return;
        int wanted = output.wanted();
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
        if (!Double.isNaN(repeatTo) && position() >= repeatTo) {
            seekLocked(repeatFrom);
            quietSeek = true;
            return;
        }
        if (all && (output.done() || queued <= 1)) {
            finish();
            return;
        }
        if (!waiting && output.started() && output.ranDry() && !all) {
            output.grow();
            waiting = true;
            canPlayThrough = false;
            state = ReadyState.HAVE_CURRENT_DATA;
            output.hold(true);
            emit(CgMediaEvent.WAITING);
            return;
        }
        long now = nanos.getAsLong();
        if (output.started() && !waiting && now - timeupdateAt >= TIMEUPDATE_NANOS) {
            timeupdateAt = now;
            emit(CgMediaEvent.TIMEUPDATE);
        }
    }

    private void begin() {
        output.hold(gameHeld);
        if (!output.started()) output.start(sentGain = gain());
        timeupdateAt = nanos.getAsLong();
        emit(CgMediaEvent.PLAYING);
    }

    private void finish() {
        follower = null;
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
        output.hold(true);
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
        if (suspended || !output.ready() || decodeGeneration != generation) return seekTo;
        boolean held = paused || waiting || gameHeld;
        double at = output.time(held);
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
        return muted ? 0 : volume * fade * CgSoundClass.MEDIA.volume() * (mine == null ? 1 : mine.level());
    }

    private void regain() {
        if (output.started()) output.gain(sentGain = gain());
        emit(CgMediaEvent.VOLUMECHANGE);
    }

    void fail(CgMediaError.Code code, @Nullable String message) {
        synchronized (this) {
            if (released || error != null) return;
            error = new CgMediaError(code, message == null ? code.name() : message);
            output.stop();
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
            for (CgDemuxer.Packet packet; (packet = sound.take()) != null; ) packet.close();
            for (CgDemuxer.Packet packet; (packet = picture.take()) != null; ) packet.close();
            for (CgDemuxer.Packet packet : spare) packet.close();
            spare.clear();
        }
        output.close();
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
