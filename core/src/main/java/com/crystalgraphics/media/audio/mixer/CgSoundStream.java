package com.crystalgraphics.media.audio.mixer;

import com.crystalgraphics.media.audio.sound.CgSound;
import com.crystalgraphics.platform.audio.CgAudioDecoder;

/**
 * A streamed sound playing: a {@link CgPcmVoice} whose ring the engine's decode thread keeps ahead of it. Unreal's
 * real-time source: buffers decoded on an audio task while the voice plays the ones before, never on the game thread.
 *
 * <pre>{@code
 * long id = audio.play(sounds.load("mymod:sounds/theme.ogg", true), CgSoundClass.MUSIC, 1f);
 * CgSoundStream theme = (CgSoundStream) audio.activeSounds().voice(id);   // after the next frame
 * }</pre>
 *
 * <ul>
 *   <li>Its first quarter second is decoded as it is made, on the caller's thread, so it starts on its sample.</li>
 *   <li>Looping, the decode thread seeks it back to its start at its end.</li>
 * </ul>
 */
public final class CgSoundStream extends CgPcmVoice {

    /** The ring's length, in seconds of the sound. */
    static final double RING_SECONDS = 1.0;
    /** Decoded as it is made: what plays while the decode thread takes over. */
    private static final double PRIME_SECONDS = 0.25;

    private final CgAudioDecoder.Stream decoder;
    private final boolean loop;

    public CgSoundStream(CgSound sound, CgAudioDecoder decoder, int outputRate, float pitch, boolean loop, double offset) {
        this(open(sound, decoder), outputRate, pitch, loop, offset);
    }

    private CgSoundStream(CgAudioDecoder.Stream decoder, int outputRate, float pitch, boolean loop, double offset) {
        super(new CgPcmRing(decoder.channels(), (int) (RING_SECONDS * decoder.sampleRate())), decoder.sampleRate(),
                outputRate, pitch);
        this.decoder = decoder;
        this.loop = loop;
        if (offset > 0) decoder.seek((long) (offset * decoder.sampleRate()));
        fill((int) (PRIME_SECONDS * decoder.sampleRate()));
    }

    private static CgAudioDecoder.Stream open(CgSound sound, CgAudioDecoder decoder) {
        CgAudioDecoder.Stream stream = decoder.open(sound.ogg().duplicate());
        if (stream == null) throw new IllegalStateException(sound + ": its bytes no longer decode");
        return stream;
    }

    /** The decode thread's: decodes into the ring as far as the voice allows, at most {@code limit} frames. */
    public void fill(int limit) {
        CgPcmRing ring = ring();
        if (ring.ended() || done()) return;
        int want = Math.min(ring.space(), limit);
        while (want > 0) {
            int n = decoder.read(ring.data(), ring.writeAt(), Math.min(want, ring.writable()));
            if (n <= 0) {
                if (!loop) {
                    ring.end();
                    return;
                }
                decoder.seek(0);
                continue;
            }
            ring.wrote(n);
            want -= n;
        }
    }

    /** Whether the decode thread should come back to it. */
    public boolean needs() {
        return !ring().ended() && !done() && ring().queued() < ring().capacity() / 2;
    }

    /** Decodes no more: the voice plays out what its ring holds, then ends. */
    public void stopDecoding() {
        ring().end();
    }

    public void close() {
        decoder.close();
    }
}
