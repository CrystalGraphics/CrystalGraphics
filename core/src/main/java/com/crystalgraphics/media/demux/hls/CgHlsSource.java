package com.crystalgraphics.media.demux.hls;

import com.crystalgraphics.storage.web.CgByteSource;
import com.crystalgraphics.storage.web.CgWebUrl;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Where a playlist is and how addresses beside it are read, under the same rules as the playlist's own: a web one can
 * only name web addresses.
 *
 * <pre>{@code
 * CgHlsSource at = new CgHlsSource("https://host/v/index.m3u8", CgByteSource::open);
 * CgHlsPlaylist list = at.load();
 * }</pre>
 */
public record CgHlsSource(String url, Fetch fetch) {

    private static final int MOST_PLAYLIST = 4 << 20;

    /** {@link CgByteSource#open}, or {@link CgByteSource#openFromServer}. */
    public interface Fetch {
        CgByteSource open(String url) throws IOException;
    }

    /** Follows one read, and may end it by throwing. */
    interface Watch {
        void opened(CgByteSource source);

        /** @param total the bytes asked for, or -1 where nobody says */
        default void got(long got, long total) throws IOException {
        }
    }

    private static final Map<String, byte[]> offered = new ConcurrentHashMap<>();
    private static final int MOST_OFFERED = 4;

    /**
     * Gives the playlist at {@code url}, already downloaded by whoever found it, to the next {@link #load} of it, which
     * then fetches nothing. Used once.
     *
     * <pre>{@code
     * CgHlsSource.offer(master, text);      // as a look-up read it
     * CgMedia.open(master).play();
     * }</pre>
     */
    public static void offer(String url, byte[] playlist) {
        if (offered.size() >= MOST_OFFERED) offered.clear();
        offered.put(url, playlist);
    }

    public CgHlsPlaylist load() throws IOException {
        byte[] given = offered.remove(url);
        byte[] text = given != null ? given : read(url, 0, -1, MOST_PLAYLIST, source -> {
        });
        return CgHlsPlaylist.parse(new String(text, StandardCharsets.UTF_8));
    }

    /** The playlist {@code reference} names, read the same way. */
    public CgHlsSource beside(String reference) throws IOException {
        return new CgHlsSource(resolve(reference), fetch);
    }

    byte[] fetch(String reference, long offset, long length, int most, Watch watch) throws IOException {
        return read(resolve(reference), offset, length, most, watch);
    }

    String resolve(String reference) throws IOException {
        if (CgWebUrl.is(url)) return CgWebUrl.parse(url).resolve(reference).toString();
        if (CgWebUrl.is(reference)) return reference;
        // A colon too: mymod:index.m3u8 has no slash
        int slash = Math.max(url.lastIndexOf(':'), Math.max(url.lastIndexOf('/'), url.lastIndexOf('\\')));
        // Beside a file or a resource id: relative names only
        if (slash < 0 || reference.indexOf(':') >= 0 || reference.startsWith("/") || reference.startsWith("\\")) {
            throw new IOException("A playlist here can only name files beside it, not " + reference);
        }
        return url.substring(0, slash + 1) + reference;
    }

    private byte[] read(String at, long offset, long length, int most, Watch watch) throws IOException {
        if (length > most) throw new IOException(at + " is over " + most + " bytes");
        try (CgByteSource source = fetch.open(at)) {
            watch.opened(source);
            ByteBuffer block = ByteBuffer.allocate(64 << 10);
            ByteArrayOutputStream out = new ByteArrayOutputStream(length > 0 ? (int) length : block.capacity());
            while (length < 0 || out.size() < length) {
                block.clear();
                if (length >= 0) block.limit((int) Math.min(block.capacity(), length - out.size()));
                int n = source.read(offset + out.size(), block);
                if (n < 0) break;
                out.write(block.array(), 0, n);
                watch.got(out.size(), length >= 0 ? length : source.length());
                if (out.size() > most) throw new IOException(at + " is over " + most + " bytes");
            }
            if (length >= 0 && out.size() < length) throw new IOException(at + " ended early");
            return out.toByteArray();
        }
    }
}
