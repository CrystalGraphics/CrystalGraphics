package com.crystalgraphics.media.audio;

import com.crystalgraphics.frame.CgWorld;
import com.crystalgraphics.media.audio.sound.CgSound;
import com.crystalgraphics.media.audio.sound.CgSoundClass;
import com.crystalgraphics.platform.audio.CgAudioStream;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** An owner's sounds end with it; an interface's one-shot is nobody's. */
public class CgSoundOwnerTest {

    private static final CgSound SECOND = new CgSound("test:second", 1, 48000, 48000, new short[48000], null);

    private static CgAudioEngine audio;

    @BeforeClass
    public static void engine() {
        audio = CgWorld.client().add(new CgAudioEngine(format -> new CgAudioStream() {
            @Override public int free() { return 0; }
            @Override public boolean write(float[] interleaved) { return true; }
            @Override public int underruns() { return 0; }
            @Override public double latency() { return 0; }
            @Override public void close() { }
        }));
    }

    @AfterClass
    public static void closed() {
        CgWorld.client().close();
    }

    private boolean playing(long id) {
        CgWorld.client().frame(null);
        return audio.activeSounds().playing(id);
    }

    @Test
    public void closingStopsWhatWasPlayedUnderIt() {
        CgSoundOwner owner = new CgSoundOwner();
        long loop, effect, click;
        try (CgSoundOwner.Running ignored = owner.makeCurrent()) {
            loop = CgSounds.loop(SECOND, CgSoundClass.AMBIENT, 1f);
            effect = CgSounds.play(SECOND, CgSoundClass.SFX, 1f);
            click = CgSounds.play(SECOND, CgSoundClass.UI, 1f);
        }
        long nobodys = CgSounds.loop(SECOND, CgSoundClass.AMBIENT, 1f);
        assertTrue(playing(loop) && playing(effect) && playing(click) && playing(nobodys));

        owner.close();
        assertFalse(playing(loop));
        assertFalse(playing(effect));
        assertTrue("the click is heard out", playing(click));
        assertTrue("not its own", playing(nobodys));

        try (CgSoundOwner.Running ignored = owner.makeCurrent()) {
            assertFalse("a closed owner keeps nothing playing", playing(CgSounds.loop(SECOND, CgSoundClass.SFX, 1f)));
        }
    }

    @Test
    public void manyShortSoundsAreForgottenAsTheyEnd() {
        CgSoundOwner owner = new CgSoundOwner();
        try (CgSoundOwner.Running ignored = owner.makeCurrent()) {
            for (int i = 0; i < 200; i++) CgSounds.stop(CgSounds.play(SECOND, CgSoundClass.SFX, 1f));
        }
        long last;
        try (CgSoundOwner.Running ignored = owner.makeCurrent()) {
            last = CgSounds.loop(SECOND, CgSoundClass.MUSIC, 1f);
        }
        assertTrue(playing(last));
        owner.stopAll();
        assertEquals(false, playing(last));
    }
}
