package com.crystalgraphics.media.audio;

import com.crystalgraphics.media.audio.sound.CgSoundMix;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

import javax.annotation.Nullable;

/**
 * The sounds and mixes one thing started, ended with it: an application, a screen, a minigame.
 *
 * <p>{@link CgSounds} gives what it plays to the owner that is {@link #current()}. A UI toolkit says which that is while
 * an application's code runs, so an application does nothing: its loops, its music and its pushed mixes stop when it
 * closes or crashes.</p>
 *
 * <pre>{@code
 * // an owner of your own
 * CgSoundOwner owner = new CgSoundOwner();
 * try (CgSoundOwner.Running ignored = owner.makeCurrent()) {
 *     CgSounds.loop(HUM, CgSoundClass.AMBIENT, 0.6f);
 * }
 * owner.close();                                    // the hum stops
 *
 * // work on another thread, kept with its application
 * CgSoundOwner mine = CgSoundOwner.current();       // taken while the application's code runs
 * CgJob.executor(CgJobLane.LATENCY).execute(() -> {
 *     try (CgSoundOwner.Running ignored = mine.makeCurrent()) {
 *         CgSounds.play2D("mymod:sounds/done.ogg", CgSoundClass.SFX, 1f, 1f);
 *     }
 * });
 * }</pre>
 *
 * <ul>
 *   <li>A one-shot sound in {@link com.crystalgraphics.media.audio.sound.CgSoundClass#UI} is not held: the click of the
 *       button that closes an application is heard out.</li>
 *   <li>What is played on {@link CgSounds#engine()} itself is nobody's.</li>
 *   <li>A closed owner stops whatever is still given to it.</li>
 * </ul>
 */
public final class CgSoundOwner {

    private static volatile Supplier<CgSoundOwner> running = () -> null;
    private static final ThreadLocal<CgSoundOwner> CARRIED = new ThreadLocal<>();

    private long[] ids = new long[4];
    private int count;
    private final List<CgSoundMix> mixes = new ArrayList<>(0);
    private boolean closed;

    /**
     * Says whose code is running when no owner was made current: for a UI toolkit, once.
     *
     * <pre>{@code
     * CgSoundOwner.resolveWith(() -> { Screen open = Screen.running(); return open == null ? null : open.sounds(); });
     * }</pre>
     */
    public static void resolveWith(Supplier<CgSoundOwner> resolver) {
        running = resolver;
    }

    /** Whose a sound played now would be; null for nobody's. */
    @Nullable
    public static CgSoundOwner current() {
        CgSoundOwner carried = CARRIED.get();
        return carried != null ? carried : running.get();
    }

    /** A scope in which an owner is {@link #current()}; closing restores the one before. */
    public interface Running extends AutoCloseable {
        @Override
        void close();
    }

    public Running makeCurrent() {
        CgSoundOwner before = CARRIED.get();
        CARRIED.set(this);
        return () -> {
            if (before == null) CARRIED.remove();
            else CARRIED.set(before);
        };
    }

    /** Takes the sound of {@code id}, which {@link CgSounds} does itself; nothing for 0. */
    public synchronized void adopt(long id) {
        if (id == 0L) return;
        if (closed) {
            CgSounds.stop(id);
            return;
        }
        if (count == ids.length) {
            forgetEnded();
            if (count > ids.length / 2) ids = Arrays.copyOf(ids, ids.length * 2);
        }
        ids[count++] = id;
    }

    synchronized void adopt(CgSoundMix mix) {
        if (closed) CgSounds.pop(mix);
        else if (!mixes.contains(mix)) mixes.add(mix);
    }

    synchronized void popped(CgSoundMix mix) {
        mixes.remove(mix);
    }

    /** Stops every sound held and pops every mix. Any thread. */
    public synchronized void stopAll() {
        for (int i = 0; i < count; i++) CgSounds.stop(ids[i]);
        count = 0;
        for (CgSoundMix mix : new ArrayList<>(mixes)) CgSounds.pop(mix);
        mixes.clear();
    }

    /** {@link #stopAll}, and whatever is given to it from now on is stopped at once. Any thread. */
    public synchronized void close() {
        closed = true;
        stopAll();
    }

    private void forgetEnded() {
        CgAudioEngine audio = CgSounds.engine();
        int kept = 0;
        for (int i = 0; i < count; i++) {
            if (audio != null && audio.activeSounds().playing(ids[i])) ids[kept++] = ids[i];
        }
        count = kept;
    }
}
