package com.crystalgraphics.storage.web;

import com.crystalgraphics.job.CgJobLoop;
import com.crystalgraphics.job.reply.CgPendingReply;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.trace.CgTraceSnapshot;
import com.crystalgraphics.util.trace.CgChannels;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** One fetch per URL, the order and limits of requests, what the cache answers, and what failures are remembered. */
public class CgWebSchedulerTest {

    private static final long START = 1796299200000L;

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    private final AtomicLong clock = new AtomicLong(START);
    /** Requests the scheduler has handed to a network thread, run when the test says. */
    private final ArrayDeque<Runnable> network = new ArrayDeque<>();
    private final List<String> sent = new ArrayList<>();
    private final Map<String, Answer> answers = new HashMap<>();
    private final CgJobLoop loop = CgJobLoop.create("web test");
    private CgJobLoop.Scope scope;
    private CgWebCache cache;
    private CgWebPolicy policy = CgWebPolicy.client();
    private CgWebScheduler scheduler;

    private interface Answer {
        CgWebResponse send(CgWebUrl url, CgWebEntry held, BooleanSupplier cancelled) throws IOException;
    }

    @Before
    public void start() {
        scope = loop.enter();
        cache = CgWebCache.open(temp.getRoot().toPath().resolve("web"), clock::get);
        scheduler = new CgWebScheduler(() -> cache, Runnable::run, network::add, clock::get, () -> policy,
                (url, kind, how, held, cancelled, progress) -> {
                    sent.add(url.path().substring(1));
                    Answer answer = answers.get(url.toString());
                    return answer != null ? answer.send(url, held, cancelled) : ok(url, url.path().substring(1));
                });
    }

    @After
    public void stop() {
        scope.close();
    }

    private static String url(String name) {
        return "https://example.com/" + name;
    }

    private CgWebResponse ok(CgWebUrl url, String body, String... headers) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("cache-control", "max-age=60");
        for (int i = 0; i < headers.length; i += 2) map.put(headers[i], headers[i + 1]);
        return new CgWebResponse(200, url, map, body.getBytes(StandardCharsets.UTF_8), clock.get(), clock.get());
    }

    private CgWebResource fetch(String name) {
        return fetch(name, CgWeb.Kind.IMAGE, CgWeb.Priority.VISIBLE);
    }

    private CgWebResource fetch(String name, CgWeb.Kind kind, CgWeb.Priority priority) {
        return scheduler.fetch(name.contains(":") ? name : url(name), kind, priority);
    }

    /** Runs every queued request, and the ones those let through, then delivers. */
    private void settle() {
        while (!network.isEmpty()) network.poll().run();
        loop.drain();
    }

    private static String text(CgWebResource resource) {
        return resource.bytes() == null ? null : new String(resource.bytes(), StandardCharsets.UTF_8);
    }

    /** Everything a resource says, in order. */
    private static List<String> heard(CgWebResource resource) {
        List<String> out = new ArrayList<>();
        resource.whenReady(b -> out.add("ready " + new String(b, StandardCharsets.UTF_8)))
                .onChange(b -> out.add("change " + new String(b, StandardCharsets.UTF_8)))
                .onFailure(why -> out.add("failed " + why));
        return out;
    }

    @Test
    public void manyAsksForOneUrlAreOneRequest() {
        CgWebResource a = fetch("a");
        CgWebResource again = fetch("HTTPS://Example.com:443/a#top");
        List<String> first = heard(a), second = heard(again);
        assertEquals(CgWebResource.State.LOADING, a.state());
        settle();
        assertEquals(Collections.singletonList("a"), sent);
        assertEquals(Collections.singletonList("ready a"), first);
        assertEquals(first, second);
        assertEquals(1, a.version());
        // Listening late is told at the next drain, never inside the call
        CgWebResource late = fetch("a");
        List<String> third = heard(late);
        assertTrue(third.isEmpty());
        loop.drain();
        assertEquals(first, third);
        assertEquals(1, sent.size());
        a.release();
        again.release();
        assertEquals(1, scheduler.slots());
        late.release();
        assertEquals(0, scheduler.slots());
    }

    @Test
    public void anErrorInATransferFailsTheFetchOnce() {
        answers.put(url("a"), (u, held, cancelled) -> {
            throw new AssertionError("a linkage error, say");
        });
        CgWebResource a = fetch("a");
        for (int i = 0; i < 5 && !network.isEmpty(); i++) {
            try {
                network.poll().run();
            } catch (Throwable escaped) {
                throw new AssertionError("escaped the network thread", escaped);
            }
        }
        assertTrue("not asked again and again", network.isEmpty());
        assertEquals(CgWebResource.State.FAILED, a.state());
        assertEquals(1, sent.size());
    }

    @Test
    public void aRaisedFetchGoesAheadOfTheQueue() {
        for (int i = 0; i < CgWebScheduler.PER_HOST; i++) fetch("busy" + i);
        fetch("first", CgWeb.Kind.IMAGE, CgWeb.Priority.SOON);
        CgWebResource laidOut = fetch("later", CgWeb.Kind.IMAGE, CgWeb.Priority.PREFETCH);
        laidOut.raise(CgWeb.Priority.VISIBLE).raise(CgWeb.Priority.PREFETCH);
        settle();
        assertEquals("later", sent.get(CgWebScheduler.PER_HOST));
        assertEquals("first", sent.get(CgWebScheduler.PER_HOST + 1));
    }

    @Test
    public void sixToAHostAndSixteenInAll() {
        for (int i = 0; i < 10; i++) fetch("a" + i);
        assertEquals(CgWebScheduler.PER_HOST, network.size());
        network.poll().run();
        assertEquals("one done lets one more through", CgWebScheduler.PER_HOST, network.size());
        for (int i = 0; i < 20; i++) fetch("https://host" + i + ".example/x");
        assertEquals(CgWebScheduler.OVERALL, network.size());
        settle();
        assertEquals(30, sent.size());
        assertEquals(0, scheduler.inFlight.get());
    }

    @Test
    public void theMostUrgentGoesFirstThenTheFirstAsked() {
        for (int i = 0; i < 6; i++) fetch("busy" + i);
        fetch("prefetch", CgWeb.Kind.IMAGE, CgWeb.Priority.PREFETCH);
        fetch("soon", CgWeb.Kind.IMAGE, CgWeb.Priority.SOON);
        fetch("visible");
        fetch("visible2");
        fetch("raised", CgWeb.Kind.IMAGE, CgWeb.Priority.PREFETCH);
        fetch("raised");
        settle();
        assertEquals(Arrays.asList("visible", "visible2", "raised", "soon", "prefetch"), sent.subList(6, 11));
    }

    @Test
    public void aFetchNobodyWaitsForStops() {
        for (int i = 0; i < 6; i++) fetch("busy" + i);
        CgWebResource queued = fetch("queued");
        CgWebResource kept = fetch("kept"), twin = fetch("kept");
        queued.release();
        twin.release();
        assertEquals("a queued fetch nobody waits for is dropped at once", 7, scheduler.slots());
        settle();
        assertTrue(sent.contains("kept"));
        assertTrue(!sent.contains("queued"));
        assertEquals(CgWebResource.State.READY, kept.state());

        // Released while transferring: the transfer is told, and it is no failure of the URL's
        CgWebResource[] holder = new CgWebResource[1];
        boolean[] told = new boolean[2];
        answers.put(url("slow"), (url, held, cancelled) -> {
            told[0] = cancelled.getAsBoolean();
            holder[0].release();
            told[1] = cancelled.getAsBoolean();
            throw new IOException("cancelled");
        });
        holder[0] = fetch("slow");
        settle();
        assertTrue(!told[0] && told[1]);
        assertEquals(0, scheduler.failed.get());
        answers.remove(url("slow"));
        CgWebResource after = fetch("slow");
        settle();
        assertEquals("slow", text(after));
    }

    @Test
    public void aHolderArrivingAsAFetchIsDroppedGetsItsOwn() {
        CgWebResource[] holder = new CgWebResource[2];
        AtomicInteger calls = new AtomicInteger();
        answers.put(url("a"), (url, held, cancelled) -> {
            if (calls.getAndIncrement() > 0) return ok(url, "second");
            holder[0].release();
            assertTrue(cancelled.getAsBoolean());
            holder[1] = fetch("a");
            assertTrue("a transfer told to stop stays told", cancelled.getAsBoolean());
            throw new IOException("cancelled");
        });
        holder[0] = fetch("a");
        settle();
        assertEquals("second", text(holder[1]));
        assertEquals(0, scheduler.failed.get());
    }

    @Test
    public void aFailureIsNotAskedAgainUntilItsBackoffPasses() {
        answers.put(url("a"), (url, held, cancelled) -> {
            throw new CgWebException(url + ": HTTP 500", 500);
        });
        List<String> heard = heard(fetch("a"));
        settle();
        assertTrue(heard.toString(), heard.size() == 1 && heard.get(0).startsWith("failed ") && heard.get(0).contains("500"));
        long[] gaps = {1000, 2000, 4000, 8000, 16000, 32000, 64000, 128000, 256000, 512000, 600000, 600000};
        for (long gap : gaps) {
            int before = sent.size();
            clock.addAndGet(gap - 1);
            CgWebResource early = fetch("a");
            settle();
            assertEquals("asked before " + gap, before, sent.size());
            assertEquals(CgWebResource.State.FAILED, early.state());
            assertTrue(early.failure().contains("500"));
            early.release();
            clock.addAndGet(1);
            fetch("a").release();
            // Releasing before it ran cancels it: ask again and let it run
            CgWebResource due = fetch("a");
            settle();
            assertEquals("not asked after " + gap, before + 1, sent.size());
            due.release();
        }
        // A 404 is believed for ten minutes at once, and a success forgets
        answers.put(url("gone"), (url, held, cancelled) -> {
            throw new CgWebException(url + ": HTTP 404", 404);
        });
        fetch("gone");
        settle();
        clock.addAndGet(CgWebFailures.LONGEST_MILLIS - 1);
        int before = sent.size();
        fetch("gone");
        settle();
        assertEquals(before, sent.size());
        answers.remove(url("gone"));
        clock.addAndGet(1);
        CgWebResource back = fetch("gone");
        settle();
        assertEquals("gone", text(back));
        assertNull(back.failure());
    }

    @Test
    public void anUnknownHostMeansOfflineUnlessSomethingElseJustAnswered() {
        Answer unknown = (url, held, cancelled) -> {
            throw new CgWebException(url.host() + ": unknown host", new UnknownHostException(url.host()));
        };
        answers.put("https://typo.example/x", unknown);
        fetch("fine");
        settle();
        fetch("https://typo.example/x");
        settle();
        CgWebResource other = fetch("other");
        settle();
        assertEquals("one bad name after a success stops nothing", "other", text(other));

        clock.addAndGet(CgWebFailures.OFFLINE_MILLIS);
        answers.put("https://typo.example/y", unknown);
        fetch("https://typo.example/y");
        settle();
        int before = sent.size();
        CgWebResource blocked = fetch("third");
        settle();
        assertEquals(before, sent.size());
        assertTrue(blocked.failure(), blocked.failure().contains("offline"));
        policy = CgWebPolicy.client();
        fetch("http://localhost/local");
        settle();
        assertEquals("this machine is never offline", before + 1, sent.size());
        // That success cleared it
        CgWebResource fourth = fetch("fourth");
        settle();
        assertEquals("fourth", text(fourth));
    }

    @Test
    public void aFreshFileComesFromTheCacheAndAStaleOneIsServedThenChecked() {
        CgWebResource first = fetch("a");
        settle();
        first.release();

        CgWebResource fresh = fetch("a");
        assertEquals("a", text(fresh));
        assertEquals(1, sent.size());
        assertEquals(1, scheduler.hits.get());
        fresh.release();

        clock.addAndGet(61_000);
        answers.put(url("a"), (url, held, cancelled) -> {
            assertEquals("max-age=60", held.headers().get("cache-control"));
            return new CgWebResponse(304, url, Collections.singletonMap("cache-control", "max-age=60"), new byte[0],
                    clock.get(), clock.get());
        });
        CgWebResource same = fetch("a");
        List<String> heard = heard(same);
        assertEquals("served before the check", "a", text(same));
        settle();
        assertEquals(Collections.singletonList("ready a"), heard);
        assertEquals(1, same.version());
        assertEquals(1, scheduler.notModified.get());

        // Held on screen while it goes stale: the next ask checks, and every holder hears the new one
        clock.addAndGet(61_000);
        answers.put(url("a"), (url, held, cancelled) -> ok(url, "newer"));
        CgWebResource another = fetch("a");
        settle();
        assertEquals(Arrays.asList("ready a", "change newer"), heard);
        assertEquals(2, same.version());
        assertEquals("newer", text(another));
        assertEquals(3, sent.size());
    }

    /** Take the bytes and release at once, as a font does: the next ask still gets the newer file. */
    @Test
    public void theCheckBehindAStaleFileOutlivesItsHolders() {
        String window = "max-age=60, stale-while-revalidate=600";
        answers.put(url("a"), (url, held, cancelled) -> ok(url, "a", "cache-control", window));
        CgWebResource first = fetch("a", CgWeb.Kind.FONT, CgWeb.Priority.VISIBLE);
        settle();
        first.release();
        clock.addAndGet(61_000);

        answers.put(url("a"), (url, held, cancelled) -> ok(url, "newer", "cache-control", window));
        CgWebResource queued = fetch("a", CgWeb.Kind.FONT, CgWeb.Priority.VISIBLE);
        assertEquals("a", text(queued));
        queued.release();
        settle();
        assertEquals("released while the check was queued", 2, sent.size());
        assertEquals(0, scheduler.slots());
        CgWebResource next = fetch("a", CgWeb.Kind.FONT, CgWeb.Priority.VISIBLE);
        assertEquals("newer", text(next));
        next.release();

        clock.addAndGet(61_000);
        CgWebResource[] holder = new CgWebResource[1];
        answers.put(url("a"), (url, held, cancelled) -> {
            holder[0].release();
            assertTrue("released while the check ran", !cancelled.getAsBoolean());
            return ok(url, "newest", "cache-control", window);
        });
        holder[0] = fetch("a", CgWeb.Kind.FONT, CgWeb.Priority.VISIBLE);
        settle();
        assertEquals("newest", text(fetch("a", CgWeb.Kind.FONT, CgWeb.Priority.VISIBLE)));
    }

    @Test
    public void aFreshFileIsAskedAboutAgainOnlyWhenTold() {
        CgWebResource first = fetch("a", CgWeb.Kind.DATA, CgWeb.Priority.VISIBLE);
        settle();
        first.release();

        answers.put(url("a"), (url, held, cancelled) -> {
            assertTrue("a re-check offers the held copy", held != null);
            return ok(url, "v2");
        });
        CgWebResource checked = scheduler.fetch(url("a"), CgWeb.Kind.DATA, CgWeb.Priority.VISIBLE, false,
                CgWebScheduler.Check.REVALIDATE);
        settle();
        assertEquals("v2", text(checked));
        checked.release();

        answers.put(url("a"), (url, held, cancelled) -> {
            assertTrue("a reload offers nothing", held == null);
            return ok(url, "v3");
        });
        CgWebResource reloaded = scheduler.fetch(url("a"), CgWeb.Kind.DATA, CgWeb.Priority.VISIBLE, false,
                CgWebScheduler.Check.RELOAD);
        settle();
        assertEquals("v3", text(reloaded));
        assertEquals(3, sent.size());
    }

    @Test
    public void aSheetThatMustBeCheckedWaitsAndAPictureShowsItsOldOne() {
        answers.put(url("a"), (url, held, cancelled) -> ok(url, "v1", "cache-control", "max-age=60, must-revalidate"));
        CgWebResource a = fetch("a", CgWeb.Kind.STYLESHEET, CgWeb.Priority.VISIBLE);
        settle();
        a.release();
        clock.addAndGet(61_000);

        CgWebResource sheet = fetch("a", CgWeb.Kind.STYLESHEET, CgWeb.Priority.VISIBLE);
        assertEquals("not handed over unchecked", CgWebResource.State.LOADING, sheet.state());
        CgWebResource picture = fetch("a");
        assertEquals("v1", text(picture));

        answers.put(url("a"), (url, held, cancelled) -> {
            throw new IOException("reset");
        });
        List<String> forSheet = heard(sheet), forPicture = heard(picture);
        settle();
        assertEquals(CgWebResource.State.FAILED, sheet.state());
        assertEquals("must-revalidate: the old one may not stand in", CgWebResource.State.FAILED, picture.state());
        assertEquals(1, forSheet.size());
        assertTrue(forPicture.toString(), forPicture.get(forPicture.size() - 1).startsWith("failed "));
    }

    @Test
    public void aStaleFileStandsInWhenTheNetworkFails() {
        CgWebResource first = fetch("a", CgWeb.Kind.STYLESHEET, CgWeb.Priority.VISIBLE);
        answers.put(url("a"), (url, held, cancelled) -> ok(url, "v1", "cache-control", "no-cache"));
        settle();
        first.release();
        answers.put(url("a"), (url, held, cancelled) -> {
            throw new IOException("reset");
        });
        CgWebResource strict = fetch("a", CgWeb.Kind.STYLESHEET, CgWeb.Priority.VISIBLE);
        settle();
        assertEquals("no-cache never stands in", CgWebResource.State.FAILED, strict.state());
        strict.release();

        clock.addAndGet(10_000);
        answers.put(url("b"), (url, held, cancelled) -> ok(url, "old"));
        fetch("b", CgWeb.Kind.DATA, CgWeb.Priority.VISIBLE).release();
        CgWebResource b = fetch("b", CgWeb.Kind.DATA, CgWeb.Priority.VISIBLE);
        settle();
        b.release();
        clock.addAndGet(61_000);
        answers.put(url("b"), (url, held, cancelled) -> {
            throw new IOException("reset");
        });
        CgWebResource stale = fetch("b", CgWeb.Kind.DATA, CgWeb.Priority.VISIBLE);
        settle();
        assertEquals("old", text(stale));
        stale.release();
        // And while the failure is remembered, without asking
        int before = sent.size();
        CgWebResource remembered = fetch("b", CgWeb.Kind.DATA, CgWeb.Priority.VISIBLE);
        settle();
        assertEquals(before, sent.size());
        assertEquals("old", text(remembered));
    }

    @Test
    public void whatThePlayerTurnsOffIsNotFetched() {
        CgWebResource plain = fetch("http://example.com/a");
        assertTrue(plain.failure(), plain.failure().contains("plain http"));
        policy = null;
        CgWebResource off = fetch("a");
        assertTrue(off.failure(), off.failure().contains("turned off"));
        CgWebResource inline = fetch("data:text/plain,still");
        assertEquals("still", text(inline));
        assertTrue(sent.isEmpty());
    }

    @Test
    public void dataUrlsAndFilesGoThroughTheSameDoor() throws IOException {
        CgWebResource data = fetch("data:image/png;base64,aGVsbG8=");
        assertEquals("hello", text(data));
        assertEquals("image/png", data.mimeType());
        Path file = temp.newFile("picture.bin").toPath();
        Files.write(file, "from disk".getBytes(StandardCharsets.UTF_8));
        CgWebResource local = fetch(file.toAbsolutePath().toString());
        assertEquals("from disk", text(local));
        CgWebResource missing = fetch("nomod:textures/nothing.png");
        assertTrue(missing.failure(), missing.failure().contains("no such file"));
        CgWebResource bad = fetch("https://exa mple.com/");
        assertTrue(bad.failure(), bad.failure().contains("bad host"));
        assertTrue(sent.isEmpty());
    }

    @Test
    public void aListenerThatReleasesHearsNothingMore() {
        CgWebResource a = fetch("a");
        List<String> heard = new ArrayList<>();
        a.whenReady(b -> {
            heard.add("first");
            a.release();
        });
        a.whenReady(b -> heard.add("second"));
        a.whenReady(b -> {
            throw new IllegalStateException("never reached");
        });
        settle();
        assertEquals(Collections.singletonList("first"), heard);
        // One that throws stops no other
        CgWebResource b = fetch("b");
        b.whenReady(x -> {
            throw new IllegalStateException("a listener's own bug");
        });
        b.whenReady(x -> heard.add("after"));
        settle();
        assertEquals(Arrays.asList("first", "after"), heard);
        assertEquals(0, scheduler.failed.get());
    }

    @Test
    public void preloadingEndsWhenEveryUrlHasAnsweredAndHoldsNothing() {
        answers.put(url("bad"), (url, held, cancelled) -> {
            throw new CgWebException(url + ": HTTP 404", 404);
        });
        CgPendingReply<Void> all = new CgPendingReply<>(null);
        CgWeb.preload(scheduler, Arrays.asList(url("a"), url("bad"), url("a")), all);
        assertTrue(!all.isDone());
        settle();
        assertTrue(all.isDone());
        assertEquals(0, scheduler.slots());
        assertEquals(2, sent.size());
        CgPendingReply<Void> none = new CgPendingReply<>(null);
        CgWeb.preload(scheduler, Collections.emptyList(), none);
        assertTrue(none.isDone());
    }

    @Test
    public void whatIsOnScreenStaysWhenTheCacheHasLostItAndTheNetworkFails() {
        CgWebResource held = fetch("a");
        settle();
        cache.clear(url -> false);
        clock.addAndGet(61_000);
        answers.put(url("a"), (url, entry, cancelled) -> {
            throw new IOException("reset");
        });
        CgWebResource again = fetch("a");
        settle();
        assertEquals(2, sent.size());
        assertEquals(CgWebResource.State.READY, held.state());
        assertEquals("a", text(again));
    }

    @Test
    public void theCountersReachATrace() {
        CgTrace.resetForTesting();
        try {
            CgTrace.enable(CgChannels.WEB.name());
            CgTrace.frameBegin();
            CgWebResource first = fetch("a");
            settle();
            first.release();
            fetch("a");
            CgWeb.trace(scheduler);
            CgTrace.frameEnd();
            CgTrace.frameBegin();
            Map<String, Long> counters = new HashMap<>();
            for (CgTraceSnapshot.CounterView each : CgTrace.countersIn(CgTrace.frames().get(0))) {
                counters.put(each.name(), each.value());
            }
            assertEquals(Long.valueOf(1), counters.get("web-misses"));
            assertEquals(Long.valueOf(1), counters.get("web-hits"));
            assertEquals(Long.valueOf(1), counters.get("web-bytes-in"));
            assertEquals(Long.valueOf(0), counters.get("web-in-flight"));
            assertEquals(Long.valueOf(0), counters.get("web-failed"));
            assertEquals(Long.valueOf(0), counters.get("web-revalidated"));
            assertEquals(Long.valueOf(0), counters.get("web-not-modified"));
        } finally {
            CgTrace.resetForTesting();
        }
    }

    /** The public door, as a mod calls it: the engine's own scheduler, threads and cache. */
    @Test
    public void theEnginesOwnSchedulerAnswers() throws InterruptedException {
        HttpServer server;
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        server.createContext("/a", exchange -> {
            // Nothing of a test's is kept on disk
            exchange.getResponseHeaders().add("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, 4);
            exchange.getResponseBody().write("door".getBytes(StandardCharsets.UTF_8));
            exchange.close();
        });
        server.start();
        try {
            CgWebResource served = CgWeb.fetch("http://127.0.0.1:" + server.getAddress().getPort() + "/a").start();
            CgWebResource inline = CgWeb.fetch("data:,inline").kind(CgWeb.Kind.DATA).start();
            List<String> first = heard(served), second = heard(inline);
            long deadline = System.nanoTime() + 5_000_000_000L;
            while ((first.isEmpty() || second.isEmpty()) && System.nanoTime() < deadline) {
                Thread.sleep(5);
                loop.drain();
            }
            assertEquals(Collections.singletonList("ready door"), first);
            assertEquals(Collections.singletonList("ready inline"), second);
            served.release();
            inline.release();
        } finally {
            server.stop(0);
        }
    }

    /** The real transport, cache and threads, against a server on this machine. */
    @Test
    public void endToEnd() throws Exception {
        AtomicInteger asks = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/a", exchange -> {
            asks.incrementAndGet();
            exchange.getResponseHeaders().add("ETag", "\"1\"");
            exchange.getResponseHeaders().add("Cache-Control", "max-age=0");
            if ("\"1\"".equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
                exchange.sendResponseHeaders(304, -1);
            } else {
                byte[] body = "served".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.start();
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            CgWebScheduler real = new CgWebScheduler(() -> cache, threads, threads, System::currentTimeMillis,
                    CgWebPolicy::client, CgWebScheduler.HTTP);
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/a";
            for (int round = 0; round < 2; round++) {
                CgWebResource resource = real.fetch(url, CgWeb.Kind.IMAGE, CgWeb.Priority.VISIBLE);
                List<String> heard = heard(resource);
                long deadline = System.nanoTime() + 5_000_000_000L;
                while ((heard.isEmpty() || asks.get() <= round || real.inFlight.get() > 0)
                        && System.nanoTime() < deadline) {
                    Thread.sleep(5);
                    loop.drain();
                }
                assertEquals(Collections.singletonList("ready served"), heard);
                assertArrayEquals("served".getBytes(StandardCharsets.UTF_8), resource.bytes());
                resource.release();
                Thread.sleep(50);
            }
            assertEquals(2, asks.get());
            assertEquals(1, real.notModified.get());

            CgWebResource filled = real.fetch(url + "?again", CgWeb.Kind.IMAGE, CgWeb.Priority.VISIBLE);
            List<String> heard = heard(filled);
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (heard.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(5);
                loop.drain();
            }
            assertEquals(6, filled.progress().total());
            assertEquals(6, filled.progress().done());
            filled.release();
        } finally {
            threads.shutdownNow();
            server.stop(0);
        }
    }
}
