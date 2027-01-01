package com.crystalgraphics.media;

import com.crystalgraphics.media.audio.mixer.CgAudioMixer;
import com.crystalgraphics.media.audio.mixer.CgPcmRing;
import com.crystalgraphics.media.audio.mixer.CgPcmVoice;
import com.crystalgraphics.storage.web.CgByteSource;
import com.crystalgraphics.media.demux.CgFfmpegDemuxer;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** One file after another: on the sample, fading, shuffled, repeated; and the mixer's handover itself. */
public class CgMediaQueueTest {

    private static final int RATE = 48_000;

    private long nanos = 1_000_000_000L;
    private final CgMediaSink sink = new CgMediaSink.Silent(() -> nanos);
    private final List<CgMediaPlayer> players = new ArrayList<>();
    private final List<String> opened = new ArrayList<>();

    private static byte[] second(double seconds) {
        int frames = (int) (seconds * RATE);
        ByteBuffer out = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN);
        out.put("RIFF".getBytes()).putInt(36 + frames * 2).put("WAVEfmt ".getBytes()).putInt(16);
        out.putShort((short) 1).putShort((short) 1).putInt(RATE).putInt(RATE * 2).putShort((short) 2).putShort((short) 16);
        out.put("data".getBytes()).putInt(frames * 2);
        return out.array();
    }

    private CgMediaPlayer open(String url) {
        opened.add(url);
        double seconds = url.startsWith("long") ? 3 : 1;
        CgMediaPlayer player = new CgMediaPlayer(opening -> {
            CgByteSource source = CgByteSource.of(url.startsWith("bad") ? new byte[64] : second(seconds));
            return new CgMediaPlayer.Opened(CgFfmpegDemuxer.open(source), source);
        }, sink, () -> nanos, Runnable::run, () -> { }, Runnable::run);
        players.add(player);
        return player;
    }

    private CgMediaQueue queue(String... urls) {
        CgMediaQueue queue = new CgMediaQueue(this::open, Runnable::run, new Random(7));
        for (String url : urls) queue.add(url);
        return queue;
    }

    private void run(double seconds) {
        for (int i = 0; i < seconds * 200; i++) {
            nanos += 5_000_000;
            for (CgMediaPlayer player : new ArrayList<>(players)) {
                for (int n = 0; n < 64 && player.demuxStep(); n++) { }
                for (int n = 0; n < 64 && player.decodeStep(); n++) { }
                player.update();
            }
            sink.tick();
        }
    }

    @Test
    public void theNextStartsAsTheLastEnds() {
        CgMediaQueue queue = queue("a", "b", "c");
        queue.play();
        run(1.5);
        assertEquals(1, queue.index());
        assertEquals(0.5, queue.player().currentTime(), 0.03);
        run(1.0);
        assertEquals(2, queue.index());
        assertEquals(0.5, queue.player().currentTime(), 0.03);
        run(1.0);
        assertTrue(queue.player().ended());
        assertEquals(List.of("a", "b", "c"), opened);
        queue.release();
    }

    @Test
    public void aCrossfadePlaysBothAtOnce() {
        CgMediaQueue queue = queue("long a", "long b").crossfade(1);
        queue.play();
        run(2.5);
        assertEquals(0, queue.index());
        assertFalse(players.get(1).paused());
        assertEquals(0.5, players.get(1).currentTime(), 0.05);
        run(1.0);
        assertEquals(1, queue.index());
        assertEquals(1.5, queue.player().currentTime(), 0.05);
        queue.release();
    }

    @Test
    public void repeatingAllComesRoundAgain() {
        CgMediaQueue queue = queue("a", "b").repeat(CgMediaQueue.Repeat.ALL);
        queue.play();
        run(2.5);
        assertEquals(0, queue.index());
        assertFalse(queue.player().paused());
        queue.release();
    }

    @Test
    public void shufflingKeepsWhatPlaysAndStillPlaysEach() {
        CgMediaQueue queue = queue("a", "b", "c", "d");
        queue.play();
        queue.jump(2);
        queue.shuffle(true);
        assertEquals(2, queue.index());
        List<Integer> heard = new ArrayList<>(List.of(queue.index()));
        while (queue.hasNext()) {
            queue.next();
            heard.add(queue.index());
        }
        assertEquals(4, heard.size());
        assertEquals(4, heard.stream().distinct().count());
        queue.release();
    }

    @Test
    public void aQueueOfNothingThatPlaysStops() {
        CgMediaQueue queue = queue("bad a", "bad b").repeat(CgMediaQueue.Repeat.ALL);
        queue.play();
        run(1.0);
        assertTrue("opened " + opened.size(), opened.size() <= 5);
        queue.release();
    }

    @Test
    public void previousStartsAgainWhenWellIn() {
        CgMediaQueue queue = queue("long a", "long b");
        queue.play();
        queue.next();
        run(0.5);
        queue.previous();
        assertEquals(0, queue.index());
        queue.release();
    }

    @Test
    public void aRepeatedPassageGoesRound() {
        CgMediaPlayer player = open("long a");
        player.repeatBetween(0.5, 1.0).play();
        run(2.2);
        assertTrue("" + player.currentTime(), player.currentTime() >= 0.5 && player.currentTime() < 1.05);
        player.release();
    }

    /* A voice of ones, then another, through the mixer: not a sample of silence between them */
    @Test
    public void theMixerHandsOverOnTheSample() {
        CgAudioMixer mixer = new CgAudioMixer(RATE, 2, 512, 8);
        CgPcmVoice first = voice(700), second = voice(700);
        mixer.start(first, 1, false);
        mixer.startAfter(second, first, 1, false, 0, 0);
        float[] out = new float[1024];
        for (int buffer = 0; buffer < 2; buffer++) {
            mixer.render(out);
            for (int f = 0; f < 512; f++) assertEquals("frame " + (buffer * 512 + f), 0.5f, out[f * 2], 1e-6);
        }
        mixer.render(out);
        assertEquals(0.5f, out[(1400 - 1024 - 1) * 2], 1e-6);
        assertEquals(0f, out[(1400 - 1024) * 2], 1e-6);
    }

    private static CgPcmVoice voice(int frames) {
        CgPcmRing ring = new CgPcmRing(2, 4096);
        float[] samples = new float[frames * 2];
        Arrays.fill(samples, 0.5f);
        ring.write(samples, frames);
        ring.end();
        return new CgPcmVoice(ring, RATE, RATE, 1);
    }
}
