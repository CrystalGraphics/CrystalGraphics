package com.crystalgraphics.storage.web;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Freshness by RFC 9111, and what is kept on disk. */
public class CgWebCacheTest {

    /** Thu, 03 Dec 2026 12:00:00 GMT. */
    private static final long NOON = 1796299200000L;
    private static final long SECOND = 1000, HOUR = 3600 * SECOND, DAY = 24 * HOUR;
    private static final String AT_NOON = "Thu, 03 Dec 2026 12:00:00 GMT";

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    private final AtomicLong clock = new AtomicLong(NOON);

    private static CgWebUrl url(String name) throws CgWebException {
        return CgWebUrl.parse("https://example.com/" + name);
    }

    private static Map<String, String> headers(String... pairs) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) out.put(pairs[i], pairs[i + 1]);
        return out;
    }

    private CgWebResponse ok(String name, byte[] body, String... headers) throws CgWebException {
        return new CgWebResponse(200, url(name), headers(headers), body, clock.get(), clock.get());
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private Path directory() {
        return temp.getRoot().toPath().resolve("web");
    }

    private CgWebCache open() {
        return CgWebCache.open(directory(), clock::get);
    }

    private List<Path> bodies() throws IOException {
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(directory().resolve("bodies"))) return out;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory().resolve("bodies"))) {
            stream.forEach(out::add);
        }
        return out;
    }

    private CgWebEntry entry(String... headers) throws CgWebException {
        return new CgWebEntry("https://example.com/x", "https://example.com/x", "", 0, 200, headers(headers), NOON,
                NOON, NOON, 0, 0, 0);
    }

    @Test
    public void aLifetimeIsMaxAgeThenExpiresThenAGuess() throws CgWebException {
        CgWebEntry maxAge = entry("cache-control", "public, max-age=60", "expires", AT_NOON, "date", AT_NOON);
        assertEquals(CgWebEntry.Use.FRESH, maxAge.use(NOON + 59 * SECOND));
        assertEquals(CgWebEntry.Use.STALE_CHECK_FIRST, maxAge.use(NOON + 60 * SECOND));

        CgWebEntry expires = entry("date", AT_NOON, "expires", "Thu, 03 Dec 2026 13:00:00 GMT");
        assertEquals(HOUR, expires.lifetime());
        // The server's clock, not ours: an hour from its Date however wrong either is
        assertEquals(CgWebEntry.Use.FRESH, expires.use(NOON + HOUR - SECOND));
        assertEquals(0, entry("date", AT_NOON, "expires", "0").lifetime());

        CgWebEntry guessed = entry("date", AT_NOON, "last-modified", "Thu, 03 Dec 2026 02:00:00 GMT");
        assertEquals(HOUR, guessed.lifetime());
        assertEquals(DAY, entry("date", AT_NOON, "last-modified", "Mon, 05 Jan 2026 00:00:00 GMT").lifetime());
        assertEquals(CgWebEntry.Use.STALE_CHECK_FIRST, entry().use(NOON));

        // Immutable speaks of the lifetime only (RFC 8246 section 2): past it, checked like any other
        assertEquals(CgWebEntry.Use.STALE_CHECK_FIRST,
                entry("cache-control", "max-age=1, immutable").use(NOON + DAY));
        assertEquals(0, entry("cache-control", "max-age=soon").lifetime());
        assertEquals((1L << 31) * SECOND, entry("cache-control", "max-age=99999999999999999999").lifetime());
        assertEquals(5 * SECOND, entry("cache-control", "ext=\"a,max-age=1\", max-age=\"5\"").lifetime());
    }

    @Test
    public void staleIsShownUncheckedOnlyWithinItsWindow() throws CgWebException {
        CgWebEntry entry = entry("cache-control", "max-age=60, stale-while-revalidate=30", "date", AT_NOON);
        assertEquals(CgWebEntry.Use.STALE_SERVE_AND_CHECK, entry.use(NOON + 89 * SECOND));
        assertEquals(CgWebEntry.Use.STALE_CHECK_FIRST, entry.use(NOON + 90 * SECOND));
    }

    @Test
    public void anAgeAlreadySpentCounts() throws CgWebException {
        // Fifty seconds old when it arrived, from a proxy's cache
        CgWebEntry aged = entry("cache-control", "max-age=60", "age", "50", "date", AT_NOON);
        assertEquals(CgWebEntry.Use.FRESH, aged.use(NOON + 9 * SECOND));
        assertEquals(CgWebEntry.Use.STALE_CHECK_FIRST, aged.use(NOON + 10 * SECOND));
        // A Date before it arrived is age too
        assertEquals(30 * SECOND,
                entry("date", "Thu, 03 Dec 2026 11:59:30 GMT").age(NOON));
        assertEquals(NOON, CgWebEntry.httpDate("Thursday, 03-Dec-26 12:00:00 GMT", 0));
        assertEquals(NOON, CgWebEntry.httpDate("Thu Dec  3 12:00:00 2026", 0));
        assertEquals(7, CgWebEntry.httpDate("yesterday", 7));
    }

    @Test
    public void mustRevalidateAndNoCacheAreCheckedFirstAndNeverStandIn() throws CgWebException {
        CgWebEntry must = entry("cache-control", "max-age=60, must-revalidate");
        assertEquals(CgWebEntry.Use.FRESH, must.use(NOON));
        assertEquals(CgWebEntry.Use.STALE_CHECK_FIRST, must.use(NOON + 61 * SECOND));
        assertFalse(must.usableOnError());
        CgWebEntry noCache = entry("cache-control", "max-age=60, no-cache");
        assertEquals(CgWebEntry.Use.STALE_CHECK_FIRST, noCache.use(NOON));
        assertFalse(noCache.usableOnError());
        assertTrue(entry("cache-control", "max-age=60").usableOnError());
    }

    @Test
    public void whatIsKeptComesBackAfterAReopen() throws IOException {
        CgWebCache cache = open();
        cache.store(url("a"), new CgWebResponse(200, url("moved/a"),
                headers("etag", "\"1\"", "cache-control", "max-age=60"), bytes("hello"), NOON, NOON + 5));
        cache.picture(url("a"), 32, 16, 4);
        cache.flush();

        CgWebCache again = open();
        // The size is known without asking for the entry, as a frame asks it
        assertArrayEquals(new int[] {32, 16, 4}, again.size(url("a").toString()));
        CgWebEntry entry = again.get(url("a"));
        assertNotNull(entry);
        assertEquals("https://example.com/moved/a", entry.answeredBy());
        assertEquals("\"1\"", entry.etag());
        assertEquals(NOON + 5, entry.responseMillis());
        assertEquals(32, entry.width());
        assertEquals(16, entry.height());
        assertEquals(4, entry.frames());
        assertArrayEquals(bytes("hello"), again.body(entry));
        assertNull(again.get(url("b")));
        assertEquals(5, again.size());
    }

    @Test
    public void oneBodyServesEveryUrlThatHoldsIt() throws IOException {
        CgWebCache cache = open();
        cache.store(url("a"), ok("a", bytes("same")));
        cache.store(url("b"), ok("b", bytes("same")));
        assertEquals(1, bodies().size());
        assertEquals(4, cache.size());
        cache.store(url("a"), ok("a", bytes("changed")));
        assertEquals(2, bodies().size());
        assertArrayEquals(bytes("same"), cache.body(cache.get(url("b"))));
        cache.store(url("b"), ok("b", bytes("changed")));
        assertEquals("the old bytes are named by nothing", 1, bodies().size());
    }

    @Test
    public void notModifiedRenewsTheEntry() throws IOException {
        CgWebCache cache = open();
        CgWebEntry first = cache.store(url("a"), ok("a", bytes("v1"), "etag", "\"1\"", "cache-control", "max-age=10",
                "age", "9", "content-type", "image/png", "content-length", "2"));
        clock.set(NOON + 60 * SECOND);
        assertEquals(CgWebEntry.Use.STALE_CHECK_FIRST, first.use(clock.get()));
        CgWebEntry renewed = cache.renew(first, new CgWebResponse(304, url("a"),
                headers("cache-control", "max-age=100", "content-length", "0"), new byte[0], clock.get(), clock.get()));
        assertEquals(CgWebEntry.Use.FRESH, renewed.use(clock.get() + 99 * SECOND));
        assertEquals("image/png", renewed.headers().get("content-type"));
        assertEquals("2", renewed.headers().get("content-length"));
        assertEquals("\"1\"", renewed.etag());
        assertEquals(renewed.headers(), cache.get(url("a")).headers());
        assertArrayEquals(bytes("v1"), cache.body(renewed));
        // Told to stop keeping it, it goes
        cache.renew(renewed, new CgWebResponse(304, url("a"), headers("cache-control", "no-store"), new byte[0],
                clock.get(), clock.get()));
        assertNull(cache.get(url("a")));
        assertEquals(0, bodies().size());
    }

    @Test
    public void noStoreAndAForeignVaryStayInMemory() throws IOException {
        CgWebCache cache = open();
        CgWebEntry secret = cache.store(url("a"), ok("a", bytes("secret"), "cache-control", "no-store"));
        cache.store(url("b"), ok("b", bytes("varies"), "vary", "*"));
        cache.store(url("c"), ok("c", bytes("fine"), "vary", "accept-encoding"));
        cache.flush();
        assertEquals(1, bodies().size());
        assertArrayEquals(bytes("secret"), cache.body(secret));
        assertArrayEquals(bytes("varies"), cache.body(cache.get(url("b"))));
        CgWebCache again = open();
        assertNull(again.get(url("a")));
        assertNull(again.get(url("b")));
        assertNotNull(again.get(url("c")));
        // A later answer that may be kept replaces the one in memory
        cache.store(url("a"), ok("a", bytes("public now")));
        assertEquals(2, bodies().size());
    }

    @Test
    public void anAnswerVaryingOnOriginIsKept() throws IOException {
        CgWebCache cache = open();
        cache.store(url("a"), ok("a", bytes("picture"), "vary", "Origin, Accept-Encoding"));
        cache.flush();
        assertNotNull(open().get(url("a")));
    }

    @Test
    public void pastItsLimitTheLeastRecentlyUsedGo() throws IOException {
        CgWebCache cache = open();
        for (String name : new String[] {"a", "b", "c", "d"}) {
            clock.addAndGet(SECOND);
            cache.store(url(name), ok(name, bytes(name + "........................")));
        }
        clock.addAndGet(SECOND);
        cache.get(url("a"));
        cache.limit(60);
        assertNotNull("used last", cache.get(url("a")));
        assertNull(cache.get(url("b")));
        assertNull(cache.get(url("c")));
        assertNotNull(cache.get(url("d")));
        assertEquals(2, bodies().size());
        assertTrue(cache.size() <= 60);
        // The one just stored stays, however big
        cache.store(url("e"), ok("e", new byte[100]));
        assertNotNull(cache.get(url("e")));
        assertNull(cache.get(url("a")));
    }

    @Test
    public void clearKeepsOnlyWhatIsInUse() throws IOException {
        CgWebCache cache = open();
        cache.store(url("a"), ok("a", bytes("a")));
        cache.store(url("b"), ok("b", bytes("b")));
        cache.store(url("s"), ok("s", bytes("s"), "cache-control", "no-store"));
        Files.write(directory().resolve("bodies").resolve("orphan"), bytes("left over"));
        cache.clear(url -> url.endsWith("/a"));
        assertNotNull(cache.get(url("a")));
        assertNull(cache.get(url("b")));
        assertNull(cache.get(url("s")));
        assertEquals(1, bodies().size());
        assertNull(open().get(url("b")));
    }

    @Test
    public void aDamagedBodyIsNeverHandedOver() throws IOException {
        CgWebCache cache = open();
        CgWebEntry entry = cache.store(url("a"), ok("a", bytes("whole")));
        Files.write(bodies().get(0), bytes("w4ole"));
        assertNull(cache.body(entry));
        assertNull(cache.get(url("a")));
        assertEquals(0, bodies().size());
    }

    @Test
    public void aKilledProcessLeavesAReadableCache() throws IOException {
        CgWebCache cache = open();
        cache.store(url("a"), ok("a", bytes("a")));
        // Within the second: not written to the index yet
        cache.store(url("b"), ok("b", bytes("b")));
        // Half a write of each kind, as a kill leaves them beside the whole files
        Files.write(directory().resolve(".cg-1.tmp"), bytes("half an index"));
        Files.write(directory().resolve("bodies").resolve(".cg-2.tmp"), bytes("half a body"));
        CgWebCache again = open();
        assertNotNull(again.get(url("a")));
        assertNull(again.get(url("b")));
        // Fetched again, its body is found by hash rather than written twice
        Path orphan = directory().resolve("bodies").resolve(CgWebCache.sha256(bytes("b")));
        assertTrue(Files.exists(orphan));
        assertArrayEquals(bytes("b"), again.body(again.store(url("b"), ok("b", bytes("b")))));
        // And the next eviction takes what nothing names
        again.limit(0);
        assertEquals(0, bodies().size());
    }

    @Test
    public void anyIndexLoadsOrIsSetAside() throws IOException {
        CgWebCache cache = open();
        cache.store(url("a"), ok("a", bytes("a"), "etag", "\"1\""));
        cache.store(url("b"), ok("b", bytes("bb"), "cache-control", "max-age=5"));
        cache.flush();
        Path index = directory().resolve("index.bin");
        byte[] good = Files.readAllBytes(index);
        Random random = new Random(20261204);
        int whole = 0;
        for (int i = 0; i < 3000; i++) {
            byte[] bad = good.clone();
            if (i % 3 == 0) {
                bad = Arrays.copyOf(good, random.nextInt(good.length));
            } else {
                for (int n = 1 + random.nextInt(4); n > 0; n--) bad[random.nextInt(bad.length)] ^= 1 << random.nextInt(8);
            }
            Files.write(index, bad);
            CgWebCache read = open();
            for (String name : new String[] {"a", "b"}) {
                CgWebEntry entry = read.get(url(name));
                if (entry == null) continue;
                whole++;
                assertEquals(64, entry.hash().length());
                entry.use(NOON);
            }
        }
        assertTrue(whole > 0);
        // A hash that is a path is refused whole
        String text = new String(good, StandardCharsets.ISO_8859_1);
        String hash = CgWebCache.sha256(bytes("a"));
        String path = "../../" + hash.substring(6);
        Files.write(index, text.replace(hash, path).getBytes(StandardCharsets.ISO_8859_1));
        assertNull(open().get(url("a")));
        assertNull(open().get(url("b")));
    }

    @Test
    public void withNoDirectoryEverythingIsInMemory() throws IOException {
        CgWebCache cache = CgWebCache.inMemory();
        CgWebEntry entry = cache.store(url("a"), ok("a", bytes("a")));
        assertArrayEquals(bytes("a"), cache.body(entry));
        cache.flush();
        // Oldest out first past 32 MB
        for (int i = 0; i < 4; i++) cache.store(url("big" + i), ok("big" + i, new byte[10 << 20]));
        assertNull(cache.get(url("a")));
        assertNull(cache.get(url("big0")));
        assertNotNull(cache.get(url("big3")));
    }
}
