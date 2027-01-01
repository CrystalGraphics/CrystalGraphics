package com.crystalgraphics.media;

import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;
import com.crystalgraphics.job.CgJobLoop;
import com.crystalgraphics.media.demux.CgFfmpegDemuxer;
import com.crystalgraphics.media.demux.hls.CgHlsDemuxer;
import com.crystalgraphics.media.demux.hls.CgHlsPlaylist;
import com.crystalgraphics.media.demux.hls.CgHlsSource;
import com.crystalgraphics.storage.web.CgByteSource;
import com.crystalgraphics.storage.web.CgWeb;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.util.function.Consumer;
import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.Arrays;
import java.nio.file.Files;
import java.io.File;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Collections;
import java.net.URI;

/**
 * Plays sound and video from a file, a resource id, a {@code data:} URL or a web address, an HLS playlist included.
 *
 * <pre>{@code
 * CgMediaPlayer music = CgMedia.open("mymod:music/theme.ogg");
 * music.loop(true);
 * music.play();
 * ...
 * music.release();
 * }</pre>
 *
 * <pre>{@code
 * CgMediaPlayer clip = CgMedia.openFromServer(urlFromTheServer);   // read through that server, never directly
 * clip.on(CgMediaEvent.LOADEDMETADATA, () -> title.text(clip.title()));
 * clip.on(CgMediaEvent.ERROR, () -> log(clip.error().message()));
 * }</pre>
 *
 * <ul>
 *   <li>Opening returns at once; the file is read on threads of the player's own.</li>
 *   <li>Events arrive on the thread that opened it, as its job loop drains: a client's frame thread does. Register
 *       them straight after opening.</li>
 *   <li>With no audio output it plays silently and keeps time.</li>
 *   <li>Release it. Nothing else frees its decoders.</li>
 *   <li>{@link CgMediaCaps} by where the file is from: one over them raises {@code error}.</li>
 * </ul>
 */
public final class CgMedia {

    private static final Logger LOG = LogManager.getLogger("CgMedia");

    private CgMedia() {
    }

    /**
     * Loads the decoding libraries and makes the video device on a worker, so the first file opened does not wait for
     * them, about a second.
     *
     * <pre>{@code
     * CgMedia.warm();   // something here is likely to play: an editor over files, a media browser
     * }</pre>
     *
     * <p>Returns at once and does nothing the second time. A file opened meanwhile waits for the rest of the load.</p>
     */
    public static void warm() {
        CgJob.executor(CgJobLane.BACKGROUND).execute(() -> {
            try {
                CgFfmpegDemuxer.warm();
            } catch (UnsatisfiedLinkError e) {
                LOG.warn("Video and compressed audio will not play: {}", e.getMessage());
            }
        });
    }

    public static CgMediaPlayer open(String url) {
        return open(url, false);
    }

    /**
     * As {@link #open(String)}, but nothing is fetched until {@link CgMediaPlayer#play} or a seek, as HTML's
     * {@code preload="none"}: for a video the player may never start. Its length and size are unknown until then.
     *
     * <pre>{@code
     * CgMediaPlayer trailer = CgMedia.openOnPlay("https://example.com/trailer.mp4");
     * trailer.play();   // opens it
     * }</pre>
     */
    public static CgMediaPlayer openOnPlay(String url) {
        return open(url, true);
    }

    /**
     * As {@link #open(String)} for an address that wants to know who asks: {@code headers} go with every request to its
     * origin, a stream's segments included, and to no other.
     *
     * <pre>{@code
     * CgMedia.open(url, Map.of("Authorization", "Bearer " + token, "Referer", "https://example.com/"));
     * }</pre>
     *
     * <p>For your application's own addresses. {@link #openFromServer} takes none.</p>
     */
    public static CgMediaPlayer open(String url, Map<String, String> headers) {
        Map<String, String> sent = new LinkedHashMap<>(headers);
        CgHlsSource at = new CgHlsSource(url.trim(), each -> CgByteSource.open(each,
                sameOrigin(url.trim(), each) ? sent : Collections.emptyMap()));
        return player(() -> CgByteSource.open(url, sent), CgMediaCaps.forPath(url), at, true);
    }

    private static boolean sameOrigin(String of, String other) {
        try {
            URI a = URI.create(of), b = URI.create(other);
            return a.getScheme().equalsIgnoreCase(b.getScheme()) && a.getAuthority().equalsIgnoreCase(b.getAuthority());
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    private static CgMediaPlayer open(String url, boolean onPlay) {
        CgHlsSource at = CgWeb.isOfServer(url.trim())
                ? new CgHlsSource(CgWeb.address(url.trim()), CgByteSource::openFromServer)
                : new CgHlsSource(url.trim(), CgByteSource::open);
        boolean far = CgWeb.isOfServer(url.trim()) || url.trim().regionMatches(true, 0, "http", 0, 4) && url.contains("://");
        CgMediaPlayer player = player(() -> CgByteSource.open(url), CgMediaCaps.forPath(url), at, far, onPlay, 0);
        if (!far) sidecars(player, url.trim());
        return player;
    }

    private static final String[] SIDECARS = {".ass", ".ssa", ".srt", ".vtt"};
    private static final int MOST_SIDECARS = 16;

    /*
     * The subtitle files beside a file of the player's own, as mpv and VLC find them: film.srt, film.en.srt. Listed as
     * text tracks, and read only when shown.
     */
    private static void sidecars(CgMediaPlayer player, String path) {
        File film = new File(path);
        if (!film.isAbsolute() || !film.isFile()) return;
        int dot = film.getName().lastIndexOf('.');
        String name = dot > 0 ? film.getName().substring(0, dot) : film.getName();
        File[] beside = film.getParentFile().listFiles((folder, other) -> other.startsWith(name + "."));
        if (beside == null) return;
        Arrays.sort(beside);
        int found = 0;
        for (File file : beside) {
            String other = file.getName();
            String kind = null;
            for (String ending : SIDECARS) {
                if (other.toLowerCase(Locale.ROOT).endsWith(ending)) kind = ending;
            }
            if (kind == null || found++ == MOST_SIDECARS) continue;
            // What is between the film's name and the ending is the language, where there is one
            String language = other.length() > name.length() + kind.length()
                    ? other.substring(name.length() + 1, other.length() - kind.length()) : "";
            player.addTextTrackOnDemand(() -> Files.readAllBytes(file.toPath()), language, language.isEmpty() ? other : language);
        }
    }

    /* For CgVideoStills: a playlist at a variant sharp enough to be looked at, not the smallest */
    static CgMediaPlayer.Opened openForStill(String url) throws IOException {
        return demuxer(() -> CgByteSource.open(url), CgMediaCaps.forPath(url),
                new CgHlsSource(url.trim(), CgByteSource::open), true, false, STILL_LINES, closing -> { });
    }

    private static final int STILL_LINES = 720;

    /** An address a server's UI named: fetched by the server and sent over the game's connection. */
    public static CgMediaPlayer openFromServer(String url) {
        return openFromServer(url, 0);
    }

    /** As {@link #openFromServer(String)}, at a starting quality as {@link #openPublic(String, int)}. */
    public static CgMediaPlayer openFromServer(String url, int lines) {
        return player(() -> CgByteSource.openFromServer(url), CgMediaCaps.strict(),
                new CgHlsSource(CgWeb.address(url.trim()), CgByteSource::openFromServer), true, false, lines);
    }

    /**
     * A web address somebody else chose, fetched by this machine: public addresses only, and held to the caps of a file
     * nobody vouches for. Ask the player before it: the site learns who they are. A playlist's files are read the same way.
     */
    public static CgMediaPlayer openPublic(String url) {
        return openPublic(url, 0);
    }

    /**
     * As {@link #openPublic(String)}, a stream of several qualities opening at its tallest no taller than {@code lines}
     * and keeping it; 0 leaves it to the connection. Said here because the player is already opening when it is returned.
     *
     * <pre>{@code
     * CgMediaPlayer player = CgMedia.openPublic(url, 1080);
     * }</pre>
     */
    public static CgMediaPlayer openPublic(String url, int lines) {
        return openThrough(url.trim(), CgByteSource::openPublic, lines);
    }

    /**
     * Reads {@code url}, and what a playlist names beside it, through {@code source}: for bytes that come from somewhere
     * of your own. Held to the caps of a file nobody vouches for.
     *
     * <pre>{@code
     * CgMedia.openThrough("mine:films/index.m3u8", at -> myArchive.source(at));
     * }</pre>
     */
    public static CgMediaPlayer openThrough(String url, CgHlsSource.Fetch source) {
        return openThrough(url, source, 0);
    }

    /** As {@link #openThrough(String, CgHlsSource.Fetch)}, at a starting quality as {@link #openPublic(String, int)}. */
    public static CgMediaPlayer openThrough(String url, CgHlsSource.Fetch source, int lines) {
        return player(() -> source.open(url), CgMediaCaps.strict(), new CgHlsSource(url, source), true, false, lines);
    }

    /**
     * A file already in memory, as a server project's is. The bytes are not copied.
     *
     * <pre>{@code
     * CgMediaPlayer clip = CgMedia.open(file.name(), file.bytes());
     * }</pre>
     *
     * @param name what an error calls it
     */
    public static CgMediaPlayer open(String name, byte[] bytes) {
        return player(() -> {
            if (bytes.length == 0) throw new IOException(name + " is empty");
            return CgByteSource.of(bytes);
        }, CgMediaCaps.strict(), null, false);
    }

    private static volatile boolean gamePaused;

    /** For the host's audio engine: holds the players that {@link CgMediaPlayer#pausesWithGame(boolean)}. */
    public static void gamePaused(boolean paused) {
        gamePaused = paused;
    }

    static boolean gamePaused() {
        return gamePaused;
    }

    interface Opener {
        CgByteSource open() throws IOException;
    }

    /**
     * {@code playlists} is how a playlist's neighbours are read, or null where it has none to name; {@code far} reads
     * further ahead, as for a network.
     */
    private static CgMediaPlayer player(Opener source, CgMediaCaps caps, @Nullable CgHlsSource playlists, boolean far) {
        return player(source, caps, playlists, far, false, 0);
    }

    private static CgMediaPlayer player(Opener source, CgMediaCaps caps, @Nullable CgHlsSource playlists, boolean far,
                                        boolean onPlay, int lines) {
        CgJobLoop caller = CgJobLoop.current();
        CgMediaPlayer.Opener demuxers = new CgMediaPlayer.Opener() {
            @Override
            public CgMediaPlayer.Opened open(Consumer<Closeable> opening) throws IOException {
                return open(opening, 0);
            }

            @Override
            public CgMediaPlayer.Opened open(Consumer<Closeable> opening, int lines) throws IOException {
                return demuxer(source, caps, playlists, far, false, lines, opening);
            }

            @Override
            public CgMediaPlayer.Opened openForPictures(Consumer<Closeable> opening) throws IOException {
                return demuxer(source, caps, playlists, far, true, 0, opening);
            }
        };
        CgMediaPlayer player = new CgMediaPlayer(demuxers, CgMediaThread.sink(), System::nanoTime, caller::post,
                CgMediaThread::wake, CgMediaThread.pictures());
        CgMediaThread.add(player);
        CgMediaHost host = CgMediaHost.current();
        if (host != null) host.adopt(player);
        if (onPlay) player.deferOpening();
        player.startingQuality(lines);
        player.startDemuxing();
        return player;
    }

    private static CgMediaPlayer.Opened demuxer(Opener source, CgMediaCaps caps, @Nullable CgHlsSource playlists,
                                                boolean far, boolean pictures, int lines,
                                                Consumer<Closeable> opening) throws IOException {
        // Named as a playlist, it is not fetched once to see that it is one and again to read it
        if (playlists != null && namesPlaylist(playlists.url())) return stream(playlists, caps, far, pictures, lines, opening);
        CgByteSource bytes = source.open();
        opening.accept(bytes);
        try {
            if (playlists != null && isPlaylist(bytes)) {
                bytes.close();
                return stream(playlists, caps, far, pictures, lines, opening);
            }
            return new CgMediaPlayer.Opened(CgFfmpegDemuxer.open(bytes, caps), bytes, far);
        } catch (IOException | RuntimeException | UnsatisfiedLinkError e) {
            bytes.close();
            throw e;
        }
    }

    private static CgMediaPlayer.Opened stream(CgHlsSource playlists, CgMediaCaps caps, boolean far, boolean pictures,
                                               int lines, Consumer<Closeable> opening) throws IOException {
        CgHlsDemuxer stream = pictures ? CgHlsDemuxer.openForPictures(playlists, caps, opening)
                : CgHlsDemuxer.open(playlists, caps, lines, opening);
        return new CgMediaPlayer.Opened(stream, stream::stop, far);
    }

    private static boolean namesPlaylist(String url) {
        int query = url.indexOf('?');
        String path = query < 0 ? url : url.substring(0, query);
        return path.regionMatches(true, path.length() - 5, ".m3u8", 0, 5);
    }

    private static boolean isPlaylist(CgByteSource bytes) throws IOException {
        ByteBuffer head = ByteBuffer.allocate(10);
        while (head.hasRemaining() && bytes.read(head.position(), head) > 0) {
        }
        return CgHlsPlaylist.looksLike(head.array(), head.position());
    }
}
