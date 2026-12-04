package com.crystalgraphics.storage.web;

import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLoop;
import com.crystalgraphics.storage.download.CgDownloads;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.io.CgIO;
import com.crystalgraphics.util.trace.CgChannels;

import javax.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Behind {@link CgWeb}: one fetch per URL however many ask, the cache before the network, the most urgent first, six
 * requests a host and sixteen overall, and a fetch nobody waits for stopped.
 */
final class CgWebScheduler {

    static final int PER_HOST = 6, OVERALL = 16;

    /** One exchange: {@link CgWebTransport}, or a test's. */
    interface Transport {
        CgWebResponse send(CgWebUrl url, CgWeb.Kind kind, CgWebPolicy policy, @Nullable CgWebEntry held,
                           BooleanSupplier cancelled) throws IOException;
    }

    static final Transport HTTP = (url, kind, policy, held, cancelled) -> {
        CgWebTransport request = CgWebTransport.request(url).kind(kind).policy(policy).cancelledWhen(cancelled);
        if (held != null) request.ifNoneMatch(held.etag()).ifModifiedSince(held.lastModified());
        return request.send();
    };

    /** What a slot has, replaced whole so a reader on any thread sees one consistent state. */
    record News(CgWebResource.State state, @Nullable byte[] bytes, int version, @Nullable String hash,
                @Nullable String failure, @Nullable String mimeType, @Nullable String answeredBy) {

        static final News NOTHING = new News(CgWebResource.State.LOADING, null, 0, null, null, null, null);
    }

    /** One URL in use: who holds it, what it has, and the fetch under way. Guarded by the scheduler. */
    static final class Slot {
        final String url;
        final CgWeb.Kind kind;
        /** Null for {@code data:}, resource ids and files. */
        @Nullable
        final CgWebUrl web;
        final List<CgWebResource> holders = new ArrayList<>();
        private volatile News news = News.NOTHING;
        /** A lookup or a request is queued or running. */
        private boolean busy;
        /** What the bytes came from, which says when to check again. */
        @Nullable
        private CgWebEntry entry;
        /** For the queued request: the held copy to condition on, and its bytes. */
        @Nullable
        private CgWebEntry held;
        @Nullable
        private byte[] heldBytes;
        private long order;
        private volatile boolean wanted = true;

        private Slot(String url, CgWeb.Kind kind, @Nullable CgWebUrl web) {
            this.url = url;
            this.kind = kind;
            this.web = web;
        }

        News now() {
            return news;
        }

        private String key() {
            return kind.name() + ' ' + url;
        }

        private String host() {
            return web.host() + ':' + web.effectivePort();
        }

        private CgWeb.Priority priority() {
            CgWeb.Priority best = CgWeb.Priority.PREFETCH;
            for (CgWebResource each : holders) {
                if (each.priority.ordinal() < best.ordinal()) best = each.priority;
            }
            return best;
        }
    }

    final AtomicLong hits = new AtomicLong(), misses = new AtomicLong(), revalidated = new AtomicLong(),
            notModified = new AtomicLong(), failed = new AtomicLong(), bytesIn = new AtomicLong(),
            inFlight = new AtomicLong();

    private final Supplier<CgWebCache> cache;
    /** Short work off the caller's thread: the cache, {@code data:} and files. */
    private final Executor local;
    /** Blocking transfers. */
    private final Executor network;
    private final LongSupplier clock;
    /** The policy now, or null while web files are turned off. */
    private final Supplier<CgWebPolicy> policy;
    private final Transport transport;
    private final CgWebFailures failures;

    private final Map<String, Slot> slots = new HashMap<>();
    private final List<Slot> queue = new ArrayList<>();
    private final Map<String, Integer> perHost = new HashMap<>();
    private int running;
    private long orders;

    CgWebScheduler(Supplier<CgWebCache> cache, Executor local, Executor network, LongSupplier clock,
                   Supplier<CgWebPolicy> policy, Transport transport) {
        this.cache = cache;
        this.local = local;
        this.network = network;
        this.clock = clock;
        this.policy = policy;
        this.transport = transport;
        this.failures = new CgWebFailures(clock);
    }

    CgWebResource fetch(String url, CgWeb.Kind kind, CgWeb.Priority priority) {
        url = url.trim();
        CgWebUrl web = null;
        String bad = null;
        if (url.regionMatches(true, 0, "http:", 0, 5) || url.regionMatches(true, 0, "https:", 0, 6)) {
            try {
                web = CgWebUrl.parse(url);
                url = web.toString();
            } catch (CgWebException e) {
                bad = e.getMessage();
            }
        }
        CgJobLoop loop = CgJob.isWorkerThread() ? null : CgJobLoop.current();
        CgWebResource resource;
        Slot start = null;
        synchronized (this) {
            String key = kind.name() + ' ' + url;
            Slot slot = slots.get(key);
            if (slot == null) {
                slot = new Slot(url, kind, web);
                slots.put(key, slot);
            }
            resource = new CgWebResource(this, slot, loop, priority);
            slot.holders.add(resource);
            slot.wanted = true;
            News news = slot.news;
            if (bad != null) {
                slot.news = new News(CgWebResource.State.FAILED, null, 0, null, bad, null, null);
            } else if (!slot.busy) {
                // New, failed before (the backoff decides whether to ask), or held and gone stale
                boolean stale = news.state == CgWebResource.State.READY && slot.entry != null
                        && slot.entry.use(clock.getAsLong()) != CgWebEntry.Use.FRESH;
                if (news.state == CgWebResource.State.FAILED) {
                    slot.news = new News(CgWebResource.State.LOADING, null, news.version, null, null, null, null);
                }
                if (news.state != CgWebResource.State.READY || stale) {
                    slot.busy = true;
                    start = slot;
                }
            }
        }
        if (start != null) {
            Slot slot = start;
            local.execute(() -> lookup(slot));
        }
        return resource;
    }

    /** Off the caller's thread: what there is without the network, then whether to ask it. */
    private void lookup(Slot slot) {
        try {
            if (slot.web == null) {
                local(slot);
                return;
            }
            CgWebPolicy now = policy.get();
            if (now == null) {
                fail(slot, "web files are turned off in the settings");
                done(slot);
                return;
            }
            try {
                now.check(slot.web);
            } catch (CgWebException refused) {
                fail(slot, refused.getMessage());
                done(slot);
                return;
            }
            CgWebEntry entry = cache.get().get(slot.web);
            byte[] bytes = entry == null ? null : cache.get().body(entry);
            if (bytes == null) {
                entry = null;
                misses.incrementAndGet();
            } else {
                CgWebEntry.Use use = entry.use(clock.getAsLong());
                if (use == CgWebEntry.Use.FRESH) {
                    hits.incrementAndGet();
                    ready(slot, entry, bytes);
                    done(slot);
                    return;
                }
                revalidated.incrementAndGet();
                // A picture never goes blank while it is checked; a sheet or a font is not handed over unchecked
                if (use == CgWebEntry.Use.STALE_SERVE_AND_CHECK || slot.kind == CgWeb.Kind.IMAGE) {
                    ready(slot, entry, bytes);
                }
            }
            String blocked = failures.blocked(slot.web);
            if (blocked != null) {
                standIn(slot, entry, bytes, blocked);
                done(slot);
                return;
            }
            synchronized (this) {
                slot.held = entry;
                slot.heldBytes = bytes;
                slot.order = orders++;
                queue.add(slot);
            }
            dispatch();
        } catch (RuntimeException e) {
            fail(slot, CgDownloads.describe(e));
            done(slot);
        }
    }

    private void local(Slot slot) {
        try {
            byte[] bytes;
            String mime = null;
            if (CgDataUrl.is(slot.url)) {
                CgDataUrl data = CgDataUrl.parse(slot.url, slot.kind.maxBytes());
                bytes = data.body();
                mime = data.mimeType();
            } else {
                bytes = read(slot.url, slot.kind.maxBytes());
            }
            publish(slot, new News(CgWebResource.State.READY, bytes, 1, null, null, mime, null));
        } catch (IOException e) {
            fail(slot, CgDataUrl.describe(slot.url) + ": " + e.getMessage());
        }
        done(slot);
    }

    private static byte[] read(String path, int cap) throws IOException {
        try (InputStream in = CgIO.openStream(path)) {
            if (in == null) throw new IOException("no such file");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            for (int n; (n = in.read(buffer)) >= 0; ) {
                if (out.size() + n > cap) throw new IOException("over " + cap + " bytes");
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }

    /** Starts the most urgent queued requests that the limits allow. */
    private void dispatch() {
        while (true) {
            Slot next = null;
            synchronized (this) {
                if (running >= OVERALL) return;
                CgWeb.Priority best = null;
                for (Slot slot : queue) {
                    if (perHost.getOrDefault(slot.host(), 0) >= PER_HOST) continue;
                    CgWeb.Priority priority = slot.priority();
                    if (next == null || priority.ordinal() < best.ordinal()
                            || priority == best && slot.order < next.order) {
                        next = slot;
                        best = priority;
                    }
                }
                if (next == null) return;
                queue.remove(next);
                perHost.merge(next.host(), 1, Integer::sum);
                inFlight.set(++running);
            }
            Slot slot = next;
            network.execute(() -> request(slot));
        }
    }

    /** On a network thread. */
    private void request(Slot slot) {
        CgWebEntry held = slot.held;
        byte[] bytes = slot.heldBytes;
        // Once it has said stop, it keeps saying it: a holder joining as the transfer unwinds gets a fresh one
        boolean[] stopped = {false};
        BooleanSupplier cancelled = () -> stopped[0] |= !slot.wanted;
        try (CgTrace.Zone zone = CgTrace.zone(CgChannels.WEB, held == null ? "web.fetch" : "web.revalidate")) {
            CgWebPolicy now = policy.get();
            if (now == null) throw new CgWebException("web files are turned off in the settings");
            if (cancelled.getAsBoolean()) return;
            CgWebResponse response = transport.send(slot.web, slot.kind, now, held, cancelled);
            failures.succeeded(slot.web);
            if (response.notModified()) {
                if (held == null) throw new CgWebException(slot.web + ": HTTP 304", 304);
                notModified.incrementAndGet();
                ready(slot, cache.get().renew(held, response), bytes);
            } else {
                bytesIn.addAndGet(response.body().length);
                ready(slot, cache.get().store(slot.web, response), response.body());
            }
        } catch (IOException | RuntimeException e) {
            // A transfer stopped because nobody wants it is no failure of the URL's
            if (!stopped[0]) {
                failed.incrementAndGet();
                standIn(slot, held, bytes, failures.failed(slot.web, e));
            }
        } finally {
            synchronized (this) {
                slot.held = null;
                slot.heldBytes = null;
                perHost.merge(slot.host(), -1, Integer::sum);
                perHost.remove(slot.host(), 0);
                inFlight.set(--running);
            }
            done(slot);
            dispatch();
        }
    }

    /** The network cannot answer: the held copy where it may stand in, else the failure. */
    private void standIn(Slot slot, @Nullable CgWebEntry held, @Nullable byte[] bytes, String why) {
        if (held != null && bytes != null) {
            if (held.usableOnError()) ready(slot, held, bytes);
            else fail(slot, why);
        } else if (slot.news.state != CgWebResource.State.READY || !slot.entry.usableOnError()) {
            // What is on screen stays there when only the cache has lost it
            fail(slot, why);
        }
    }

    private void ready(Slot slot, CgWebEntry entry, byte[] bytes) {
        News before = slot.news;
        boolean same = before.state == CgWebResource.State.READY && entry.hash().equals(before.hash);
        synchronized (this) {
            slot.entry = entry;
        }
        // The same bytes again are the same version, and the same array
        publish(slot, new News(CgWebResource.State.READY, same ? before.bytes : bytes,
                same ? before.version : before.version + 1, entry.hash(), null,
                entry.headers().get("content-type"), entry.answeredBy()));
    }

    private void fail(Slot slot, String why) {
        publish(slot, new News(CgWebResource.State.FAILED, null, slot.news.version, null, why, null, null));
    }

    private void publish(Slot slot, News news) {
        List<CgWebResource> holders;
        synchronized (this) {
            News before = slot.news;
            slot.news = news;
            if (before.state == news.state && before.version == news.version) return;
            holders = new ArrayList<>(slot.holders);
        }
        holders.forEach(CgWebResource::signal);
    }

    /** The slot's fetch is over: forget a slot nobody holds, restart one asked for again as it was being dropped. */
    private void done(Slot slot) {
        boolean again = false, idle;
        synchronized (this) {
            slot.busy = false;
            if (slot.holders.isEmpty()) {
                slots.remove(slot.key(), slot);
            } else if (slot.news.state == CgWebResource.State.LOADING) {
                slot.busy = true;
                again = true;
            }
            idle = running == 0 && queue.isEmpty();
        }
        if (again) local.execute(() -> lookup(slot));
        // Written as a burst ends, not at the next change
        if (idle && slot.web != null) cache.get().flush();
    }

    synchronized void released(CgWebResource resource) {
        Slot slot = resource.slot;
        if (!slot.holders.remove(resource) || !slot.holders.isEmpty()) return;
        slot.wanted = false;
        // A queued request is dropped here; a running one sees it is unwanted at its next read
        if (queue.remove(slot)) slot.busy = false;
        if (!slot.busy) slots.remove(slot.key(), slot);
    }

    /** Records a picture's size against its URL, off the caller's thread. */
    void picture(CgWebResource resource, int width, int height, int frames) {
        CgWebUrl web = resource.slot.web;
        if (web != null) local.execute(() -> cache.get().picture(web, width, height, frames));
    }

    /** Empties the cache of everything not in use, off the caller's thread. */
    void clear() {
        local.execute(() -> {
            List<String> used = new ArrayList<>();
            synchronized (this) {
                for (Slot slot : slots.values()) used.add(slot.url);
            }
            cache.get().clear(used::contains);
        });
    }

    synchronized int slots() {
        return slots.size();
    }
}
