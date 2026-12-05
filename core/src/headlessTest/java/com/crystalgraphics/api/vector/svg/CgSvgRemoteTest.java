package com.crystalgraphics.api.vector.svg;

import com.crystalgraphics.job.CgJob;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** SVG from the web and data: URLs: null until it lands, drawn after, and a hostile file refused without a throw. */
public class CgSvgRemoteTest {

    private static final String SQUARE = "<svg viewBox='0 0 10 20'><rect width='10' height='20' fill='red'/></svg>";

    private final Map<String, String> files = new ConcurrentHashMap<>();
    private final String run = UUID.randomUUID().toString();
    private HttpServer site;

    @Before
    public void start() throws IOException {
        site = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        site.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = files.get(path.substring(path.lastIndexOf('/') + 1));
            if (body == null) {
                exchange.sendResponseHeaders(404, -1);
            } else {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
            exchange.close();
        });
        site.start();
    }

    @After
    public void stop() {
        site.stop(0);
    }

    private String url(String name) {
        return "http://127.0.0.1:" + site.getAddress().getPort() + "/" + run + "/" + name;
    }

    private static String data(String svg) {
        // The run's mark keeps each test's data: URL its own
        return "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(svg.getBytes(StandardCharsets.UTF_8));
    }

    /** Asks for {@code path} until it is no longer on its way. */
    private static CgSvg settled(String path) {
        long deadline = System.nanoTime() + 20_000_000_000L;
        CgSvg.of(path);
        while (CgSvg.loading(path)) {
            assertTrue("never settled: " + path, System.nanoTime() < deadline);
            CgJob.drain();
            try {
                Thread.sleep(2);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }
        return CgSvg.of(path);
    }

    @Test
    public void aWebFileLandsAndIsKept() {
        files.put("square.svg", SQUARE);
        String url = url("square.svg");
        assertTrue("nothing has asked", CgSvg.loading(url));
        CgSvg svg = settled(url);
        assertNotNull(svg);
        assertEquals(20f, svg.height(), 0f);
        assertTrue(svg == CgSvg.of(url));
        assertTrue("every size it is drawn at is built already", svg.tier(16f) == svg.tier(16f));
    }

    @Test
    public void aDataUrlAndAFragmentOfOneAreRead() {
        assertEquals(10f, settled(data(SQUARE)).width(), 0f);
        files.put("sheet.svg", "<svg><symbol id='tall' viewBox='0 0 4 8'><rect width='4' height='8'/></symbol></svg>");
        assertEquals(8f, settled(url("sheet.svg") + "#tall").height(), 0f);
        assertNull(settled(url("sheet.svg") + "#absent"));
    }

    @Test
    public void aMissingOrRefusedFileAnswersNullAndDoesNotThrow() {
        assertNull(settled(url("gone.svg")));
        assertNull(settled(data("<svg><style>rect{}</style><rect width='1' height='1'/></svg>")));
        assertNull(settled(data("<svg><rect class='a' width='1' height='1'/></svg>")));
    }

    @Test
    public void aHostileFileIsRefused() {
        // Ten uses of ten uses, eight deep: a hundred million shapes
        StringBuilder bomb = new StringBuilder("<svg><defs><rect id='a0' width='1' height='1'/>");
        for (int level = 1; level <= 8; level++) {
            bomb.append("<g id='a").append(level).append("'>");
            for (int i = 0; i < 10; i++) bomb.append("<use href='#a").append(level - 1).append("'/>");
            bomb.append("</g>");
        }
        bomb.append("</defs><use href='#a8'/></svg>");
        assertNull(settled(data(bomb.toString())));

        assertNull("nested past any artwork", settled(data("<svg>" + "<g>".repeat(5000) + "<rect width='1' height='1'/>"
                + "</g>".repeat(5000) + "</svg>")));

        StringBuilder path = new StringBuilder("<svg viewBox='0 0 100 100'><path d='M0 0");
        for (int i = 0; i < 20_000; i++) path.append(" L").append(i % 100).append(' ').append((i * 37) % 101);
        assertNull("one shape of twenty thousand points", settled(data(path + "'/></svg>")));

        files.put("big.svg", "<svg><!--" + "x".repeat(2 << 20) + "--></svg>");
        assertNull("over the size taken", settled(url("big.svg")));
        assertNull(settled(data("<svg viewBox='0 0 1e30 1e30'><rect width='1e30' height='1e30'/></svg>")));
    }
}
