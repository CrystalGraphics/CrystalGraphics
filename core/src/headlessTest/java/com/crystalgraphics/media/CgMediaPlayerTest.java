package com.crystalgraphics.media;

import com.crystalgraphics.job.CgJobLoop;
import com.crystalgraphics.media.demux.CgDemuxer;
import com.crystalgraphics.media.demux.CgFfmpegDemuxer;
import com.crystalgraphics.storage.web.CgByteSource;
import org.junit.Test;

import javax.annotation.Nullable;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static com.crystalgraphics.media.CgMediaEvent.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** A player stepped by hand: a file that is three seconds of packets a tenth of a second long, and a clock. */
public class CgMediaPlayerTest {

    private long nanos;
    private final CgMediaSink sink = new CgMediaSink.Silent(() -> nanos);
    private final List<CgMediaEvent> events = new ArrayList<>();
    private final Fake file = new Fake();

    private CgMediaPlayer player() {
        return player(opening -> new CgMediaPlayer.Opened(file, null));
    }

    private CgMediaPlayer player(CgMediaPlayer.Opener opener) {
        CgMediaPlayer player = new CgMediaPlayer(opener, sink, () -> nanos, Runnable::run, () -> { });
        player.onEvent(events::add);
        return player;
    }

    /** Both threads' work and {@code seconds} of the clock, 5 ms at a time. */
    private void run(CgMediaPlayer player, double seconds, boolean reading) {
        for (int i = 0; i < Math.round(seconds * 200); i++) {
            step(player, reading);
            nanos += 5_000_000;
            sink.tick();
        }
        step(player, reading);
    }

    private void run(CgMediaPlayer player, double seconds) {
        run(player, seconds, true);
    }

    private void step(CgMediaPlayer player, boolean reading) {
        for (int n = 0; reading && n < 64 && player.demuxStep(); n++) { }
        for (int n = 0; n < 64 && player.decodeStep(); n++) { }
        player.update();
    }

    @Test
    public void openingLoadsWithoutPlaying() {
        CgMediaPlayer player = player();
        run(player, 0.1);
        assertEquals(List.of(DURATIONCHANGE, LOADEDMETADATA, LOADEDDATA, CANPLAY, CANPLAYTHROUGH), events);
        assertEquals(3.0, player.duration(), 1e-9);
        assertEquals(CgMediaPlayer.ReadyState.HAVE_ENOUGH_DATA, player.readyState());
        assertTrue(player.paused());
        assertEquals(0, player.currentTime(), 0);
        assertEquals("Fake", player.title());
    }

    @Test
    public void playingMovesTimeAndPausingHoldsIt() {
        CgMediaPlayer player = player();
        player.play();
        assertEquals(List.of(PLAY, WAITING), events);
        run(player, 1.0);
        assertTrue(events.contains(PLAYING));
        assertEquals(1.0, player.currentTime(), 0.05);
        assertTrue(events.stream().filter(e -> e == TIMEUPDATE).count() >= 3);

        player.pause();
        double held = player.currentTime();
        run(player, 0.5);
        assertEquals(held, player.currentTime(), 0);
        player.play();
        run(player, 0.5);
        assertEquals(held + 0.5, player.currentTime(), 0.05);
    }

    @Test
    public void seekingGoesThereAndPlaysOn() {
        CgMediaPlayer player = player();
        player.play();
        run(player, 0.3);
        events.clear();
        player.seek(2.0);
        assertTrue(player.seeking());
        assertEquals(2.0, player.currentTime(), 0);
        run(player, 0.4);
        assertEquals(List.of(SEEKING, TIMEUPDATE, SEEKED, CANPLAY, PLAYING), events.subList(0, 5));
        assertEquals(2_000_000, file.soughtTo);
        assertEquals(2.4, player.currentTime(), 0.05);
    }

    @Test
    public void aSeekBeforeItHasLoadedIsKept() {
        CgMediaPlayer player = player();
        player.seek(2.0).play();
        run(player, 0.4);
        assertEquals(2_000_000, file.soughtTo);
        assertEquals(2.4, player.currentTime(), 0.05);
    }

    @Test
    public void itEndsAndPlaysAgain() {
        CgMediaPlayer player = player();
        player.play();
        run(player, 3.5);
        assertTrue(player.ended());
        assertTrue(player.paused());
        assertEquals(3.0, player.currentTime(), 0);
        assertEquals(List.of(TIMEUPDATE, PAUSE, ENDED), events.subList(events.size() - 3, events.size()));

        player.play();
        run(player, 0.5);
        assertFalse(player.ended());
        assertEquals(0.5, player.currentTime(), 0.05);
    }

    @Test
    public void loopingGoesRound() {
        CgMediaPlayer player = player();
        player.loop(true).play();
        run(player, 3.6);
        assertFalse(events.contains(ENDED));
        assertTrue(events.contains(SEEKING));
        assertEquals(0.6, player.currentTime(), 0.1);
    }

    @Test
    public void runningDryWaitsForMore() {
        // Longer than the packet queue holds, so a demuxer that stops reading leaves it dry
        file.packets = 600;
        CgMediaPlayer player = player();
        player.play();
        run(player, 0.2);
        events.clear();
        run(player, 30, false);
        assertTrue(events.contains(WAITING));
        assertFalse(events.contains(ENDED));
        double stuck = player.currentTime();
        run(player, 0.3, false);
        assertEquals(stuck, player.currentTime(), 0);

        events.clear();
        run(player, 0.3);
        assertTrue(events.contains(PLAYING));
        assertTrue(player.currentTime() > stuck);
    }

    @Test
    public void volumeAndMuteAreTold() {
        CgMediaPlayer player = player();
        player.volume(0.5f).volume(0.5f).muted(true);
        assertEquals(List.of(VOLUMECHANGE, VOLUMECHANGE), events);
        assertEquals(0.5f, player.volume(), 0);
        assertTrue(player.muted());
    }

    @Test
    public void aFailureEndsIt() {
        CgMediaPlayer unreadable = player(opening -> {
            throw new IOException("Not a media file");
        });
        unreadable.demuxStep();
        assertEquals(List.of(ERROR), events);
        assertEquals(CgMediaError.Code.SRC_NOT_SUPPORTED, unreadable.error().code());

        events.clear();
        CgMediaPlayer lost = player();
        run(lost, 0.1);
        file.broken = true;
        lost.seek(1);
        run(lost, 0.1);
        assertNotNull(lost.error());
        assertEquals(CgMediaError.Code.NETWORK, lost.error().code());
    }

    @Test
    public void releasingFreesEverything() {
        CgMediaPlayer player = player();
        player.play();
        run(player, 0.5);
        player.release();
        events.clear();
        run(player, 0.1);
        assertTrue(player.disposed());
        assertTrue(file.closed);
        assertEquals(0, file.openPackets);
        assertTrue(events.isEmpty());
    }

    @Test
    public void aRealFilePlaysThroughFfmpeg() throws IOException {
        File wav = File.createTempFile("tone", ".wav");
        wav.deleteOnExit();
        Files.write(wav.toPath(), wav(44_100, 22_050));
        CgMediaPlayer player = player(opening -> {
            CgByteSource bytes = CgByteSource.open(wav.getAbsolutePath());
            return new CgMediaPlayer.Opened(CgFfmpegDemuxer.open(bytes), bytes);
        });
        player.play();
        run(player, 1.0);
        assertEquals(null, player.error());
        assertEquals(0.5, player.duration(), 0.01);
        assertTrue(player.ended());
        player.release();
        run(player, 0.05);
        assertTrue(player.disposed());
    }

    /** Its own threads, and events through the caller's job loop. */
    @Test
    public void anOpenedPlayerPlaysToItsEnd() throws Exception {
        File wav = File.createTempFile("tone", ".wav");
        wav.deleteOnExit();
        Files.write(wav.toPath(), wav(48_000, 12_000));
        CgMediaPlayer player = CgMedia.open(wav.getAbsolutePath()).on(ENDED, () -> events.add(ENDED));
        player.play();
        long until = System.currentTimeMillis() + 10_000;
        while (!events.contains(ENDED) && player.error() == null && System.currentTimeMillis() < until) {
            CgJobLoop.current().drain();
            Thread.sleep(5);
        }
        assertEquals(null, player.error());
        assertTrue(events.contains(ENDED));
        player.release();
        until = System.currentTimeMillis() + 5_000;
        while (!player.disposed() && System.currentTimeMillis() < until) Thread.sleep(5);
        assertTrue(player.disposed());
    }

    /** Mono 16-bit silence with a WAV header. */
    private static byte[] wav(int rate, int frames) {
        ByteBuffer out = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN);
        out.put("RIFF".getBytes()).putInt(36 + frames * 2).put("WAVEfmt ".getBytes()).putInt(16);
        out.putShort((short) 1).putShort((short) 1).putInt(rate).putInt(rate * 2).putShort((short) 2).putShort((short) 16);
        out.put("data".getBytes()).putInt(frames * 2);
        return out.array();
    }

    private static final class Fake implements CgDemuxer {
        private int packets = 30, next, openPackets;
        private long soughtTo = -1;
        private boolean closed, broken;

        @Override
        public Info info() {
            return new Info(packets * 100_000L, 0, -1, 0, 0, "Fake");
        }

        @Override
        public Packet packet() {
            openPackets++;
            return new Piece();
        }

        @Override
        public boolean read(Packet into) throws IOException {
            if (broken) throw new IOException("The connection dropped");
            if (next >= packets) return false;
            ((Piece) into).at = next++;
            return true;
        }

        @Override
        public void seek(long micros) {
            soughtTo = micros;
            next = (int) (micros / 100_000);
        }

        @Override
        public AudioDecoder audio(int rate, int channels) {
            return new AudioDecoder() {
                private int at = -1;
                private long time;
                private boolean ending;

                @Override
                public boolean send(@Nullable Packet packet) {
                    if (packet == null) ending = true;
                    else if (at >= 0) return false;
                    else at = ((Piece) packet).at;
                    return true;
                }

                @Override
                public int decode(float[] into) {
                    if (at < 0) return ending ? -1 : 0;
                    time = at * 100_000L;
                    at = -1;
                    return rate / 10;
                }

                @Override
                public long time() {
                    return time;
                }

                @Override
                public void flush() {
                    at = -1;
                    ending = false;
                }

                @Override
                public void close() {
                }
            };
        }

        @Override
        public void close() {
            closed = true;
        }

        private final class Piece implements Packet {
            private int at;

            @Override
            public int track() {
                return 0;
            }

            @Override
            public int size() {
                return 100;
            }

            @Override
            public void close() {
                openPackets--;
            }
        }
    }
}
