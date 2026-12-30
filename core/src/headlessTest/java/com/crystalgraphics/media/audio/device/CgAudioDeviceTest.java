package com.crystalgraphics.media.audio.device;

import com.crystalgraphics.media.audio.mixer.CgPcmRing;
import com.crystalgraphics.media.audio.mixer.CgPcmVoice;
import com.crystalgraphics.platform.audio.CgAudioStream;
import org.junit.Test;

import java.util.function.BooleanSupplier;

import static org.junit.Assert.assertTrue;

public class CgAudioDeviceTest {

    @Test
    public void aVoicePlaysWithNoWorldAndItsQueueStopsIt() throws InterruptedException {
        try (CgAudioDevice device = new CgAudioDevice(format -> new CgAudioStream() {
            @Override
            public int free() {
                return 1;
            }

            @Override
            public boolean write(float[] frames) {
                return true;
            }

            @Override
            public int underruns() {
                return 0;
            }

            @Override
            public double latency() {
                return 0;
            }

            @Override
            public void close() {
            }
        })) {
            CgPcmRing ring = new CgPcmRing(2, 48000);
            ring.write(new float[2 * 24000], 24000);
            CgPcmVoice voice = new CgPcmVoice(ring, 48000, 48000, 1f);
            CgAudioQueue queue = device.queue();
            queue.play(voice, 1f, false, CgAudioQueue.NOW, device.submix("media").index);
            until(() -> voice.played() > 0.1);
            queue.close();
            until(voice::done);
        }
    }

    private static void until(BooleanSupplier met) throws InterruptedException {
        long end = System.currentTimeMillis() + 5000;
        while (!met.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(5);
        assertTrue(met.getAsBoolean());
    }
}
