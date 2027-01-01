package com.crystalgraphics.storage.web;

import com.crystalgraphics.job.progress.CgProgress;
import com.crystalgraphics.media.image.cache.CgWebpConversions;
import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLoop;
import com.crystalgraphics.job.reply.CgReply;
import com.crystalgraphics.net.CgNetwork;
import com.crystalgraphics.net.CgPeer;
import com.crystalgraphics.net.CgRequest;
import com.crystalgraphics.net.protocol.CgProtocolConnection;
import com.crystalgraphics.platform.service.CgCacheDirectory;
import com.crystalgraphics.serialization.CgCodec;
import com.crystalgraphics.serialization.CgCodecs;
import com.crystalgraphics.settings.CgGraphicsSettings;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;
import com.crystalgraphics.variable.CgVar;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Web files for a server's UIs, fetched by the server and sent over the game connection, so a player talks to no site
 * their server's UI links to. The server fetches only what it has said it will show that player.
 *
 * <pre>{@code
 * // server: before sending a UI, say what it links to, its style sheets apart
 * CgWebRoute.allow(player.getUUID(), List.of("https://example.com/banner.webp"));
 * CgWebRoute.allowSheets(player.getUUID(), List.of("https://example.com/menu.css"));
 *
 * // client: ask for what a server's UI links to like this, never as an ordinary fetch
 * CgWeb.fetch("https://example.com/banner.webp").fromServer().start().whenReady(this::show);
 * }</pre>
 *
 * <ul>
 *   <li>A URL not allowed for the player is refused, whoever asks. What was allowed as a style sheet also allows
 *       what it links to, once sent; an {@code @import} it holds is a sheet in turn.</li>
 *   <li>The server fetches public addresses only, keeps one cache for every player, and sends a GIF as the smaller
 *       animated WebP.</li>
 *   <li>A file is held to its kind's cap, as a direct fetch is; one over 4 MB crosses in pieces, asked for in order,
 *       and is counted against the player's minute whole when the first is sent.</li>
 *   <li>Either side can turn it off: {@code CgGraphicsSettings.WEB_ROUTE} on the server, {@code WEB_FROM_SERVERS} on
 *       the client.</li>
 *   <li>{@code -Dcrystalgraphics.web.route.local=true} lets a server fetch private and local addresses, for tests.</li>
 * </ul>
 */
public final class CgWebRoute {

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    /** The most one answer holds, under the connection's own limit on a message. */
    static final int PIECE = 4 << 20;
    /** The files one player may be partway through; past it the oldest is dropped. */
    static final int MAX_DOWNLOADS = 8;
    private static final long DOWNLOAD_IDLE_MILLIS = 300_000;

    static final String OFF = "crystalgraphics/web_route_off";
    static final String NOT_SENT = "crystalgraphics/web_not_sent";
    static final String BUSY = "crystalgraphics/web_busy";
    static final String TOO_LARGE = "crystalgraphics/web_too_large";
    static final String GONE = "crystalgraphics/web_gone";
    static final String FAILED = "crystalgraphics/web_failed";

    static final int MAX_ALLOWED = 4096, MAX_OUTSTANDING = 16, MAX_PER_MINUTE = 600;
    static final long MAX_BYTES_PER_MINUTE = 256L << 20;

    private static final boolean LOCAL = CgVar.bool("crystalgraphics.web.route.local", false, CgVar.RESTART,
            "Lets a server's web route fetch private and local addresses, for tests").get();
    /* What the policy reads; a test sets it */
    static volatile boolean local = LOCAL;

    /**
     * What a client asks: a URL, what it is, and the hash of the copy it holds, or empty. Past 0, {@code offset} asks
     * for the next piece of the file whose hash is {@code have}.
     */
    record Ask(String url, String kind, String have, int offset) {
        static final CgCodec<Ask> CODEC = CgCodecs.record(
                CgCodecs.field("u", CgCodecs.STRING, Ask::url),
                CgCodecs.field("k", CgCodecs.STRING, Ask::kind),
                CgCodecs.field("h", CgCodecs.STRING, Ask::have),
                CgCodecs.field("o", CgCodecs.INT, Ask::offset),
                Ask::new);
    }

    /**
     * The server's answer; the body is empty where the held copy is still what it would send. {@code size} and
     * {@code hash} are the whole file's, and a body shorter than {@code size} is its first piece. A later piece says
     * only its body.
     */
    record Answer(boolean unchanged, String type, String answeredBy, String control, byte[] body, int size,
                  String hash) {
        static Answer piece(byte[] body) {
            return new Answer(false, "", "", "", body, 0, "");
        }

        static final CgCodec<Answer> CODEC = CgCodecs.record(
                CgCodecs.field("u", CgCodecs.BOOL, Answer::unchanged),
                CgCodecs.field("t", CgCodecs.STRING, Answer::type),
                CgCodecs.field("a", CgCodecs.STRING, Answer::answeredBy),
                CgCodecs.field("c", CgCodecs.STRING, Answer::control),
                CgCodecs.field("b", CgCodecs.BYTES, Answer::body),
                CgCodecs.field("s", CgCodecs.INT, Answer::size),
                CgCodecs.field("h", CgCodecs.STRING, Answer::hash),
                Answer::new);
    }

    static final CgRequest<Ask, Answer> FETCH = CgRequest
            .toServer("crystalgraphics:web/fetch", Ask.CODEC, Answer.CODEC)
            // The server's own fetch may take its whole body timeout
            .timeout(150_000);

    /** A piece of a file read as it plays: {@code url} from {@code offset}. */
    record RangeAsk(String url, long offset) {
        static final CgCodec<RangeAsk> CODEC = CgCodecs.record(
                CgCodecs.field("u", CgCodecs.STRING, RangeAsk::url),
                CgCodecs.field("o", CgCodecs.LONG, RangeAsk::offset),
                RangeAsk::new);
    }

    /** The piece, empty past the end, and the whole file's size or -1. */
    record RangeAnswer(long length, byte[] body) {
        static final CgCodec<RangeAnswer> CODEC = CgCodecs.record(
                CgCodecs.field("s", CgCodecs.LONG, RangeAnswer::length),
                CgCodecs.field("b", CgCodecs.BYTES, RangeAnswer::body),
                RangeAnswer::new);
    }

    static final CgRequest<RangeAsk, RangeAnswer> RANGE = CgRequest
            .toServer("crystalgraphics:web/range", RangeAsk.CODEC, RangeAnswer.CODEC)
            .timeout(90_000);

    /** One piece of a streamed file. */
    static final int RANGE_PIECE = 512 << 10;
    /** The files one player may be reading at once. */
    static final int MAX_STREAMS = 4;

    static {
        FETCH.onServer((peer, ask, reply) -> Serving.SERVER.serve(peer, ask, reply));
        RANGE.onServer((peer, ask, reply) -> Serving.SERVER.range(peer, ask, reply));
    }

    private CgWebRoute() {
    }

    /** Declares the route's request, so a server answers it from its first player. The network's, at install. */
    public static void install() {
    }

    /**
     * On the server: lets this player ask for these URLs while connected. Anything but {@code http(s)} is ignored, so
     * every URL a UI names may be passed. Before the UI is sent.
     */
    public static void allow(UUID player, Collection<String> urls) {
        CgProtocolConnection<Object> connection = CgNetwork.forPlayer(player);
        if (connection != null) allow(connection, urls);
    }

    /** {@link #allow(UUID, Collection)} for a caller holding the player's connection. */
    public static void allow(CgProtocolConnection<Object> connection, Collection<String> urls) {
        allow(connection, urls, false);
    }

    /** {@link #allow(UUID, Collection)} for style sheets, whose own links are then allowed too. */
    public static void allowSheets(UUID player, Collection<String> urls) {
        CgProtocolConnection<Object> connection = CgNetwork.forPlayer(player);
        if (connection != null) allowSheets(connection, urls);
    }

    /** {@link #allowSheets(UUID, Collection)} for a caller holding the player's connection. */
    public static void allowSheets(CgProtocolConnection<Object> connection, Collection<String> urls) {
        allow(connection, urls, true);
    }

    private static void allow(CgProtocolConnection<Object> connection, Collection<String> urls, boolean sheets) {
        Served served = served(connection);
        for (String url : urls) {
            String trimmed = url.trim();
            if (!trimmed.regionMatches(true, 0, "http:", 0, 5) && !trimmed.regionMatches(true, 0, "https:", 0, 6)) {
                continue;
            }
            try {
                served.allow(CgWebUrl.parse(trimmed).toString(), sheets);
            } catch (CgWebException bad) {
                LOG.warn("Web route: {}", bad.getMessage());
            }
        }
    }

    /**
     * On the server: lets this player ask for every web address {@code text} names, an {@code @import}'s as a style
     * sheet's: a file of a UI about to be sent, in CSS or anything that writes its links as {@code url()}s and strings.
     *
     * <pre>{@code
     * CgServerMounts.whenTaken("sheet", (connection, css) ->
     *         CgWebRoute.allowNamedBy(connection, new String(css, StandardCharsets.UTF_8)));
     * }</pre>
     */
    public static void allowNamedBy(CgProtocolConnection<Object> connection, String text) {
        Serving.allowLinks(served(connection), (CgWebUrl) null, text);
    }

    /** The client's share of a tick: sends what is waiting to be asked. */
    public static void clientTick() {
        Client.GAME.tick();
    }

    private static Served served(CgProtocolConnection<Object> connection) {
        return connection.attachment(Served.class, c -> new Served());
    }

    /** What one player may ask for, and has. */
    static final class Served {

        private final LinkedHashMap<String, Boolean> allowed = new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                return size() > MAX_ALLOWED;
            }
        };
        int outstanding;
        /** The files this player is reading, the least recently asked for first. */
        private final LinkedHashMap<String, CgByteSource> streams = new LinkedHashMap<>(8, 0.75f, true);
        private int asks;
        private long bytes;
        private long windowStart;

        CgByteSource stream(CgWebUrl url, Supplier<CgWebPolicy> policy) {
            String key = url.toString();
            CgByteSource open = streams.get(key);
            if (open != null) return open;
            if (streams.size() >= MAX_STREAMS) {
                Iterator<CgByteSource> eldest = streams.values().iterator();
                eldest.next().close();
                eldest.remove();
            }
            open = new CgStreamByteSource(from -> CgWebTransport.request(url).policy(policy.get()).open(from));
            streams.put(key, open);
            return open;
        }

        synchronized void allow(String url, boolean sheet) {
            allowed.put(url, sheet || sheet(url));
        }

        synchronized boolean allows(String url) {
            return allowed.get(url) != null;
        }

        synchronized boolean sheet(String url) {
            return allowed.get(url) == Boolean.TRUE;
        }

        /** Counts an ask against the player's minute, or says it is over. */
        boolean admit(long now) {
            if (now - windowStart >= 60_000) {
                windowStart = now;
                asks = 0;
                bytes = 0;
            }
            if (outstanding >= MAX_OUTSTANDING || asks >= MAX_PER_MINUTE || bytes >= MAX_BYTES_PER_MINUTE) return false;
            asks++;
            outstanding++;
            return true;
        }

        void sent(int length) {
            bytes += length;
        }

        /** A file partway to this player. */
        private static final class Download {
            final byte[] body;
            int next = PIECE;
            long used;

            Download(byte[] body, long now) {
                this.body = body;
                this.used = now;
            }
        }

        private final LinkedHashMap<String, Download> downloads = new LinkedHashMap<>();

        /** Keeps {@code body}, its first piece sent, for the player to ask for the rest. */
        void hold(String url, String hash, byte[] body, long now) {
            drop(now);
            if (downloads.size() >= MAX_DOWNLOADS) downloads.remove(downloads.keySet().iterator().next());
            downloads.put(url + ' ' + hash, new Download(shared(hash, body), now));
        }

        /** The piece at {@code offset}, or null unless it is the next one of a file held for this player. */
        @Nullable
        byte[] piece(String url, String hash, int offset, long now) {
            drop(now);
            String key = url + ' ' + hash;
            Download download = downloads.get(key);
            if (download == null || download.next != offset) return null;
            byte[] piece = Arrays.copyOfRange(download.body, offset, Math.min(offset + PIECE, download.body.length));
            download.next += piece.length;
            download.used = now;
            if (download.next >= download.body.length) downloads.remove(key);
            return piece;
        }

        private void drop(long now) {
            downloads.values().removeIf(each -> now - each.used > DOWNLOAD_IDLE_MILLIS);
        }

        // One copy of a file however many players are partway through it. Threads: the server's
        private static final Map<String, WeakReference<byte[]>> SHARED = new HashMap<>();

        private static byte[] shared(String hash, byte[] body) {
            SHARED.values().removeIf(each -> each.get() == null);
            WeakReference<byte[]> held = SHARED.get(hash);
            byte[] same = held == null ? null : held.get();
            if (same != null) return same;
            SHARED.put(hash, new WeakReference<>(body));
            return body;
        }
    }

    // ── The server ──────────────────────────────────────────────────────────────────────────────

    /** The server's half: checks an ask, fetches it from one cache for every player, and answers. */
    static final class Serving {

        static Serving SERVER = new Serving(Lazy.SCHEDULER, CgGraphicsSettings.WEB_ROUTE::get,
                System::currentTimeMillis, Serving::serverPolicy);

        private final Supplier<CgWebScheduler> scheduler;
        private final BooleanSupplier on;
        private final LongSupplier clock;

        /** What a streamed file's requests are held to. */
        private final Supplier<CgWebPolicy> policy;

        Serving(Supplier<CgWebScheduler> scheduler, BooleanSupplier on, LongSupplier clock,
                Supplier<CgWebPolicy> policy) {
            this.policy = policy;
            this.scheduler = scheduler;
            this.on = on;
            this.clock = clock;
        }

        /** Server thread. */
        void serve(CgPeer peer, Ask ask, CgRequest.Reply<Answer> reply) {
            CgProtocolConnection<Object> connection = CgNetwork.forPlayer(peer.id());
            if (connection != null) serve(connection, ask, reply);
        }

        void serve(CgProtocolConnection<Object> connection, Ask ask, CgRequest.Reply<Answer> reply) {
            if (!on.getAsBoolean()) {
                reply.fail(OFF);
                return;
            }
            CgWeb.Kind kind;
            String url;
            try {
                if (ask.url().length() > MAX_LINK) throw new IllegalArgumentException("too long");
                kind = CgWeb.Kind.valueOf(ask.kind());
                url = CgWebUrl.parse(ask.url()).toString();
            } catch (CgWebException | IllegalArgumentException bad) {
                reply.fail(NOT_SENT);
                return;
            }
            Served served = served(connection);
            if (ask.offset() > 0) {
                // Admitted and counted whole with its first piece
                byte[] piece = served.piece(url, ask.have(), ask.offset(), clock.getAsLong());
                if (piece == null) reply.fail(GONE);
                else reply.ok(Answer.piece(piece));
                return;
            }
            // Counted before it is looked at, so what is refused is limited too, its warning with it
            if (!served.admit(clock.getAsLong())) {
                reply.fail(BUSY);
                return;
            }
            if (!served.allows(url)) {
                served.outstanding--;
                LOG.warn("Web route: {} asked for a URL no UI sent them: {}", connection.peer(), url);
                reply.fail(NOT_SENT);
                return;
            }
            try (CgTrace.Zone zone = CgTrace.zone(CgChannels.WEB, "web.route")) {
                CgWebResource resource = scheduler.get().fetch(url, kind, CgWeb.Priority.VISIBLE);
                Runnable over = () -> {
                    served.outstanding--;
                    resource.release();
                };
                resource.whenReady(bytes -> {
                    // A sheet's own links are part of the UI that linked the sheet
                    if (kind == CgWeb.Kind.STYLESHEET && served.sheet(url)) {
                        allowLinks(served, resource.answeredBy(), bytes);
                    }
                    CgWebEntry entry = resource.slot.entry();
                    String type = resource.mimeType() == null ? "" : resource.mimeType();
                    String control = control(entry, clock.getAsLong());
                    String answeredBy = resource.answeredBy();
                    // The cache's own, so a large file is not hashed again on the server's thread
                    String hash = entry != null ? entry.hash() : CgWebCache.sha256(bytes);
                    Body asFetched = new Body(bytes, type, hash);
                    over.run();
                    if (kind == CgWeb.Kind.IMAGE && isGif(bytes)) {
                        CgJob.run(() -> {
                            byte[] out = smaller(url, bytes);
                            return out == bytes ? asFetched : new Body(out, "image/webp", CgWebCache.sha256(out));
                        })
                                .then(body -> answer(served, ask, url, kind, answeredBy, control, body, reply))
                                .onError(error -> answer(served, ask, url, kind, answeredBy, control, asFetched, reply));
                    } else {
                        answer(served, ask, url, kind, answeredBy, control, asFetched, reply);
                    }
                }).onFailure(why -> {
                    over.run();
                    reply.fail(FAILED + " " + why);
                });
            }
        }

        /** Server thread. */
        void range(CgPeer peer, RangeAsk ask, CgRequest.Reply<RangeAnswer> reply) {
            CgProtocolConnection<Object> connection = CgNetwork.forPlayer(peer.id());
            if (connection != null) range(connection, ask, reply);
        }

        void range(CgProtocolConnection<Object> connection, RangeAsk ask, CgRequest.Reply<RangeAnswer> reply) {
            if (!on.getAsBoolean()) {
                reply.fail(OFF);
                return;
            }
            CgWebUrl url;
            try {
                if (ask.url().length() > MAX_LINK || ask.offset() < 0) throw new IllegalArgumentException("not an ask");
                url = CgWebUrl.parse(ask.url());
            } catch (CgWebException | IllegalArgumentException bad) {
                reply.fail(NOT_SENT);
                return;
            }
            Served served = served(connection);
            if (!served.admit(clock.getAsLong())) {
                reply.fail(BUSY);
                return;
            }
            if (!served.allows(url.toString())) {
                served.outstanding--;
                LOG.warn("Web route: {} asked for a URL no UI sent them: {}", connection.peer(), url);
                reply.fail(NOT_SENT);
                return;
            }
            CgByteSource source = served.stream(url, policy);
            CgJobLoop loop = CgJobLoop.current();
            // A socket's wait, so on the web's threads; answered back on this one
            Shared.READS.execute(() -> {
                try {
                    ByteBuffer piece = ByteBuffer.allocate(RANGE_PIECE);
                    while (piece.hasRemaining() && source.read(ask.offset() + piece.position(), piece) >= 0) {
                        // Until full, or the end
                    }
                    byte[] body = Arrays.copyOf(piece.array(), piece.position());
                    long length = source.length();
                    loop.post(() -> {
                        served.outstanding--;
                        served.sent(body.length);
                        reply.ok(new RangeAnswer(length, body));
                    });
                } catch (IOException failed) {
                    loop.post(() -> {
                        served.outstanding--;
                        reply.fail(FAILED + " " + failed.getMessage());
                    });
                }
            });
        }

        /** Public addresses only, or a client could aim the server inward. */
        static CgWebPolicy serverPolicy() {
            return (local ? CgWebPolicy.client() : CgWebPolicy.server()).allowHttp(CgGraphicsSettings.WEB_HTTP.get());
        }

        /** Where a range's reads wait, made at the first. */
        private static final class Shared {
            static final ThreadPoolExecutor READS = CgWeb.threads();
        }

        /** What is to be sent, and its SHA-256. */
        private record Body(byte[] bytes, String type, String hash) {
        }

        private void answer(Served served, Ask ask, String url, CgWeb.Kind kind, String answeredBy, String control,
                            Body body, CgRequest.Reply<Answer> reply) {
            int size = body.bytes.length;
            if (size > kind.maxBytes()) {
                reply.fail(TOO_LARGE);
                return;
            }
            if (ask.have().equals(body.hash)) {
                reply.ok(new Answer(true, body.type, answeredBy, control, new byte[0], 0, body.hash));
                return;
            }
            served.sent(size);
            byte[] first = body.bytes;
            if (size > PIECE) {
                served.hold(url, body.hash, body.bytes, clock.getAsLong());
                first = Arrays.copyOf(body.bytes, PIECE);
            }
            reply.ok(new Answer(false, body.type, answeredBy, control, first, size, body.hash));
        }

        /** How much longer what the server holds is good for, as the client should hold it. */
        static String control(@Nullable CgWebEntry entry, long now) {
            if (entry == null) return "no-store";
            Map<String, String> directives = CgWebEntry.directives(entry.headers().get("cache-control"));
            if (!CgWebEntry.storable(entry.headers())) return "no-store";
            if (directives.containsKey("no-cache")) return "no-cache";
            String control = "max-age=" + Math.max(0, entry.lifetime() - entry.age(now)) / 1000;
            return directives.containsKey("must-revalidate") ? control + ", must-revalidate" : control;
        }

        /**
         * Allows every URL a sheet could mean: each {@code url()} and string, resolved against where it came from. More
         * than the sheet fetches, never a URL it does not hold. One pass: the sheet is a stranger's, and this is the
         * server's thread.
         */
        static void allowLinks(Served served, String sheet, byte[] bytes) {
            try {
                allowLinks(served, CgWebUrl.parse(sheet), new String(bytes, StandardCharsets.UTF_8));
            } catch (CgWebException notWeb) {
                // Nothing to resolve its links against
            }
        }

        /** {@link #allowLinks(Served, String, byte[])}, with no base: only absolute addresses. */
        static void allowLinks(Served served, @Nullable CgWebUrl base, String text) {
            int length = text.length(), left = MAX_ALLOWED / 4;
            // Between an @import and its semicolon, what is linked is a sheet
            boolean importing = false;
            for (int i = 0; i < length && left > 0; ) {
                char c = text.charAt(i);
                int from = -1, to = -1;
                if (c == '/' && text.startsWith("*", i + 1)) {
                    int close = text.indexOf("*/", i + 2);
                    i = close < 0 ? length : close + 2;
                } else if (c == '"' || c == '\'') {
                    boolean escaped = false;
                    int end = i + 1;
                    while (end < length && text.charAt(end) != c && !isNewline(text.charAt(end))) {
                        if (text.charAt(end) == '\\') {
                            escaped = true;
                            end++;
                        }
                        end++;
                    }
                    if (end < length && text.charAt(end) == c && !escaped) {
                        from = i + 1;
                        to = end;
                    }
                    i = end + 1;
                } else if (text.regionMatches(true, i, "url(", 0, 4)) {
                    int start = i + 4;
                    while (start < length && Character.isWhitespace(text.charAt(start))) start++;
                    int end = start;
                    while (end < length && text.charAt(end) != ')' && !Character.isWhitespace(text.charAt(end))
                            && text.charAt(end) != '"' && text.charAt(end) != '\'') {
                        end++;
                    }
                    int close = end;
                    while (close < length && Character.isWhitespace(text.charAt(close))) close++;
                    if (close < length && text.charAt(close) == ')') {
                        from = start;
                        to = end;
                    }
                    // A quoted one is the string case's; either way nothing scanned is scanned again
                    i = end;
                } else if (text.regionMatches(true, i, "@import", 0, 7)) {
                    importing = true;
                    i += 7;
                } else {
                    if (c == ';' || c == '{' || c == '}') importing = false;
                    i++;
                }
                if (to <= from || to - from > MAX_LINK || text.regionMatches(true, from, "data:", 0, 5)) continue;
                try {
                    String link = text.substring(from, to);
                    served.allow((base == null ? CgWebUrl.parse(link) : base.resolve(link)).toString(), importing);
                    left--;
                } catch (CgWebException notAUrl) {
                    // A string that is no URL
                }
            }
        }

        private static final int MAX_LINK = 4096;

        private static boolean isNewline(char c) {
            return c == '\n' || c == '\r' || c == '\f';
        }

        private static boolean isGif(byte[] bytes) {
            return bytes.length > 4 && bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == '8';
        }

        private static byte[] smaller(String url, byte[] gif) {
            try {
                byte[] webp = CgWebpConversions.of(gif, CgDecodeRequest.of(url));
                return webp.length < gif.length ? webp : gif;
            } catch (IOException e) {
                LOG.debug("Web route: {} is sent as it is: {}", url, e.toString());
                return gif;
            }
        }

        /** The server's own fetcher, made at the first ask. */
        private static final class Lazy {
            static final Supplier<CgWebScheduler> SCHEDULER = new Supplier<>() {
                private CgWebScheduler made;

                @Override
                public synchronized CgWebScheduler get() {
                    if (made == null) {
                        Path directory = CgCacheDirectory.of("web-served");
                        CgWebCache cache = directory == null ? CgWebCache.inMemory() : CgWebCache.open(directory);
                        Runtime.getRuntime().addShutdownHook(new Thread(cache::flush, "crystalgraphics-web-served"));
                        made = CgWeb.scheduler(() -> cache, Serving::serverPolicy, null);
                    }
                    return made;
                }
            };
        }
    }

    // ── The client ──────────────────────────────────────────────────────────────────────────────

    /** The client's half: what the scheduler sends instead of connecting to a site. */
    static final class Client implements CgWebScheduler.Route {

        static final Client GAME = new Client(CgNetwork::client, new Supplier<>() {
            private CgWebCache cache;

            @Override
            public synchronized CgWebCache get() {
                if (cache == null) {
                    // Apart from the web's own: what a server says a URL holds is believed for its UIs alone
                    Path directory = CgCacheDirectory.of("web-routed");
                    cache = directory == null ? CgWebCache.inMemory() : CgWebCache.open(directory);
                    Runtime.getRuntime().addShutdownHook(new Thread(cache::flush, "crystalgraphics-web-routed"));
                }
                return cache;
            }
        }, () -> CgGraphicsSettings.WEB.get() && CgGraphicsSettings.WEB_FROM_SERVERS.get());

        /** One request the scheduler is waiting on. */
        static final class Send {
            final CgWebUrl url;
            final CgWeb.Kind kind;
            @Nullable
            final CgWebEntry held;
            final BooleanSupplier cancelled;
            final CgProgress progress;
            final BiConsumer<CgWebResponse, IOException> done;
            @Nullable
            CgReply<Answer> reply;
            boolean over;
            /** A file arriving in pieces: what the first answer said, and the bytes so far. */
            @Nullable
            private Answer first;
            private byte[] whole;
            private int received;

            Send(CgWebUrl url, CgWeb.Kind kind, @Nullable CgWebEntry held, BooleanSupplier cancelled,
                 CgProgress progress, BiConsumer<CgWebResponse, IOException> done) {
                this.url = url;
                this.kind = kind;
                this.held = held;
                this.cancelled = cancelled;
                this.progress = progress;
                this.done = done;
            }

            void finish(@Nullable CgWebResponse response, @Nullable IOException error) {
                if (over) return;
                over = true;
                done.accept(response, error);
            }
        }

        /** The URLs this connection's server has vouched for: what is held of one is shown without asking again. */
        private static final class Confirmed {
            final Set<String> urls = ConcurrentHashMap.newKeySet();
        }

        private final Supplier<CgProtocolConnection<Object>> connection;
        private final Supplier<CgWebCache> cache;
        private final BooleanSupplier on;
        private final ConcurrentLinkedQueue<Send> waiting = new ConcurrentLinkedQueue<>();
        final List<Send> asked = new ArrayList<>();

        Client(Supplier<CgProtocolConnection<Object>> connection, Supplier<CgWebCache> cache, BooleanSupplier on) {
            this.connection = connection;
            this.cache = cache;
            this.on = on;
        }

        @Override
        public CgWebCache cache() {
            return cache.get();
        }

        @Override
        public boolean confirmed(String url) {
            CgProtocolConnection<Object> now = connection.get();
            return now != null && !now.isClosed() && confirmations(now).contains(url);
        }

        private static Set<String> confirmations(CgProtocolConnection<Object> of) {
            return of.attachment(Confirmed.class, c -> new Confirmed()).urls;
        }

        @Override
        @Nullable
        public String refusal() {
            if (!on.getAsBoolean()) return "web files from servers are turned off in the settings";
            CgProtocolConnection<Object> now = connection.get();
            return now == null || now.isClosed() ? "not connected to a server" : null;
        }

        @Override
        public void send(CgWebUrl url, CgWeb.Kind kind, @Nullable CgWebEntry held, BooleanSupplier cancelled,
                         CgProgress progress, BiConsumer<CgWebResponse, IOException> done) {
            waiting.add(new Send(url, kind, held, cancelled, progress, done));
        }

        private record Piece(String url, long offset, CompletableFuture<RangeAnswer> answer) {
        }

        private final ConcurrentLinkedQueue<Piece> pieces = new ConcurrentLinkedQueue<>();

        /** A file read through the server a piece at a time. Read off the client thread, which sends the asks. */
        CgStreamByteSource.Upstream upstream(CgWebUrl url) {
            return from -> {
                String refused = refusal();
                if (refused != null) throw new CgWebException(url + ": " + refused);
                Routed in = new Routed(url.toString(), from);
                long length = in.fetch();
                return new CgStreamByteSource.Opened(in, from, length, true);
            };
        }

        /** The stream of one run of pieces; closing it gives up the one in flight. */
        private final class Routed extends InputStream {

            private final String url;
            private long next;
            private byte[] piece = new byte[0];
            private int taken;
            @Nullable
            private volatile CompletableFuture<RangeAnswer> asked;
            private volatile boolean closed;

            Routed(String url, long from) {
                this.url = url;
                this.next = from;
            }

            /** Waits for the next piece; the whole file's length. */
            long fetch() throws IOException {
                CompletableFuture<RangeAnswer> answer = new CompletableFuture<>();
                asked = answer;
                if (closed) throw new InterruptedIOException("closed");
                pieces.add(new Piece(url, next, answer));
                try {
                    RangeAnswer got = answer.get(100, TimeUnit.SECONDS);
                    piece = got.body();
                    taken = 0;
                    next += piece.length;
                    return got.length();
                } catch (CancellationException | InterruptedException e) {
                    throw new InterruptedIOException("closed");
                } catch (ExecutionException e) {
                    throw new CgWebException(url + ": " + e.getCause().getMessage());
                } catch (TimeoutException e) {
                    throw new IOException(url + ": the server did not answer");
                }
            }

            @Override
            public int read(byte[] into, int off, int len) throws IOException {
                if (taken == piece.length) {
                    // A short piece was the last
                    if (piece.length < RANGE_PIECE) return -1;
                    fetch();
                    if (piece.length == 0) return -1;
                }
                int count = Math.min(len, piece.length - taken);
                System.arraycopy(piece, taken, into, off, count);
                taken += count;
                return count;
            }

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
            }

            @Override
            public void close() {
                closed = true;
                CompletableFuture<RangeAnswer> waiting = asked;
                if (waiting != null) waiting.cancel(false);
            }
        }

        private void send(Piece piece) {
            CgProtocolConnection<Object> now = connection.get();
            if (now == null || now.isClosed()) {
                piece.answer.completeExceptionally(new IOException("not connected to a server"));
                return;
            }
            RANGE.ask(now, new RangeAsk(piece.url, piece.offset))
                    .then(answer -> {
                        if (answer.body().length > RANGE_PIECE) {
                            piece.answer.completeExceptionally(new IOException("the server's answer is no file"));
                        } else {
                            piece.answer.complete(answer);
                        }
                    })
                    .onError(error -> piece.answer.completeExceptionally(new IOException(words(error.code()))));
        }

        /** Client thread. */
        void tick() {
            for (Piece piece; (piece = pieces.poll()) != null; ) {
                if (!piece.answer.isDone()) send(piece);
            }
            for (int i = asked.size() - 1; i >= 0; i--) {
                Send send = asked.get(i);
                if (!send.over && send.cancelled.getAsBoolean()) {
                    send.reply.cancel();
                    send.finish(null, new InterruptedIOException("cancelled"));
                }
                if (send.over) asked.remove(i);
            }
            for (Send send; (send = waiting.poll()) != null; ) ask(send);
        }

        private void ask(Send send) {
            if (send.cancelled.getAsBoolean()) {
                send.finish(null, new InterruptedIOException("cancelled"));
                return;
            }
            asked.add(send);
            request(connection.get(), send, send.held == null ? "" : send.held.hash(), 0);
        }

        private void request(CgProtocolConnection<Object> now, Send send, String have, int offset) {
            send.reply = FETCH.ask(now, new Ask(send.url.toString(), send.kind.name(), have, offset));
            send.reply.then(answer -> {
                if (offset == 0) first(now, send, answer);
                else next(now, send, answer);
            }).onError(error -> send.finish(null, new CgWebException(send.url + ": " + words(error.code()))));
        }

        private void first(CgProtocolConnection<Object> now, Send send, Answer answer) {
            // The size is the server's word: held to the kind's cap before anything is allocated for it
            if (answer.unchanged() && send.held == null || answer.body().length > send.kind.maxBytes()
                    || !answer.unchanged() && (answer.size() > send.kind.maxBytes() || answer.body().length > answer.size())) {
                noFile(send);
            } else if (answer.unchanged() || answer.body().length == answer.size()) {
                arrived(now, send, answer, answer.body());
            } else if (answer.body().length == 0) {
                noFile(send);
            } else {
                send.first = answer;
                send.whole = Arrays.copyOf(answer.body(), answer.size());
                send.received = answer.body().length;
                send.progress.begin("Downloading", answer.size(), CgProgress.Unit.BYTES);
                send.progress.advance(send.received);
                request(now, send, answer.hash(), send.received);
            }
        }

        private void next(CgProtocolConnection<Object> now, Send send, Answer answer) {
            byte[] piece = answer.body();
            if (piece.length == 0 || piece.length > send.whole.length - send.received) {
                noFile(send);
                return;
            }
            System.arraycopy(piece, 0, send.whole, send.received, piece.length);
            send.received += piece.length;
            send.progress.advance(send.received);
            if (send.received < send.whole.length) request(now, send, send.first.hash(), send.received);
            else if (!CgWebCache.sha256(send.whole).equals(send.first.hash())) noFile(send);
            else arrived(now, send, send.first, send.whole);
        }

        private static void noFile(Send send) {
            send.finish(null, new CgWebException(send.url + ": the server's answer is no file"));
        }

        private static void arrived(CgProtocolConnection<Object> now, Send send, Answer answer, byte[] body) {
            long at = System.currentTimeMillis();
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("cache-control", answer.control());
            if (!answer.type().isEmpty()) headers.put("content-type", answer.type());
            CgWebUrl answeredBy;
            try {
                answeredBy = CgWebUrl.parse(answer.answeredBy());
            } catch (CgWebException bad) {
                answeredBy = send.url;
            }
            confirmations(now).add(send.url.toString());
            send.finish(new CgWebResponse(answer.unchanged() ? 304 : 200, answeredBy,
                    Collections.unmodifiableMap(headers), body, at, at), null);
        }

        /** A refusal as a person reads it. */
        static String words(String code) {
            int space = code.indexOf(' ');
            String kind = space < 0 ? code : code.substring(0, space);
            if (kind.equals(FAILED)) return "the server could not fetch it: " + code.substring(space + 1);
            for (String[] each : Arrays.asList(
                    new String[] {OFF, "the server does not serve web files"},
                    new String[] {NOT_SENT, "the server did not send this link"},
                    new String[] {BUSY, "the server is asked for too much at once"},
                    new String[] {TOO_LARGE, "too large for the server to send"},
                    new String[] {GONE, "the server stopped sending it"},
                    new String[] {CgRequest.UNSUPPORTED, "the server cannot serve web files"})) {
                if (each[0].equals(kind)) return each[1];
            }
            return code;
        }
    }
}
