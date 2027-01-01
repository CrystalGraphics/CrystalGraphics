package com.crystalgraphics.media;

import com.crystalgraphics.media.audio.device.CgAudioDevice;
import com.crystalgraphics.media.audio.device.CgAudioQueue;
import com.crystalgraphics.media.audio.mixer.CgPcmVoice;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

/** Where players' voices are heard: the shared device, or nowhere at the speed of a clock. */
interface CgMediaSink {

    int RATE = 48_000;
    int CHANNELS = 2;

    void play(CgPcmVoice voice, float gain);

    void gain(CgPcmVoice voice, float gain);

    void stop(CgPcmVoice voice);

    /** Places a playing voice: its gain a side, a low-pass and a reverb send, as {@code CgAudioQueue.spatial}. */
    default void spatial(CgPcmVoice voice, float left, float right, float lowPassHz, float reverbSend) {
    }

    /** Seconds between what a voice has handed over and what is heard. */
    double latency();

    /** Called often by the media thread. */
    void tick();

    /** The device's {@code media} submix. One queue for every player, so it is posted to under a lock. */
    final class Device implements CgMediaSink {
        private final CgAudioDevice device;
        private final CgAudioQueue queue;
        private final int submix;

        Device(CgAudioDevice device) {
            this.device = device;
            this.queue = device.queue();
            this.submix = device.submix("media").index;
        }

        @Override
        public synchronized void play(CgPcmVoice voice, float gain) {
            queue.play(voice, gain, false, CgAudioQueue.NOW, submix);
        }

        @Override
        public synchronized void gain(CgPcmVoice voice, float gain) {
            queue.gain(voice, gain);
        }

        @Override
        public synchronized void stop(CgPcmVoice voice) {
            queue.stop(voice);
        }

        @Override
        public synchronized void spatial(CgPcmVoice voice, float left, float right, float lowPassHz, float reverbSend) {
            queue.spatial(voice, left, right, lowPassHz, reverbSend);
        }

        @Override
        public double latency() {
            return device.latency();
        }

        @Override
        public void tick() {
        }
    }

    /** No output: voices are rendered into nothing as time passes, so a player keeps time and ends. */
    final class Silent implements CgMediaSink {
        private final LongSupplier nanos;
        private final List<CgPcmVoice> voices = new ArrayList<>();
        private final float[] scratch = new float[1024 * CHANNELS];
        private long rendered;
        private final long from;

        Silent(LongSupplier nanos) {
            this.nanos = nanos;
            this.from = nanos.getAsLong();
        }

        @Override
        public synchronized void play(CgPcmVoice voice, float gain) {
            tick();
            voices.add(voice);
        }

        @Override
        public void gain(CgPcmVoice voice, float gain) {
        }

        @Override
        public synchronized void stop(CgPcmVoice voice) {
            if (voices.remove(voice)) voice.ended();
        }

        @Override
        public double latency() {
            return 0;
        }

        @Override
        public synchronized void tick() {
            long due = (nanos.getAsLong() - from) * RATE / 1_000_000_000L;
            if (voices.isEmpty()) rendered = due;
            while (rendered < due) {
                int frames = (int) Math.min(due - rendered, scratch.length / CHANNELS);
                for (int i = voices.size() - 1; i >= 0; i--) {
                    CgPcmVoice voice = voices.get(i);
                    if (voice.render(scratch, 0, frames, CHANNELS, RATE, 0)) continue;
                    voices.remove(i);
                    voice.ended();
                }
                rendered += frames;
            }
        }
    }
}
