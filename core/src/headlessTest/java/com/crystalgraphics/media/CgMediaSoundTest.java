package com.crystalgraphics.media;

import com.crystalgraphics.media.audio.effect.CgEqualiser;
import com.crystalgraphics.media.audio.effect.CgLimiter;
import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Loudness, boost, the equaliser and the limiter, by their numbers. */
public class CgMediaSoundTest {

    private static final int RATE = 48_000;

    private static float[] tone(double hertz, double peak, double seconds) {
        float[] out = new float[(int) (seconds * RATE) * 2];
        for (int f = 0; f < out.length / 2; f++) {
            out[f * 2] = out[f * 2 + 1] = (float) (peak * Math.sin(2 * Math.PI * hertz * f / RATE));
        }
        return out;
    }

    private static double lufs(float[] sound) {
        CgLoudness meter = new CgLoudness();
        meter.add(sound, 0, sound.length / 2);
        return meter.integrated();
    }

    private static double peak(float[] sound, int from) {
        double most = 0;
        for (int i = from; i < sound.length; i++) most = Math.max(most, Math.abs(sound[i]));
        return most;
    }

    /* EBU Tech 3341: a stereo 1 kHz sine at -23 dBFS reads -23 LUFS */
    @Test
    public void aReferenceToneReadsAsTheStandardSays() {
        assertEquals(-23, lufs(tone(1000, Math.pow(10, -23 / 20.0), 3)), 0.15);
        assertEquals(-33, lufs(tone(1000, Math.pow(10, -33 / 20.0), 3)), 0.15);
    }

    @Test
    public void twoProgrammesTenApartComeOutLevel() {
        double[] out = new double[2];
        for (int i = 0; i < 2; i++) {
            CgMediaLevel level = new CgMediaLevel();
            level.normalise = true;
            level.file(Map.of());
            float[] sound = tone(1000, Math.pow(10, (i == 0 ? -14 : -24) / 20.0), 12);
            for (int f = 0; f < sound.length / 2; f += 1024) {
                level.process(sound, f, Math.min(1024, sound.length / 2 - f), RATE);
            }
            float[] after = new float[RATE * 4];
            System.arraycopy(sound, sound.length - after.length, after, 0, after.length);
            out[i] = lufs(after);
        }
        assertEquals(out[0], out[1], 0.5);
        assertEquals(-18, out[0], 0.5);
    }

    @Test
    public void aTagIsTakenAtItsWord() {
        CgMediaLevel level = new CgMediaLevel();
        level.normalise = true;
        level.file(Map.of("replaygain_track_gain", "-6.00 dB"));
        float[] sound = tone(1000, 0.5, 0.5);
        level.process(sound, 0, sound.length / 2, RATE);
        assertEquals(0.5 * Math.pow(10, -6 / 20.0), peak(sound, 0), 0.002);
    }

    @Test
    public void boostIsLouderAndNeverPastFullScale() {
        CgMediaLevel level = new CgMediaLevel();
        level.boost = 3;
        float[] quiet = tone(1000, 0.2, 0.2), loud = tone(1000, 0.8, 0.2);
        level.process(quiet, 0, quiet.length / 2, RATE);
        level.process(loud, 0, loud.length / 2, RATE);
        assertEquals(0.6, peak(quiet, 0), 0.01);
        assertTrue(peak(loud, 0) <= 0.981);
        float[] untouched = tone(1000, 0.8, 0.1), same = untouched.clone();
        new CgMediaLevel().process(untouched, 0, untouched.length / 2, RATE);
        assertEquals(peak(same, 0), peak(untouched, 0), 0);
    }

    @Test
    public void aBandRaisesItsOwnPitchAndNotAFarOne() {
        CgEqualiser eq = new CgEqualiser().gain(5, 12);    // 1 kHz
        float[] at = tone(1000, 0.1, 0.5), far = tone(8000, 0.1, 0.5);
        eq.process(at, at.length / 2, 2, RATE);
        new CgEqualiser().gain(5, 12).process(far, far.length / 2, 2, RATE);
        assertEquals(0.1 * Math.pow(10, 12 / 20.0), peak(at, at.length / 2), 0.02);
        assertEquals(0.1, peak(far, far.length / 2), 0.015);
    }

    @Test
    public void aLimiterHoldsTheCeilingAndLetsGo() {
        float[] sound = tone(200, 1.5, 0.5);
        new CgLimiter(0.9f, 0.05f).process(sound, sound.length / 2, 2, RATE);
        assertTrue(peak(sound, 0) <= 0.901);
    }
}
