package com.crystalgraphics.media;


import com.crystalgraphics.job.CgJobLoop;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;

import javax.annotation.Nullable;

/**
 * Things to play one after another: the next is opened before it is needed, so it starts on the sample the last one
 * ends on, or fades in over it.
 *
 * <pre>{@code
 * CgMediaQueue queue = new CgMediaQueue(CgMedia::open)
 *         .add("mymod:music/one.ogg").add("mymod:music/two.ogg")
 *         .repeat(CgMediaQueue.Repeat.ALL);
 * queue.onChange(player -> view.show(player));      // each new player, the first included
 * queue.play();
 * // ...
 * queue.next();
 * queue.release();
 * }</pre>
 *
 * <pre>{@code
 * queue.crossfade(4);      // four seconds of both, instead of gapless
 * queue.shuffle(true);     // what is playing stays; the rest in a new order
 * }</pre>
 *
 * <ul>
 *   <li>The players are the queue's: do not release them.</li>
 *   <li>A file that will not play is skipped.</li>
 *   <li>Any thread; {@code onChange} for a move the queue makes itself comes on the thread that created it, which
 *       must drain its {@code CgJobLoop}, as Minecraft's threads do each tick.</li>
 * </ul>
 */
public final class CgMediaQueue {

    public enum Repeat { NONE, ONE, ALL }

    /* How long before the end the next is opened */
    private static final double AHEAD_SECONDS = 10;
    /* A press of previous later than this starts the same one again */
    private static final double RESTART_AFTER = 3;

    private final Function<String, CgMediaPlayer> opener;
    /* Where players are opened and heard from: what the media thread decides is done there */
    private final Executor caller;
    private boolean asked;
    private final Random random;
    private final List<String> items = new ArrayList<>();
    /* The order they play in: places in items */
    private final List<Integer> order = new ArrayList<>();
    private int at = -1;
    private Repeat repeat = Repeat.NONE;
    private boolean shuffled, playing, released;
    private double crossfade;
    private Consumer<CgMediaPlayer> changed = player -> { };
    @Nullable
    private CgMediaPlayer current, ahead;
    private int aheadAt = -1;
    /* The next has been told to start: on the sample, or fading in */
    private boolean handing;
    /* Files in a row that would not play, so that a queue of none but those stops */
    private int failed;

    public CgMediaQueue(Function<String, CgMediaPlayer> opener) {
        this(opener, CgJobLoop.current()::post, new Random());
    }

    CgMediaQueue(Function<String, CgMediaPlayer> opener, Executor caller, Random random) {
        this.opener = opener;
        this.caller = caller;
        this.random = random;
    }

    public synchronized CgMediaQueue add(String url) {
        items.add(url);
        int place = items.size() - 1;
        if (shuffled && at >= 0) order.add(at + 1 + random.nextInt(order.size() - at), place);
        else order.add(place);
        drop();
        return this;
    }

    public synchronized CgMediaQueue clear() {
        drop();
        if (current != null) current.release();
        current = null;
        items.clear();
        order.clear();
        at = -1;
        return this;
    }

    public synchronized List<String> items() {
        return Collections.unmodifiableList(new ArrayList<>(items));
    }

    /** The place in {@link #items} of what is current, or -1. */
    public synchronized int index() {
        return at < 0 ? -1 : order.get(at);
    }

    /** The current one's player, opened if it is not; null with nothing in it. */
    @Nullable
    public synchronized CgMediaPlayer player() {
        if (current == null && !released && !items.isEmpty()) {
            if (at < 0) at = 0;
            take(opener.apply(items.get(order.get(at))));
        }
        return current;
    }

    public synchronized CgMediaQueue onChange(Consumer<CgMediaPlayer> listener) {
        changed = listener;
        if (current != null) listener.accept(current);
        return this;
    }

    public synchronized CgMediaQueue play() {
        playing = true;
        CgMediaPlayer now = player();
        if (now != null) now.play();
        return this;
    }

    public synchronized CgMediaQueue pause() {
        playing = false;
        drop();
        if (current != null) current.pause();
        return this;
    }

    public synchronized Repeat repeat() {
        return repeat;
    }

    public synchronized CgMediaQueue repeat(Repeat how) {
        repeat = how;
        drop();
        if (current != null) current.loop(how == Repeat.ONE);
        return this;
    }

    public synchronized boolean shuffled() {
        return shuffled;
    }

    public synchronized CgMediaQueue shuffle(boolean on) {
        if (shuffled == on) return this;
        shuffled = on;
        int playingNow = index();
        order.clear();
        for (int i = 0; i < items.size(); i++) order.add(i);
        if (on) {
            Collections.shuffle(order, random);
            // What is current leads, so that the rest all still follow it
            if (playingNow >= 0) {
                Collections.swap(order, 0, order.indexOf(playingNow));
                at = 0;
            }
        } else {
            at = playingNow;
        }
        drop();
        return this;
    }

    /** Seconds the end of one and the start of the next are heard together; 0, the default, for gapless. */
    public synchronized CgMediaQueue crossfade(double seconds) {
        crossfade = Math.max(0, Math.min(12, seconds));
        return this;
    }

    public synchronized boolean hasNext() {
        return following() >= 0;
    }

    public synchronized void next() {
        int to = following();
        if (to < 0) return;
        go(to);
    }

    /** The one before, or the same again from its start when well into it. */
    public synchronized void previous() {
        if (current != null && (current.currentTime() > RESTART_AFTER || at <= 0 && repeat != Repeat.ALL)) {
            current.seek(0);
            return;
        }
        if (!order.isEmpty()) go(at <= 0 ? order.size() - 1 : at - 1);
    }

    /** To item {@code index} of {@link #items}. */
    public synchronized void jump(int index) {
        int to = order.indexOf(index);
        if (to >= 0) go(to);
    }

    /** Lets the players go and keeps the place: {@link #player} opens the current one again. */
    public synchronized void unload() {
        drop();
        if (current != null) current.release();
        current = null;
    }

    public synchronized void release() {
        if (released) return;
        released = true;
        drop();
        if (current != null) current.release();
        current = null;
    }

    private void go(int to) {
        CgMediaPlayer next = ahead != null && aheadAt == to ? ahead : null;
        if (next == null) drop();
        CgMediaPlayer old = current;
        // Whether it was going, whoever started it
        boolean on = playing || old != null && (!old.paused() || old.ended());
        ahead = null;
        handing = false;
        at = to;
        take(next != null ? next : opener.apply(items.get(order.get(at))));
        // After the next is told apart from it, so that its going starts nothing twice
        if (old != null) old.release();
        if (on) current.play();
    }

    private void take(CgMediaPlayer player) {
        current = player;
        player.fade(1);
        player.loop(repeat == Repeat.ONE);
        player.eachUpdate(() -> tick(player));
        changed.accept(player);
    }

    /* Where what follows is in the order, or -1 where nothing does */
    private int following() {
        if (at + 1 < order.size()) return at + 1;
        return repeat == Repeat.ALL && !order.isEmpty() ? 0 : -1;
    }

    /* Gives up what was opened ahead: the order or the intent changed */
    private void drop() {
        if (ahead != null) ahead.release();
        ahead = null;
        aheadAt = -1;
        handing = false;
        if (current != null) current.fade(1);
    }

    /* The media thread's, after each pass over the current player: only what cannot wait for the owner's thread */
    private synchronized void tick(CgMediaPlayer of) {
        if (released || of != current) return;
        int to = following();
        if (of.error() != null) {
            if (to >= 0 && to != at && failed < items.size()) ask(of, () -> {
                failed++;
                go(following());
            });
            return;
        }
        if (of.currentTime() > 0) failed = 0;
        if (of.ended()) {
            if (to >= 0) ask(of, () -> go(following()));
            else playing = false;
            return;
        }
        if (of.paused() || repeat == Repeat.ONE) return;
        double left = of.remaining();
        if (to < 0 || to == at || Double.isNaN(left) || left > AHEAD_SECONDS + crossfade) return;
        if (ahead == null) {
            ask(of, this::openAhead);
            return;
        }
        if (crossfade > 0) {
            if (left > crossfade) return;
            if (!handing) {
                handing = true;
                ahead.play();
            }
            // Equal power, so the two together are as loud as either
            double through = Math.max(0, Math.min(1, 1 - left / crossfade));
            of.fade((float) Math.cos(through * Math.PI / 2));
            ahead.fade((float) Math.sin(through * Math.PI / 2));
        } else {
            // Something else moved the first back: what was to follow waits again
            if (handing && ahead.paused()) handing = false;
            if (!handing && of.soundComplete()) handing = ahead.startAfter(of);
        }
    }

    /* On the owner's thread, once, and only if {@code of} is still what plays */
    private void ask(CgMediaPlayer of, Runnable then) {
        if (asked) return;
        asked = true;
        caller.execute(() -> {
            synchronized (this) {
                asked = false;
                if (!released && of == current) then.run();
            }
        });
    }

    private void openAhead() {
        int to = following();
        if (ahead != null || to < 0 || to == at) return;
        ahead = opener.apply(items.get(order.get(to)));
        aheadAt = to;
        ahead.fade(crossfade > 0 ? 0 : 1);
    }
}
