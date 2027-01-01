package com.crystalgraphics.media.demux.hls;

import com.crystalgraphics.media.CgMediaCaps;
import com.crystalgraphics.media.CgMediaQuality;
import com.crystalgraphics.media.CgMediaTrack;
import com.crystalgraphics.media.demux.CgDemuxer;
import com.crystalgraphics.media.demux.CgFfmpegDemuxer;
import com.crystalgraphics.storage.web.CgWebUrl;
import com.crystalgraphics.variable.CgVar;

import javax.annotation.Nullable;
import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.HashSet;
import java.util.HashMap;
import java.nio.charset.StandardCharsets;
import java.io.InterruptedIOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * An HLS stream as a demuxer, on demand or live: a master playlist's variants within
 * {@code crystalgraphics.media.hls.height}, its separate audio where it has one, its segments read by FFmpeg as one
 * stream. A seek starts again at the segment holding that time, as a browser does.
 *
 * <p>Over the web the variant follows the connection ({@link CgHlsAbr}), changing between segments; {@link #quality}
 * keeps one instead. Elsewhere the best is played.</p>
 *
 * <pre>{@code
 * CgDemuxer stream = CgHlsDemuxer.open(new CgHlsSource(url, CgByteSource::open), CgMediaCaps.forPath(url), c -> { });
 * }</pre>
 *
 * <ul>
 *   <li>Only variants of one video codec are moved between, and the separate audio stays with the group it was opened
 *       in. Each of its languages is an audio track; the default plays first, or the original where none is marked.</li>
 *   <li>Not played: SAMPLE-AES, and timestamps that restart at a discontinuity.</li>
 * </ul>
 */
public final class CgHlsDemuxer implements CgDemuxer {

    private static final int MOST_HEIGHT = CgVar.integer("crystalgraphics.media.hls.height", 1080, 1, 8192,
            "The tallest variant of an HLS stream that is picked.").get();
    /** The separate audio's tracks are numbered from here. */
    private static final int AUDIO_BASE = 1000;
    /** How far past where the reader is to have fetched, once a stream has played: the player reads well ahead itself. */
    private static final double AHEAD_SECONDS = 6;
    /* What the last stream measured, in bits a second, for the next to open at; and what the first one assumes */
    private static volatile double connection;
    private static final double FIRST_ESTIMATE = 3_000_000;

    /* A picture is the first of a segment. FFmpeg reads a megabyte to open a stream that goes on: several segments */
    private static final CgHlsStream.Guide ONE_SEGMENT = new CgHlsStream.Guide() {
        @Override
        public boolean leave() {
            return true;
        }

        @Override
        public void fetched(long bytes, long nanos) {
        }

        @Override
        public boolean abandon(long got, long total, long nanos, double seconds) {
            return false;
        }
    };

    /** One playlist's segments, read through FFmpeg from somewhere in them. */
    private final class Input implements Closeable, CgHlsStream.Guide {
        /* Read by {@link CgHlsDemuxer#holds} from other threads */
        private volatile CgHlsSource source;
        private volatile CgHlsPlaylist playlist;
        /** The variants this moves between, null for the separate audio; and the one {@code source} is. */
        @Nullable
        private final CgHlsAbr abr;
        private volatile int level;
        private int video = -1, audio = -1;
        @Nullable
        private CgHlsStream stream;
        private volatile CgFfmpegDemuxer demuxer;
        private long start = Long.MIN_VALUE, last;
        private boolean ended;
        /* The period the clock was started in, and what each other one's own timestamps are counted from */
        private long anchor = -1;
        private final Map<Long, Long> periods = new HashMap<>();

        private Input(CgHlsSource source, CgHlsPlaylist playlist, @Nullable CgHlsAbr abr) throws IOException {
            this.source = source;
            this.playlist = playlist;
            this.abr = abr;
            if (abr != null) level = abr.level();
            if (playlist.segments().isEmpty()) throw new IOException("An HLS playlist with nothing in it");
            int size = playlist.segments().size();
            // Live starts three from the end, as the standard asks
            open(playlist.segments().get(playlist.ended() ? 0 : Math.max(0, size - 3)).sequence(), 0);
        }

        /** Starts again at {@code sequence}, on the variant now wanted. */
        private void open(long sequence, long micros) throws IOException {
            while (true) {
                int want = abr == null ? 0 : abr.level();
                // A held segment is played as it is, whatever would be chosen now, unless the player fixed one
                if (abr != null && want != level && !(abr.fixed() < 0 && holds(sequence))) {
                    CgHlsSource at = master.beside(abr.ladder().get(want).uri());
                    playlist = at.load();
                    source = at;
                    level = want;
                    switched = true;
                }
                CgHlsStream next = new CgHlsStream(source, playlist, sequence, forPictures ? ONE_SEGMENT : this,
                        forPictures ? null : store, this);
                current(next);
                CgFfmpegDemuxer opened;
                try {
                    opened = CgFfmpegDemuxer.open(next, caps);
                } catch (IOException e) {
                    next.close();
                    // Given up before it had enough to open: the lower variant
                    if (next.leftAt() >= 0 && !closed) continue;
                    throw e;
                }
                long packed = next.packedAt(), period = periodOf(sequence);
                // A recorded stream's clock is its first segment's; a live one's is wherever it is joined
                if (anchor < 0) anchor = playlist.ended() ? playlist.segments().get(0).period() : period;
                if (period != anchor) {
                    // Its timestamps start anywhere: placed where the playlist says this segment falls
                    long at = live ? micros : timeOf(sequence);
                    if (packed >= 0) opened.startAt(-at);
                    else {
                        Long base = periods.get(period);
                        if (base == null) periods.put(period, base = opened.startTime() - at);
                        opened.startAt(base);
                    }
                    switched = true;
                } else if (packed >= 0) {
                    // Separate audio counts on the video's clock, not from wherever its own first segment is
                    if (start == Long.MIN_VALUE) start = main != null ? main.start : packed;
                    opened.startAt(start - packed);
                } else if (start == Long.MIN_VALUE) start = opened.startTime();
                else opened.startAt(start);
                if (abr != null) opened.expect(pixels);
                // Under the lock: a video job may be asking the old one for a decoder
                synchronized (CgHlsDemuxer.this) {
                    close();
                    stream = next;
                    demuxer = opened;
                }
                if (video < 0) video = opened.info().videoTrack();
                if (audio < 0) audio = opened.info().audioTrack();
                describeAudio = switched;
                last = micros;
                ended = false;
                return;
            }
        }

        private long periodOf(long sequence) {
            long at = sequence - playlist.segments().get(0).sequence();
            return playlist.segments().get((int) Math.max(0, Math.min(at, playlist.segments().size() - 1))).period();
        }

        /* Where the playlist says a segment falls */
        private long timeOf(long sequence) {
            double at = 0;
            for (CgHlsPlaylist.Segment segment : playlist.segments()) {
                if (segment.sequence() >= sequence) break;
                at += segment.duration();
            }
            return (long) (at * 1e6);
        }

        /** Reads the next packet, moving to another variant where the stream ended for one. */
        private boolean read(Packet into) throws IOException {
            while (!demuxer.read(into)) {
                long next = stream.leftAt();
                if (next < 0 || closed) return false;
                open(next, last);
            }
            if (abr != null) CgFfmpegDemuxer.numberFrom(into, 0);
            return true;
        }

        /** Gives a packet of this variant the numbers the first one had, and the decoders its codec setup. */
        private void renumber(Packet into) {
            Info of = demuxer.info();
            if (into.track() == of.videoTrack()) {
                if (switched && into.key()) demuxer.describe(into);
                CgFfmpegDemuxer.numberFrom(into, video - of.videoTrack());
            } else if (into.track() == of.audioTrack()) {
                if (describeAudio) demuxer.describe(into);
                describeAudio = false;
                CgFfmpegDemuxer.numberFrom(into, audio - of.audioTrack());
            }
        }

        private boolean holds(long sequence) {
            for (CgHlsPlaylist.Segment segment : playlist.segments()) {
                if (segment.sequence() != sequence) continue;
                return store.has(new CgHlsStore.Want(source, segment.at().uri(), segment.at().offset(),
                        segment.at().length(), 0));
            }
            return false;
        }

        /* The end of the run of held segments from the one at micros, which is playing whether or not it is held */
        private long heldUntil(long micros) {
            CgHlsPlaylist.Segment playing = segmentAt(micros);
            double end = 0;
            boolean any = false;
            for (CgHlsPlaylist.Segment segment : playlist.segments()) {
                if (segment.sequence() > playing.sequence()) {
                    if (!holds(segment.sequence())) break;
                    any = true;
                } else if (segment.sequence() == playing.sequence()) any = holds(segment.sequence());
                end += segment.duration();
            }
            return any ? Math.max(micros, (long) (end * 1e6)) : micros;
        }

        private CgHlsPlaylist.Segment segmentAt(long micros) {
            double at = 0;
            CgHlsPlaylist.Segment into = playlist.segments().get(0);
            for (CgHlsPlaylist.Segment segment : playlist.segments()) {
                if (at * 1e6 > micros) break;
                into = segment;
                at += segment.duration();
            }
            return into;
        }

        @Override
        public double ahead() {
            // Nothing until it has played: a video only readied, as a link card's is, should not fetch ahead
            return played ? AHEAD_SECONDS : 0;
        }

        @Override
        public boolean leave() {
            // Not before it plays: opening reads into the second segment, and a switch there is waited for
            return abr != null && played && abr.choose() != level;
        }

        @Override
        public void fetched(long bytes, long nanos) {
            if (abr == null) return;
            abr.sample(bytes, nanos);
            connection = abr.estimate();
        }

        @Override
        public boolean abandon(long got, long total, long nanos, double seconds) {
            return abr != null && abr.abandon(got, total, nanos, seconds, Math.max(0, last - playing) / 1e6);
        }

        private void seek(long micros) throws IOException {
            open(segmentAt(micros).sequence(), micros);
        }

        @Override
        public void close() {
            if (demuxer != null) demuxer.close();
            if (stream != null) stream.close();
            demuxer = null;
            stream = null;
        }
    }

    private final CgMediaCaps caps;
    /** What has been fetched, and fetches what comes next: a seek to either reads nothing again. */
    private final CgHlsStore store = new CgHlsStore(this::measured);
    /** Where variants are named from. */
    private final CgHlsSource master;
    @Nullable
    private final CgHlsAbr abr;
    private final List<CgMediaQuality> qualities;
    /** The largest variant's. */
    private long pixels;
    private boolean switched, describeAudio;
    private volatile long playing;
    private volatile boolean played;
    private final Input main;
    /** The separate audio, one of {@link #sounds}; null where the variants carry it. */
    @Nullable
    private volatile Input sound;
    /** The languages of the separate audio, and which {@code sound} reads. */
    private final List<CgHlsPlaylist.Rendition> sounds = new ArrayList<>();
    private final List<CgHlsPlaylist.Rendition> subtitles = new ArrayList<>();
    private static final int MOST_SUBTITLES = 8 << 20;
    private int heard, first;
    private final Info info;
    private final boolean live;
    /** Only looked through: the smallest variant, without its separate audio. */
    private final boolean forPictures;
    private volatile boolean closed;
    private final List<CgHlsStream> streams = new ArrayList<>(2);

    /* A fetch ahead, on the store's thread */
    private void measured(long bytes, long nanos) {
        CgHlsAbr moves = abr;
        if (moves != null) moves.sample(bytes, nanos);
    }

    private CgHlsDemuxer(CgHlsSource source, CgMediaCaps caps, boolean forPictures, int lines,
                         Consumer<Closeable> opening) throws IOException {
        this.caps = caps;
        this.forPictures = forPictures;
        opening.accept(this::stop);
        master = source;
        CgHlsPlaylist playlist = source.load();
        subtitles.addAll(playlist.subtitles());
        CgHlsPlaylist.Rendition rendition = null;
        CgHlsAbr moves = null;
        List<CgMediaQuality> offered = new ArrayList<>();
        CgHlsPlaylist.Variant top = null;
        if (playlist.master()) {
            List<CgHlsPlaylist.Variant> ladder = ladder(playlist.variants());
            top = ladder.get(forPictures ? 0 : ladder.size() - 1);
            CgHlsPlaylist.Variant variant = top;
            if (!forPictures && ladder.size() > 1 && CgFfmpegDemuxer.canDescribe()) {
                moves = new CgHlsAbr(ladder, CgWebUrl.is(source.url()),
                        connection > 0 ? connection : FIRST_ESTIMATE);
                if (lines > 0) moves.fix(fitting(ladder, lines));
                variant = ladder.get(moves.level());
                for (CgHlsPlaylist.Variant v : ladder) offered.add(new CgMediaQuality(v.width(), v.height(), v.bandwidth()));
                pixels = (long) top.width() * top.height();
            }
            if (!forPictures) {
                sounds.addAll(audioOf(playlist, variant));
                if (!sounds.isEmpty()) rendition = sounds.get(0);
            }
            source = source.beside(variant.uri());
            playlist = source.load();
            if (playlist.master()) throw new IOException("An HLS variant that is another master playlist");
        }
        // The separate audio's playlist and first segments, fetched while the video opens
        CompletableFuture<CgHlsPlaylist> heardList = null;
        if (rendition != null) heardList = fetchEarly(master.beside(rendition.uri()));
        abr = moves;
        qualities = Collections.unmodifiableList(offered);
        main = new Input(source, playlist, moves);
        Input other = null;
        if (rendition != null) {
            CgHlsSource at = master.beside(rendition.uri());
            try {
                other = new Input(at, await(heardList), null);
            } catch (IOException e) {
                main.close();
                throw e;
            }
        }
        sound = other;
        live = !playlist.ended();
        double seconds = 0;
        for (CgHlsPlaylist.Segment segment : playlist.segments()) seconds += segment.duration();
        Info of = main.demuxer.info();
        int audio = sound == null ? of.audioTrack() : AUDIO_BASE + heard;
        // The largest variant's size, so that what lays the picture out does not move with the connection
        boolean sized = moves != null && top.width() > 0 && of.videoTrack() >= 0;
        info = new Info(live ? -1 : (long) (seconds * 1e6), audio, of.videoTrack(), sized ? top.width() : of.width(),
                sized ? top.height() : of.height(), of.frameRate(), of.title());
    }

    /* The playlist at once, and its first two segments into the store behind it, where a reader finds them */
    private CompletableFuture<CgHlsPlaylist> fetchEarly(CgHlsSource at) {
        CompletableFuture<CgHlsPlaylist> list = new CompletableFuture<>();
        Thread thread = new Thread(() -> {
            try {
                CgHlsPlaylist playlist = at.load();
                list.complete(playlist);
                if (forPictures || !playlist.ended()) return;
                List<CgHlsPlaylist.Segment> segments = playlist.segments();
                for (int i = 0; i < Math.min(2, segments.size()) && !closed; i++) {
                    store.get(CgHlsStream.want(at, segments.get(i).at()), source -> {
                        if (closed) source.close();
                    }, () -> closed);
                }
            } catch (IOException | RuntimeException e) {
                // The reader asks for it again, and says why it cannot
                list.completeExceptionally(e);
            }
        }, "crystalgraphics-media-fetch");
        thread.setDaemon(true);
        thread.start();
        return list;
    }

    private static CgHlsPlaylist await(CompletableFuture<CgHlsPlaylist> list) throws IOException {
        try {
            return list.join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof IOException cause) throw cause;
            throw new IOException(e.getCause());
        }
    }

    /** @param opening given what ends the open from another thread, before anything is fetched */
    public static CgHlsDemuxer open(CgHlsSource source, CgMediaCaps caps, Consumer<Closeable> opening)
            throws IOException {
        return open(source, caps, 0, opening);
    }

    /** As {@link #open(CgHlsSource, CgMediaCaps, Consumer)}, keeping the tallest variant no taller than {@code lines}. */
    public static CgHlsDemuxer open(CgHlsSource source, CgMediaCaps caps, int lines, Consumer<Closeable> opening)
            throws IOException {
        return new CgHlsDemuxer(source, caps, false, lines, opening);
    }

    /**
     * A reader for a seek bar's pictures: the smallest variant alone, so each seek costs as little as the stream allows.
     *
     * <pre>{@code
     * CgDemuxer glance = CgHlsDemuxer.openForPictures(source, caps, c -> { });
     * glance.seek(micros);   // fetches from the start of the segment holding it
     * }</pre>
     */
    public static CgHlsDemuxer openForPictures(CgHlsSource source, CgMediaCaps caps, Consumer<Closeable> opening)
            throws IOException {
        return new CgHlsDemuxer(source, caps, true, 0, opening);
    }

    /*
     * The tallest no taller than asked, else the shortest; of one height the best. Its shorter side, as a player names
     * a quality, so a portrait video's 720p is 720 wide. -1, for the connection to choose, where there is one height.
     */
    static int fitting(List<CgHlsPlaylist.Variant> ladder, int lines) {
        int best = -1, shortest = 0;
        boolean several = false;
        for (int i = 0; i < ladder.size(); i++) {
            int tall = lines(ladder.get(i));
            several |= tall != lines(ladder.get(0));
            if (tall <= lines(ladder.get(shortest))) shortest = i;
            if (tall <= lines && (best < 0 || tall >= lines(ladder.get(best)))) best = i;
        }
        return !several ? -1 : best >= 0 ? best : shortest;
    }

    private static int lines(CgHlsPlaylist.Variant variant) {
        return variant.width() > 0 ? Math.min(variant.width(), variant.height()) : variant.height();
    }

    /** Its own lock, not this: {@link #stop} must not wait for a seek's fetch. */
    private void current(CgHlsStream stream) {
        synchronized (streams) {
            streams.removeIf(s -> s.closed());
            streams.add(stream);
            if (closed) stream.close();
        }
    }

    /** The variants that may be played, the lowest first: those of the best one's video codec within the height. */
    static List<CgHlsPlaylist.Variant> ladder(List<CgHlsPlaylist.Variant> variants) {
        List<CgHlsPlaylist.Variant> playable = new ArrayList<>(variants.size());
        CgHlsPlaylist.Variant best = null, smallest = null;
        boolean linux = System.getProperty("os.name", "").startsWith("Linux");
        for (CgHlsPlaylist.Variant v : variants) {
            String codecs = v.codecs();
            // Dolby Vision is not decoded. Linux often has no H.265, where Windows and macOS mostly do
            if (codecs.contains("dvh") || linux && (codecs.contains("hvc1") || codecs.contains("hev1"))) continue;
            if (smallest == null || v.bandwidth() < smallest.bandwidth()) smallest = v;
            if (v.height() > MOST_HEIGHT) continue;
            playable.add(v);
            if (best == null || v.bandwidth() > best.bandwidth()) best = v;
        }
        if (best == null) return List.of(smallest != null ? smallest : variants.get(0));
        String codec = videoCodec(best);
        playable.removeIf(v -> !videoCodec(v).equals(codec));
        playable.sort(Comparator.comparingLong(CgHlsPlaylist.Variant::bandwidth));
        // Two of one bandwidth are one stream on two hosts
        for (int i = playable.size() - 1; i > 0; i--) {
            if (playable.get(i).bandwidth() == playable.get(i - 1).bandwidth()) playable.remove(i);
        }
        return playable;
    }

    /** The video codec's family, such as {@code avc1}; empty where the playlist does not say. */
    private static String videoCodec(CgHlsPlaylist.Variant variant) {
        for (String codec : variant.codecs().split(",")) {
            String name = codec.trim();
            for (String video : new String[] {"avc", "hvc1", "hev1", "av01", "vp09"}) {
                if (name.startsWith(video)) return name.substring(0, Math.min(4, name.length()));
            }
        }
        return "";
    }

    /** The variant's audio, the one to start with first: the default, or the original, then by name. */
    static List<CgHlsPlaylist.Rendition> audioOf(CgHlsPlaylist master, CgHlsPlaylist.Variant variant) {
        List<CgHlsPlaylist.Rendition> group = new ArrayList<>();
        for (CgHlsPlaylist.Rendition r : master.audio()) {
            if (r.group().equals(variant.audioGroup())) group.add(r);
        }
        group.sort(Comparator.<CgHlsPlaylist.Rendition, Boolean>comparing(r -> !r.isDefault())
                .thenComparing(r -> !r.original()).thenComparing(CgHlsDemuxer::label));
        return group;
    }

    /** A menu's words for one language. YouTube's own names are in each language's script, so are said over. */
    static String label(CgHlsPlaylist.Rendition r) {
        boolean dubbed = r.name().endsWith("dubbed-auto");
        boolean marked = r.original() && r.name().contains("original");
        if (!dubbed && !marked && !r.name().isEmpty()) return r.name();
        Locale locale = Locale.forLanguageTag(r.language());
        String language = locale.getDisplayLanguage(Locale.ENGLISH);
        if (language.isEmpty()) return r.name();
        if (!locale.getCountry().isEmpty()) language += " (" + locale.getCountry() + ")";
        return language + (dubbed ? " (auto-dubbed)" : marked ? " original" : "");
    }

    /* Another language: the same place in its playlist, on the video's clock. The reading thread's, as read is */
    private void hear(int rendition) throws IOException {
        CgHlsSource at = master.beside(sounds.get(rendition).uri());
        Input next = new Input(at, at.load(), null);
        try {
            if (!live) next.seek(main.last);
        } catch (IOException e) {
            next.close();
            throw e;
        }
        sound.close();
        store.forget(sound);
        sound = next;
        heard = rendition;
    }

    @Override
    public Info info() {
        return info;
    }

    /** The playlist's subtitle languages, each read from its segments when first shown. Recorded streams only. */
    @Override
    public List<Subtitles> subtitles() {
        if (live) return List.of();
        List<Subtitles> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (CgHlsPlaylist.Rendition r : subtitles) {
            if (!seen.add(r.language() + '/' + r.name())) continue;   // the same words offered by another group
            out.add(new Subtitles(r.language(), label(r), () -> read(r)));
        }
        return out;
    }

    private byte[] read(CgHlsPlaylist.Rendition rendition) throws IOException {
        CgHlsSource at = master.beside(rendition.uri());
        List<String> parts = new ArrayList<>();
        int bytes = 0;
        for (CgHlsPlaylist.Segment segment : at.load().segments()) {
            if (closed) throw new InterruptedIOException("closed");
            byte[] part = at.fetch(segment.at().uri(), segment.at().offset(), segment.at().length(), MOST_SUBTITLES,
                    source -> { });
            if ((bytes += part.length) > MOST_SUBTITLES) throw new IOException("Subtitles over " + MOST_SUBTITLES + " bytes");
            parts.add(new String(part, StandardCharsets.UTF_8));
        }
        return CgHlsSubtitles.join(parts, Math.max(0, main.start)).getBytes(StandardCharsets.UTF_8);
    }

    /** A seek here fetches a segment: too much on the variant that plays, not on the smallest. */
    @Override
    public boolean cheapSeeks() {
        return forPictures;
    }

    @Override
    public List<CgMediaQuality> qualities() {
        return qualities;
    }

    @Override
    public int quality() {
        return abr == null ? -1 : abr.fixed();
    }

    /** Taken up at the next segment, or at once by a seek. */
    @Override
    public void quality(int index) {
        if (abr != null) abr.fix(index);
    }

    @Override
    public int playingQuality() {
        return abr == null ? -1 : main.level;
    }

    @Override
    public long connectionSpeed() {
        return abr == null || !abr.measured() ? 0 : (long) abr.estimate();
    }

    @Override
    public void playingAt(long micros) {
        // Moved on by playing, not by a seek: a readied or resumed video stays where it is
        if (micros > playing && micros - playing < 1_000_000 && playing > 0) played = true;
        playing = micros;
    }

    @Override
    public synchronized List<CgMediaTrack> tracks() {
        List<CgMediaTrack> out = new ArrayList<>();
        for (CgMediaTrack track : main.demuxer.tracks()) {
            if (sound == null || track.kind() != CgMediaTrack.Kind.AUDIO) out.add(track);
        }
        if (sound != null) {
            String codec = "";
            for (CgMediaTrack t : sound.demuxer.tracks()) {
                if (t.kind() == CgMediaTrack.Kind.AUDIO) codec = t.codec();
            }
            for (int i = 0; i < sounds.size(); i++) {
                CgHlsPlaylist.Rendition r = sounds.get(i);
                out.add(new CgMediaTrack(AUDIO_BASE + i, CgMediaTrack.Kind.AUDIO, codec, r.language(), label(r),
                        i == first));
            }
        }
        return out;
    }

    @Override
    public synchronized byte[] codecData(int stream) {
        return main.demuxer.codecData(stream);
    }

    @Override
    public synchronized List<Font> fonts() {
        return main.demuxer.fonts();
    }

    @Override
    @Nullable
    public synchronized AudioDecoder audio(int sampleRate, int channels) throws IOException {
        return sound != null ? sound.demuxer.audio(sampleRate, channels) : main.demuxer.audio(sampleRate, channels);
    }

    @Override
    public synchronized AudioDecoder audio(int stream, int sampleRate, int channels) throws IOException {
        if (stream >= AUDIO_BASE) {
            if (stream - AUDIO_BASE != heard) hear(stream - AUDIO_BASE);
            return sound.demuxer.audio(sampleRate, channels);
        }
        int of = stream == main.audio ? main.demuxer.info().audioTrack() : stream;
        return main.demuxer.audio(of, sampleRate, channels);
    }

    @Override
    @Nullable
    public synchronized VideoDecoder video(int threads, long maxPixels) throws IOException {
        return main.demuxer.video(threads, maxPixels);
    }

    @Override
    public Packet packet() {
        return main.demuxer.packet();
    }

    /** Not synchronized: a segment may be long in coming, and a decoder must not wait for it. */
    @Override
    public boolean read(Packet into) throws IOException {
        if (sound == null) {
            if (!main.read(into)) return false;
            if (abr != null || switched) main.renumber(into);
            if (into.time() != Long.MIN_VALUE) main.last = into.time();
            return true;
        }
        // Whichever is behind, so neither queue runs away from the other
        while (!main.ended || !sound.ended) {
            Input from = sound.ended || !main.ended && main.last <= sound.last ? main : sound;
            if (!from.read(into)) {
                from.ended = true;
                continue;
            }
            // Numbered for the language heard, so a queued packet of the one before is dropped
            if (from == sound) CgFfmpegDemuxer.numberFrom(into, AUDIO_BASE + heard - sound.demuxer.info().audioTrack());
            else if (abr != null || switched) main.renumber(into);
            else CgFfmpegDemuxer.numberFrom(into, 0);
            if (into.time() != Long.MIN_VALUE) from.last = into.time();
            return true;
        }
        return false;
    }

    /* Not synchronized: a seek holds this through its fetch */
    @Override
    public boolean holds(long micros) {
        if (live) return true;
        Input other = sound;
        return main.holds(main.segmentAt(micros).sequence())
                && (other == null || other.holds(other.segmentAt(micros).sequence()));
    }

    @Override
    public boolean buffersAhead() {
        return !live && !forPictures;
    }

    @Override
    public long heldUntil(long micros) {
        if (live) return micros;
        Input other = sound;
        long end = main.heldUntil(micros);
        return other == null ? end : Math.min(end, other.heldUntil(micros));
    }

    /** A live stream stays where it is. */
    @Override
    public synchronized void seek(long micros) throws IOException {
        if (live) return;
        // Nothing is left to play, so the quality that arrives soonest first; it climbs again after a segment
        if (abr != null && !main.holds(main.segmentAt(micros).sequence())) abr.hurry(main.playlist.targetDuration());
        seekPrecisely(micros);
    }

    @Override
    public synchronized void seekPrecisely(long micros) throws IOException {
        if (live) return;
        main.seek(micros);
        if (sound != null) sound.seek(micros);
    }

    /** A live stream stays where it is, so its fetch carries on. */
    @Override
    public void interrupt() {
        if (live) return;
        synchronized (streams) {
            for (CgHlsStream stream : streams) stream.close();
        }
    }

    /** Any thread: ends a fetch or a wait in progress. {@link #close} frees the rest, on the reading thread. */
    public void stop() {
        store.close();
        synchronized (streams) {
            closed = true;
            for (CgHlsStream stream : streams) stream.close();
        }
    }

    @Override
    public void close() {
        stop();
        main.close();
        if (sound != null) sound.close();
    }
}
