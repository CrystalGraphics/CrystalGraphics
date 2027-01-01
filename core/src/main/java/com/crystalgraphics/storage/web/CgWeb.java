package com.crystalgraphics.storage.web;

import com.crystalgraphics.util.io.CgIO;
import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;
import com.crystalgraphics.job.reply.CgPendingReply;
import com.crystalgraphics.loading.task.CgLoadPlan;
import com.crystalgraphics.platform.service.CgCacheDirectory;
import com.crystalgraphics.settings.CgGraphicsSettings;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;

import javax.annotation.Nullable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Files by URL: {@code https:} (and {@code http:} where the player allows it) from the web through a cache,
 * {@code data:} URLs decoded, and resource ids and file paths read. Fetched off the calling thread, once however many
 * ask.
 *
 * <pre>{@code
 * CgWebResource banner = CgWeb.fetch("https://example.com/banner.webp").start();
 * banner.whenReady(bytes -> show(bytes));
 *
 * CgWeb.fetch(sheetUrl).kind(CgWeb.Kind.STYLESHEET).priority(CgWeb.Priority.SOON).start();
 * CgWeb.fetch("mymod:textures/gui/panel.png").start();          // a resource id, the same way
 *
 * // At loading, so the first screen has them
 * CgWeb.preload(plan, "mymod:web", List.of("https://example.com/a.png", "https://example.com/b.png"));
 * }</pre>
 *
 * <ul>
 *   <li>Release a resource when done with it; the cache keeps the file.</li>
 *   <li>The cache follows the site's headers, as a browser does: a copy past its freshness is checked before it is
 *       handed over. A picture, and an answer within its {@code stale-while-revalidate}, is handed over at once and
 *       checked behind, so listen with {@code onChange} where a newer one matters.</li>
 *   <li>{@link Request#revalidate} and {@link Request#reload} are a browser's reloads.</li>
 *   <li>A URL that failed answers failed, without asking, until its backoff passes.</li>
 *   <li>The player can turn web files off, or plain {@code http} on: {@code CgGraphicsSettings.WEB_FILE}.</li>
 * </ul>
 */
public final class CgWeb {

    /** What is fetched, which sets its size cap and whether it may arrive compressed. */
    public enum Kind {
        IMAGE(32 << 20, false),
        STYLESHEET(2 << 20, true),
        FONT(16 << 20, true),   // a Chinese or Japanese font is past 8 MB
        DATA(8 << 20, true),
        /** A whole sound or video, held in memory once read: {@code CgMedia.open(url)} streams one instead. */
        MEDIA(256 << 20, false);

        private final int maxBytes;
        private final boolean compressed;

        Kind(int maxBytes, boolean compressed) {
            this.maxBytes = maxBytes;
            this.compressed = compressed;
        }

        /** The largest body taken, after any compression is undone. */
        public int maxBytes() {
            return maxBytes;
        }

        /** Whether gzip and deflate are asked for: an image is compressed already. */
        public boolean compressed() {
            return compressed;
        }
    }

    /** How urgently: the highest first, and within one, the first asked. */
    public enum Priority {
        /** On screen now. */
        VISIBLE,
        /** Laid out, off screen. */
        SOON,
        /** Loading screens and a mod's preloads. */
        PREFETCH
    }

    /** A fetch being described; {@link #start} begins it. */
    public static final class Request {
        private final String url;
        private Kind kind = Kind.IMAGE;
        private Priority priority = Priority.VISIBLE;
        private boolean fromServer;
        private CgWebScheduler.Check check = CgWebScheduler.Check.AS_NEEDED;

        private Request(String url) {
            this.url = url;
        }

        /** {@code IMAGE} unless said. */
        public Request kind(Kind kind) {
            this.kind = kind;
            return this;
        }

        /** {@code VISIBLE} unless said. */
        public Request priority(Priority priority) {
            this.priority = priority;
            return this;
        }

        /**
         * For a URL a server's UI names: a web one is fetched by that server ({@link CgWebRoute}), so the player talks
         * only to the server, and a file path is refused. A resource id and a {@code data:} URL are as ever.
         */
        public Request fromServer() {
            this.fromServer = true;
            return this;
        }

        /**
         * Asks the site whether the cached copy is still current, however fresh it is; a browser's reload.
         *
         * <pre>{@code
         * CgWeb.fetch(url).revalidate().start().whenReady(this::show);   // a 304 costs no body
         * }</pre>
         */
        public Request revalidate() {
            this.check = CgWebScheduler.Check.REVALIDATE;
            return this;
        }

        /** Fetches it again, ignoring the cached copy; a browser's reload without cache. */
        public Request reload() {
            this.check = CgWebScheduler.Check.RELOAD;
            return this;
        }

        /** Begins, or joins, the fetch. Any thread. */
        public CgWebResource start() {
            return Shared.SCHEDULER.fetch(url, kind, priority, fromServer, check);
        }
    }

    static final String SERVER = "server+";

    /**
     * {@code url} marked as one a server's files name, for what keeps it: every fetch of it, then and later, goes
     * through that server ({@link CgWebRoute}), as {@link Request#fromServer} does for one fetch.
     *
     * <pre>{@code
     * String banner = CgWeb.ofServer(config.bannerUrl);      // "server+https://example.com/banner.webp"
     * CgImages.of(banner);                                   // asks the server, never the site
     * }</pre>
     *
     * <ul>
     *   <li>A {@code data:} URL is marked too, so it is held to a server's limits rather than this app's.</li>
     *   <li>A file of an editor project ({@link CgIO#isProject}) is empty: it is this computer's, and no server's to
     *       name.</li>
     *   <li>Anything else is returned as it is.</li>
     *   <li>The server fetches only what it allowed the player ({@link CgWebRoute#allow}), by the unmarked URL.</li>
     * </ul>
     */
    public static String ofServer(String url) {
        String trimmed = url.trim();
        if (CgIO.isProject(trimmed)) return "";
        return !isOfServer(trimmed) && (CgWebUrl.is(trimmed) || CgDataUrl.is(trimmed)) ? SERVER + trimmed : url;
    }

    /** Whether {@code url} is marked as a server's ({@link #ofServer}). */
    public static boolean isOfServer(String url) {
        return url.regionMatches(true, 0, SERVER, 0, SERVER.length());
    }

    /** {@code url} without a server's mark: the address itself. */
    public static String address(String url) {
        return isOfServer(url) ? url.substring(SERVER.length()) : url;
    }

    public static Request fetch(String url) {
        return new Request(url);
    }

    /**
     * Fetches {@code urls} into the cache as a loading-screen task named {@code task} ({@code <owner>:<name>}). A URL
     * that cannot be fetched does not fail the task: whoever shows it says so. Render thread, as in {@code onLoad}.
     */
    public static void preload(CgLoadPlan plan, String task, Collection<String> urls) {
        CgPendingReply<Void> all = new CgPendingReply<>(null);
        plan.track(task, all);
        preload(Shared.SCHEDULER, urls, all);
    }

    static void preload(CgWebScheduler scheduler, Collection<String> urls, CgPendingReply<Void> all) {
        if (urls.isEmpty()) {
            all.resolve(null);
            return;
        }
        List<CgWebResource> held = new ArrayList<>();
        for (String url : urls) held.add(scheduler.fetch(url, Kind.IMAGE, Priority.PREFETCH));
        int[] left = {held.size()};
        for (CgWebResource each : held) {
            Runnable one = () -> {
                each.release();
                if (--left[0] == 0) all.resolve(null);
            };
            each.whenReady(bytes -> one.run()).onFailure(why -> one.run());
        }
    }

    /**
     * Opens the cache now, so {@link #cachedPicture} answers from the first frame. The engine calls it on a worker as
     * a client starts; it reads the cache's index, so never on the frame thread.
     */
    public static void openCache() {
        Shared.cache();
    }

    /**
     * A web picture's size as last decoded, as {@code {width, height, frames}}, or null where the cache holds none.
     * Reads no file, so a frame may ask: until the cache has opened, in the background, it answers null.
     *
     * <pre>{@code
     * int[] size = CgWeb.cachedPicture("https://example.com/banner.webp");
     * if (size != null) layout(size[0], size[1]);       // before any byte of it is read
     * }</pre>
     */
    @Nullable
    public static int[] cachedPicture(String url) {
        CgWebCache cache = Shared.cache;
        if (cache == null) {
            CgJob.executor(CgJobLane.BACKGROUND).execute(Shared::cache);
            return null;
        }
        try {
            return cache.size(CgWebUrl.parse(url).toString());
        } catch (CgWebException notAUrl) {
            return null;
        }
    }

    /** Deletes every cached file no resource holds. */
    public static void clearCache() {
        Shared.SCHEDULER.clear();
    }

    /** The engine's, once a frame, on the {@code crystalgraphics.web} channel. */
    public static void traceCounters() {
        if (CgTrace.isEnabled(CgChannels.WEB)) trace(Shared.SCHEDULER);
    }

    static void trace(CgWebScheduler scheduler) {
        CgTrace.counter(CgChannels.WEB, "web-hits", scheduler.hits.get());
        CgTrace.counter(CgChannels.WEB, "web-misses", scheduler.misses.get());
        CgTrace.counter(CgChannels.WEB, "web-revalidated", scheduler.revalidated.get());
        CgTrace.counter(CgChannels.WEB, "web-not-modified", scheduler.notModified.get());
        CgTrace.counter(CgChannels.WEB, "web-failed", scheduler.failed.get());
        CgTrace.counter(CgChannels.WEB, "web-bytes-in", scheduler.bytesIn.get());
        CgTrace.counter(CgChannels.WEB, "web-in-flight", scheduler.inFlight.get());
    }

    /** The player's policy, or a refusal where they have web files turned off. */
    static CgWebPolicy clientPolicy() throws CgWebException {
        CgWebPolicy policy = Shared.policy();
        if (policy == null) throw new CgWebException("web files are turned off in the settings");
        return policy;
    }

    /** A scheduler on the engine's job and network threads. */
    static CgWebScheduler scheduler(Supplier<CgWebCache> cache,
                                    Supplier<CgWebPolicy> policy,
                                    CgWebScheduler.Route route) {
        return new CgWebScheduler(cache, CgJob.executor(CgJobLane.LATENCY), threads(), System::currentTimeMillis,
                policy, CgWebScheduler.HTTP, route);
    }

    /** The engine's one scheduler, made at the first use; its cache is opened on a worker. */
    private static final class Shared {

        static final CgWebScheduler SCHEDULER = CgWeb.scheduler(Shared::cache, Shared::policy, CgWebRoute.Client.GAME);

        private static volatile CgWebCache cache;

        private static CgWebPolicy policy() {
            return CgGraphicsSettings.WEB.get()
                    ? CgWebPolicy.client().allowHttp(CgGraphicsSettings.WEB_HTTP.get()) : null;
        }

        private static synchronized CgWebCache cache() {
            if (cache != null) return cache;
            Path directory = CgCacheDirectory.of("web");
            CgWebCache opened = directory == null ? CgWebCache.inMemory() : CgWebCache.open(directory);
            long automatic = opened.limit();
            CgGraphicsSettings.WEB_CACHE_MB.var().onChange(mb -> CgJob.executor(CgJobLane.BACKGROUND)
                    .execute(() -> opened.limit(mb > 0 ? (long) (mb * (1 << 20)) : automatic)));
            float mb = CgGraphicsSettings.WEB_CACHE_MB.get();
            if (mb > 0) opened.limit((long) (mb * (1 << 20)));
            Runtime.getRuntime().addShutdownHook(new Thread(opened::flush, "crystalgraphics-web-flush"));
            cache = opened;
            return cache;
        }
    }

    /** Transfers wait on sockets: on the job pool they would starve the CPU work queued behind them. */
    static ThreadPoolExecutor threads() {
        AtomicInteger count = new AtomicInteger();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(CgWebScheduler.OVERALL, CgWebScheduler.OVERALL, 10,
                TimeUnit.SECONDS, new LinkedBlockingQueue<>(), work -> {
                    Thread thread = new Thread(work, "crystalgraphics-web-" + count.incrementAndGet());
                    thread.setDaemon(true);
                    thread.setPriority(Thread.NORM_PRIORITY - 1);
                    return thread;
                });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private CgWeb() {
    }
}
