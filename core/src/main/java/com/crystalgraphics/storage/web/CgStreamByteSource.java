package com.crystalgraphics.storage.web;

import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;

import javax.annotation.Nullable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Random access over something read forward: one stream, its blocks kept ({@link CgBlockCache}), and another stream
 * opened where a read is behind it or far ahead. No thread of its own: a read pulls what it needs, and whoever reads
 * ahead does so by reading.
 */
final class CgStreamByteSource implements CgByteSource {

    /** Where the bytes come from. */
    interface Upstream {
        /** A stream from {@code from}, or from 0 where it cannot start elsewhere. */
        Opened open(long from) throws IOException;
    }

    /**
     * @param at     where the stream starts: what was asked, or 0
     * @param length the whole resource's, or -1
     * @param ranged whether it can start anywhere
     */
    record Opened(InputStream in, long at, long length, boolean ranged) {
    }

    private static final int BLOCK = CgBlockCache.BLOCK;
    /** Read through rather than open again: a connection costs more than this many bytes. */
    static final long SKIP = 512 * 1024;
    private static final int RETRIES = 3;

    private final Upstream upstream;
    private final CgBlockCache cache;
    private final CgBlockCache.Blocks blocks = new CgBlockCache.Blocks();
    private final byte[] chunk = new byte[BLOCK];
    /* Held by a read, which may be connecting for tens of seconds: close() never waits for it */
    private final ReentrantLock reading = new ReentrantLock();

    @Nullable private volatile InputStream stream;
    private long streamAt;
    private volatile long length = -1;
    private volatile boolean ranged = true;
    private volatile boolean closed;

    CgStreamByteSource(Upstream upstream) {
        this(upstream, CgBlockCache.SHARED);
    }

    CgStreamByteSource(Upstream upstream, CgBlockCache cache) {
        this.upstream = upstream;
        this.cache = cache;
    }

    @Override
    public int read(long position, ByteBuffer into) throws IOException {
        reading.lock();
        try {
            return readHeld(position, into);
        } finally {
            reading.unlock();
            // Closed meanwhile, its job found this held
            if (closed) releaseIfFree();
        }
    }

    private int readHeld(long position, ByteBuffer into) throws IOException {
        if (position < 0) throw new IOException("a position before the start");
        if (!into.hasRemaining()) return 0;
        int index = (int) (position / BLOCK), from = (int) (position % BLOCK);
        for (int failures = 0; ; ) {
            if (closed) throw new InterruptedIOException("closed");
            if (length >= 0 && position >= length) return -1;
            int copied = cache.read(blocks, index, from, into);
            if (copied > 0) return copied;
            // A short block is the last one
            if (copied == 0) return -1;
            try {
                fill(index);
            } catch (InterruptedIOException e) {
                if (closed || ++failures >= RETRIES) throw e;
                drop();
            } catch (CgWebException e) {
                // An answer, not a broken connection
                drop();
                throw e;
            } catch (IOException e) {
                drop();
                if (closed) throw new InterruptedIOException("closed");
                if (++failures >= RETRIES) throw e;
            }
        }
    }

    /** Reads on until block {@code index} is held, or the end is known to be before it. */
    private void fill(int index) throws IOException {
        long start = (long) index * BLOCK;
        InputStream in = stream;
        if (in == null || streamAt > start || ranged && start - streamAt > SKIP) in = openAt(start);
        while (streamAt <= start) {
            if (closed) throw new InterruptedIOException("closed");
            int block = (int) (streamAt / BLOCK), got = 0;
            for (int n; got < BLOCK && (n = in.read(chunk, got, BLOCK - got)) >= 0; ) got += n;
            if (got < BLOCK) {
                long end = streamAt + got;
                if (length >= 0 && end < length) throw new IOException("the body was cut off");
                length = end;
                cache.put(blocks, block, chunk, got);
                streamAt = end;
                drop();
                return;
            }
            cache.put(blocks, block, chunk, got);
            streamAt += got;
        }
    }

    private InputStream openAt(long start) throws IOException {
        drop();
        Opened opened = upstream.open(ranged ? start : 0);
        if (opened.length() >= 0) length = opened.length();
        ranged = opened.ranged();
        streamAt = opened.at();
        InputStream in = opened.in();
        stream = in;
        // Closed while connecting
        if (closed) {
            drop();
            throw new InterruptedIOException("closed");
        }
        if (streamAt > start || streamAt % BLOCK != 0) throw new CgWebException("a stream from the wrong place");
        return in;
    }

    private void drop() {
        InputStream in = stream;
        stream = null;
        if (in != null) closeQuietly(in);
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
        }
    }

    @Override
    public long length() {
        return length;
    }

    @Override
    public boolean seekable() {
        return ranged;
    }

    /** Never waits: a read in progress is woken by closing its stream from a worker. */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        CgJob.executor(CgJobLane.BACKGROUND).execute(() -> {
            InputStream in = stream;
            if (in != null) closeQuietly(in);
            releaseIfFree();
        });
    }

    /* What a closed source held, unless a read has it: that read releases it as it ends */
    boolean releaseIfFree() {
        if (!reading.tryLock()) return false;
        try {
            stream = null;
            cache.drop(blocks);
            return true;
        } finally {
            reading.unlock();
        }
    }
}
