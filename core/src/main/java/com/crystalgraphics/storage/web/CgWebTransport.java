package com.crystalgraphics.storage.web;

import com.crystalgraphics.media.image.codec.CgImageTypes;
import com.crystalgraphics.job.progress.CgProgress;

import javax.annotation.Nullable;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.PushbackInputStream;
import java.net.CookieHandler;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * One HTTP GET, on the calling thread: the policy and trust at every hop, redirects, compression, size caps, a
 * deadline and cancellation. No cache, no retries: {@code CgWeb} is what application code fetches through.
 *
 * <pre>{@code
 * CgWebResponse image = CgWebTransport.request(CgWebUrl.parse("https://example.com/a.png")).send();
 *
 * CgWebResponse sheet = CgWebTransport.request(url)
 *         .kind(CgWeb.Kind.STYLESHEET)
 *         .policy(CgWebPolicy.server())
 *         .ifNoneMatch(etag)                          // a 304 if it has not changed
 *         .header("X-Api-Key", key)                   // not sent on to another origin
 *         .cancelledWhen(job::isCancelled)
 *         .progress(job.progress())                   // bytes of the body, as they arrive
 *         .send();
 * }</pre>
 *
 * <ul>
 *   <li>Blocks for as long as the transfer takes: never on the frame thread.</li>
 *   <li>Sends no cookies and no referrer, even where another mod installed a JVM-wide cookie store.</li>
 *   <li>A status other than 200, 203 or an asked-for 304 throws {@link CgWebException} carrying it.</li>
 *   <li>The system's proxy settings apply; behind a proxy, the proxy resolves names.</li>
 * </ul>
 */
public final class CgWebTransport {

    private static final String[] KEPT = {"ETag", "Last-Modified", "Cache-Control", "Expires", "Date", "Age",
            "Content-Type", "Content-Length", "Vary"};

    private static final String AGENT = agent();
    private static final AtomicLong OPENED = new AtomicLong();
    private static final int REPORT_BYTES = 16 * 1024;

    /** How many connections to sites this process has opened. */
    static long opened() {
        return OPENED.get();
    }

    private final CgWebUrl url;
    private final Map<String, String> headers = new LinkedHashMap<>();
    private CgWeb.Kind kind = CgWeb.Kind.IMAGE;
    private CgWebPolicy policy = CgWebPolicy.client();
    private BooleanSupplier cancelled = () -> false;
    private CgProgress progress = CgProgress.NONE;
    @Nullable private String ifNoneMatch;
    @Nullable private String ifModifiedSince;
    private int readTimeout = CgWebPolicy.READ_TIMEOUT_MS;
    private long bodyTimeout = CgWebPolicy.BODY_TIMEOUT_MS;

    private CgWebTransport(CgWebUrl url) {
        this.url = url;
    }

    public static CgWebTransport request(CgWebUrl url) {
        return new CgWebTransport(url);
    }

    /** Sets the size cap, the {@code Accept} header and whether compression is asked for; {@code IMAGE} unless said. */
    public CgWebTransport kind(CgWeb.Kind kind) {
        this.kind = kind;
        return this;
    }

    public CgWebTransport policy(CgWebPolicy policy) {
        this.policy = policy;
        return this;
    }

    /** The held copy's {@code ETag}; null for none. */
    public CgWebTransport ifNoneMatch(@Nullable String etag) {
        ifNoneMatch = etag;
        return this;
    }

    /** The held copy's {@code Last-Modified}; null for none. */
    public CgWebTransport ifModifiedSince(@Nullable String date) {
        ifModifiedSince = date;
        return this;
    }

    /**
     * A header of your own, such as an API key.
     *
     * @throws IllegalArgumentException for a header the transport owns ({@code Host}, {@code Cookie},
     *                                  {@code Referer}, conditionals and the like) or one holding a line break
     */
    public CgWebTransport header(String name, String value) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (name.isEmpty() || !name.chars().allMatch(c -> c > ' ' && c < 127 && c != ':')
                || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0 || value.indexOf(0) >= 0) {
            throw new IllegalArgumentException("not a header: " + name);
        }
        switch (lower) {
            case "host", "cookie", "cookie2", "content-length", "connection", "transfer-encoding", "accept-encoding",
                    "range", "referer", "if-none-match", "if-modified-since" ->
                    throw new IllegalArgumentException("the transport sets " + name + " itself");
            default -> headers.put(name, value);
        }
        return this;
    }

    /**
     * A {@code Cookie} or {@code Referer} your application was given for this address. Like any header of your own it
     * is not sent on to another origin. Never take either from a server's UI.
     */
    public CgWebTransport identity(String name, String value) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (!lower.equals("cookie") && !lower.equals("referer") || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0
                || value.indexOf(0) >= 0) {
            throw new IllegalArgumentException("not a cookie or referrer: " + name);
        }
        headers.put(name, value);
        return this;
    }

    /** Polled between reads; true stops the transfer with an {@link InterruptedIOException}. */
    public CgWebTransport cancelledWhen(BooleanSupplier cancelled) {
        this.cancelled = cancelled;
        return this;
    }

    /**
     * Where the body's bytes are reported: its length, or -1 where the server gives none, then how many have arrived.
     */
    public CgWebTransport progress(CgProgress progress) {
        this.progress = progress;
        return this;
    }

    CgWebTransport timeouts(int readMillis, long bodyMillis) {
        readTimeout = readMillis;
        bodyTimeout = bodyMillis;
        return this;
    }

    public CgWebResponse send() throws IOException {
        Answered answered = connect(-1);
        HttpURLConnection connection = answered.connection;
        CgWebUrl at = answered.at;
        boolean done = false;
        try {
            int status = answered.status;
            boolean unchanged = status == 304 && (ifNoneMatch != null || ifModifiedSince != null);
            if (status != 200 && status != 203 && !unchanged) {
                throw new CgWebException(at + ": HTTP " + status, status);
            }
            byte[] body = unchanged ? new byte[0] : read(connection, at);
            done = true;
            return new CgWebResponse(status, at, kept(connection), body, answered.sent, answered.received);
        } finally {
            // A connection read to its end is left for reuse; any other is dropped
            if (!done) connection.disconnect();
        }
    }

    /**
     * The body as a stream from byte {@code from}, or from 0 where the site takes no ranges. No size cap and no
     * compression; closing the stream drops the connection.
     */
    CgStreamByteSource.Opened open(long from) throws IOException {
        Answered answered = connect(from);
        HttpURLConnection connection = answered.connection;
        boolean done = false;
        try {
            int status = answered.status;
            String range = connection.getHeaderField("Content-Range");
            // Past the end
            if (status == 416) {
                done = true;
                connection.disconnect();
                return new CgStreamByteSource.Opened(new ByteArrayInputStream(new byte[0]), from, total(range), true);
            }
            if (status != 200 && status != 203 && status != 206) {
                throw new CgWebException(answered.at + ": HTTP " + status, status);
            }
            String encoding = connection.getContentEncoding();
            if (encoding != null && !encoding.trim().equalsIgnoreCase("identity")) {
                throw new CgWebException(answered.at + ": sent as " + encoding + ", which is not read");
            }
            long at = 0, length = connection.getContentLengthLong();
            if (status == 206) {
                at = first(range);
                if (at < 0 || at > from) throw new CgWebException(answered.at + ": another range than the one asked");
                length = total(range);
            }
            InputStream body = new FilterInputStream(connection.getInputStream()) {
                @Override
                public void close() {
                    connection.disconnect();
                }
            };
            done = true;
            return new CgStreamByteSource.Opened(body, at, length, status == 206);
        } finally {
            if (!done) connection.disconnect();
        }
    }

    /** {@code bytes 100-199/1000}'s 100, or -1. */
    private static long first(@Nullable String range) {
        if (range == null || !range.startsWith("bytes ")) return -1;
        return number(range.substring(6, Math.max(6, range.indexOf('-'))));
    }

    /** {@code bytes 100-199/1000}'s 1000, or -1. */
    private static long total(@Nullable String range) {
        return range == null ? -1 : number(range.substring(range.indexOf('/') + 1));
    }

    private static long number(String digits) {
        try {
            return Long.parseLong(digits.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private record Answered(HttpURLConnection connection, CgWebUrl at, int status, long sent, long received) {
    }

    /** Follows redirects to the answer. {@code from} is -1 for the whole body. */
    private Answered connect(long from) throws IOException {
        CgWebUrl at = url;
        boolean ownHeaders = true;
        for (int hop = 0; ; hop++) {
            stopIfCancelled();
            policy.check(at);
            // Right before connecting: the JVM connects to the answer it caches here
            if (policy.mode() == CgWebPolicy.Mode.SERVER) policy.resolve(at);
            HttpURLConnection connection = null;
            boolean done = false;
            Cookieless.FETCHING.set(Boolean.TRUE);
            try {
                long sent = System.currentTimeMillis();
                connection = open(at, ownHeaders, from);
                int status = connection.getResponseCode();
                long received = System.currentTimeMillis();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new CgWebException(at + ": " + status + " with nowhere to go", status);
                    if (hop >= CgWebPolicy.MAX_REDIRECTS) throw new CgWebException(url + ": too many redirects");
                    CgWebUrl next = at.resolve(location);
                    ownHeaders &= sameOrigin(url, next);
                    at = next;
                    continue;
                }
                done = true;
                return new Answered(connection, at, status, sent, received);
            } finally {
                if (!done && connection != null) connection.disconnect();
                Cookieless.FETCHING.remove();
            }
        }
    }

    private HttpURLConnection open(CgWebUrl at, boolean ownHeaders, long from) throws IOException {
        OPENED.incrementAndGet();
        HttpURLConnection connection = (HttpURLConnection) openWithoutCookies(new URL(at.toString()));
        CgWebTrust.apply(connection);
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(CgWebPolicy.CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(readTimeout);
        connection.setRequestProperty("User-Agent", AGENT);
        connection.setRequestProperty("Accept", from < 0 && kind == CgWeb.Kind.IMAGE
                ? CgImageTypes.accept() : "*/*");
        connection.setRequestProperty("Accept-Encoding", from < 0 && kind.compressed() ? "gzip, deflate" : "identity");
        if (from >= 0) connection.setRequestProperty("Range", "bytes=" + from + "-");
        if (ifNoneMatch != null) connection.setRequestProperty("If-None-Match", ifNoneMatch);
        if (ifModifiedSince != null) connection.setRequestProperty("If-Modified-Since", ifModifiedSince);
        if (ownHeaders) headers.forEach(connection::setRequestProperty);
        return connection;
    }

    private byte[] read(HttpURLConnection connection, CgWebUrl at) throws IOException {
        long deadline = System.nanoTime() + bodyTimeout * 1_000_000L;
        long declared = connection.getContentLengthLong();
        String encoding = connection.getContentEncoding();
        encoding = encoding == null ? "identity" : encoding.trim().toLowerCase(Locale.ROOT);
        boolean plain = encoding.isEmpty() || encoding.equals("identity");
        int cap = kind.maxBytes();
        if (plain && declared > cap) throw tooLarge(at);
        try (InputStream raw = connection.getInputStream(); InputStream in = decoded(raw, encoding, at)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(
                    plain && declared > 0 ? (int) declared : 16 * 1024);
            byte[] buffer = new byte[16 * 1024];
            // A compressed length counts other bytes than the ones counted here, so it is no total
            long total = plain && declared > 0 ? declared : -1;
            progress.begin("Downloading", total, CgProgress.Unit.BYTES);
            long step = Math.max(REPORT_BYTES, total / 100), reported = 0;
            for (int n; (n = in.read(buffer)) >= 0; ) {
                // The cap is on what comes out, so a declared length and a compression ratio count for nothing
                if (out.size() + n > cap) throw tooLarge(at);
                out.write(buffer, 0, n);
                if (out.size() - reported >= step) progress.advance(reported = out.size());
                stopIfCancelled();
                if (System.nanoTime() > deadline) throw new CgWebException(at + ": the body took too long");
            }
            // The JVM ends a body cut short without a word
            if (plain && declared >= 0 && out.size() < declared) throw new CgWebException(at + ": the body was cut off");
            progress.advance(out.size());
            return out.toByteArray();
        }
    }

    private CgWebException tooLarge(CgWebUrl at) {
        return new CgWebException(at + ": larger than " + (kind.maxBytes() >> 20) + " MB");
    }

    private static InputStream decoded(InputStream raw, String encoding, CgWebUrl at) throws IOException {
        switch (encoding) {
            case "", "identity":
                return raw;
            case "gzip", "x-gzip":
                return new GZIPInputStream(raw);
            case "deflate": {
                // Means zlib; some servers send the bare deflate stream, told apart by zlib's header check
                PushbackInputStream peek = new PushbackInputStream(raw, 2);
                int a = peek.read(), b = a < 0 ? -1 : peek.read();
                if (b >= 0) peek.unread(b);
                if (a >= 0) peek.unread(a);
                boolean zlib = b >= 0 && (a & 0x0F) == 8 && (a << 8 | b) % 31 == 0;
                Inflater inflater = new Inflater(!zlib);
                return new InflaterInputStream(peek, inflater) {
                    @Override
                    public void close() throws IOException {
                        super.close();
                        inflater.end();
                    }
                };
            }
            default:
                throw new CgWebException(at + ": sent as " + encoding + ", which is not read");
        }
    }

    private void stopIfCancelled() throws InterruptedIOException {
        if (cancelled.getAsBoolean()) throw new InterruptedIOException("cancelled");
    }

    private static boolean sameOrigin(CgWebUrl a, CgWebUrl b) {
        return a.scheme().equals(b.scheme()) && a.host().equals(b.host()) && a.effectivePort() == b.effectivePort();
    }

    private static Map<String, String> kept(HttpURLConnection connection) {
        Map<String, List<String>> found = new LinkedHashMap<>();
        for (int i = 0; ; i++) {
            String name = connection.getHeaderFieldKey(i), value = connection.getHeaderField(i);
            if (value == null) break;
            if (name == null) continue;
            for (String each : KEPT) {
                if (each.equalsIgnoreCase(name)) {
                    found.computeIfAbsent(each.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(value);
                }
            }
        }
        Map<String, String> out = new LinkedHashMap<>();
        found.forEach((name, values) -> out.put(name, String.join(", ", values)));
        return Collections.unmodifiableMap(out);
    }

    private static String agent() {
        String version = CgWebTransport.class.getPackage() == null ? null
                : CgWebTransport.class.getPackage().getImplementationVersion();
        return version == null ? "CrystalGraphics" : "CrystalGraphics/" + version;
    }

    /**
     * A connection that keeps a JVM-wide {@link CookieHandler} out of this thread's request. It takes the handler
     * when it is built and offers no way to refuse it, so while ours is built the handler is swapped for one that is
     * silent on a flagged thread and passes every other thread through.
     */
    private static synchronized URLConnection openWithoutCookies(URL url) throws IOException {
        CookieHandler theirs = CookieHandler.getDefault();
        if (theirs == null) return url.openConnection();
        Cookieless quiet = new Cookieless(theirs);
        CookieHandler.setDefault(quiet);
        try {
            return url.openConnection();
        } finally {
            if (CookieHandler.getDefault() == quiet) CookieHandler.setDefault(theirs);
        }
    }

    private static final class Cookieless extends CookieHandler {

        static final ThreadLocal<Boolean> FETCHING = new ThreadLocal<>();

        private final CookieHandler under;

        Cookieless(CookieHandler under) {
            this.under = under;
        }

        @Override
        public Map<String, List<String>> get(URI uri, Map<String, List<String>> request) throws IOException {
            return FETCHING.get() != null ? Collections.emptyMap() : under.get(uri, request);
        }

        @Override
        public void put(URI uri, Map<String, List<String>> response) throws IOException {
            if (FETCHING.get() == null) under.put(uri, response);
        }
    }
}
