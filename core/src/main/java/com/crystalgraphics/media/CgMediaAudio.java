package com.crystalgraphics.media;

import com.crystalgraphics.media.audio.mixer.CgPcmRing;
import com.crystalgraphics.media.audio.sound.CgSoundAttenuation;
import com.crystalgraphics.media.audio.mixer.CgPcmVoice;
import com.crystalgraphics.media.demux.CgDemuxer;

import java.io.IOException;
import java.util.Arrays;

import javax.annotation.Nullable;

/**
 * The sound half of a player, as {@link CgMediaVideo} is its picture half: the decoder, the time stretch, the voice it
 * fills and the clock that voice keeps.
 *
 * <ul>
 *   <li>{@link #pump} and the decoder are the media thread's. Everything else is called under the player's lock.</li>
 *   <li>There is no voice before the first {@link #restart}, or after a {@link #release}; {@link #ready} says.</li>
 * </ul>
 */
final class CgMediaAudio {

    static final int RATE = CgMediaSink.RATE;
    /* The output's: 2, or 6 or 8 for surround */
    private final int channels;
    private static final int RING = RATE * 2;
    /** Sound ready before it starts, grown after each time it runs dry. */
    private static final int FIRST_TARGET = RATE / 10, MOST_TARGET = RATE * 3 / 2;
    /** As far ahead as it writes, so that a new rate is soon heard. */
    private static final int AHEAD = RATE / 2;

    private final CgMediaPlayer player;
    private final CgMediaSink sink;
    private final CgRateMap timeline = new CgRateMap();
    @Nullable
    private CgDemuxer.AudioDecoder decoder;
    @Nullable
    private CgPcmVoice voice;
    private boolean started;
    private final float[] pcm;
    private int pcmFrames, pcmAt;
    private long skipBefore;
    private boolean sentEnd, soundDone;
    /** A packet the decoder had no room for. */
    @Nullable
    private CgDemuxer.Packet held;
    /** Made the first time the rate is not 1. */
    @Nullable
    private CgTimeStretch stretch;
    @Nullable
    private float[] raw;
    private int target = FIRST_TARGET, starved;
    /** Frames written into the voice's ring. */
    private long written;

    /* Where it is heard from, kept for each new voice; unplaced, it is everywhere */
    private boolean placed;
    private float left = 1, right = 1, lowPass = CgSoundAttenuation.MAX_FILTER_HZ, send;

    final CgMediaLevel level = new CgMediaLevel();
    /* Seconds the sound is heard after the picture, and the silence that puts it there after a restart */
    volatile double delay;
    private long lead;

    CgMediaAudio(CgMediaPlayer player, CgMediaSink sink) {
        this.player = player;
        this.sink = sink;
        channels = sink.channels();
        pcm = new float[8192 * channels];
    }

    /** The file's decoder, as it opens; null where it has no sound, and silence keeps its time. */
    void decoder(@Nullable CgDemuxer.AudioDecoder first) {
        decoder = first;
    }

    // ── The voice ────────────────────────────────────────────────────────────

    boolean ready() {
        return voice != null;
    }

    /** A new ring and voice from {@code from} seconds, with {@code next} in place of the decoder where one is given. */
    void restart(double from, @Nullable CgDemuxer.AudioDecoder next) {
        stop();
        if (next != null) {
            if (decoder != null) decoder.close();
            decoder = next;
        }
        if (decoder != null) decoder.flush();
        if (held != null) player.recycle(held);
        held = null;
        voice = new CgPcmVoice(new CgPcmRing(channels, RING), RATE, RATE, 1);
        started = false;
        timeline.reset(from, 1);
        if (stretch != null) stretch.reset();
        // Later: silence first, the clock running over it. Sooner: that much of the sound is passed over
        double late = delay;
        lead = decoder == null ? 0 : (long) (Math.max(0, late) * RATE);
        skipBefore = (long) ((from + Math.max(0, -late)) * 1e6);
        written = 0;
        pcmAt = pcmFrames = 0;
        sentEnd = soundDone = false;
        starved = 0;
    }

    void hold(boolean on) {
        if (voice != null) voice.hold(on);
    }

    /** Gives the voice to the output, the first time; it must be {@link #ready}. */
    void start(float gain) {
        if (!started) {
            started = true;
            sink.play(voice, gain);
            if (placed) sink.spatial(voice, left, right, lowPass, send);
        }
    }

    /** Gives the voice to the output to start where {@code previous}'s ends; both must be {@link #ready}. */
    void startAfter(CgMediaAudio previous, float gain) {
        if (started) return;
        started = true;
        sink.playAfter(voice, previous.voice, gain);
        if (placed) sink.spatial(voice, left, right, lowPass, send);
    }

    /** Takes the voice back, unplayed: what it was to follow has moved. */
    void unstart() {
        stop();
        started = false;
    }

    /** Whether the output has the voice. */
    boolean started() {
        return started;
    }

    void gain(float gain) {
        if (started) sink.gain(voice, gain);
    }

    void unplace() {
        if (!placed) return;
        placed = false;
        left = right = 1;
        lowPass = CgSoundAttenuation.MAX_FILTER_HZ;
        send = 0;
        if (started) sink.unplaced(voice);
    }

    void place(float left, float right, float lowPass, float send) {
        if (placed && left == this.left && right == this.right && lowPass == this.lowPass && send == this.send) return;
        placed = true;
        this.left = left;
        this.right = right;
        this.lowPass = lowPass;
        this.send = send;
        if (started) sink.spatial(voice, left, right, lowPass, send);
    }

    void stop() {
        if (voice != null) sink.stop(voice);
    }

    /** Frames written and not yet played. */
    int queued() {
        return voice == null ? 0 : voice.ring().queued();
    }

    /** Whether the last of the sound is in the ring. */
    boolean complete() {
        return voice != null && voice.ring().ended();
    }

    boolean done() {
        return voice != null && voice.done();
    }

    /** Whether the output has run out of sound since the last {@link #grow}. */
    boolean ranDry() {
        return voice != null && voice.starved() > starved;
    }

    boolean stillDry() {
        return voice != null && voice.starved() == starved;
    }

    /** It ran dry: more is gathered before it starts again. */
    void grow() {
        starved = voice.starved();
        target = Math.min(MOST_TARGET, target * 2);
    }

    /** Frames it wants in hand before it starts. Silence goes only a little past the pictures decoded, so no more of it. */
    int wanted() {
        return decoder == null || soundDone ? FIRST_TARGET : target;
    }

    /** The media time being heard, or while held the last given to the output. */
    double time(boolean holding) {
        return timeline.media(Math.max(0, voice.played() - (holding ? 0 : sink.latency())));
    }

    /**
     * The last {@code out.length} frames heard, both channels as one; zeros where there were none. Any thread, under
     * the player's lock; the ring is read as it is, which the audio thread never waits for.
     */
    void heard(float[] out) {
        Arrays.fill(out, 0);
        if (voice == null || !started) return;
        CgPcmRing ring = voice.ring();
        long end = (long) (Math.max(0, voice.played() - sink.latency()) * RATE);
        float[] data = ring.data();
        int capacity = ring.capacity();
        // What is older than the ring holds has been written over
        long first = Math.max(0, Math.max(end - out.length, written - capacity));
        for (long at = first; at < end; at++) {
            int i = (int) (at % capacity) * channels;
            out[(int) (at - end + out.length)] = 0.5f * (data[i] + data[i + 1]);
        }
    }

    // ── The media thread ─────────────────────────────────────────────────────

    /**
     * Decodes some sound into the ring; false when there is no room or nothing to decode.
     *
     * @param duration the file's, in microseconds, negative where unknown
     */
    boolean pump(long duration, boolean pictures) throws IOException {
        if (stretch == null && player.playbackRate() != 1) {
            stretch = new CgTimeStretch(channels);
            raw = new float[pcm.length];
        }
        CgPcmRing ring = voice.ring();
        if (ring.ended()) return false;
        if (pcmAt < pcmFrames) return write(ring);
        if (lead > 0) return leadIn(ring);
        if (stretch != null && stretched(ring)) return true;
        long end = duration < 0 ? Long.MAX_VALUE : duration * RATE / 1_000_000;
        if (decoder == null || soundDone) return silence(end);
        if (stretch != null && stretch.writable() < raw.length / channels) return false;
        float[] into = stretch == null ? pcm : raw;
        int count = decoder.decode(into);
        if (count > 0) {
            int from = skipped(decoder.time(), count);
            level.process(into, from, count - from, channels, RATE);
            if (stretch == null) {
                pcmFrames = count;
                pcmAt = from;
                write(ring);
            } else {
                stretch.write(raw, from, count - from);
            }
            return true;   // though a seek may have dropped all of it
        }
        if (count < 0) {
            // A track shorter than the pictures goes on as silence
            if (pictures && duration >= 0 && writtenTo() < end) soundDone = true;
            else end(ring);
            return true;
        }
        return feed();
    }

    /** A hop at the current rate, if the stretcher holds enough. */
    private boolean stretched(CgPcmRing ring) {
        double rate;
        synchronized (player) {
            rate = player.playbackRate();
            if (rate != timeline.rate()) timeline.change(written / (double) RATE, rate);
        }
        if (!stretch.hop(pcm, rate)) return false;
        pcmFrames = CgTimeStretch.HOP;
        pcmAt = 0;
        write(ring);
        return true;
    }

    /** No more sound: the ring ends once the stretcher has given up what it holds. */
    private void end(CgPcmRing ring) {
        if (stretch == null) {
            ring.end();
            return;
        }
        stretch.finish();
        if (!stretched(ring)) ring.end();
    }

    /** The media sample written up to. */
    private long writtenTo() {
        synchronized (player) {
            return (long) (timeline.media(written / (double) RATE) * RATE);
        }
    }

    /** Sound before where a seek asked for is decoded and dropped. */
    private int skipped(long time, int frames) {
        if (time == Long.MIN_VALUE || time >= skipBefore) return 0;
        return (int) Math.min(frames, (skipBefore - time) * RATE / 1_000_000);
    }

    private boolean write(CgPcmRing ring) {
        int wrote = 0;
        while (pcmAt < pcmFrames) {
            int n = Math.min(Math.min(pcmFrames - pcmAt, ring.writable()), Math.max(AHEAD, target + AHEAD / 2) - ring.queued());
            if (n <= 0) break;
            System.arraycopy(pcm, pcmAt * channels, ring.data(), ring.writeAt() * channels, n * channels);
            ring.wrote(n);
            pcmAt += n;
            wrote += n;
        }
        written += wrote;
        return wrote > 0;
    }

    /** A file with no sound plays silence, which is its clock; never far ahead of pictures that are being watched. */
    /* The silence ahead of sound asked to be heard later */
    private boolean leadIn(CgPcmRing ring) {
        if (pcmAt >= pcmFrames) {
            pcmFrames = (int) Math.min(lead, pcm.length / channels);
            pcmAt = 0;
            lead -= pcmFrames;
            Arrays.fill(pcm, 0, pcmFrames * channels, 0);
        }
        return write(ring);
    }

    private boolean silence(long end) {
        long at = writtenTo();
        if (at >= end) {
            end(voice.ring());
            return true;
        }
        long limit = Math.min(end, player.silenceLimit());
        float[] into = stretch == null ? pcm : raw;
        int room = stretch == null ? pcm.length / channels : Math.min(raw.length / channels, stretch.writable());
        int quiet = (int) Math.max(0, Math.min(room, limit - at));
        if (quiet == 0) return false;
        Arrays.fill(into, 0, quiet * channels, 0);
        if (stretch != null) {
            stretch.write(raw, 0, quiet);
            return true;
        }
        pcmFrames = quiet;
        pcmAt = 0;
        return write(voice.ring());
    }

    private boolean feed() throws IOException {
        CgDemuxer.Packet packet = held;
        boolean last = false;
        if (packet == null) {
            synchronized (player) {
                packet = player.takeSoundPacket();
                if (packet == null) last = player.atEndOfFile() && !sentEnd;
            }
        }
        if (packet == null) {
            if (!last) return false;
            sentEnd = decoder.send(null);
            return true;
        }
        if (decoder.send(packet)) {
            player.recycle(packet);
            held = null;
        } else {
            held = packet;
        }
        return true;
    }

    // ── Ending ───────────────────────────────────────────────────────────────

    /** Gives back the voice, the decoder and the stretcher; a {@link #restart} with a new decoder takes it up again. */
    void release() {
        stop();
        voice = null;
        started = false;
        stretch = null;
        raw = null;
        close();
    }

    /** Closes the decoder and the packet waiting for it. */
    void close() {
        if (held != null) held.close();
        held = null;
        if (decoder != null) decoder.close();
        decoder = null;
    }
}
