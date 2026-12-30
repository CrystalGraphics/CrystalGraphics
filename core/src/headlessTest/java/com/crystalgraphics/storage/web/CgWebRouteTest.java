package com.crystalgraphics.storage.web;

import com.crystalgraphics.media.image.codec.CgImageCaps;
import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLoop;
import com.crystalgraphics.net.CgNetwork;
import com.crystalgraphics.net.CgServerMounts;
import com.crystalgraphics.net.CgRequest;
import com.crystalgraphics.net.object.CgNetTestRig;
import com.crystalgraphics.net.protocol.CgProtocolConnection;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** A client fetching through its server: only what was sent to it, from one cache, over the game connection. */
public class CgWebRouteTest {

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    private final ConcurrentHashMap<String, byte[]> files = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicInteger> hits = new ConcurrentHashMap<>();
    private String cacheControl = "max-age=600";
    private HttpServer site;
    private ExecutorService threads;
    private CgNetTestRig rig;
    private CgWebRoute.Serving was;
    private CgWebScheduler serving;
    private final boolean[] serves = {true};
    private final long[] minute = {1_000_000};
    private final List<Player> players = new ArrayList<>();

    /** One client's own scheduler, as its game has. */
    private final class Player {
        final int index;
        final boolean[] allows = {true};
        final CgWebCache routed = CgWebCache.inMemory();
        final CgWebRoute.Client route;
        final CgWebScheduler scheduler;

        Player(int index) {
            this.index = index;
            this.route = new CgWebRoute.Client(() -> rig.client(index).connection(), () -> routed, () -> allows[0]);
            this.scheduler = new CgWebScheduler(CgWebCache::inMemory, threads, threads, System::currentTimeMillis,
                    CgWebPolicy::client, (url, kind, policy, held, cancelled, progress) -> {
                throw new AssertionError("a client went to the site itself: " + url);
            }, route);
        }

        CgWebResource fetch(String url) {
            return fetch(url, CgWeb.Kind.IMAGE);
        }

        CgWebResource fetch(String url, CgWeb.Kind kind) {
            return scheduler.fetch(url, kind, CgWeb.Priority.VISIBLE, true);
        }

        void allowSheets(String... urls) {
            CgWebRoute.allowSheets(rig.client(index).id(), Arrays.asList(urls));
        }

        void allow(String... urls) {
            CgWebRoute.allow(rig.client(index).id(), Arrays.asList(urls));
        }

        long received() {
            return rig.client(index).bytesReceived();
        }
    }

    @Before
    public void start() throws IOException {
        site = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        site.createContext("/", exchange -> {
            String name = exchange.getRequestURI().getPath().substring(1);
            hits.computeIfAbsent(name, n -> new AtomicInteger()).incrementAndGet();
            byte[] body = files.get(name);
            if (body == null) {
                exchange.sendResponseHeaders(404, -1);
            } else {
                if (name.endsWith(".css")) exchange.getResponseHeaders().add("Content-Type", "text/css");
                exchange.getResponseHeaders().add("Cache-Control", cacheControl);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        site.start();
        threads = Executors.newFixedThreadPool(4);
        rig = CgNetTestRig.of(2);
        CgWebCache shared = CgWebCache.inMemory();
        serving = new CgWebScheduler(() -> shared, threads, threads, System::currentTimeMillis, CgWebPolicy::client,
                CgWebScheduler.HTTP);
        was = CgWebRoute.Serving.SERVER;
        CgWebRoute.Serving.SERVER = new CgWebRoute.Serving(() -> serving, () -> serves[0], () -> minute[0],
                CgWebPolicy::client);
        players.add(new Player(0));
        players.add(new Player(1));
        rig.tick(5);
    }

    @After
    public void stop() {
        CgWebRoute.Serving.SERVER = was;
        rig.close();
        threads.shutdownNow();
        site.stop(0);
    }

    private String url(String name) {
        return "http://127.0.0.1:" + site.getAddress().getPort() + "/" + name;
    }

    private int hits(String name) {
        AtomicInteger count = hits.get(name);
        return count == null ? 0 : count.get();
    }

    private void step() {
        for (Player each : players) each.route.tick();
        rig.tick(1);
        CgJob.drain();
        try {
            Thread.sleep(2);
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private CgWebResource await(CgWebResource resource) {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (resource.state() == CgWebResource.State.LOADING && System.nanoTime() < deadline) step();
        assertTrue("never answered", resource.state() != CgWebResource.State.LOADING);
        return resource;
    }

    private static byte[] noise(int length) {
        byte[] out = new byte[length];
        new Random(length).nextBytes(out);
        return out;
    }

    @Test
    public void whatWasSentArrivesThroughTheServerAndFromItsCacheForTheNext() {
        byte[] picture = noise(300_000);
        files.put("a.png", picture);
        players.get(0).allow(url("a.png"), "data:,ignored", "mymod:textures/x.png");
        players.get(1).allow(url("a.png") + "#top");

        CgWebResource first = await(players.get(0).fetch(url("a.png")));
        assertArrayEquals(picture, first.bytes());
        CgWebResource second = await(players.get(1).fetch(url("a.png")));
        assertArrayEquals(picture, second.bytes());
        assertEquals("one fetch from the site for both players", 1, hits("a.png"));
        assertTrue(players.get(1).received() > picture.length);

        // Vouched for on this connection and still fresh: nothing is asked again
        first.release();
        long before = players.get(0).received();
        CgWebResource again = await(players.get(0).fetch(url("a.png")));
        assertArrayEquals(picture, again.bytes());
        for (int i = 0; i < 3; i++) step();
        assertEquals(before, players.get(0).received());
    }

    @Test
    public void aLargeFileArrivesInPieces() {
        byte[] picture = noise(CgWebRoute.PIECE * 3 - 17);
        files.put("large.png", picture);
        players.get(0).allow(url("large.png"));
        players.get(1).allow(url("large.png"));
        CgWebResource first = players.get(0).fetch(url("large.png"));
        CgWebResource second = players.get(1).fetch(url("large.png"));
        assertArrayEquals(picture, await(first).bytes());
        assertArrayEquals(picture, await(second).bytes());
        assertEquals(1, hits("large.png"));
    }

    @Test
    public void aStreamedFileIsReadThroughTheServerAPieceAtATime() throws Exception {
        byte[] video = noise(CgWebRoute.RANGE_PIECE * 3 + 11);
        files.put("v.webm", video);
        players.get(0).allow(url("v.webm"));
        CgByteSource source = new CgStreamByteSource(
                players.get(0).route.upstream(CgWebUrl.parse(url("v.webm"))));
        Future<byte[]> whole = threads.submit(() -> CgByteSourceTest.read(source, 0, video.length + 1));
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (!whole.isDone() && System.nanoTime() < deadline) step();
        assertArrayEquals(video, whole.get(1, TimeUnit.SECONDS));
        assertEquals(video.length, source.length());
        source.close();

        Future<byte[]> refused = threads.submit(() -> CgByteSourceTest.read(
                new CgStreamByteSource(players.get(1).route.upstream(CgWebUrl.parse(url("v.webm")))), 0, 10));
        while (!refused.isDone() && System.nanoTime() < deadline) step();
        ExecutionException why = assertThrows(ExecutionException.class, () -> refused.get(1, TimeUnit.SECONDS));
        assertTrue(why.getCause().getMessage(), why.getCause().getMessage().contains("did not send this link"));
    }

    @Test
    public void onlyTheNextPieceOfAFileHeldForThePlayerIsSent() {
        CgWebRoute.Served served = new CgWebRoute.Served();
        byte[] file = noise(CgWebRoute.PIECE * 2 + 5);
        served.hold("u", "h", file, 0);
        assertNull("not asked for", served.piece("other", "h", CgWebRoute.PIECE, 1));
        assertNull("another file's hash", served.piece("u", "x", CgWebRoute.PIECE, 1));
        assertNull("not the next", served.piece("u", "h", CgWebRoute.PIECE * 2, 1));
        assertEquals(CgWebRoute.PIECE, served.piece("u", "h", CgWebRoute.PIECE, 1).length);
        assertNull("sent already", served.piece("u", "h", CgWebRoute.PIECE, 1));
        assertEquals(5, served.piece("u", "h", CgWebRoute.PIECE * 2, 1).length);
        assertNull("done with", served.piece("u", "h", CgWebRoute.PIECE * 2 + 5, 1));

        served.hold("u", "h", file, 0);
        assertNull("left too long", served.piece("u", "h", CgWebRoute.PIECE, 400_000));
        for (int i = 0; i <= CgWebRoute.MAX_DOWNLOADS; i++) served.hold("n" + i, "h", file, 500_000);
        assertNull("the oldest gave way", served.piece("n0", "h", CgWebRoute.PIECE, 500_000));
    }

    @Test
    public void aUrlNoUiSentThatPlayerIsRefused() {
        files.put("secret.png", noise(100));
        players.get(1).allow(url("secret.png"));
        CgWebResource refused = await(players.get(0).fetch(url("secret.png")));
        assertEquals(CgWebResource.State.FAILED, refused.state());
        assertTrue(refused.failure(), refused.failure().contains("did not send"));
        assertEquals("the server fetched nothing for it", 0, hits("secret.png"));
    }

    @Test
    public void anotherConnectionIsAskedBeforeTheHeldCopyShowsAndSendsNoBodyAgain() {
        byte[] picture = noise(200_000);
        files.put("a.png", picture);
        players.get(0).allow(url("a.png"));
        await(players.get(0).fetch(url("a.png"))).release();

        rig.restart();
        rig.tick(5);
        players.get(0).allow(url("a.png"));
        long before = players.get(0).received();
        CgWebResource again = players.get(0).fetch(url("a.png"));
        List<String> heard = new ArrayList<>();
        again.whenReady(bytes -> heard.add("ready"));
        assertNull("not shown before this server vouched for it", again.bytes());
        await(again);
        assertArrayEquals(picture, again.bytes());
        assertTrue("only that it is unchanged was sent", players.get(0).received() - before < 2_000);

        // A server that did not send it cannot be made to show it
        rig.restart();
        rig.tick(5);
        CgWebResource unsent = await(players.get(0).fetch(url("a.png")));
        assertEquals(CgWebResource.State.FAILED, unsent.state());
        assertNull(unsent.bytes());
    }

    @Test
    public void anAddressMarkedAsTheServersGoesThroughItHoweverItIsFetched() {
        byte[] picture = noise(5_000);
        files.put("a.png", picture);
        players.get(0).allow(url("a.png"));
        // No fromServer(): the mark alone routes it. A direct fetch would fail the test in the player's transport
        String marked = CgWeb.ofServer(url("a.png"));
        assertTrue(marked, CgWeb.isOfServer(marked) && CgWebUrl.is(marked));
        assertEquals(marked, CgWeb.ofServer(marked));
        assertEquals("mymod:a.png", CgWeb.ofServer("mymod:a.png"));
        assertEquals("this computer's, and no server's to name", "", CgWeb.ofServer(" @orrery:a.png"));
        CgWebResource fetched = await(players.get(0).scheduler.fetch(marked, CgWeb.Kind.IMAGE, CgWeb.Priority.VISIBLE));
        assertArrayEquals(picture, fetched.bytes());
    }

    @Test
    public void aMountedNamespacesFilesAllowWhatTheyName() throws IOException {
        files.put("named.png", noise(100));
        files.put("imported.css", ".a { background: url(deep.png) }".getBytes(StandardCharsets.UTF_8));
        files.put("deep.png", noise(101));
        files.put("unnamed.png", noise(102));
        Path folder = temp.newFolder("linked").toPath();
        Files.createDirectories(folder.resolve("ui"));
        Files.write(folder.resolve("ui/a.css"), ("@import url(\"" + url("imported.css") + "\");\n"
                + ".a { background: url(" + url("named.png") + ") }").getBytes(StandardCharsets.UTF_8));
        CgServerMounts.cacheIn(temp.newFolder("mounts").toPath());
        CgServerMounts.allowKind("linkedsheet", path -> path.endsWith(".css"));
        CgServerMounts.whenTaken("linkedsheet", (connection, css) ->
                CgWebRoute.allowNamedBy(connection, new String(css, StandardCharsets.UTF_8)));
        CgServerMounts.offer("linked", folder);
        try {
            rig.restart();
            rig.tick(30);
            assertTrue(CgServerMounts.isMounted("linked"));
            assertEquals("a server's pictures are held to the strict limits",
                    CgImageCaps.strict(), CgImageCaps.forPath("linked:ui/a.png"));
            assertEquals(CgWebResource.State.READY, await(players.get(0).fetch(url("named.png"))).state());
            assertEquals(CgWebResource.State.READY,
                    await(players.get(0).fetch(url("imported.css"), CgWeb.Kind.STYLESHEET)).state());
            assertEquals("an imported sheet's links", CgWebResource.State.READY,
                    await(players.get(0).fetch(url("deep.png"))).state());
            assertEquals(CgWebResource.State.FAILED, await(players.get(0).fetch(url("unnamed.png"))).state());
        } finally {
            CgServerMounts.withdraw("linked");
        }
    }

    @Test
    public void aSheetAllowsWhatItLinks() {
        files.put("sheets/main.css", ("@import \"base.css\";\n"
                + "/* url(commented.png) */\n"
                + ".a { background: url(a.png) }\n"
                + ".b { background: url( '../b.png' ) }\n"
                + ".c { background: image-set(\"c.png\" 1x) }\n").getBytes(StandardCharsets.UTF_8));
        for (String name : new String[] {"sheets/a.png", "b.png", "sheets/c.png", "sheets/deep.png",
                "sheets/commented.png", "sheets/other.png"}) {
            files.put(name, name.getBytes(StandardCharsets.UTF_8));
        }
        files.put("sheets/base.css", ".d { background: url(deep.png) }".getBytes(StandardCharsets.UTF_8));
        players.get(0).allowSheets(url("sheets/main.css"));
        assertEquals(CgWebResource.State.READY,
                await(players.get(0).fetch(url("sheets/main.css"), CgWeb.Kind.STYLESHEET)).state());
        for (String name : new String[] {"sheets/a.png", "b.png", "sheets/c.png"}) {
            assertEquals(name, CgWebResource.State.READY, await(players.get(0).fetch(url(name))).state());
        }
        for (String name : new String[] {"sheets/commented.png", "sheets/other.png"}) {
            assertEquals(name, CgWebResource.State.FAILED, await(players.get(0).fetch(url(name))).state());
            assertEquals(0, hits(name));
        }
        // What it imports is a sheet in turn
        assertEquals(CgWebResource.State.READY,
                await(players.get(0).fetch(url("sheets/base.css"), CgWeb.Kind.STYLESHEET)).state());
        assertEquals(CgWebResource.State.READY, await(players.get(0).fetch(url("sheets/deep.png"))).state());
        // What was not allowed as a sheet allows nothing, whatever its bytes look like or it is asked for as
        files.put("trick.png", "url(sheets/other.png)".getBytes(StandardCharsets.UTF_8));
        players.get(1).allow(url("trick.png"));
        await(players.get(1).fetch(url("trick.png"), CgWeb.Kind.STYLESHEET));
        assertEquals(CgWebResource.State.FAILED, await(players.get(1).fetch(url("sheets/other.png"))).state());
    }

    @Test
    public void aGifCrossesAsTheSmallerAnimatedWebp() throws IOException {
        byte[] gif = Files.readAllBytes(Paths.get("src/test/resources/images/emoji-bounce.gif"));
        files.put("e.gif", gif);
        players.get(0).allow(url("e.gif"));
        CgWebResource got = await(players.get(0).fetch(url("e.gif")));
        assertEquals("image/webp", got.mimeType());
        assertTrue(got.bytes().length < gif.length);
        assertEquals(CgImageCodecs.info(gif, CgDecodeRequest.of("e.gif")).frames(),
                CgImageCodecs.info(got.bytes(), CgDecodeRequest.of("e.webp")).frames());
    }

    @Test
    public void whatCannotBeSentSaysWhy() {
        files.put("big.png", new byte[CgWeb.Kind.IMAGE.maxBytes() + 1]);
        players.get(0).allow(url("big.png"), url("missing.png"));
        CgWebResource big = await(players.get(0).fetch(url("big.png")));
        assertTrue(big.failure(), big.failure().contains("larger than 32 MB"));
        CgWebResource missing = await(players.get(0).fetch(url("missing.png")));
        assertTrue(missing.failure(), missing.failure().contains("could not fetch") && missing.failure().contains("404"));

        files.put("a.png", noise(50));
        players.get(1).allow(url("a.png"));
        serves[0] = false;
        CgWebResource off = await(players.get(1).fetch(url("a.png")));
        assertTrue(off.failure(), off.failure().contains("does not serve"));
        assertEquals(0, hits("a.png"));
    }

    @Test
    public void theClientsOwnSwitchAndItsFilesStayItsOwn() {
        players.get(0).allows[0] = false;
        CgWebResource off = await(players.get(0).fetch(url("a.png")));
        assertTrue(off.failure(), off.failure().contains("turned off"));

        // A file the app itself may read is not made to fail by a server's UI naming it
        String mine = Paths.get("src/test/resources/images/gif-87a.gif").toAbsolutePath().toString();
        CgWebResource own = players.get(1).scheduler.fetch(mine, CgWeb.Kind.IMAGE, CgWeb.Priority.VISIBLE);
        await(own);
        assertEquals(CgWebResource.State.READY, own.state());
        CgWebResource named = players.get(1).fetch(mine);
        assertEquals(CgWebResource.State.FAILED, named.state());
        assertEquals(CgWebResource.State.READY, own.state());

        CgWebResource inline = await(players.get(1).fetch("data:,still"));
        assertEquals("still", new String(inline.bytes(), StandardCharsets.UTF_8));
        for (String file : new String[] {"C:/Users/someone/secret.txt", "c:secret.txt", "/etc/passwd",
                "file:///etc/passwd", "mymod:../../options.txt", "..\\options.txt"}) {
            CgWebResource refused = await(players.get(1).fetch(file));
            assertEquals(file, CgWebResource.State.FAILED, refused.state());
            assertTrue(file + ": " + refused.failure(), refused.failure().contains("cannot name a file"));
        }
        assertTrue(hits.isEmpty());
    }

    @Test
    public void aPlayerWithTooManyUnansweredIsTurnedAway() {
        List<Runnable> held = new ArrayList<>();
        CgWebScheduler stuck = new CgWebScheduler(CgWebCache::inMemory, held::add, held::add,
                System::currentTimeMillis, CgWebPolicy::client, CgWebScheduler.HTTP);
        CgWebRoute.Serving server = new CgWebRoute.Serving(() -> stuck, () -> true, () -> minute[0],
                CgWebPolicy::client);
        List<String> refused = new ArrayList<>();
        CgRequest.Reply<CgWebRoute.Answer> reply = new Replies(refused);
        List<String> urls = new ArrayList<>();
        for (int i = 0; i <= CgWebRoute.MAX_OUTSTANDING; i++) urls.add(url(i + ".png"));
        CgWebRoute.allow(rig.client(0).id(), urls);
        CgProtocolConnection<Object> connection =
                CgNetwork.forPlayer(rig.client(0).id());
        for (String each : urls) server.serve(connection, new CgWebRoute.Ask(each, "IMAGE", "", 0), reply);
        assertEquals(Collections.singletonList(CgWebRoute.BUSY), refused);

        // What is refused counts too, so a client cannot fill a server's log
        refused.clear();
        CgProtocolConnection<Object> other = CgNetwork.forPlayer(rig.client(1).id());
        for (int i = 0; i <= CgWebRoute.MAX_PER_MINUTE; i++) {
            server.serve(other, new CgWebRoute.Ask(url("never"), "IMAGE", "", 0), reply);
        }
        assertEquals(CgWebRoute.NOT_SENT, refused.get(0));
        assertEquals("a refusal is over at once", CgWebRoute.NOT_SENT, refused.get(CgWebRoute.MAX_OUTSTANDING + 1));
        assertEquals(CgWebRoute.BUSY, refused.get(refused.size() - 1));
    }

    @Test
    public void aPlayersMinuteHasALimitOfAsksAndOfBytes() {
        CgWebRoute.Served served = new CgWebRoute.Served();
        for (int i = 0; i < CgWebRoute.MAX_PER_MINUTE; i++) {
            assertTrue(served.admit(100_000));
            served.outstanding--;
        }
        assertTrue(!served.admit(159_999));
        assertTrue("a new minute", served.admit(160_000));
        served.sent((int) CgWebRoute.MAX_BYTES_PER_MINUTE);
        assertTrue(!served.admit(160_001));
        assertTrue(served.admit(220_000));
    }

    @Test(timeout = 30_000)
    public void noSheetBreaksTheLinkReader() {
        String[] parts = {"url(", ")", "\"", "'", "/*", "*/", "\\", "\n", " ", "data:", "http://", "//", ":", "?", "#",
                "..", "[", "%", "a.png", "é", String.valueOf((char) 0), "@import "};
        Random random = new Random(17);
        for (int round = 0; round < 4_000; round++) {
            StringBuilder sheet = new StringBuilder();
            for (int i = random.nextInt(60); i > 0; i--) sheet.append(parts[random.nextInt(parts.length)]);
            CgWebRoute.Serving.allowLinks(new CgWebRoute.Served(), "https://example.com/a/b.css",
                    sheet.toString().getBytes(StandardCharsets.UTF_8));
        }
        // The shapes a pattern backtracks over, at a sheet's size
        for (String each : new String[] {"url(", "\"", "/*", "url( ", "'a"}) {
            StringBuilder sheet = new StringBuilder();
            while (sheet.length() < 1 << 20) sheet.append(each);
            CgWebRoute.Serving.allowLinks(new CgWebRoute.Served(), "https://example.com/b.css",
                    sheet.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private static final class Replies implements CgRequest.Reply<CgWebRoute.Answer> {
        private final List<String> refused;

        Replies(List<String> refused) {
            this.refused = refused;
        }

        @Override
        public void ok(CgWebRoute.Answer value) {
            throw new AssertionError("answered");
        }

        @Override
        public void fail(String error) {
            refused.add(error);
        }
    }

    @Test
    public void aFetchNobodyWaitsForIsDroppedAndCanBeAskedAgain() throws InterruptedException {
        files.put("a.png", noise(100));
        players.get(0).allow(url("a.png"));
        CgWebResource dropped = players.get(0).fetch(url("a.png"));
        CgWebRoute.Client route = players.get(0).route;
        for (int i = 0; i < 1000 && route.asked.isEmpty(); i++) {
            route.tick();
            Thread.sleep(1);
        }
        assertTrue("the ask is on the wire", !route.asked.isEmpty());
        dropped.release();
        for (int i = 0; i < 20; i++) step();
        assertEquals(0, players.get(0).scheduler.inFlight.get());
        assertEquals(0, players.get(0).scheduler.failed.get());
        assertTrue("its answer is not taken", !route.confirmed(url("a.png")));
        assertEquals(CgWebResource.State.READY, await(players.get(0).fetch(url("a.png"))).state());
    }
}
