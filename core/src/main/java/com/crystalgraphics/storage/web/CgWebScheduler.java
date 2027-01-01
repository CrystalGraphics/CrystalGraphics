package com.crystalgraphics.storage.web;

import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLoop;
import com.crystalgraphics.job.progress.CgProgress;
import com.crystalgraphics.job.progress.CgProgressTracker;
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
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Behind {@link CgWeb}: one fetch per URL however many ask, the cache before the network, the most urgent first, six
 * requests a host and sixteen overall, and a fetch nobody waits for stopped.
 */
final class CgWebScheduler {

    static final int PER_HOST = 6, OVERALL = 16;

    /** One exchange: {@link CgWebTransport}, or a test's. */
    interface Transport {
        CgWebResponse send(CgWebUrl url, CgWeb.Kind kind, CgWebPolicy policy, @Nullable CgWebEntry held,
                           BooleanSupplier cancelled, CgProgress progress) throws IOException;
    }

    /** The game connection in place of the web, for what a server's UI links to. */
    interface Route {
        /** What servers sent, kept apart from what sites did. */
        CgWebCache cache();

        /** Whether this connection's server has vouched for what is held of {@code url}. */
        boolean confirmed(String url);

        /** Why nothing can be asked now, or null. */
        @Nullable
        String refusal();

        /** Asks; {@code done} is told once, on any thread, an answer or why there is none. */
        void send(CgWebUrl url, CgWeb.Kind kind, @Nullable CgWebEntry held, BooleanSupplier cancelled,
                  CgProgress progress, BiConsumer<CgWebResponse, IOException> done);
    }

    static final Transport HTTP = (url, kind, policy, held, cancelled, progress) -> {
        CgWebTransport request = CgWebTransport.request(url).kind(kind).policy(policy).cancelledWhen(cancelled)
                .progress(progress);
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
        /** Fetched by the connected server. */
        final boolean routed;
        /** Null for {@code data:}, resource ids and files. */
        @Nullable
        final CgWebUrl web;
        final List<CgWebResource> holders = new ArrayList<>();
        final CgProgressTracker progress = new CgProgressTracker(System::currentTimeMillis);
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
        /** Whether the held copy may be shown before it is checked: always, but for one the server has yet to vouch for. */
        private boolean trusted;
        private volatile boolean wanted = true;
        /** A stale copy has been handed out: the check behind it is for the next ask, so it outlives its holders. */
        private /** What the ask that started this fetch wanted of the cache. */
 volatile Check check = Check.AS_NEEDED;
 boolean refreshing;

        private Slot(String url, CgWeb.Kind kind, boolean routed, @Nullable CgWebUrl web) {
            this.url = url;
            this.kind = kind;
            this.routed = routed;
            this.web = web;
        }

        @Nullable
        CgWebEntry entry() {
            return entry;
        }

        News now() {
            return news;
        }

        private static String key(CgWeb.Kind kind, boolean routed, String url) {
            return (routed ? "server " : "") + kind.name() + ' ' + url;
        }

        private String key() {
            return key(kind, routed, url);
        }

        /** What the per-host limit counts: the server is one host, whatever it fetches. */
        private String host() {
            return routed ? "server" : web.host() + ':' + web.effectivePort();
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
    @Nullable
    private final Route route;
    private final CgWebFailures routeFailures;

    private final Map<String, Slot> slots = new HashMap<>();
    private final List<Slot> queue = new ArrayList<>();
    private final Map<String, Integer> perHost = new HashMap<>();
    private int running;
    private long orders;

    CgWebScheduler(Supplier<CgWebCache> cache, Executor local, Executor network, LongSupplier clock,
                   Supplier<CgWebPolicy> policy, Transport transport) {
        this(cache, local, network, clock, policy, transport, null);
    }

    CgWebScheduler(Supplier<CgWebCache> cache, Executor local, Executor network, LongSupplier clock,
                   Supplier<CgWebPolicy> policy, Transport transport, @Nullable Route route) {
        this.cache = cache;
        this.local = local;
        this.network = network;
        this.clock = clock;
        this.policy = policy;
        this.transport = transport;
        this.failures = new CgWebFailures(clock);
        this.route = route;
        this.routeFailures = new CgWebFailures(clock);
    }

    private CgWebCache cache(Slot slot) {
        return slot.routed ? route.cache() : cache.get();
    }

    private CgWebFailures failures(Slot slot) {
        return slot.routed ? routeFailures : failures;
    }

    CgWebResource fetch(String url, CgWeb.Kind kind, CgWeb.Priority priority) {
        return fetch(url, kind, priority, false);
    }

    /** {@code fromServer} for a URL a server's UI names: the web through that server, and never a file of this machine. */
    CgWebResource fetch(String url, CgWeb.Kind kind, CgWeb.Priority priority, boolean fromServer) {
        return fetch(url, kind, priority, fromServer, Check.AS_NEEDED);
    }

    /** How far a fetch trusts the cached copy. */
    enum Check { AS_NEEDED, REVALIDATE, RELOAD }

    CgWebResource fetch(String url, CgWeb.Kind kind, CgWeb.Priority priority, boolean fromServer, Check check) {
        url = url.trim();
        if (CgWeb.isOfServer(url)) {
            url = CgWeb.address(url);
            fromServer = true;
        }
        CgWebUrl web = null;
        String bad = null;
        if (url.regionMatches(true, 0, "http:", 0, 5) || url.regionMatches(true, 0, "https:", 0, 6)) {
            try {
                web = CgWebUrl.parse(url);
                url = web.toString();
            } catch (CgWebException e) {
                bad = e.getMessage();
            }
        } else if (fromServer && !CgDataUrl.is(url) && !isResourceId(url)) {
            bad = "a server's UI cannot name a file: " + url;
        }
        boolean routed = fromServer && web != null;
        if (routed && route == null) bad = "no server route here";
        CgJobLoop loop = CgJob.isWorkerThread() ? null : CgJobLoop.current();
        CgWebResource resource;
        Slot start = null;
        synchronized (this) {
            // A refusal gets a slot of its own: what one caller may not name, another may
            String key = Slot.key(kind, routed, url);
            Slot slot = bad == null ? slots.get(key) : null;
            if (slot == null) {
                slot = new Slot(url, kind, routed, web);
                if (bad == null) slots.put(key, slot);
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
                // What an earlier connection's server sent is not this one's: ask before showing it
                boolean unvouched = slot.routed && news.state == CgWebResource.State.READY && !route.confirmed(slot.url);
                if (news.state == CgWebResource.State.FAILED || unvouched) {
                    slot.news = new News(CgWebResource.State.LOADING, null, news.version, null, null, null, null);
                }
                slot.check = check;
                if (news.state != CgWebResource.State.READY || stale || unvouched || check != Check.AS_NEEDED) {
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

    /** {@code namespace:path}, which resolves inside the game's assets; not a drive letter, and no way out. */
    static boolean isResourceId(String url) {
        return RESOURCE_ID.matcher(url).matches() && !url.contains("..");
    }

    private static final Pattern RESOURCE_ID = Pattern.compile("[a-z0-9_.-]{2,}:[a-z0-9_.-][a-z0-9_./-]*");

    /** Off the caller's thread: what there is without the network, then whether to ask it. */
    private void lookup(Slot slot) {
        try {
            if (slot.web == null) {
                local(slot);
                return;
            }
            String refusal = refusal(slot);
            if (refusal != null) {
                fail(slot, refusal);
                done(slot);
                return;
            }
            CgWebCache store = cache(slot);
            CgWebEntry entry = slot.check == Check.RELOAD ? null : store.get(slot.web);
            byte[] bytes = entry == null ? null : store.body(entry);
            slot.trusted = !slot.routed || route.confirmed(slot.url);
            if (bytes == null) {
                entry = null;
                misses.incrementAndGet();
            } else {
                CgWebEntry.Use use = entry.use(clock.getAsLong());
                if (slot.check == Check.REVALIDATE) use = CgWebEntry.Use.STALE_CHECK_FIRST;
                if (use == CgWebEntry.Use.FRESH && slot.trusted) {
                    hits.incrementAndGet();
                    ready(slot, entry, bytes);
                    done(slot);
                    return;
                }
                revalidated.incrementAndGet();
                // A picture never goes blank while it is checked; a sheet or a font is not handed over unchecked
                if (slot.trusted && (use == CgWebEntry.Use.STALE_SERVE_AND_CHECK || slot.kind == CgWeb.Kind.IMAGE)) {
                    synchronized (this) {
                        slot.refreshing = true;
                    }
                    ready(slot, entry, bytes);
                }
            }
            String blocked = failures(slot).blocked(slot.web);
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

    /** Why this slot's URL is not to be fetched at all now, or null. */
    @Nullable
    private String refusal(Slot slot) {
        if (slot.routed) return route.refusal();
        CgWebPolicy now = policy.get();
        if (now == null) return "web files are turned off in the settings";
        try {
            now.check(slot.web);
            return null;
        } catch (CgWebException refused) {
            return refused.getMessage();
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
            if (slot.routed) ask(slot);
            else network.execute(() -> request(slot));
        }
    }

    /** A request under way. Once it has said stop it keeps saying it: a holder joining as it unwinds gets its own. */
    private static final class Cancel implements BooleanSupplier {
        private final Slot slot;
        volatile boolean stopped;

        Cancel(Slot slot) {
            this.slot = slot;
        }

        @Override
        public boolean getAsBoolean() {
            if (!slot.wanted) stopped = true;
            return stopped;
        }
    }

    /** On a network thread. */
    private void request(Slot slot) {
        Cancel cancelled = new Cancel(slot);
        CgWebResponse response = null;
        Exception error = null;
        try (CgTrace.Zone zone = CgTrace.zone(CgChannels.WEB, slot.held == null ? "web.fetch" : "web.revalidate")) {
            CgWebPolicy now = policy.get();
            if (now == null) throw new CgWebException("web files are turned off in the settings");
            if (!cancelled.getAsBoolean()) response = transport.send(slot.web, slot.kind, now, slot.held, cancelled, slot.progress);
        } catch (IOException | RuntimeException e) {
            error = e;
        } catch (Throwable e) {
            // Unreported, the slot would still be loading and so be asked again, for ever
            error = new IOException(e.toString(), e);
        } finally {
            finish(slot, cancelled, response, error);
        }
    }

    /** Through the server: answered later, on whichever thread has it, and stored off it. */
    private void ask(Slot slot) {
        Cancel cancelled = new Cancel(slot);
        try {
            route.send(slot.web, slot.kind, slot.held, cancelled, slot.progress,
                    (response, error) -> local.execute(() -> finish(slot, cancelled, response, error)));
        } catch (RuntimeException e) {
            finish(slot, cancelled, null, e);
        }
    }

    /** The request is over: with an answer, with why not, or with neither where it was cancelled before it started. */
    private void finish(Slot slot, Cancel cancelled, @Nullable CgWebResponse response, @Nullable Exception error) {
        CgWebEntry held = slot.held;
        byte[] bytes = slot.heldBytes;
        try {
            if (response != null) {
                failures(slot).succeeded(slot.web);
                if (response.notModified()) {
                    if (held == null) throw new CgWebException(slot.web + ": HTTP 304", 304);
                    notModified.incrementAndGet();
                    ready(slot, cache(slot).renew(held, response), bytes);
                } else {
                    bytesIn.addAndGet(response.body().length);
                    ready(slot, cache(slot).store(slot.web, response), response.body());
                }
            } else if (error != null) {
                failed(slot, cancelled, held, bytes, error);
            }
        } catch (IOException | RuntimeException e) {
            failed(slot, cancelled, held, bytes, e);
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

    private void failed(Slot slot, Cancel cancelled, @Nullable CgWebEntry held, @Nullable byte[] bytes, Exception e) {
        // A transfer stopped because nobody wants it is no failure of the URL's
        if (cancelled.stopped) return;
        failed.incrementAndGet();
        // What the server has not vouched for never stands in
        standIn(slot, slot.trusted ? held : null, slot.trusted ? bytes : null, failures(slot).failed(slot.web, e));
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
            slot.refreshing = false;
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
        if (idle && slot.web != null) cache(slot).flush();
    }

    synchronized void released(CgWebResource resource) {
        Slot slot = resource.slot;
        if (!slot.holders.remove(resource) || !slot.holders.isEmpty() || slot.refreshing) return;
        slot.wanted = false;
        // A queued request is dropped here; a running one sees it is unwanted at its next read
        if (queue.remove(slot)) slot.busy = false;
        if (!slot.busy) slots.remove(slot.key(), slot);
    }

    /** Records a picture's size against its URL, off the caller's thread. */
    void picture(CgWebResource resource, int width, int height, int frames) {
        CgWebUrl web = resource.slot.web;
        if (web != null) local.execute(() -> cache(resource.slot).picture(web, width, height, frames));
    }

    /** Empties the cache of everything not in use, off the caller's thread. */
    void clear() {
        local.execute(() -> {
            List<String> used = new ArrayList<>();
            synchronized (this) {
                for (Slot slot : slots.values()) used.add(slot.url);
            }
            cache.get().clear(used::contains);
            if (route != null) route.cache().clear(used::contains);
        });
    }

    synchronized int slots() {
        return slots.size();
    }
}
