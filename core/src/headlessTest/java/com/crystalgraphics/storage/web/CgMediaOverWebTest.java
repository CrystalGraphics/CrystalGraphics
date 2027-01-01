package com.crystalgraphics.storage.web;

import com.crystalgraphics.media.CgMediaRef;
import com.crystalgraphics.media.CgMediaTrust;
import com.crystalgraphics.media.party.CgMediaConfig;
import com.crystalgraphics.media.party.CgPartyView;
import com.crystalgraphics.media.party.CgWatchParties;
import com.crystalgraphics.media.party.CgWatchParty;
import com.crystalgraphics.net.object.CgNetTestRig;
import com.crystalgraphics.storage.config.CgInMemoryConfigStorage;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** A real file on a web server, played by real players on two clients of one party. */
public class CgMediaOverWebTest {

    private HttpServer site;
    private CgNetTestRig rig;
    private final AtomicInteger hits = new AtomicInteger();
    private String address;

    @Before
    public void start() throws Exception {
        byte[] film = Files.readAllBytes(Paths.get(getClass().getResource("/media-corpus/ten.mp4").toURI()));
        site = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        site.createContext("/", exchange -> {
            hits.incrementAndGet();
            exchange.sendResponseHeaders(200, film.length);
            exchange.getResponseBody().write(film);
            exchange.close();
        });
        site.start();
        address = "http://127.0.0.1:" + site.getAddress().getPort() + "/ten.mp4";
        CgMediaTrust.storage(new CgInMemoryConfigStorage());
        CgMediaConfig.use(CgMediaConfig.DEFAULTS);
        CgWatchParty.install();
        rig = CgNetTestRig.of(2);
    }

    @After
    public void end() {
        CgWebRoute.local = false;
        rig.close();
        site.stop(0);
        CgMediaConfig.use(null);
    }

    @Test
    public void aPrivateAddressSomebodyElseNamedIsNotReached() {
        CgWebRoute.local = false;
        try (CgByteSource source = CgByteSource.openPublic(address)) {
            source.read(0, ByteBuffer.allocate(16));
            fail("read from this machine");
        } catch (IOException refused) {
            assertTrue(refused.getMessage(), refused.getMessage().contains("public"));
        }
        assertEquals(0, hits.get());
    }

    @Test
    public void twoClientsPlayOneRealFileOnceTheyAgree() throws Exception {
        CgWebRoute.local = true;
        CgWatchParty party = CgWatchParty.create(rig.at(0, 0, 0)).spawn();
        party.play(CgMediaRef.web(address));
        run(20);
        List<CgPartyView> views = CgWatchParties.views();
        assertEquals(2, views.size());
        assertEquals(CgPartyView.Status.ASKING, views.get(0).status());
        assertEquals("nothing before the player agrees", 0, hits.get());

        views.get(0).answer(true, CgMediaTrust.Scope.SERVER);
        // Five seconds of film: looked at while it still plays
        run(60);
        double server = party.position();
        assertTrue("played " + server + " of " + party.current(), server > 2);
        for (CgPartyView view : views) {
            assertEquals(view.message(), CgPartyView.Status.OPEN, view.status());
            assertEquals(server, view.media().currentTime(), 0.25);
        }
        run(80);
        assertTrue("it ended", party.current().isNone());
    }

    /* Real players keep real time, so the ticks do too */
    private void run(int ticks) throws InterruptedException {
        for (int i = 0; i < ticks; i++) {
            rig.tick(1);
            Thread.sleep(50);
        }
    }
}
