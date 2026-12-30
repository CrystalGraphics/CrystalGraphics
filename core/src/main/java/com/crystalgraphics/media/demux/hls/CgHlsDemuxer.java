package com.crystalgraphics.media.demux.hls;

import com.crystalgraphics.media.CgMediaCaps;
import com.crystalgraphics.media.CgMediaTrack;
import com.crystalgraphics.media.demux.CgDemuxer;
import com.crystalgraphics.media.demux.CgFfmpegDemuxer;
import com.crystalgraphics.variable.CgVar;

import javax.annotation.Nullable;
import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * An HLS stream as a demuxer, on demand or live: a master playlist's best variant within
 * {@code crystalgraphics.media.hls.height}, its separate audio where it has one, its segments read by FFmpeg as one
 * stream. A seek starts again at the segment holding that time, as a browser does.
 *
 * <pre>{@code
 * CgDemuxer stream = CgHlsDemuxer.open(new CgHlsSource(url, CgByteSource::open), CgMediaCaps.forPath(url), c -> { });
 * }</pre>
 *
 * <ul>
 *   <li>One variant for the whole play: no switching with bandwidth.</li>
 *   <li>Not played: SAMPLE-AES, and timestamps that restart at a discontinuity.</li>
 * </ul>
 */
public final class CgHlsDemuxer implements CgDemuxer {

    private static final int MOST_HEIGHT = CgVar.integer("crystalgraphics.media.hls.height", 1080, 1, 8192,
            "The tallest variant of an HLS stream that is picked.").get();
    /** The separate audio's tracks are numbered from here. */
    private static final int AUDIO_BASE = 1000;

    /** One playlist's segments, read through FFmpeg from somewhere in them. */
    private final class Input implements Closeable {
        private final CgHlsSource source;
        private final CgHlsPlaylist playlist;
        @Nullable
        private CgHlsStream stream;
        private volatile CgFfmpegDemuxer demuxer;
        private long start = Long.MIN_VALUE, last;
        private boolean ended;

        private Input(CgHlsSource source, CgHlsPlaylist playlist) throws IOException {
            this.source = source;
            this.playlist = playlist;
            if (playlist.segments().isEmpty()) throw new IOException("An HLS playlist with nothing in it");
            int size = playlist.segments().size();
            // Live starts three from the end, as the standard asks
            open(playlist.segments().get(playlist.ended() ? 0 : Math.max(0, size - 3)).sequence(), 0);
        }

        private void open(long sequence, long micros) throws IOException {
            close();
            stream = new CgHlsStream(source, playlist, sequence);
            current(stream);
            demuxer = CgFfmpegDemuxer.open(stream, caps);
            if (start == Long.MIN_VALUE) start = demuxer.startTime();
            else demuxer.startAt(start);
            last = micros;
            ended = false;
        }

        private void seek(long micros) throws IOException {
            double at = 0;
            CgHlsPlaylist.Segment into = playlist.segments().get(0);
            for (CgHlsPlaylist.Segment segment : playlist.segments()) {
                if (at * 1e6 > micros) break;
                into = segment;
                at += segment.duration();
            }
            open(into.sequence(), micros);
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
    private final Input main;
    @Nullable
    private final Input sound;
    private final Info info;
    private final boolean live;
    private volatile boolean closed;
    private final List<CgHlsStream> streams = new ArrayList<>(2);

    private CgHlsDemuxer(CgHlsSource source, CgMediaCaps caps, Consumer<Closeable> opening) throws IOException {
        this.caps = caps;
        opening.accept(this::stop);
        CgHlsPlaylist playlist = source.load();
        CgHlsPlaylist.Rendition rendition = null;
        if (playlist.master()) {
            CgHlsPlaylist.Variant variant = pick(playlist.variants());
            rendition = audioOf(playlist, variant);
            source = source.beside(variant.uri());
            playlist = source.load();
            if (playlist.master()) throw new IOException("An HLS variant that is another master playlist");
        }
        main = new Input(source, playlist);
        Input other = null;
        if (rendition != null) {
            CgHlsSource at = source.beside(rendition.uri());
            try {
                other = new Input(at, at.load());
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
        int audio = sound == null ? of.audioTrack() : AUDIO_BASE + sound.demuxer.info().audioTrack();
        info = new Info(live ? -1 : (long) (seconds * 1e6), audio, of.videoTrack(), of.width(), of.height(),
                of.frameRate(), of.title());
    }

    /** @param opening given what ends the open from another thread, before anything is fetched */
    public static CgHlsDemuxer open(CgHlsSource source, CgMediaCaps caps, Consumer<Closeable> opening)
            throws IOException {
        return new CgHlsDemuxer(source, caps, opening);
    }

    /** Its own lock, not this: {@link #stop} must not wait for a seek's fetch. */
    private void current(CgHlsStream stream) {
        synchronized (streams) {
            streams.removeIf(s -> s.closed());
            streams.add(stream);
            if (closed) stream.close();
        }
    }

    private static CgHlsPlaylist.Variant pick(List<CgHlsPlaylist.Variant> variants) {
        CgHlsPlaylist.Variant best = null, smallest = null;
        boolean linux = System.getProperty("os.name", "").startsWith("Linux");
        for (CgHlsPlaylist.Variant v : variants) {
            String codecs = v.codecs();
            // Dolby Vision is not decoded. Linux often has no H.265, where Windows and macOS mostly do
            if (codecs.contains("dvh") || linux && (codecs.contains("hvc1") || codecs.contains("hev1"))) continue;
            if (smallest == null || v.bandwidth() < smallest.bandwidth()) smallest = v;
            if (v.height() <= MOST_HEIGHT && (best == null || v.bandwidth() > best.bandwidth())) best = v;
        }
        if (best != null) return best;
        return smallest != null ? smallest : variants.get(0);
    }

    @Nullable
    private static CgHlsPlaylist.Rendition audioOf(CgHlsPlaylist master, CgHlsPlaylist.Variant variant) {
        CgHlsPlaylist.Rendition first = null;
        for (CgHlsPlaylist.Rendition r : master.audio()) {
            if (!r.group().equals(variant.audioGroup())) continue;
            if (r.isDefault()) return r;
            if (first == null) first = r;
        }
        return first;
    }

    @Override
    public Info info() {
        return info;
    }

    /** A seek here fetches a segment, so a seek bar's hover pictures are not made this way. */
    @Override
    public boolean cheapSeeks() {
        return false;
    }

    @Override
    public synchronized List<CgMediaTrack> tracks() {
        List<CgMediaTrack> out = new ArrayList<>();
        for (CgMediaTrack track : main.demuxer.tracks()) {
            if (sound == null || track.kind() != CgMediaTrack.Kind.AUDIO) out.add(track);
        }
        if (sound != null) {
            for (CgMediaTrack t : sound.demuxer.tracks()) {
                if (t.kind() != CgMediaTrack.Kind.AUDIO) continue;
                out.add(new CgMediaTrack(AUDIO_BASE + t.stream(), t.kind(), t.codec(), t.language(), t.label(), t.isDefault()));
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
        return stream >= AUDIO_BASE ? sound.demuxer.audio(stream - AUDIO_BASE, sampleRate, channels)
                : main.demuxer.audio(stream, sampleRate, channels);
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
        if (sound == null) return main.demuxer.read(into);
        // Whichever is behind, so neither queue runs away from the other
        while (!main.ended || !sound.ended) {
            Input from = sound.ended || !main.ended && main.last <= sound.last ? main : sound;
            if (!from.demuxer.read(into)) {
                from.ended = true;
                continue;
            }
            CgFfmpegDemuxer.numberFrom(into, from == sound ? AUDIO_BASE : 0);
            if (into.time() != Long.MIN_VALUE) from.last = into.time();
            return true;
        }
        return false;
    }

    /** A live stream stays where it is. */
    @Override
    public synchronized void seek(long micros) throws IOException {
        if (live) return;
        main.seek(micros);
        if (sound != null) sound.seek(micros);
    }

    /** Any thread: ends a fetch or a wait in progress. {@link #close} frees the rest, on the reading thread. */
    public void stop() {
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
