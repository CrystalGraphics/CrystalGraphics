package com.crystalgraphics.media;

import com.crystalgraphics.job.CgJobLoop;
import com.crystalgraphics.media.demux.CgDemuxer;
import com.crystalgraphics.media.demux.CgFfmpegDemuxer;
import com.crystalgraphics.media.demux.hls.CgHlsDemuxer;
import com.crystalgraphics.media.demux.hls.CgHlsSource;
import com.crystalgraphics.media.video.CgVideoFrame;
import com.crystalgraphics.storage.web.CgByteSource;
import com.crystalgraphics.storage.web.CgWebException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Awkward files and connections, from {@code media-corpus/make.sh}. */
public class CgMediaCorpusTest {

    /** What one decoded picture says of itself; {@code grey} is its middle sample. */
    private record Shown(long time, int width, int height, boolean interlaced, int grey) {
    }

    private static String file(String name) throws Exception {
        return new File(CgMediaCorpusTest.class.getResource("/media-corpus/" + name).toURI()).getAbsolutePath();
    }

    private static CgDemuxer open(String name) throws Exception {
        return CgFfmpegDemuxer.open(CgByteSource.open(file(name)), CgMediaCaps.local());
    }

    private static CgDemuxer hls(String name) throws Exception {
        return CgHlsDemuxer.open(new CgHlsSource(file(name), CgByteSource::open), CgMediaCaps.local(), closing -> { });
    }

    /* Every picture from where the demuxer is, up to {@code most} */
    private static List<Shown> pictures(CgDemuxer file, CgDemuxer.VideoDecoder decoder, int most) throws IOException {
        List<Shown> out = new ArrayList<>();
        CgVideoFrame frame = new CgVideoFrame();
        CgDemuxer.Packet packet = file.packet();
        boolean more = true;
        while (out.size() < most) {
            int got = decoder.decode(frame);
            if (got > 0) {
                ByteBuffer pixels = frame.pixels();
                int middle = frame.planeWidth(0) * (frame.planeHeight(0) / 2) + frame.planeWidth(0) / 2;
                // Of 8 bits whatever the depth; more than 8 is two bytes, low first
                int grey = frame.bitDepth() == 8 ? pixels.get(middle) & 0xFF
                        : (pixels.get(middle * 2) & 0xFF | (pixels.get(middle * 2 + 1) & 0xFF) << 8) >> frame.bitDepth() - 8;
                out.add(new Shown(frame.time(), frame.displayWidth(), frame.displayHeight(), frame.interlaced(), grey));
            } else if (got < 0) {
                break;
            } else if (more) {
                more = file.read(packet);
                if (!more) decoder.send(null);
                else if (packet.track() == file.info().videoTrack()) decoder.send(packet);
            }
        }
        packet.close();
        return out;
    }

    private static List<Shown> all(CgDemuxer file) throws IOException {
        CgDemuxer.VideoDecoder decoder = file.video(1, Long.MAX_VALUE);
        try {
            return pictures(file, decoder, 1000);
        } finally {
            decoder.close();
        }
    }

    @Test
    public void aTurnedOrStretchedPictureSaysItsShownSize() throws Exception {
        try (CgDemuxer turned = open("rot90.mp4")) {
            assertEquals(32, turned.info().width());
            assertEquals(64, turned.info().height());
            assertEquals(32, all(turned).get(0).width());
        }
        try (CgDemuxer stretched = open("sar.mp4")) {
            assertEquals(128, stretched.info().width());
            assertEquals(64, all(stretched).get(0).height());
        }
        try (CgDemuxer woven = open("interlaced.mkv")) {
            assertTrue(all(woven).get(0).interlaced());
        }
        try (CgDemuxer flat = open("flat.mp4")) {
            assertFalse(all(flat).get(0).interlaced());
        }
    }

    /* A seek goes to a keyframe at or before; decoding on reaches the very picture asked for */
    @Test
    public void everyPictureCanBeReachedBySeeking() throws Exception {
        for (String name : new String[] {"count.mp4", "count.webm", "count.ts", "ten.mp4", "vfr.mp4"}) {
            try (CgDemuxer file = open(name)) {
                CgDemuxer.VideoDecoder decoder = file.video(1, Long.MAX_VALUE);
                for (int wanted : new int[] {37, 3, 0, 49, 22}) {
                    // The variable file's pictures are three tenths apart from the 25th on
                    long time = name.startsWith("vfr") && wanted > 25 ? 2_500_000 + (wanted - 25) * 300_000L : wanted * 100_000L;
                    long at = time + 50_000;
                    file.seek(at);
                    decoder.flush();
                    Shown found = null;
                    while (found == null) {
                        List<Shown> next = pictures(file, decoder, 1);
                        if (next.isEmpty()) break;
                        if (next.get(0).time() + 100_000 > at) found = next.get(0);
                    }
                    assertTrue(name + ": no picture at " + wanted, found != null);
                    assertEquals(name + ": time of " + wanted, time, found.time(), 2_000);
                    assertEquals(name + ": picture " + wanted, 16 + 4 * wanted, found.grey(), 2);
                }
                decoder.close();
            }
        }
    }

    /* Cut without re-encoding: the pictures before the cut are decoded for those after it, and never shown */
    @Test
    public void aTrimmedFileStartsWhereItWasCut() throws Exception {
        try (CgDemuxer file = open("trimmed.mp4")) {
            List<Shown> shown = all(file);
            assertEquals(30, shown.size());
            assertEquals(0, shown.get(0).time(), 2_000);
            assertEquals(16 + 4 * 20, shown.get(0).grey(), 2);
        }
    }

    @Test
    public void chaptersTagsAndACover() throws Exception {
        try (CgDemuxer file = open("chapters.mka")) {
            assertEquals("A title", file.tags().get("title"));
            assertEquals("An artist", file.tags().get("artist"));
            List<CgMediaChapter> chapters = file.chapters();
            assertEquals(2, chapters.size());
            assertEquals("Two", chapters.get(1).title());
            assertEquals(1.0, chapters.get(1).start(), 0.02);
        }
        try (CgDemuxer file = open("cover.m4a")) {
            byte[] cover = file.artwork();
            assertTrue(cover != null && cover[1] == 'P' && cover[2] == 'N' && cover[3] == 'G');
        }
    }

    @Test
    public void damagedFilesPlayWhatTheyHold() throws Exception {
        for (String name : new String[] {"truncated.mp4", "damaged.mp4"}) {
            try (CgDemuxer file = open(name)) {
                assertTrue(name, all(file).size() > 5);
            }
        }
    }

    @Test
    public void timestampsThatStartOverKeepOneClock() throws Exception {
        try (CgDemuxer file = hls("video.m3u8")) {
            List<Shown> shown = all(file);
            assertEquals(20, shown.size());
            for (int i = 0; i < 20; i++) {
                assertEquals("time of " + i, i * 100_000L, shown.get(i).time(), 5_000);
                assertEquals("which half " + i, i >= 10, shown.get(i).grey() > 120);
            }
            file.seek(1_500_000);
            CgDemuxer.VideoDecoder decoder = file.video(1, Long.MAX_VALUE);
            Shown after = pictures(file, decoder, 1).get(0);
            assertTrue("a seek into the second half", after.grey() > 120 && after.time() >= 1_000_000);
            decoder.close();
        }
    }

    @Test
    public void aPlaylistsSubtitlesAreOneTrack() throws Exception {
        try (CgDemuxer file = hls("master.m3u8")) {
            List<CgDemuxer.Subtitles> beside = file.subtitles();
            assertEquals(1, beside.size());
            assertEquals("en", beside.get(0).language());
            String text = new String(beside.get(0).file().call(), StandardCharsets.UTF_8);
            assertTrue(text, text.contains("00:00:00.200 --> 00:00:00.800"));
            assertTrue(text, text.contains("second"));
            assertEquals("a cue over a boundary once", text.indexOf("across"), text.lastIndexOf("across"));
        }
    }

    @Test
    public void aTrackNobodyDecodesIsListedAndTheRestPlays() throws Exception {
        CgMediaPlayer player = CgMedia.open(file("dts.mkv"));
        until("loaded", () -> player.duration() > 0);
        assertNull(player.error());
        assertTrue(player.hasVideo());
        assertFalse(player.hasAudio());
        assertEquals("dts", player.unsupportedTracks().get(0).codec());
        player.release();

        CgMediaPlayer only = CgMedia.open(file("dtsonly.mka"));
        until("refused", () -> only.error() != null);
        assertEquals(CgMediaError.Code.SRC_NOT_SUPPORTED, only.error().code());
        only.release();
    }

    @Test
    public void aDroppedConnectionIsTakenUpAgain() throws Exception {
        byte[] body = new byte[1 << 20];
        new Random(1).nextBytes(body);
        AtomicInteger asked = new AtomicInteger();
        HttpServer server = serve(exchange -> {
            int request = asked.incrementAndGet();
            if (request == 2 || request == 3) {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
                return;
            }
            int from = from(exchange);
            exchange.getResponseHeaders().add("Content-Range", "bytes " + from + "-" + (body.length - 1) + "/" + body.length);
            exchange.sendResponseHeaders(206, body.length - from);
            // The first answer stops part way
            exchange.getResponseBody().write(body, from, request == 1 ? 300_000 : body.length - from);
            exchange.close();
        });
        try (CgByteSource source = CgByteSource.open(address(server))) {
            assertArrayEquals(body, read(source, body.length));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void headersGoWithEveryRequestAndARefusalIsNotRetried() throws Exception {
        byte[] body = "signed in".getBytes(StandardCharsets.UTF_8);
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger asked = new AtomicInteger();
        HttpServer server = serve(exchange -> {
            asked.incrementAndGet();
            String who = exchange.getRequestHeaders().getFirst("Authorization");
            if (who == null) {
                exchange.sendResponseHeaders(401, -1);
            } else {
                seen.add(who + " " + exchange.getRequestHeaders().getFirst("Cookie"));
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        try {
            try (CgByteSource source = CgByteSource.open(address(server), Map.of("Authorization", "me", "Cookie", "a=1"))) {
                assertArrayEquals(body, read(source, body.length));
            }
            assertEquals("me a=1", seen.get(0));
            asked.set(0);
            try (CgByteSource source = CgByteSource.open(address(server))) {
                source.read(0, ByteBuffer.allocate(16));
                fail("read without saying who");
            } catch (CgWebException refused) {
                assertEquals(401, refused.status());
            }
            assertEquals(1, asked.get());
        } finally {
            server.stop(0);
        }
    }

    private interface Answer {
        void to(HttpExchange exchange) throws IOException;
    }

    private static HttpServer serve(Answer answer) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/", answer::to);
        server.start();
        return server;
    }

    private static String address(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/file";
    }

    private static int from(HttpExchange exchange) {
        String range = exchange.getRequestHeaders().getFirst("Range");
        return range == null ? 0 : Integer.parseInt(range.substring(6, range.indexOf('-')));
    }

    private static byte[] read(CgByteSource source, int length) throws IOException {
        ByteBuffer into = ByteBuffer.allocate(length);
        while (into.hasRemaining() && source.read(into.position(), into) >= 0) {
        }
        return into.array();
    }

    private static void until(String what, BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 500 && !done.getAsBoolean(); i++) {
            CgJobLoop.current().drain();
            Thread.sleep(10);
        }
        assertTrue(what, done.getAsBoolean());
    }
}
