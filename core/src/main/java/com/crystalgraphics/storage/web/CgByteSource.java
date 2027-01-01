package com.crystalgraphics.storage.web;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Map;

/**
 * A file read from anywhere in it, without fetching the whole: what a media player reads. A path, a resource id, a
 * {@code data:} URL, a web address or one a server's UI names, all the same way.
 *
 * <pre>{@code
 * try (CgByteSource video = CgByteSource.open("https://example.com/clip.webm")) {
 *     ByteBuffer head = ByteBuffer.allocateDirect(32 * 1024);
 *     int n = video.read(0, head);                     // blocks: never on the frame thread
 *     long size = video.length();                      // -1 until a read has learned it, or where nobody says
 *     video.read(size - 32 * 1024, tail);              // a range request, where the site takes them
 * }
 * }</pre>
 *
 * <ul>
 *   <li>{@link #read} answers as much as one block holds, often less than was asked: loop to fill a buffer.</li>
 *   <li>{@link #close} never waits, from any thread, and a read in progress then throws
 *       {@link InterruptedIOException}.</li>
 *   <li>One thread reads at a time.</li>
 *   <li>A site that takes no ranges is read from the start: going forward waits for everything between, and going
 *       back past what is kept starts again.</li>
 *   <li>A web address obeys the player's web settings and {@link CgWebPolicy}, as {@link CgWeb} does. Nothing is
 *       written to disk.</li>
 * </ul>
 */
public interface CgByteSource extends Closeable {

    /** Reads from {@code position} into {@code into}: how many bytes, at least one unless it is full, or -1 at the end. */
    int read(long position, ByteBuffer into) throws IOException;

    /** The whole size in bytes, or -1 while unknown. */
    long length();

    /** Whether a read far ahead costs no more than one here. */
    boolean seekable();

    @Override
    void close();

    /** {@code url} as {@link CgWeb#fetch} takes it. Nothing is opened or connected until the first read. */
    static CgByteSource open(String url) throws IOException {
        return open(url, false, Collections.emptyMap());
    }

    /**
     * For a URL a server's UI names, as {@link CgWeb.Request#fromServer}: a web one is read through that server, and
     * a file path is refused. {@link CgWeb#ofServer} marks an address the same way for {@link #open}.
     */
    static CgByteSource openFromServer(String url) throws IOException {
        return open(url, true, Collections.emptyMap());
    }

    /**
     * As {@link #open(String)}, sending {@code headers} with each request to that address's own origin: a signed-in
     * file's {@code Authorization}, {@code Cookie} or {@code Referer}. Only a web address takes them.
     *
     * <pre>{@code
     * CgByteSource.open(url, Map.of("Authorization", "Bearer " + token));
     * }</pre>
     */
    static CgByteSource open(String url, Map<String, String> headers) throws IOException {
        return open(url, false, headers);
    }

    /** Bytes already held: not copied, so leave them as they are. */
    static CgByteSource of(byte[] bytes) {
        return new CgMemoryByteSource(bytes);
    }

    private static CgByteSource open(String url, boolean fromServer, Map<String, String> headers) throws IOException {
        String at = url.trim();
        if (CgWeb.isOfServer(at)) {
            at = CgWeb.address(at);
            fromServer = true;
        }
        if (CgDataUrl.is(at)) return new CgMemoryByteSource(CgDataUrl.parse(at, 32 << 20).body());
        if (CgWebUrl.is(at)) {
            CgWebUrl web = CgWebUrl.parse(at);
            return new CgStreamByteSource(fromServer
                    ? CgWebRoute.Client.GAME.upstream(web)
                    : from -> {
                CgWebTransport request = CgWebTransport.request(web).policy(CgWeb.clientPolicy());
                headers.forEach((name, value) -> {
                    if (name.equalsIgnoreCase("cookie") || name.equalsIgnoreCase("referer")) request.identity(name, value);
                    else request.header(name, value);
                });
                return request.open(from);
            });
        }
        if (fromServer && !CgWebScheduler.isResourceId(at)) {
            throw new CgWebException("a server's UI cannot name a file: " + at);
        }
        File file = new File(at);
        if (file.isAbsolute() && file.isFile()) return new CgFileByteSource(file.toPath());
        return new CgStreamByteSource(new CgResourceUpstream(at));
    }
}
