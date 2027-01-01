package com.crystalgraphics.media;

import com.crystalgraphics.media.audio.mixer.CgPcmVoice;
import com.crystalgraphics.media.demux.CgFfmpegDemuxer;
import com.crystalgraphics.storage.web.CgByteSource;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * A clip that flashes white and beeps at each second: each picture is chosen within 20 ms of its beep being rendered,
 * at any rate, with a redraw every 1/60 s.
 */
public class CgMediaSyncTest {

    private static final long REDRAW = 1_000_000_000L / 60, STEP = 1_000_000;

    private long nanos;
    private final List<Long> beeps = new ArrayList<>();

    /** Renders what a device would, and notes when the sound turns loud. */
    private final class Ear implements CgMediaSink {
        private final float[] out = new float[512 * 2];
        private CgPcmVoice voice;
        private long rendered, quiet = 48_000;
        private double latency;

        @Override
        public void play(CgPcmVoice v, float gain) {
            voice = v;
            rendered = nanos * 48 / 1_000_000;
        }

        @Override
        public void gain(CgPcmVoice v, float gain) {
        }

        @Override
        public void stop(CgPcmVoice v) {
            voice = null;
        }

        @Override
        public double latency() {
            return latency;
        }

        @Override
        public void tick() {
            long due = nanos * 48 / 1_000_000;
            if (voice == null || due <= rendered) return;
            int frames = (int) Math.min(due - rendered, 512);
            Arrays.fill(out, 0);
            voice.render(out, 0, frames, 2, 48_000, 1);
            for (int i = 0; i < frames; i++) {
                if (Math.abs(out[i * 2]) < 0.2f) {
                    quiet++;
                    continue;
                }
                if (quiet > 4800) beeps.add((rendered + i) * 1_000_000 / 48);
                quiet = 0;
            }
            rendered += frames;
        }
    }

    @Test
    public void flashesComeWithTheirBeeps() throws IOException {
        byte[] bytes;
        try (InputStream in = getClass().getResourceAsStream("/media/flash-beep.mp4")) {
            bytes = in.readAllBytes();
        }
        for (double rate : new double[] {1, 1.5, 2}) measure(bytes, rate, 0);
    }

    @Test
    public void aDelayedSoundsBeepsComeThatMuchAfterTheirFlashes() throws IOException {
        byte[] bytes;
        try (InputStream in = getClass().getResourceAsStream("/media/flash-beep.mp4")) {
            bytes = in.readAllBytes();
        }
        measure(bytes, 1, 0.2);
        measure(bytes, 1, -0.2);
    }

    /* A device's delay is not taken off a paused time, so playing again must not take the clock back over it */
    @Test
    public void playingAgainDoesNotStepTheClockBack() throws IOException {
        byte[] bytes;
        try (InputStream in = getClass().getResourceAsStream("/media/flash-beep.mp4")) {
            bytes = in.readAllBytes();
        }
        nanos = 1_000_000_000L;
        Ear ear = new Ear();
        ear.latency = 0.2;
        CgMediaPlayer player = new CgMediaPlayer(opening -> {
            CgByteSource source = CgByteSource.of(bytes);
            return new CgMediaPlayer.Opened(CgFfmpegDemuxer.open(source), source);
        }, ear, () -> nanos, Runnable::run, () -> {
        }, Runnable::run);
        player.play();
        double last = 0;
        for (int i = 0; i < 1200; i++) {
            nanos += STEP;
            if (i == 200) player.pause();
            if (i == 220) player.play();
            for (int n = 0; n < 64 && player.demuxStep(); n++) { }
            for (int n = 0; n < 64 && player.decodeStep(); n++) { }
            player.update();
            ear.tick();
            double now = player.currentTime();
            assertTrue("step " + i + " went from " + last + " back to " + now, now >= last - 1e-9);
            last = now;
        }
        assertTrue("never got going: " + last, last > 0.5);
        player.release();
    }

    private void measure(byte[] bytes, double rate, double delay) {
        nanos = 1_000_000_000L;
        beeps.clear();
        Ear ear = new Ear();
        CgMediaPlayer player = new CgMediaPlayer(opening -> {
            CgByteSource source = CgByteSource.of(bytes);
            return new CgMediaPlayer.Opened(CgFfmpegDemuxer.open(source), source);
        }, ear, () -> nanos, Runnable::run, () -> {
        }, Runnable::run);
        player.audioDelay(delay).playbackRate(rate).play();
        List<Long> flashes = new ArrayList<>();
        boolean[] white = new boolean[1];
        for (long at = nanos; !player.ended() && at < 9_000_000_000L; at += STEP) {
            nanos = at;
            for (int n = 0; n < 64 && player.demuxStep(); n++) { }
            for (int n = 0; n < 64 && player.decodeStep(); n++) { }
            player.update();
            ear.tick();
            if (at % REDRAW >= STEP) continue;
            long now = at;
            player.picture(frame -> {
                boolean bright = (frame.pixels(frame.bytes()).get(0) & 0xFF) > 128;
                if (bright && !white[0]) flashes.add(now);
                white[0] = bright;
            });
        }
        assertEquals(null, player.error());
        assertEquals("beeps at " + rate, 5, beeps.size());
        assertEquals("flashes at " + rate, 5, flashes.size());
        for (int i = 0; i < 5; i++) {
            double offset = (flashes.get(i) - beeps.get(i)) / 1e6 + delay * 1000;
            assertTrue("flash " + i + " at rate " + rate + " delayed " + delay + " is " + offset + " ms out",
                    Math.abs(offset) <= 20);
        }
        player.release();
    }
}
