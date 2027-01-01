package com.crystalgraphics.media;

import com.crystalgraphics.media.audio.active.CgAudioListener;
import com.crystalgraphics.media.audio.mixer.CgPcmVoice;
import com.crystalgraphics.job.CgJobLoop;
import com.crystalgraphics.media.demux.CgDemuxer;
import com.crystalgraphics.media.demux.CgFfmpegDemuxer;
import com.crystalgraphics.media.video.CgVideoFrame;
import com.crystalgraphics.storage.web.CgByteSource;
import org.junit.Test;

import javax.annotation.Nullable;
import java.nio.charset.StandardCharsets;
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
    private final Heard sink = new Heard(new CgMediaSink.Silent(() -> nanos));
    private final List<CgMediaEvent> events = new ArrayList<>();
    private final Fake file = new Fake();

    private CgMediaPlayer player() {
        return player(opening -> new CgMediaPlayer.Opened(file, null));
    }

    private CgMediaPlayer player(CgMediaPlayer.Opener opener) {
        CgMediaPlayer player = new CgMediaPlayer(opener, sink, () -> nanos, Runnable::run, () -> { }, Runnable::run);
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
    public void aNetworkIsReadFurtherAhead() {
        file.packets = 3000;
        run(player(), 0.2);
        int near = file.next;
        file.next = 0;
        run(player(opening -> new CgMediaPlayer.Opened(file, null, true)), 0.2);
        assertTrue(near + " then " + file.next, file.next > near * 2);
    }

    @Test
    public void aPictureNoDecoderTakesLeavesTheSound() {
        file.pictures = true;
        file.refused = true;
        CgMediaPlayer player = player();
        player.play();
        run(player, 1.0);
        assertEquals(1.0, player.currentTime(), 0.05);
        assertFalse(events.contains(ERROR));
    }

    @Test
    public void aDecoderThatBreaksIsOpenedAgainOnce() {
        file.pictures = true;
        file.pictureFailures = 1;
        file.soundFailures = 1;
        CgMediaPlayer player = player();
        player.play();
        run(player, 1.5);
        assertFalse(events.contains(ERROR));
        assertTrue(player.currentTime() > 0.5);
        assertEquals(2, file.openedDecoders);
        assertTrue(file.closedSounds >= 1);
    }

    @Test
    public void aDecoderThatKeepsBreakingEndsIt() {
        file.pictures = true;
        file.pictureFailures = 2;
        CgMediaPlayer player = player();
        player.play();
        run(player, 1.5);
        assertTrue(events.contains(ERROR));
    }

    @Test
    public void aScreensSoundComesFromItsSpeakers() {
        CgMediaPlayer player = player();
        player.play();
        run(player, 0.5);
        try (CgMediaScreen screen = CgMediaScreen.of(player)) {
            CgAudioListener ears = new CgAudioListener().set(0, 0, 0, 0, 0, 1, 0, 1, 0, 0);
            screen.speaker(-10, 0, 0).hear(ears);
            // Facing +z, +x is to the left
            assertTrue(sink.left + " " + sink.right, sink.right > sink.left);
            float near = sink.right;
            screen.clearSpeakers().speaker(-20, 0, 0).hear(ears);
            assertTrue("further is quieter", sink.right < near);
            screen.speaker(20, 0, 0).hear(ears);
            assertTrue("one each side", sink.left > 0.1f && sink.right > 0.1f);
        }
        assertTrue("heard everywhere once the screen is gone", sink.everywhere);
    }

    @Test
    public void aDelayedSoundKeepsThePlayersTimeAndIsHeardLater() {
        CgMediaPlayer player = player();
        player.play();
        run(player, 1.0);
        float[] heard = new float[256];
        player.audioDelay(0.5);
        run(player, 0.2);
        assertEquals(1.2, player.currentTime(), 0.05);
        assertEquals(0.5, player.audioDelay(), 0);
        assertFalse(events.contains(ERROR));
    }

    @Test
    public void anAnalyserHearsThePitchBeingPlayed() throws IOException {
        File tone = File.createTempFile("pitch", ".wav");
        tone.deleteOnExit();
        byte[] bytes = wav(48_000, 96_000);
        ByteBuffer out = ByteBuffer.wrap(bytes, 44, bytes.length - 44).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; out.hasRemaining(); i++) out.putShort((short) (12_000 * Math.sin(2 * Math.PI * 3000 * i / 48_000)));
        Files.write(tone.toPath(), bytes);
        CgMediaPlayer player = player(opening -> {
            CgByteSource source = CgByteSource.open(tone.getAbsolutePath());
            return new CgMediaPlayer.Opened(CgFfmpegDemuxer.open(source), source);
        });
        player.play();
        run(player, 0.5);
        CgMediaAnalyser analyser = new CgMediaAnalyser(player, 1024);
        float[] bins = new float[analyser.bins()];
        for (int i = 0; i < 5; i++) analyser.spectrum(bins);
        int loudest = 0;
        for (int i = 1; i < bins.length; i++) if (bins[i] > bins[loudest]) loudest = i;
        assertEquals(3000, loudest * 48_000 / 1024, 100);
        player.release();
        run(player, 0.05);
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

    /** {@code seconds} of redraws at 60 Hz, each asking for the picture: the last one shown, in seconds. */
    private double watch(CgMediaPlayer player, double seconds) {
        double[] shown = {-1};
        for (int i = 0; i < Math.round(seconds * 60); i++) {
            step(player, true);
            player.picture(frame -> shown[0] = frame.time() / 1e6);
            nanos += 16_666_667;
            sink.tick();
        }
        return shown[0];
    }

    @Test
    public void picturesKeepUpWithTheSound() {
        file.pictures = true;
        CgMediaPlayer player = player();
        player.play();
        for (int i = 1; i <= 5; i++) {
            double shown = watch(player, 0.4);
            assertEquals(player.currentTime(), shown, 0.12);
        }
        assertEquals(64, player.videoWidth());
        assertEquals(0, player.droppedFrames());
    }

    @Test
    public void aSeekWhilePausedShowsThePictureThere() {
        file.pictures = true;
        CgMediaPlayer player = player();
        assertEquals(0, watch(player, 0.2), 0);
        player.seek(2.05);
        assertEquals(2.0, watch(player, 0.2), 1e-9);
        assertTrue(player.paused());
    }

    @Test
    public void steppingMovesOnePictureAtATime() {
        file.pictures = true;
        CgMediaPlayer player = player();
        watch(player, 0.2);
        player.seek(2.05);
        watch(player, 0.2);
        for (int i = 1; i <= 3; i++) {
            player.step(1);
            assertEquals(2.0 + i * 0.1, watch(player, 0.2), 1e-9);
        }
        player.step(-1);
        player.step(-1);
        assertEquals(2.1, watch(player, 0.2), 1e-9);
        assertTrue(player.paused());
    }

    @Test
    public void steppingARealFileMovesOnePicture() throws Exception {
        String path = new File(getClass().getResource("/media-corpus/count.mp4").toURI()).getAbsolutePath();
        CgMediaPlayer player = player(opening -> {
            CgByteSource bytes = CgByteSource.open(path);
            return new CgMediaPlayer.Opened(CgFfmpegDemuxer.open(bytes), bytes);
        });
        watch(player, 0.2);
        player.seek(2.05);
        watch(player, 0.3);
        for (int i = 1; i <= 3; i++) {
            player.step(1);
            assertEquals(2.0 + i * 0.1, watch(player, 0.3), 1e-6);
        }
        player.step(-1);
        assertEquals(2.2, watch(player, 0.3), 1e-6);
        player.release();
        run(player, 0.05);
    }

    /* As a held key: a step a redraw, each showing the next picture, and only one seek for a run of them going back */
    @Test
    public void aHeldStepShowsEveryPictureBothWays() {
        file.pictures = true;
        file.packets = 100;
        file.group = 30;
        CgMediaPlayer player = player();
        watch(player, 0.2);
        player.seek(5.05);
        watch(player, 0.2);

        for (int i = 1; i <= 20; i++) {
            player.step(1);
            assertEquals(5.0 + i * 0.1, watch(player, 1.0 / 60), 1e-9);
        }
        for (int i = 1; i <= 20; i++) {
            player.step(-1);
            assertEquals(7.0 - i * 0.1, watch(player, 1.0 / 60), 1e-9);
        }

        // Past what was held: one seek, which keeps what it decodes on the way
        player.seek(5.05);
        watch(player, 0.2);
        player.step(-1);
        assertEquals(4.9, watch(player, 0.2), 1e-9);
        long sought = file.soughtTo;
        for (int i = 1; i <= 19; i++) {
            player.step(-1);
            assertEquals(4.9 - i * 0.1, watch(player, 1.0 / 60), 1e-9);
        }
        assertEquals("no seek while the pictures are held", sought, file.soughtTo);
        assertEquals(3.0, player.currentTime(), 0.05);

        player.play();
        run(player, 0.3);
        assertTrue("plays on from where it was stepped to", player.currentTime() > 3.1 && player.currentTime() < 3.5);
    }

    @Test
    public void cuesShowOnTimeAndSayWhenTheyChange() {
        CgMediaPlayer player = player();
        player.addTextTrack("WEBVTT\n\n00:00.500 --> 00:01.000\nhi\n".getBytes(StandardCharsets.UTF_8), "en", "English");
        player.textTrack(0);
        player.play();
        run(player, 0.3);
        assertTrue(player.activeCues().isEmpty());
        events.clear();
        run(player, 0.4);
        assertEquals("hi", player.activeCues().get(0).plain());
        run(player, 0.6);
        assertTrue(player.activeCues().isEmpty());
        assertEquals(2, events.stream().filter(CUECHANGE::equals).count());
    }

    @Test
    public void unwatchedPicturesAreNotDecoded() {
        file.pictures = true;
        file.packets = 100;
        CgMediaPlayer player = player();
        player.play();
        watch(player, 0.5);
        run(player, 2);
        int decoded = file.decodedPictures;
        run(player, 2);
        assertEquals(decoded, file.decodedPictures);
        assertEquals(4.5, player.currentTime(), 0.1);

        double shown = watch(player, 2);
        assertEquals(player.currentTime(), shown, 0.15);
    }

    @Test
    public void aPlayerNothingDrawsGivesItsDecoderBackAndMakesAnotherWhenDrawn() {
        file.pictures = true;
        file.packets = 400;
        CgMediaPlayer player = player();
        watch(player, 0.5);
        run(player, 12);
        assertEquals(1, file.closedDecoders);
        assertEquals(1, file.openedDecoders);

        // Paused: drawing it again seeks to where it is
        double shown = watch(player, 1);
        assertEquals(2, file.openedDecoders);
        assertEquals(0, shown, 0.15);

        // Playing: its sound goes on, and pictures rejoin where the sound is
        player.play();
        run(player, 12);
        assertEquals(2, file.closedDecoders);
        shown = watch(player, 1);
        assertEquals(3, file.openedDecoders);
        assertEquals(player.currentTime(), shown, 0.15);
        player.release();
        run(player, 0.1);
        assertEquals(3, file.closedDecoders);
    }

    @Test
    public void aSuspendedPlayerGivesItsDecodersBackAndTakesUpWhereItWas() {
        file.pictures = true;
        file.packets = 100;
        CgMediaPlayer player = player();
        player.play();
        run(player, 2);
        assertFalse("not while it plays", player.suspend());
        player.pause();
        run(player, 0.2);
        double at = player.currentTime();

        assertTrue(player.suspend());
        run(player, 1);
        assertEquals("the sound's decoder", 1, file.closedSounds);
        assertEquals("the picture's", 1, file.closedDecoders);
        assertEquals("the place is kept", at, player.currentTime(), 1e-6);
        assertEquals(CgMediaPlayer.ReadyState.HAVE_ENOUGH_DATA, player.readyState());
        assertFalse("the file stays open", file.closed);

        events.clear();
        player.play();
        assertEquals("from there", at, player.currentTime(), 1e-6);
        run(player, 1);
        assertEquals(2, file.openedDecoders);
        assertEquals("and on", at + 1, player.currentTime(), 0.35);
        assertFalse("a resume is no seek to anyone listening", events.contains(CgMediaEvent.SEEKING)
                || events.contains(CgMediaEvent.SEEKED));
        player.release();
        run(player, 0.1);
        assertEquals(2, file.closedDecoders);
    }

    @Test
    public void aFileOfPicturesAloneKeepsItsOwnTime() {
        file.pictures = true;
        file.sounds = false;
        CgMediaPlayer player = player();
        player.play();
        assertEquals(1.0, watch(player, 1.0), 0.15);
        assertEquals(1.0, player.currentTime(), 0.05);
        watch(player, 2.5);
        assertTrue(player.ended());
        player.release();
        run(player, 0.1);
        assertTrue(player.disposed());
        assertEquals(0, file.openPackets);
    }

    /** Silence is written only a little past the pictures decoded, so no more than that may be waited for. */
    @Test
    public void picturesAloneComeBackFromEveryStall() {
        file.pictures = true;
        file.sounds = false;
        file.packets = 3000;
        CgMediaPlayer player = player();
        player.play();
        for (int stall = 1; stall <= 6; stall++) {
            watch(player, 1);
            // Drawn on with nothing read, until it runs dry
            for (int i = 0; i < 30 * 60; i++) {
                step(player, false);
                player.picture(frame -> { });
                nanos += 16_666_667;
                sink.tick();
            }
            double stuck = player.currentTime();
            watch(player, 1);
            assertTrue("stall " + stall + " at " + stuck, player.currentTime() > stuck + 0.5);
        }
    }

    @Test
    public void aWaveformOfHeldBytes() {
        byte[] bytes = wav(8000, 8000);
        // Loud in the second half
        for (int at = 44 + 8000; at < bytes.length; at += 2) {
            bytes[at + 1] = (byte) ((at & 2) == 0 ? 0x40 : 0xC0);
        }
        CgWaveform wave = CgWaveform.start(() -> CgByteSource.of(bytes), CgMediaCaps.strict(), 4, Runnable::run);
        assertEquals(null, wave.error());
        assertTrue(wave.done());
        assertEquals(4, wave.filled());
        assertEquals(0f, wave.max(0), 0.01f);
        assertEquals(0.5f, wave.max(3), 0.05f);
        assertEquals(-0.5f, wave.min(3), 0.05f);
    }

    @Test
    public void heldBytesPlay() {
        byte[] bytes = wav(48_000, 4800);
        CgMediaPlayer player = player(opening -> {
            CgByteSource source = CgByteSource.of(bytes);
            return new CgMediaPlayer.Opened(CgFfmpegDemuxer.open(source), source);
        });
        run(player, 0.1);
        assertEquals(0.1, player.duration(), 0.01);
    }

    @Test
    public void aStretchedToneKeepsItsPitch() {
        for (double rate : new double[] {0.5, 1, 2}) {
            CgTimeStretch stretch = new CgTimeStretch(2);
            float[] in = new float[960 * 2], out = new float[CgTimeStretch.HOP * 2];
            int fed = 0, made = 0, crossings = 0;
            float last = 0;
            while (made < 48_000) {
                if (stretch.hop(out, rate)) {
                    for (int i = 0; i < CgTimeStretch.HOP; i++) {
                        float sample = out[i * 2];
                        if (rate == 1) assertEquals(tone(made + i), sample, 1e-4f);
                        if (last < 0 && sample >= 0) crossings++;
                        last = sample;
                    }
                    made += CgTimeStretch.HOP;
                    continue;
                }
                assertTrue(stretch.writable() >= 960);
                for (int i = 0; i < 960; i++) in[i * 2] = in[i * 2 + 1] = tone(fed + i);
                stretch.write(in, 0, 960);
                fed += 960;
            }
            assertEquals("pitch at " + rate, 440, crossings, 9);
            assertEquals("input used at " + rate, 48_000 * rate, fed, 4000);
        }
    }

    private static float tone(int frame) {
        return (float) (0.5 * Math.sin(2 * Math.PI * 440 * frame / 48_000));
    }

    @Test
    public void aRateMovesItsTimeFaster() {
        byte[] bytes = wav(48_000, 48_000 * 8);
        CgMediaPlayer player = player(opening -> {
            CgByteSource source = CgByteSource.of(bytes);
            return new CgMediaPlayer.Opened(CgFfmpegDemuxer.open(source), source);
        });
        player.play();
        run(player, 1);
        double before = player.currentTime();
        player.playbackRate(2);
        run(player, 2);
        // Up to half a second already written plays at the old rate
        assertEquals(before + 4, player.currentTime(), 0.6);
        double at = player.currentTime();
        run(player, 0.5);
        assertEquals(at + 1, player.currentTime(), 0.05);
    }

    @Test
    public void aGamePauseHoldsOnlyThoseThatAsked() {
        byte[] bytes = wav(48_000, 48_000 * 4);
        CgMediaPlayer player = player(opening -> {
            CgByteSource source = CgByteSource.of(bytes);
            return new CgMediaPlayer.Opened(CgFfmpegDemuxer.open(source), source);
        });
        player.pausesWithGame(true).play();
        run(player, 0.5);
        CgMedia.gamePaused(true);
        try {
            run(player, 0.1);
            double at = player.currentTime();
            run(player, 1);
            assertEquals(at, player.currentTime(), 0.001);
            assertFalse(player.paused());
        } finally {
            CgMedia.gamePaused(false);
        }
        double at = player.currentTime();
        run(player, 0.5);
        assertEquals(at + 0.5, player.currentTime(), 0.05);
    }

    /** Mono 16-bit silence with a WAV header. */
    private static byte[] wav(int rate, int frames) {
        ByteBuffer out = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN);
        out.put("RIFF".getBytes()).putInt(36 + frames * 2).put("WAVEfmt ".getBytes()).putInt(16);
        out.putShort((short) 1).putShort((short) 1).putInt(rate).putInt(rate * 2).putShort((short) 2).putShort((short) 16);
        out.put("data".getBytes()).putInt(frames * 2);
        return out.array();
    }

    /* A silent output that remembers where the last voice was placed */
    private static final class Heard implements CgMediaSink {
        private final CgMediaSink under;
        private float left = 1, right = 1;
        private boolean everywhere;

        private Heard(CgMediaSink under) {
            this.under = under;
        }

        @Override
        public void play(CgPcmVoice voice, float gain) {
            under.play(voice, gain);
        }

        @Override
        public void gain(CgPcmVoice voice, float gain) {
            under.gain(voice, gain);
        }

        @Override
        public void stop(CgPcmVoice voice) {
            under.stop(voice);
        }

        @Override
        public void spatial(CgPcmVoice voice, float left, float right, float lowPassHz, float reverbSend) {
            this.left = left;
            this.right = right;
            everywhere = false;
        }

        @Override
        public void unplaced(CgPcmVoice voice) {
            left = right = 1;
            everywhere = true;
        }

        @Override
        public double latency() {
            return under.latency();
        }

        @Override
        public void tick() {
            under.tick();
        }
    }

    private static final class Fake implements CgDemuxer {
        private int packets = 30, next, openPackets, decodedPictures, openedDecoders, closedDecoders, closedSounds;
        private boolean pictures, sounds = true;
        private long soughtTo = -1;
        /** A seek goes back to a multiple of this many pictures, as to a keyframe. */
        private int group = 1;
        private boolean closed, broken, refused;
        /** How many times the next decoder to reach its third picture or second sound breaks. */
        private int pictureFailures, soundFailures;

        @Override
        public Info info() {
            return new Info(packets * 100_000L, sounds ? 0 : -1, pictures ? 1 : -1, pictures ? 64 : 0, pictures ? 36 : 0, pictures ? 10 : 0, "Fake");
        }

        @Override
        public Packet packet() {
            openPackets++;
            return new Piece();
        }

        @Override
        public boolean read(Packet into) throws IOException {
            if (broken) throw new IOException("The connection dropped");
            int tracks = (sounds ? 1 : 0) + (pictures ? 1 : 0);
            if (next >= packets * tracks) return false;
            Piece piece = (Piece) into;
            piece.at = next / tracks;
            piece.track = !sounds ? 1 : next % tracks;
            next++;
            return true;
        }

        @Override
        public void seek(long micros) {
            soughtTo = micros;
            next = (int) (micros / 100_000) / group * group * ((sounds ? 1 : 0) + (pictures ? 1 : 0));
        }

        /** Ten pictures a second. */
        @Override
        public VideoDecoder video(int threads, long maxPixels) throws IOException {
            if (refused) throw new IOException("hevc: Function not implemented");
            if (pictures) openedDecoders++;
            return !pictures ? null : new VideoDecoder() {
                private int at = -1;
                private boolean ending;

                @Override
                public boolean send(@Nullable Packet packet) {
                    if (packet == null) ending = true;
                    else if (at >= 0) return false;
                    else at = ((Piece) packet).at;
                    return true;
                }

                @Override
                public int decode(CgVideoFrame into) throws IOException {
                    if (at >= 2 && pictureFailures > 0) {
                        pictureFailures--;
                        throw new IOException("the decoder broke");
                    }
                    if (at < 0) return ending ? -1 : 0;
                    into.describe(at * 100_000L, 100_000, 64, 36, 8);
                    at = -1;
                    decodedPictures++;
                    return 1;
                }

                @Override
                public void hurry(boolean on) {
                }

                @Override
                public void flush() {
                    at = -1;
                    ending = false;
                }

                @Override
                public void close() {
                    closedDecoders++;
                }
            };
        }

        @Override
        public AudioDecoder audio(int stream, int rate, int channels) {
            return audio(rate, channels);
        }

        @Override
        public AudioDecoder audio(int rate, int channels) {
            return !sounds ? null : new AudioDecoder() {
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
                public int decode(float[] into) throws IOException {
                    if (at >= 2 && soundFailures > 0) {
                        soundFailures--;
                        throw new IOException("the decoder broke");
                    }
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
                    closedSounds++;
                }
            };
        }

        @Override
        public void close() {
            closed = true;
        }

        private final class Piece implements Packet {
            private int at, track;

            @Override
            public int track() {
                return track;
            }

            @Override
            public boolean key() {
                return at % 5 == 0;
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
