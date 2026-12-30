package com.crystalgraphics.media.demux.hls;

import com.crystalgraphics.storage.web.CgByteSource;

import javax.annotation.Nullable;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.Arrays;

/**
 * A media playlist's segments as one forward-only file, from a segment on: each is fetched whole when the reader reaches
 * it. A live one waits for more. One thread reads; {@link #close} from any thread ends a wait or a fetch. Its
 * {@link Guide} may end it early, for another variant to go on from {@link #leftAt}.
 */
final class CgHlsStream implements CgByteSource {

    private static final int MOST_SEGMENT = 64 << 20;

    /** Follows the segments of one variant. */
    interface Guide {
        /** Asked before each segment but the first: whether to end here. */
        boolean leave();

        /** A segment arrived whole. */
        void fetched(long bytes, long nanos);

        /** Asked as a segment arrives: whether to give it up and end here. */
        boolean abandon(long got, long total, long nanos, double seconds);
    }

    private static final class Abandoned extends IOException {
    }

    private final CgHlsSource list;
    @Nullable
    private final Guide guide;
    private long leftAt = -1;
    private boolean served;
    private CgHlsPlaylist playlist;
    /** The next segment, by its sequence number. */
    private long next;
    private byte[] chunk = new byte[0], before = new byte[0];
    private long chunkAt;
    @Nullable
    private CgHlsPlaylist.Range map;
    @Nullable
    private String keyUri;
    @Nullable
    private byte[] key;
    private volatile boolean closed;
    @Nullable
    private volatile CgByteSource fetching;

    CgHlsStream(CgHlsSource list, CgHlsPlaylist playlist, long from) {
        this(list, playlist, from, null);
    }

    CgHlsStream(CgHlsSource list, CgHlsPlaylist playlist, long from, @Nullable Guide guide) {
        this.guide = guide;
        this.list = list;
        this.playlist = playlist;
        next = from;
    }

    @Override
    public int read(long position, ByteBuffer into) throws IOException {
        while (position >= chunkAt + chunk.length) {
            byte[] more = more();
            if (more == null) return -1;
            before = chunk;
            chunkAt += chunk.length;
            chunk = more;
        }
        byte[] from = chunk;
        long at = position - chunkAt;
        if (at < 0) {
            from = before;
            at += before.length;
            if (at < 0) throw new IOException("A stream of segments cannot go back that far");
        }
        int count = (int) Math.min(into.remaining(), from.length - at);
        into.put(from, (int) at, count);
        return count;
    }

    /** The next segment's bytes, its initialisation first where that changed; null at the end. */
    @Nullable
    private byte[] more() throws IOException {
        if (leftAt >= 0) return null;
        CgHlsPlaylist.Segment segment = segment();
        if (segment == null) return null;
        if (served && guide != null && guide.leave()) {
            leftAt = segment.sequence();
            return null;
        }
        byte[] body;
        try {
            body = fetch(segment.at(), segment.duration());
        } catch (Abandoned e) {
            leftAt = segment.sequence();
            return null;
        }
        served = true;
        if (segment.key() != null) body = decrypt(segment, body);
        next = segment.sequence() + 1;
        if (segment.map() == null || segment.map().equals(map)) return body;
        map = segment.map();
        byte[] head = fetch(map, 0);
        byte[] both = Arrays.copyOf(head, head.length + body.length);
        System.arraycopy(body, 0, both, head.length, body.length);
        return both;
    }

    @Nullable
    private CgHlsPlaylist.Segment segment() throws IOException {
        while (true) {
            if (closed) throw new InterruptedIOException("closed");
            if (!playlist.segments().isEmpty()) {
                long first = playlist.segments().get(0).sequence();
                // Behind a live window: it has moved on, so go with it
                long at = Math.max(next, first) - first;
                if (at < playlist.segments().size()) return playlist.segments().get((int) at);
            }
            if (playlist.ended()) return null;
            synchronized (this) {
                try {
                    if (!closed) wait((long) (Math.max(1, playlist.targetDuration()) * 500));
                } catch (InterruptedException e) {
                    throw new InterruptedIOException("interrupted");
                }
            }
            if (!closed) playlist = list.load();
        }
    }

    /** The segment it ended before, for another variant to start at; -1 where it did not. */
    long leftAt() {
        return leftAt;
    }

    /** @param seconds the segment's length, 0 for what is not one */
    private byte[] fetch(CgHlsPlaylist.Range range, double seconds) throws IOException {
        long from = System.nanoTime();
        byte[] body = list.fetch(range.uri(), range.offset(), range.length(), MOST_SEGMENT, new CgHlsSource.Watch() {
            @Override
            public void opened(CgByteSource source) {
                fetching = source;
                if (closed) source.close();
            }

            @Override
            public void got(long got, long total) throws IOException {
                if (guide != null && seconds > 0 && guide.abandon(got, total, System.nanoTime() - from, seconds)) {
                    throw new Abandoned();
                }
            }
        });
        if (guide != null && seconds > 0) guide.fetched(body.length, System.nanoTime() - from);
        return body;
    }

    private byte[] decrypt(CgHlsPlaylist.Segment segment, byte[] body) throws IOException {
        if (!segment.key().equals(keyUri)) {
            key = list.fetch(segment.key(), 0, -1, 16, source -> {
            });
            keyUri = segment.key();
        }
        byte[] iv = segment.iv();
        if (iv == null) iv = ByteBuffer.allocate(16).putLong(8, segment.sequence()).array();
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return cipher.doFinal(body);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("A segment would not decrypt: " + e.getMessage());
        }
    }

    boolean closed() {
        return closed;
    }

    @Override
    public long length() {
        return -1;
    }

    @Override
    public boolean seekable() {
        return false;
    }

    @Override
    public synchronized void close() {
        closed = true;
        CgByteSource source = fetching;
        if (source != null) source.close();
        notifyAll();
    }
}
