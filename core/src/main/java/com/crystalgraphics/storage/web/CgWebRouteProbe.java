package com.crystalgraphics.storage.web;

import com.crystalgraphics.gauntlet.CgGauntlet;
import com.crystalgraphics.gauntlet.CgGauntletController;
import com.crystalgraphics.gauntlet.CgGauntletState;
import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.lifecycle.CgEngineLifecycle;
import com.crystalgraphics.net.CgAudience;
import com.crystalgraphics.net.CgMessage;
import com.crystalgraphics.net.CgNetwork;
import com.crystalgraphics.serialization.CgCodecs;
import com.crystalgraphics.variable.CgVar;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Proves, between a real dedicated server and a client, that a link the server sends arrives through it: the client
 * fetches the picture over the game connection, is refused a link it was not sent, and opens no connection of its own.
 *
 * <pre>{@code
 * // the server: the picture it is to send each player (any animated GIF), and leave to fetch it from this machine
 * -Dcrystalgraphics.web.probe=http://127.0.0.1:8765/party.gif -Dcrystalgraphics.web.route.local=true
 * // the client that joins it
 * -Dcrystalgraphics.gauntlet=crystalgraphics:web-route
 * }</pre>
 *
 * Its messages are declared when the network installs, in a process whose run names it.
 */
public final class CgWebRouteProbe {

    private static final String URL = CgVar.text("crystalgraphics.web.probe", "", CgVar.DEV | CgVar.RESTART,
            "The picture a server sends each player, for the web route's probe").get();

    private static final Logger LOG = LogManager.getLogger("CgWebRouteProbe");

    /** Declared at install only: a declaration is in every connection's hello. */
    private static final class Net {
        static final CgMessage<String> SENT = CgMessage.toClients("cgprobe:web/sent", CgCodecs.STRING);
    }

    private static boolean installed;
    private static volatile Test active;

    private CgWebRouteProbe() {
    }

    /** The gauntlet's {@code crystalgraphics:web-route}. */
    public static CgGauntletController test() {
        return new Test();
    }

    /** Whether this process is either half of the probe. */
    public static boolean wanted() {
        return !URL.isEmpty() || CgGauntlet.plays("crystalgraphics:web-route");
    }

    /** Both halves. From {@code CgNetwork.install}, where {@link #wanted}. */
    public static synchronized void install() {
        if (installed) return;
        installed = true;
        Net.SENT.onReceive(url -> {
            Test test = active;
            if (test != null) test.fetch(url);
        });
        if (URL.isEmpty()) return;
        Set<UUID> told = new HashSet<>();
        CgEngineLifecycle.onServerTick(() -> CgNetwork.forEachPlayer(id -> {
            if (told.contains(id) || CgNetwork.forPlayer(id) == null
                    || !CgNetwork.helloKnown(CgNetwork.forPlayer(id))) {
                return;
            }
            told.add(id);
            CgWebRoute.allow(id, Collections.singletonList(URL));
            Net.SENT.send(CgAudience.player(id), URL);
            LOG.info("web route probe: sent {} to {}", URL, id);
        }));
    }

    private static final class Test extends CgGauntletController {

        private int left = 2;

        @Override
        protected void onInit() {
            active = this;
        }

        @Override
        protected void onStateChange(CgGauntletState from, CgGauntletState to) {
            if (to.equals(CgGauntletState.TITLE)) enterWorld();
        }

        @Override
        protected void onEnd() {
            active = null;
        }

        void fetch(String url) {
            CgWebResource sent = CgWeb.fetch(url).fromServer().start();
            sent.whenReady(bytes -> {
                try {
                    int frames = CgImageCodecs.info(bytes, CgDecodeRequest.of(url)).frames();
                    check("route.arrived", true, bytes.length + " bytes of " + sent.mimeType() + ", " + frames
                            + " frames");
                    check("route.converted", "image/webp".equals(sent.mimeType()) && frames > 1, sent.mimeType());
                } catch (IOException e) {
                    check("route.arrived", false, e.toString());
                }
                over();
            }).onFailure(why -> {
                check("route.arrived", false, why);
                over();
            });
            CgWebResource unsent = CgWeb.fetch(url + "?never-sent").fromServer().start();
            unsent.whenReady(bytes -> {
                check("route.refused", false, "a link the server never sent arrived");
                over();
            }).onFailure(why -> {
                check("route.refused", why.contains("did not send"), why);
                over();
            });
        }

        private void over() {
            if (--left > 0) return;
            long opened = CgWebTransport.opened();
            check("route.noConnectionOfItsOwn", opened == 0, opened + " web connections opened by this client");
            endTest();
        }
    }
}
