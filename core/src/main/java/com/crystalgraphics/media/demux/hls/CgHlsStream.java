package com.crystalgraphics.media.demux.hls;

import com.crystalgraphics.storage.web.CgByteSource;

import javax.annotation.Nullable;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A media playlist's segments as one forward-only file, from a segment on: each is fetched whole when the reader reaches
 * it. A live one waits for more. One thread reads; {@link #close} from any thread ends a wait or a fetch. Its
 * {@link Guide} may end it early, for another variant to go on from {@link #leftAt}.
 */
final class CgHlsStream implements CgByteSource {

    private static final int MOST_SEGMENT = 64 << 20, MOST_FAILED_RELOADS = 8;
    private int failedReloads;
    /** The period of the segment last served. */
    private long period;

    /** Follows the segments of one variant. */
    interface Guide {
        /** Asked before each segment but the first: whether to end here. */
        boolean leave();

        /** A segment arrived whole. */
        void fetched(long bytes, long nanos);

        /** Asked as a segment arrives: whether to give it up and end here. */
        boolean abandon(long got, long total, long nanos, double seconds);

        /** How many seconds of segments to have coming, past the one just served. */
        default double ahead() {
            return 0;
        }
    }

    private static final class Abandoned extends IOException {
    }

    private final CgHlsSource list;
    @Nullable
    private final Guide guide;
    @Nullable
    private final CgHlsStore store;
    @Nullable
    private final Object reader;
    private long leftAt = -1;
    private boolean served;
    private long packedAt = -1;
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
        this(list, playlist, from, guide, null, null);
    }

    /** {@code store} holds what is fetched and fetches {@code reader}'s next segments; null fetches each as read. */
    CgHlsStream(CgHlsSource list, CgHlsPlaylist playlist, long from, @Nullable Guide guide,
                @Nullable CgHlsStore store, @Nullable Object reader) {
        this.store = store;
        this.reader = reader;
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
        // Past a discontinuity the timestamps start over, which takes another demuxer
        if (served && (segment.period() != period || guide != null && guide.leave())) {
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
        if (segment.key() != null) body = decrypt(segment, body);
        if (!served) packedAt = packedTime(body);
        served = true;
        period = segment.period();
        next = segment.sequence() + 1;
        fetchAhead();
        if (segment.map() == null || segment.map().equals(map)) return body;
        map = segment.map();
        byte[] head = fetch(map, 0);
        byte[] both = Arrays.copyOf(head, head.length + body.length);
        System.arraycopy(body, 0, both, head.length, body.length);
        return both;
    }

    private void fetchAhead() {
        if (store == null || guide == null || !playlist.ended() || playlist.segments().isEmpty()) return;
        double seconds = guide.ahead();
        List<CgHlsStore.Want> wants = new ArrayList<>();
        int at = (int) Math.max(0, next - playlist.segments().get(0).sequence());
        CgHlsPlaylist.Range head = map;
        for (; at < playlist.segments().size() && seconds > 0; at++) {
            CgHlsPlaylist.Segment segment = playlist.segments().get(at);
            if (segment.map() != null && !segment.map().equals(head)) wants.add(want(head = segment.map()));
            wants.add(want(segment.at()));
            seconds -= segment.duration();
        }
        store.ahead(reader, wants);
    }

    private CgHlsStore.Want want(CgHlsPlaylist.Range range) {
        return want(list, range);
    }

    /* As a reader of {@code list} asks the store for it */
    static CgHlsStore.Want want(CgHlsSource list, CgHlsPlaylist.Range range) {
        return new CgHlsStore.Want(list, range.uri(), range.offset(), range.length(), MOST_SEGMENT);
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
            if (closed) continue;
            try {
                playlist = list.load();
                failedReloads = 0;
            } catch (IOException e) {
                if (++failedReloads >= MOST_FAILED_RELOADS) throw e;
            }
        }
    }

    /**
     * Where the first segment served begins, in microseconds of the stream's own clock, where it is packed audio (plain
     * AAC or MP3): FFmpeg counts such a file from 0. -1 for a segment that carries its own times.
     */
    long packedAt() {
        return packedAt;
    }

    private static final byte[] TIMESTAMP = "com.apple.streaming.transportStreamTimestamp\0".getBytes(StandardCharsets.US_ASCII);

    /* RFC 8216 3.4: an ID3 PRIV frame holding a 33-bit MPEG-2 time, in 90 kHz ticks */
    static long packedTime(byte[] segment) {
        if (segment.length < 10 || segment[0] != 'I' || segment[1] != 'D' || segment[2] != '3') return -1;
        boolean syncsafe = segment[3] >= 4;
        long end = Math.min(segment.length, 10L + size(segment, 6, true));
        for (int at = 10; at + 10 <= end; ) {
            int length = size(segment, at + 4, syncsafe), data = at + 10;
            if (length <= 0 || data + length > end) break;
            if (segment[at] == 'P' && segment[at + 1] == 'R' && segment[at + 2] == 'I' && segment[at + 3] == 'V'
                    && length == TIMESTAMP.length + 8
                    && Arrays.equals(Arrays.copyOfRange(segment, data, data + TIMESTAMP.length), TIMESTAMP)) {
                long ticks = ByteBuffer.wrap(segment, data + TIMESTAMP.length, 8).getLong() & 0x1FFFFFFFFL;
                return ticks * 100 / 9;
            }
            at = data + length;
        }
        return -1;
    }

    private static int size(byte[] bytes, int at, boolean syncsafe) {
        int bits = syncsafe ? 7 : 8, size = 0;
        for (int i = 0; i < 4; i++) size = size << bits | bytes[at + i] & 0xFF;
        return size;
    }

    /** The segment it ended before, for another variant to start at; -1 where it did not. */
    long leftAt() {
        return leftAt;
    }

    /** @param seconds the segment's length, 0 for what is not one */
    private byte[] fetch(CgHlsPlaylist.Range range, double seconds) throws IOException {
        long from = System.nanoTime();
        boolean[] fetched = new boolean[1];
        CgHlsSource.Watch watch = new CgHlsSource.Watch() {
            @Override
            public void opened(CgByteSource source) {
                fetched[0] = true;
                fetching = source;
                if (closed) source.close();
            }

            @Override
            public void got(long got, long total) throws IOException {
                if (guide != null && seconds > 0 && guide.abandon(got, total, System.nanoTime() - from, seconds)) {
                    throw new Abandoned();
                }
            }
        };
        byte[] body = store == null
                ? list.fetch(range.uri(), range.offset(), range.length(), MOST_SEGMENT, watch)
                : store.get(want(range), watch, () -> closed);
        // One held or fetched ahead says nothing of the connection here
        if (fetched[0] && guide != null && seconds > 0) guide.fetched(body.length, System.nanoTime() - from);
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
