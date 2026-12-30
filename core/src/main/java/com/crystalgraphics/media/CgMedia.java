package com.crystalgraphics.media;

import com.crystalgraphics.job.CgJobLoop;
import com.crystalgraphics.media.demux.CgFfmpegDemuxer;
import com.crystalgraphics.storage.web.CgByteSource;

import java.io.IOException;

/**
 * Plays sound and video from a file, a resource id, a {@code data:} URL or a web address.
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

    private CgMedia() {
    }

    public static CgMediaPlayer open(String url) {
        return player(() -> CgByteSource.open(url), CgMediaCaps.forPath(url));
    }

    /** An address a server's UI named: fetched by the server and sent over the game's connection. */
    public static CgMediaPlayer openFromServer(String url) {
        return player(() -> CgByteSource.openFromServer(url), CgMediaCaps.strict());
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
        }, CgMediaCaps.strict());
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

    private static CgMediaPlayer player(Opener source, CgMediaCaps caps) {
        CgJobLoop caller = CgJobLoop.current();
        CgMediaPlayer player = new CgMediaPlayer(opening -> {
            CgByteSource bytes = source.open();
            opening.accept(bytes);
            try {
                return new CgMediaPlayer.Opened(CgFfmpegDemuxer.open(bytes, caps), bytes);
            } catch (IOException | RuntimeException | UnsatisfiedLinkError e) {
                bytes.close();
                throw e;
            }
        }, CgMediaThread.sink(), System::nanoTime, caller::post, CgMediaThread::wake, CgMediaThread.pictures());
        CgMediaThread.add(player);
        player.startDemuxing();
        return player;
    }
}
