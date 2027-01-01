package com.crystalgraphics.media.demux.hls;

import com.crystalgraphics.storage.web.CgByteSource;
import com.crystalgraphics.variable.CgVar;

import javax.annotation.Nullable;
import java.io.Closeable;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * A recorded stream's segments in memory: those fetched, so a seek back reads nothing again, and those about to be
 * wanted, fetched ahead on a thread of its own, so a seek forward mostly does not either.
 *
 * <pre>{@code
 * CgHlsStore store = new CgHlsStore();
 * store.ahead("video", next);                 // what comes after here, nearest first; replaces what was said before
 * byte[] body = store.get(want, watch);       // held, or waited for where it is on its way, or fetched now
 * store.close();
 * }</pre>
 *
 * <ul>
 *   <li>Holds at most {@code crystalgraphics.media.segments} bytes, dropping what was used longest ago.</li>
 *   <li>The bytes are as they came, still encrypted where the stream is.</li>
 *   <li>A failed fetch ahead is dropped quietly: whoever then reads it fetches it and hears why.</li>
 * </ul>
 */
final class CgHlsStore implements Closeable {

    private static final int MOST_HELD = CgVar.integer("crystalgraphics.media.segments", 96 << 20, 0, 1 << 30,
            "The most bytes of a stream's segments held in memory for seeking, a player.").get();
    private static final long IDLE_MILLIS = 5_000;

    /** A segment to fetch: {@code length} bytes at {@code offset} of {@code uri} beside {@code source}. */
    record Want(CgHlsSource source, String uri, long offset, long length, int most) {
        String key() {
            return source.url() + '\n' + uri + '\n' + offset;
        }
    }

    /** Hears each fetch ahead that completed, for the connection's speed. */
    interface Meter {
        void fetched(long bytes, long nanos);
    }

    /* Thrown into a fetch ahead that is no longer wanted */
    private static final class Unwanted extends IOException {
    }

    @Nullable
    private final Meter meter;
    private final LinkedHashMap<String, byte[]> held = new LinkedHashMap<>(16, 0.75f, true);
    private long bytes;
    /* By which reader asked: video's and separate audio's */
    private final Map<Object, List<Want>> wanted = new LinkedHashMap<>();
    /* What is being fetched now, by anyone */
    private final List<String> fetching = new ArrayList<>(2);
    @Nullable
    private Thread thread;
    @Nullable
    private CgHlsSource.Watch ahead;
    private volatile boolean closed;
    /* Reads fetching now: nothing ahead starts beside one, which would halve what it gets */
    private int reading;

    CgHlsStore(@Nullable Meter meter) {
        this.meter = meter;
    }

    synchronized boolean has(Want want) {
        return held.containsKey(want.key());
    }

    /**
     * The segment's bytes: those held, those a fetch already under way brings, or fetched on this thread under
     * {@code watch}. {@code abandoned} ends a wait on someone else's fetch.
     */
    byte[] get(Want want, CgHlsSource.Watch watch, BooleanSupplier abandoned) throws IOException {
        String key = want.key();
        synchronized (this) {
            while (true) {
                byte[] have = held.get(key);
                if (have != null) return have;
                if (!fetching.contains(key)) break;
                if (abandoned.getAsBoolean()) throw new InterruptedIOException("closed");
                try {
                    wait(20);
                } catch (InterruptedException e) {
                    throw new InterruptedIOException("interrupted");
                }
            }
            fetching.add(key);
            reading++;
        }
        try {
            byte[] body = want.source().fetch(want.uri(), want.offset(), want.length(), want.most(), watch);
            put(key, body);
            return body;
        } finally {
            synchronized (this) {
                fetching.remove(key);
                reading--;
                notifyAll();
            }
        }
    }

    /** {@code reader}'s segments to come, nearest first, in place of what it last said. */
    synchronized void ahead(Object reader, List<Want> next) {
        if (closed || MOST_HELD == 0) return;
        wanted.put(reader, next);
        if (thread == null && nextWanted() != null) {
            thread = new Thread(this::run, "crystalgraphics-media-fetch");
            thread.setDaemon(true);
            thread.start();
        }
        notifyAll();
    }

    /** Drops what {@code reader} said it wants. */
    synchronized void forget(Object reader) {
        wanted.remove(reader);
    }

    /* The nearest of any reader's not held and not on its way: each reader's first, then each one's second */
    @Nullable
    private Want nextWanted() {
        if (reading > 0) return null;
        for (int depth = 0; ; depth++) {
            boolean any = false;
            for (List<Want> list : wanted.values()) {
                if (depth >= list.size()) continue;
                any = true;
                Want want = list.get(depth);
                if (!held.containsKey(want.key()) && !fetching.contains(want.key())) return want;
            }
            if (!any) return null;
        }
    }

    private synchronized boolean stillWanted(String key) {
        for (List<Want> list : wanted.values()) {
            for (Want want : list) if (want.key().equals(key)) return true;
        }
        return false;
    }

    private void run() {
        while (true) {
            Want want;
            synchronized (this) {
                want = closed ? null : nextWanted();
                if (want == null && !closed) {
                    try {
                        wait(IDLE_MILLIS);
                    } catch (InterruptedException ignored) {
                        // Falls through to look again
                    }
                    want = closed ? null : nextWanted();
                }
                if (want == null) {
                    thread = null;
                    return;
                }
                fetching.add(want.key());
            }
            fetch(want);
        }
    }

    private void fetch(Want want) {
        String key = want.key();
        AtomicReference<CgByteSource> open = new AtomicReference<>();
        try {
            long from = System.nanoTime();
            byte[] body = want.source().fetch(want.uri(), want.offset(), want.length(), want.most(), new CgHlsSource.Watch() {
                @Override
                public void opened(CgByteSource source) {
                    open.set(source);
                    if (closed) source.close();
                }

                @Override
                public void got(long got, long total) throws IOException {
                    if (closed || !stillWanted(key)) throw new Unwanted();
                }
            });
            put(key, body);
            if (meter != null) meter.fetched(body.length, System.nanoTime() - from);
        } catch (IOException e) {
            synchronized (this) {
                // Not asked for again from here
                for (List<Want> list : wanted.values()) {
                    if (!(e instanceof Unwanted)) list.removeIf(w -> w.key().equals(key));
                }
            }
        } finally {
            synchronized (this) {
                fetching.remove(key);
                notifyAll();
            }
        }
    }

    private synchronized void put(String key, byte[] body) {
        if (closed || body.length > MOST_HELD) return;
        byte[] was = held.put(key, body);
        bytes += body.length - (was == null ? 0 : was.length);
        for (Iterator<byte[]> eldest = held.values().iterator(); bytes > MOST_HELD && eldest.hasNext(); ) {
            bytes -= eldest.next().length;
            eldest.remove();
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        wanted.clear();
        held.clear();
        bytes = 0;
        notifyAll();
    }
}
