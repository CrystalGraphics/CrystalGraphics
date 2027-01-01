package com.crystalgraphics.media;

import com.crystalgraphics.media.audio.CgSounds;
import com.crystalgraphics.media.audio.sound.CgSoundMix;
import com.crystalgraphics.job.CgHostThread;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

import javax.annotation.Nullable;

/**
 * Everything one application plays: its players, its sounds and its pushed mixes, with one mute and volume over them,
 * and ended with it.
 *
 * <p>{@link CgMedia#open} and {@link CgSounds} give what they make to the host that is {@link #current()}. A UI toolkit
 * says which that is while an application's code runs, so an application does nothing: what it plays stops when it
 * closes or crashes.</p>
 *
 * <pre>{@code
 * // what a task bar asks and does
 * if (host.audible()) showSpeaker(host.muted());
 * speaker.onPressed(() -> host.muted(!host.muted()));
 *
 * // a host of your own
 * CgMediaHost host = new CgMediaHost();
 * try (CgMediaHost.Running ignored = host.makeCurrent()) {
 *     CgSounds.loop(HUM, CgSoundClass.AMBIENT, 0.6f);
 *     CgMedia.open("mymod:videos/intro.mp4").play();
 * }
 * host.close();                                     // both stop, and the player is released
 *
 * // work on another thread, kept with its application
 * CgMediaHost mine = CgMediaHost.current();         // taken while the application's code runs
 * CgJob.executor(CgJobLane.LATENCY).execute(() -> {
 *     try (CgMediaHost.Running ignored = mine.makeCurrent()) {
 *         CgSounds.play2D("mymod:sounds/done.ogg", CgSoundClass.SFX, 1f, 1f);
 *     }
 * });
 * }</pre>
 *
 * <ul>
 *   <li>Safe from any thread.</li>
 *   <li>Its mute and volume are over each player's and sound's own, which it never changes.</li>
 *   <li>A one-shot in {@link com.crystalgraphics.media.audio.sound.CgSoundClass#UI} is not held: the click of the button
 *       that closes an application is heard out.</li>
 *   <li>What is played on {@link CgSounds#engine()} itself is nobody's.</li>
 *   <li>A closed host stops or releases whatever is still given to it.</li>
 * </ul>
 */
public final class CgMediaHost {

    private static volatile Supplier<CgMediaHost> running = () -> null;
    private static final ThreadLocal<CgMediaHost> CARRIED = new ThreadLocal<>();

    private final List<CgMediaPlayer> players = new ArrayList<>(0);
    private long[] sounds = new long[4];
    private int soundCount;
    private final List<CgSoundMix> mixes = new ArrayList<>(0);
    private boolean closed, muted;
    private float volume = 1;
    /* What every gain under it is multiplied by: read by players under their own lock, so not behind this one */
    private volatile float level = 1;

    /**
     * Says whose code is running when no host was made current: for a UI toolkit, once.
     *
     * <pre>{@code
     * CgMediaHost.resolveWith(() -> { Screen open = Screen.running(); return open == null ? null : open.media(); });
     * }</pre>
     */
    public static void resolveWith(Supplier<CgMediaHost> resolver) {
        running = resolver;
    }

    /** Whose something played now would be; null for nobody's. */
    @Nullable
    public static CgMediaHost current() {
        CgMediaHost carried = CARRIED.get();
        return carried != null ? carried : running.get();
    }

    /** A scope in which a host is {@link #current()}; closing restores the one before. */
    public interface Running extends AutoCloseable {
        @Override
        void close();
    }

    public Running makeCurrent() {
        CgMediaHost before = CARRIED.get();
        CARRIED.set(this);
        return () -> {
            if (before == null) CARRIED.remove();
            else CARRIED.set(before);
        };
    }

    // ── What it holds ───────────────────────────────────────────────────────────────────────────

    /** Takes a player, moving it from the host that had it. {@link CgMedia#open} does this itself. */
    public void adopt(CgMediaPlayer player) {
        CgMediaHost before = player.host();
        if (before == this) return;
        if (before != null) before.forget(player);
        synchronized (this) {
            if (!closed) {
                players.add(player);
                player.host(this);
                return;
            }
        }
        player.release();
    }

    /** A released player's. */
    synchronized void forget(CgMediaPlayer player) {
        players.remove(player);
    }

    /** Takes the sound of {@code id}, which {@link CgSounds} does itself; nothing for 0. */
    public synchronized void adopt(long id) {
        if (id == 0L) return;
        if (closed) {
            CgSounds.stop(id);
            return;
        }
        if (soundCount == sounds.length) {
            forgetEnded();
            if (soundCount > sounds.length / 2) sounds = Arrays.copyOf(sounds, sounds.length * 2);
        }
        sounds[soundCount++] = id;
        if (level != 1) scale(id, level);
    }

    /** Takes a pushed mix, which {@link CgSounds#push} does itself. */
    public synchronized void adopt(CgSoundMix mix) {
        if (closed) CgSounds.pop(mix);
        else if (!mixes.contains(mix)) mixes.add(mix);
    }

    /** A mix popped before the host ended it. */
    public synchronized void popped(CgSoundMix mix) {
        mixes.remove(mix);
    }

    // ── Over all of it ──────────────────────────────────────────────────────────────────────────

    public synchronized boolean muted() {
        return muted;
    }

    /** Silences everything it holds and will be given, which plays on unheard. */
    public synchronized void muted(boolean on) {
        muted = on;
        relevel();
    }

    public synchronized float volume() {
        return volume;
    }

    /** 0 to 1, over each player's and sound's own. */
    public synchronized void volume(float to) {
        volume = Math.max(0, Math.min(1, to));
        relevel();
    }

    float level() {
        return level;
    }

    private void relevel() {
        level = muted ? 0 : volume;
        // A player takes it up at the media thread's next step
        for (CgMediaPlayer player : players) player.wake();
        for (int i = 0; i < soundCount; i++) scale(sounds[i], level);
    }

    private static void scale(long id, float by) {
        CgHostThread.CLIENT.run(() -> {
            if (CgSounds.engine() != null) CgSounds.engine().activeSounds().scale(id, by);
        });
    }

    /**
     * Whether it is making sound, or would be but for being {@link #muted}: a player with sound playing unmuted, or a
     * sound held that has not ended. Ask a few times a second for a speaker mark.
     */
    public synchronized boolean audible() {
        for (CgMediaPlayer player : players) {
            if (player.audible()) return true;
        }
        if (soundCount == 0) return false;
        forgetEnded();
        return soundCount > 0;
    }

    // ── Ending ──────────────────────────────────────────────────────────────────────────────────

    /** Releases every player, stops every sound held and pops every mix. */
    public void stopAll() {
        List<CgMediaPlayer> ending;
        synchronized (this) {
            ending = new ArrayList<>(players);
            players.clear();
            for (int i = 0; i < soundCount; i++) CgSounds.stop(sounds[i]);
            soundCount = 0;
            for (CgSoundMix mix : new ArrayList<>(mixes)) CgSounds.pop(mix);
            mixes.clear();
        }
        for (CgMediaPlayer player : ending) player.release();
    }

    /** {@link #stopAll}, and whatever is given to it from now on ends at once. */
    public void close() {
        synchronized (this) {
            closed = true;
        }
        stopAll();
    }

    private void forgetEnded() {
        int kept = 0;
        for (int i = 0; i < soundCount; i++) {
            if (CgSounds.engine() != null && CgSounds.engine().activeSounds().playing(sounds[i])) sounds[kept++] = sounds[i];
        }
        soundCount = kept;
    }
}
