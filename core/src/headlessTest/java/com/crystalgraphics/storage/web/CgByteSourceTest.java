package com.crystalgraphics.storage.web;

import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Random access over files, data URLs, local web servers and forward-only streams. */
public class CgByteSourceTest {

    private static final byte[] BODY = noise(3 * 1024 * 1024 + 123);

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    private HttpServer server;
    /** The {@code Range} of each request, in order. */
    private final List<String> ranges = Collections.synchronizedList(new ArrayList<>());

    static byte[] noise(int length) {
        byte[] out = new byte[length];
        new Random(length).nextBytes(out);
        return out;
    }

    @Before
    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/", exchange -> {
            String range = exchange.getRequestHeaders().getFirst("Range");
            ranges.add(range);
            boolean takes = !exchange.getRequestURI().getPath().startsWith("/whole");
            int from = takes ? Integer.parseInt(range.substring(6, range.indexOf('-'))) : 0;
            if (takes) {
                exchange.getResponseHeaders().add("Content-Range",
                        "bytes " + from + "-" + (BODY.length - 1) + "/" + BODY.length);
            }
            exchange.sendResponseHeaders(takes ? 206 : 200, BODY.length - from);
            try {
                exchange.getResponseBody().write(BODY, from, BODY.length - from);
            } finally {
                exchange.close();
            }
        });
        server.start();
    }

    @After
    public void stop() {
        server.stop(0);
    }

    private String url(String name) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/" + name;
    }

    /** Fills {@code length} bytes from {@code position}, or what there is. */
    static byte[] read(CgByteSource source, long position, int length) throws IOException {
        ByteBuffer into = ByteBuffer.allocateDirect(length);
        while (into.hasRemaining() && source.read(position + into.position(), into) >= 0) {
            // Until full, or the end
        }
        byte[] out = new byte[into.position()];
        into.flip();
        into.get(out);
        return out;
    }

    private static byte[] slice(int from, int length) {
        return Arrays.copyOfRange(BODY, from, Math.min(BODY.length, from + length));
    }

    /** The same reads from any source of {@link #BODY}: forward, the end, back, past the end. */
    private static void reads(CgByteSource source) throws IOException {
        assertArrayEquals(slice(0, 100), read(source, 0, 100));
        assertArrayEquals(slice(70_000, 200_000), read(source, 70_000, 200_000));
        assertArrayEquals(slice(BODY.length - 50, 100), read(source, BODY.length - 50, 100));
        assertArrayEquals(slice(10, 50_000), read(source, 10, 50_000));
        assertEquals(-1, source.read(BODY.length, ByteBuffer.allocate(1)));
        assertEquals(-1, source.read(BODY.length + 100_000L, ByteBuffer.allocate(1)));
        assertEquals(BODY.length, source.length());
    }

    @Test
    public void aFileByItsPath() throws IOException {
        Path file = temp.getRoot().toPath().resolve("clip.bin");
        Files.write(file, BODY);
        try (CgByteSource source = CgByteSource.open(file.toString())) {
            reads(source);
        }
    }

    @Test
    public void aDataUrl() throws IOException {
        String url = "data:video/webm;base64," + Base64.getEncoder().encodeToString(BODY);
        try (CgByteSource source = CgByteSource.open(url)) {
            reads(source);
        }
    }

    @Test
    public void aSiteThatTakesRangesIsAskedForThem() throws IOException {
        try (CgByteSource source = CgByteSource.open(url("clip"))) {
            assertEquals("nothing is asked until a read", 0, ranges.size());
            reads(source);
            assertTrue(source.seekable());
            // The start, a jump to the end; the rest came from the blocks held or read on
            assertEquals(ranges.toString(), "bytes=0-", ranges.get(0));
            assertTrue(ranges.toString(), ranges.size() <= 3);
        }
    }

    @Test
    public void aSiteThatTakesNoneIsReadThrough() throws IOException {
        try (CgByteSource source = CgByteSource.open(url("whole"))) {
            reads(source);
            assertFalse(source.seekable());
            assertEquals("kept, so going back asks nothing", 1, ranges.size());
        }
    }

    @Test
    public void aStreamPastTheBudgetStartsAgainToGoBack() throws IOException {
        int[] opened = {0};
        CgBlockCache cache = new CgBlockCache(4 * CgBlockCache.BLOCK);
        try (CgByteSource source = new CgStreamByteSource(from -> {
            opened[0]++;
            return new CgStreamByteSource.Opened(new ByteArrayInputStream(BODY), 0, -1, false);
        }, cache)) {
            assertArrayEquals(slice(500_000, 1000), read(source, 500_000, 1000));
            assertEquals(4 * CgBlockCache.BLOCK, cache.heldBytes());
            assertArrayEquals(slice(0, 1000), read(source, 0, 1000));
            assertEquals(2, opened[0]);
            assertArrayEquals(slice(BODY.length - 10, 20), read(source, BODY.length - 10, 20));
            assertEquals(BODY.length, source.length());
        }
    }

    @Test
    public void aClosedSourceRefusesToRead() throws IOException {
        CgByteSource source = CgByteSource.open(url("clip"));
        read(source, 0, 10);
        source.close();
        assertThrows(InterruptedIOException.class, () -> source.read(0, ByteBuffer.allocate(1)));
    }

    @Test
    public void whatCannotBeReadSaysWhy() {
        assertThrows(IOException.class, () -> read(CgByteSource.open("mymod:media/missing.webm"), 0, 10));
        assertThrows(IOException.class, () -> CgByteSource.openFromServer("C:/secrets.txt"));
    }

    @Test(timeout = 5_000)
    public void closingWhileAReadConnectsDoesNotWaitForIt() throws Exception {
        CountDownLatch connecting = new CountDownLatch(1), answer = new CountDownLatch(1);
        CgStreamByteSource source = new CgStreamByteSource(from -> {
            connecting.countDown();
            try {
                answer.await();
            } catch (InterruptedException e) {
                throw new InterruptedIOException();
            }
            return new CgStreamByteSource.Opened(new ByteArrayInputStream(BODY), 0, -1, false);
        }, new CgBlockCache(4 * CgBlockCache.BLOCK));
        AtomicReference<IOException> failed = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            try {
                source.read(0, ByteBuffer.allocate(16));
            } catch (IOException e) {
                failed.set(e);
            }
        });
        reader.start();
        connecting.await();
        source.close();
        assertFalse("the read holds it, and nothing waits for it", source.releaseIfFree());
        answer.countDown();
        reader.join();
        assertNotNull(failed.get());
        assertTrue(source.releaseIfFree());
    }
}
