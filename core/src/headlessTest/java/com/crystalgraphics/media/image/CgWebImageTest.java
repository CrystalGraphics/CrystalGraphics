package com.crystalgraphics.media.image;

import com.crystalgraphics.media.image.frames.CgImagePlayback;
import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.storage.web.CgWeb;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Pictures from the web: fetched through CgWeb, sized from the cache, swapped for newer ones, and failing by name. */
public class CgWebImageTest {

    private final ConcurrentHashMap<String, byte[]> files = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicInteger> hits = new ConcurrentHashMap<>();
    /** Held answers wait for this; null for none. */
    private volatile CountDownLatch gate;
    private volatile String cacheControl = "max-age=600";
    /** URLs of one run are its own: the web cache under build/ outlives it. */
    private final String run = UUID.randomUUID().toString();
    private HttpServer site;

    @Before
    public void start() throws IOException {
        site = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        site.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String name = path.substring(path.lastIndexOf('/') + 1);
            hits.computeIfAbsent(name, n -> new AtomicInteger()).incrementAndGet();
            CountDownLatch held = gate;
            if (held != null) {
                try {
                    held.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] body = files.get(name);
            if (body == null) {
                exchange.sendResponseHeaders(404, -1);
            } else {
                exchange.getResponseHeaders().add("Cache-Control", cacheControl);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        site.start();
    }

    @After
    public void stop() {
        if (gate != null) gate.countDown();
        site.stop(0);
    }

    private String url(String name) {
        return "http://127.0.0.1:" + site.getAddress().getPort() + "/" + run + "/" + name;
    }

    private int hits(String name) {
        AtomicInteger count = hits.get(name);
        return count == null ? 0 : count.get();
    }

    private static byte[] fixture(String name) throws IOException {
        return Files.readAllBytes(Paths.get("src/test/resources/images", name));
    }

    private static void await(String what, BooleanSupplier done) {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!done.getAsBoolean()) {
            assertTrue("never " + what, System.nanoTime() < deadline);
            CgJob.drain();
            try {
                Thread.sleep(2);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }
    }

    @Test
    public void aWebPictureLoadsAndPlaysOnceHoweverManyHoldIt() throws IOException {
        files.put("e.gif", fixture("emoji-bounce.gif"));
        CgImage first = CgImages.of(url("e.gif"));
        CgImage second = CgImages.of(url("e.gif"));
        CgImage small = first.sized(16, 16);
        small.ready();
        await("decoded", () -> first.ready() && small.loaded());
        assertEquals(30, first.count());
        assertEquals(first.width(), first.decodedWidth());
        assertTrue(small.decodedWidth() < first.width());
        assertEquals(1, hits("e.gif"));
        first.release();
        second.release();
    }

    @Test
    public void itsSizeIsAskedForAloneAndKnownFromTheCacheNextTime() throws IOException {
        byte[] gif = fixture("emoji-bounce.gif");
        files.put("e.gif", gif);
        CgImage laidOut = CgImages.of(url("e.gif"));
        assertEquals("nothing known of it yet", 0, laidOut.width());
        await("sized", () -> laidOut.width() > 0);
        int width = laidOut.width(), height = laidOut.height();
        assertTrue("layout decoded no frame", !laidOut.loaded());
        laidOut.release();

        // The web held shut: only the cache can answer, and it does before any byte is read
        gate = new CountDownLatch(1);
        CgImage again = CgImages.of(url("e.gif"));
        assertEquals(width, again.width());
        assertEquals(height, again.height());
        again.release();
    }

    @Test
    public void aNewerFileSwapsInPlace() throws IOException {
        cacheControl = "max-age=0";
        files.put("a.png", fixture("gif-87a.gif"));
        CgImage shown = CgImages.of(url("a.png"));
        shown.ready();
        await("decoded", shown::loaded);
        int width = shown.width(), version = shown.version();

        files.put("a.png", fixture("emoji-bounce.gif"));
        assertEquals("nothing asks by itself", width, shown.width());
        CgImage another = CgImages.of(url("a.png"));
        await("swapped", () -> shown.version() != version);
        assertEquals(30, shown.count());
        assertTrue(shown.width() != width);
        assertTrue(another == shown);
        shown.release();
        another.release();
    }

    @Test
    public void aPictureHeldForeverIsStillAskedForAgainAsItIsDrawn() throws IOException {
        cacheControl = "max-age=0";
        files.put("a.png", fixture("gif-87a.gif"));
        long recheck = CgImageSource.recheckNanos, retry = CgImageSource.retryNanos;
        try {
            CgImage held = CgImages.of(url("a.png"));
            held.ready();
            await("decoded", held::loaded);
            int version = held.version(), epoch = CgImagePlayback.epoch();
            files.put("a.png", fixture("emoji-bounce.gif"));
            held.width();
            assertEquals("not before it has been held a while", 1, hits("a.png"));

            CgImageSource.recheckNanos = 0;
            await("swapped", () -> held.width() > 0 && held.version() != version);
            assertEquals(30, held.count());
            assertTrue("what kept a drawing of it redraws", CgImagePlayback.epoch() != epoch);
            assertTrue(held.remote());
            held.release();
        } finally {
            CgImageSource.recheckNanos = recheck;
            CgImageSource.retryNanos = retry;
        }
    }

    @Test
    public void aMissingFileSaysSoAndIsNotAskedForAtOnceAgain() throws IOException {
        CgImage missing = CgImages.of(url("gone.png"));
        missing.ready();
        await("failed", () -> missing.error() != null);
        assertTrue(missing.error(), missing.error().contains("404"));
        assertTrue(!missing.loaded());
        missing.release();

        // A 404 is believed for a while: the next to ask is told without the site being asked
        CgImage again = CgImages.of(url("gone.png"));
        again.ready();
        await("failed again", () -> again.error() != null);
        assertEquals(1, hits("gone.png"));
        again.release();
    }

    @Test
    public void nothingOfTheWebIsReadOnTheCaller() throws IOException {
        files.put("p.gif", fixture("gif-87a.gif"));
        gate = new CountDownLatch(1);
        CgImage panel = CgImages.of(url("p.gif")).loadNow(1 << 20);
        assertTrue(!panel.loaded());
        assertEquals(null, panel.error());
        gate.countDown();
        await("decoded", panel::loaded);
        assertNotNull(panel.frames());
        panel.release();
    }

    @Test
    public void theLastReleaseLetsTheWebResourceGo() throws IOException {
        files.put("e.gif", fixture("emoji-bounce.gif"));
        CgImage picture = CgImages.of(url("e.gif"));
        picture.ready();
        await("decoded", picture::loaded);
        picture.release();
        // Clearing keeps what is held, and nothing holds it
        // Asked on every poll: the decode's own job may hold it a moment past the release
        await("cleared", () -> {
            CgWeb.clearCache();
            return CgWeb.cachedPicture(url("e.gif")) == null;
        });
    }

    @Test
    public void releasedWhileFetchingIsDroppedQuietly() throws IOException {
        files.put("p.gif", fixture("gif-87a.gif"));
        gate = new CountDownLatch(1);
        AtomicInteger asked = hits.computeIfAbsent("p.gif", n -> new AtomicInteger());
        CgImage panel = CgImages.of(url("p.gif"));
        panel.ready();
        await("asked", () -> asked.get() > 0);
        panel.release();
        gate.countDown();
        for (int i = 0; i < 20; i++) CgJob.drain();
        assertTrue(!panel.loaded());
    }
}
