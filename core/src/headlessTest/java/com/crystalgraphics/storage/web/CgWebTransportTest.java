package com.crystalgraphics.storage.web;

import com.crystalgraphics.media.image.codec.CgImageTypes;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** The transport against local servers. Nothing here reaches the network. */
public class CgWebTransportTest {

    private static final byte[] BODY = "a body worth compressing, a body worth compressing".getBytes(StandardCharsets.UTF_8);

    private HttpServer server;
    private ExecutorService threads;
    /** What each request carried, as {@code path name: value} lines. */
    private final List<String> seen = new CopyOnWriteArrayList<>();

    @Before
    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        threads = Executors.newCachedThreadPool();
        server.setExecutor(threads);
        server.start();
    }

    @After
    public void stop() {
        server.stop(0);
        threads.shutdownNow();
    }

    private void serve(String path, HttpHandler handler) {
        server.createContext(path, exchange -> {
            exchange.getRequestHeaders().forEach((name, values) ->
                    seen.add(path + " " + name.toLowerCase() + ": " + String.join(",", values)));
            try {
                handler.handle(exchange);
            } finally {
                exchange.close();
            }
        });
    }

    private static void answer(HttpExchange exchange, int status, byte[] body, String... headers) throws IOException {
        for (int i = 0; i < headers.length; i += 2) exchange.getResponseHeaders().add(headers[i], headers[i + 1]);
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) exchange.getResponseBody().write(body);
    }

    private CgWebUrl url(String path) throws CgWebException {
        return CgWebUrl.parse("http://127.0.0.1:" + server.getAddress().getPort() + path);
    }

    private boolean sent(String path, String line) {
        return seen.contains(path + " " + line);
    }

    private static IOException refused(CgWebTransport request) {
        return assertThrows(IOException.class, request::send);
    }

    @Test
    public void aBodyAndItsCachingHeaders() throws IOException {
        serve("/a", e -> answer(e, 200, BODY, "ETag", "\"v1\"", "Cache-Control", "max-age=60",
                "Cache-Control", "public", "X-Other", "no"));
        CgWebResponse response = CgWebTransport.request(url("/a")).send();
        assertEquals(200, response.status());
        assertArrayEquals(BODY, response.body());
        assertEquals("\"v1\"", response.header("etag"));
        assertEquals("max-age=60, public", response.header("Cache-Control"));
        assertNull(response.header("X-Other"));
        assertTrue(response.responseMillis() >= response.requestMillis());
        assertTrue(sent("/a", "accept-encoding: identity"));
        assertTrue(sent("/a", "accept: " + CgImageTypes.accept()));
        assertTrue(sent("/a", "user-agent: CrystalGraphics"));
        assertTrue(seen.stream().noneMatch(s -> s.contains(" referer:") || s.contains(" cookie:")));
    }

    @Test
    public void aConditionalRequestGetsNotModified() throws IOException {
        serve("/c", e -> {
            if ("\"v1\"".equals(e.getRequestHeaders().getFirst("If-None-Match"))) answer(e, 304, new byte[0]);
            else answer(e, 200, BODY);
        });
        CgWebResponse response = CgWebTransport.request(url("/c")).ifNoneMatch("\"v1\"")
                .ifModifiedSince("Thu, 03 Dec 2026 00:00:00 GMT").send();
        assertTrue(response.notModified());
        assertEquals(0, response.body().length);
        assertTrue(sent("/c", "if-modified-since: Thu, 03 Dec 2026 00:00:00 GMT"));
        serve("/d", e -> answer(e, 304, new byte[0]));
        // Unasked for, it is no answer at all
        assertEquals(304, ((CgWebException) refused(CgWebTransport.request(url("/d")))).status());
    }

    @Test
    public void redirectsAreFollowedByHandUpToFive() throws IOException {
        for (int i = 0; i < 7; i++) {
            int next = i + 1;
            int status = new int[] {301, 302, 303, 307, 308, 302, 302}[i];
            serve("/r" + i, e -> answer(e, status, new byte[0], "Location", "r" + next));
        }
        serve("/r7", e -> answer(e, 200, BODY));
        assertEquals(url("/r7"), CgWebTransport.request(url("/r2")).send().url());
        assertTrue(refused(CgWebTransport.request(url("/r1"))).getMessage().contains("too many redirects"));
        serve("/lost", e -> answer(e, 302, new byte[0]));
        assertTrue(refused(CgWebTransport.request(url("/lost"))).getMessage().contains("nowhere to go"));
    }

    @Test
    public void everyHopIsCheckedByThePolicy() throws IOException {
        serve("/out", e -> answer(e, 302, new byte[0], "Location", "http://example.invalid/x"));
        assertTrue(refused(CgWebTransport.request(url("/out"))).getMessage().contains("plain http is turned off"));
        serve("/file", e -> answer(e, 302, new byte[0], "Location", "file:///etc/passwd"));
        assertTrue(refused(CgWebTransport.request(url("/file"))).getMessage().contains("only https and http"));
        // A server's fetch does not reach this machine at all
        serve("/s", e -> answer(e, 200, BODY));
        assertTrue(refused(CgWebTransport.request(url("/s")).policy(CgWebPolicy.server()))
                .getMessage().contains("not a public address"));
        assertTrue(seen.stream().noneMatch(s -> s.startsWith("/s ")));
    }

    @Test
    public void yourHeadersStayWithYourOrigin() throws IOException {
        HttpServer other = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        other.createContext("/there", e -> {
            seen.add("/there key: " + e.getRequestHeaders().getFirst("X-Key"));
            answer(e, 200, BODY);
            e.close();
        });
        other.start();
        try {
            String there = "http://127.0.0.1:" + other.getAddress().getPort() + "/there";
            serve("/same", e -> answer(e, 302, new byte[0], "Location", "/cross"));
            serve("/cross", e -> answer(e, 302, new byte[0], "Location", there));
            CgWebTransport.request(url("/same")).header("X-Key", "secret").send();
            assertTrue(sent("/same", "x-key: secret"));
            assertTrue(sent("/cross", "x-key: secret"));
            assertTrue(seen.contains("/there key: null"));
        } finally {
            other.stop(0);
        }
        CgWebTransport request = CgWebTransport.request(url("/same"));
        for (String owned : new String[] {"Cookie", "host", "Referer", "If-None-Match", "bad name", ""}) {
            assertThrows(owned, IllegalArgumentException.class, () -> request.header(owned, "x"));
        }
        assertThrows(IllegalArgumentException.class, () -> request.header("X-Key", "a\r\nCookie: b"));
    }

    @Test
    public void aJvmWideCookieStoreSeesAndGivesNothing() throws IOException {
        CookieHandler before = CookieHandler.getDefault();
        CookieManager theirs = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        URI here = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        HttpCookie session = new HttpCookie("session", "theirs");
        session.setPath("/");
        session.setVersion(0);
        theirs.getCookieStore().add(here, session);
        CookieHandler.setDefault(theirs);
        try {
            serve("/k", e -> answer(e, 200, BODY, "Set-Cookie", "tracker=1; Path=/"));
            serve("/hop", e -> answer(e, 302, new byte[0], "Location", "/k", "Set-Cookie", "hop=1; Path=/"));
            CgWebTransport.request(url("/hop")).send();
            assertSame(theirs, CookieHandler.getDefault());
            assertTrue(seen.stream().noneMatch(s -> s.contains(" cookie:")));
            assertEquals(1, theirs.getCookieStore().getCookies().size());
        } finally {
            CookieHandler.setDefault(before);
        }
    }

    private static byte[] gzip(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (OutputStream z = new GZIPOutputStream(out)) {
            z.write(data);
        }
        return out.toByteArray();
    }

    private static byte[] deflate(byte[] data, boolean bare) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (OutputStream z = new DeflaterOutputStream(out, new Deflater(6, bare))) {
            z.write(data);
        }
        return out.toByteArray();
    }

    @Test
    public void textArrivesCompressedAndImagesAskNotTo() throws IOException {
        byte[] gz = gzip(BODY), zlib = deflate(BODY, false), raw = deflate(BODY, true);
        serve("/gz", e -> answer(e, 200, gz, "Content-Encoding", "gzip"));
        serve("/zlib", e -> answer(e, 200, zlib, "Content-Encoding", "deflate"));
        serve("/raw", e -> answer(e, 200, raw, "Content-Encoding", "deflate"));
        serve("/br", e -> answer(e, 200, BODY, "Content-Encoding", "br"));
        serve("/cut", e -> answer(e, 200, Arrays.copyOf(gz, gz.length / 2), "Content-Encoding", "gzip"));
        for (String path : new String[] {"/gz", "/zlib", "/raw"}) {
            assertArrayEquals(path, BODY,
                    CgWebTransport.request(url(path)).kind(CgWeb.Kind.STYLESHEET).send().body());
        }
        assertTrue(sent("/gz", "accept-encoding: gzip, deflate"));
        assertTrue(sent("/gz", "accept: */*"));
        assertTrue(refused(CgWebTransport.request(url("/br"))).getMessage().contains("br"));
        refused(CgWebTransport.request(url("/cut")).kind(CgWeb.Kind.DATA));
    }

    @Test
    public void theCapStopsALongBodyAndABomb() throws IOException {
        int cap = CgWeb.Kind.STYLESHEET.maxBytes();
        byte[] big = new byte[cap + 1];
        byte[] bomb = gzip(big);
        serve("/declared", e -> answer(e, 200, big));
        serve("/chunked", e -> {
            e.sendResponseHeaders(200, 0);
            try {
                e.getResponseBody().write(big);
            } catch (IOException hungUp) {
                // The client stops reading at the cap
            }
        });
        serve("/bomb", e -> answer(e, 200, bomb, "Content-Encoding", "gzip"));
        serve("/fits", e -> answer(e, 200, new byte[cap]));
        for (String path : new String[] {"/declared", "/chunked", "/bomb"}) {
            IOException why = refused(CgWebTransport.request(url(path)).kind(CgWeb.Kind.STYLESHEET));
            assertTrue(path + " " + why, why.getMessage().contains("larger than 2 MB"));
        }
        assertEquals(cap, CgWebTransport.request(url("/fits")).kind(CgWeb.Kind.STYLESHEET).send().body().length);
    }

    @Test
    public void aBodyCutShortIsAnError() throws IOException, InterruptedException {
        try (ServerSocket liar = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread thread = new Thread(() -> {
                try (Socket socket = liar.accept()) {
                    socket.getInputStream().read(new byte[4096]);
                    socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: 100\r\nConnection: close\r\n\r\n"
                            + "only this").getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                } catch (IOException ignored) {
                    // the client's end
                }
            });
            thread.start();
            refused(CgWebTransport.request(CgWebUrl.parse("http://127.0.0.1:" + liar.getLocalPort() + "/")));
            thread.join(5000);
        }
    }

    @Test
    public void statusesDeadlinesAndCancellation() throws IOException {
        serve("/gone", e -> answer(e, 404, BODY));
        serve("/partial", e -> answer(e, 206, BODY));
        assertEquals(404, ((CgWebException) refused(CgWebTransport.request(url("/gone")))).status());
        assertEquals(206, ((CgWebException) refused(CgWebTransport.request(url("/partial")))).status());

        serve("/slow", e -> {
            e.sendResponseHeaders(200, 0);
            try {
                for (int i = 0; i < 100; i++) {
                    e.getResponseBody().write(1);
                    e.getResponseBody().flush();
                    Thread.sleep(20);
                }
            } catch (IOException | InterruptedException hungUp) {
                // The client left
            }
        });
        assertTrue(refused(CgWebTransport.request(url("/slow")).timeouts(30_000, 100))
                .getMessage().contains("took too long"));

        AtomicBoolean stop = new AtomicBoolean();
        long started = System.nanoTime();
        IOException why = refused(CgWebTransport.request(url("/slow")).cancelledWhen(() -> stop.getAndSet(true)));
        assertTrue(why.toString(), why instanceof InterruptedIOException);
        assertTrue(System.nanoTime() - started < 1_500_000_000L);

        serve("/never", e -> {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException done) {
                // the server stopping
            }
        });
        refused(CgWebTransport.request(url("/never")).timeouts(100, 1000));
    }
}
