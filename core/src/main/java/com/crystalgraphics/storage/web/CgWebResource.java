package com.crystalgraphics.storage.web;

import com.crystalgraphics.job.CgJobLoop;
import com.crystalgraphics.job.progress.CgProgressState;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * One file being used: its bytes once fetched, and word of newer ones. Made by {@code CgWeb.fetch(...).start()};
 * {@link #release} it when done.
 *
 * <pre>{@code
 * CgWebResource banner = CgWeb.fetch("https://example.com/banner.webp").start();
 * banner.whenReady(bytes -> show(bytes))
 *       .onChange(bytes -> show(bytes))          // the site published a new one
 *       .onFailure(why -> label.setText(why));
 * ...
 * banner.release();
 * }</pre>
 *
 * <ul>
 *   <li>Listeners run on the thread that started the fetch, at its next job drain, never inside the call that adds
 *       them. A fetch started on a job worker has no drain: its listeners run on whichever thread has the news.
 *       Any other thread of yours must drain ({@code CgJob.drain()}) or it hears nothing.</li>
 *   <li>{@link #bytes} is shared with the cache and other users: never write to it.</li>
 *   <li>A resource never released keeps its bytes in memory.</li>
 * </ul>
 */
public final class CgWebResource {

    public enum State {
        LOADING, READY, FAILED
    }

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    private final CgWebScheduler scheduler;
    final CgWebScheduler.Slot slot;
    volatile CgWeb.Priority priority;
    /** Null for one started on a worker. */
    @Nullable
    private final CgJobLoop loop;
    private final List<Listener> listeners = new ArrayList<>();
    private volatile boolean released;

    private static final int READY = 0, CHANGE = 1, FAILURE = 2;

    private static final class Listener {
        final int kind;
        final Consumer<Object> call;
        /** The version last told of. */
        int seen;

        @SuppressWarnings("unchecked")
        Listener(int kind, Consumer<?> call, int seen) {
            this.kind = kind;
            this.call = (Consumer<Object>) call;
            this.seen = seen;
        }
    }

    CgWebResource(CgWebScheduler scheduler, CgWebScheduler.Slot slot, @Nullable CgJobLoop loop,
                  CgWeb.Priority priority) {
        this.scheduler = scheduler;
        this.slot = slot;
        this.loop = loop;
        this.priority = priority;
    }

    /** The URL asked for, as the cache keys it. */
    public String url() {
        return slot.url;
    }

    public State state() {
        return slot.now().state();
    }

    /** The body once {@link State#READY}, else null. */
    @Nullable
    public byte[] bytes() {
        return slot.now().bytes();
    }

    /** 1 for the first bytes, higher each time newer ones arrive; 0 before any. */
    public int version() {
        return slot.now().version();
    }

    /** Why it {@link State#FAILED}, in words, else null. */
    @Nullable
    public String failure() {
        return slot.now().failure();
    }

    /**
     * How much of the body has arrived, or null before any has, and for a file the cache answers. Any thread, and a
     * frame may ask.
     *
     * <pre>{@code
     * CgProgressState now = picture.progress();
     * if (picture.state() == CgWebResource.State.LOADING && now != null) {
     *     bar.set(now.fraction());          // negative where the server gives no length
     *     label.set(now.summary());         // "1.2 MB of 4.8 MB · 3s left"
     * }
     * }</pre>
     *
     * A newer version checked behind a held one reports here too, while the state stays {@code READY}.
     */
    @Nullable
    public CgProgressState progress() {
        return slot.progress.state();
    }

    /** The server's {@code Content-Type}, or the {@code data:} URL's, or null. */
    @Nullable
    public String mimeType() {
        return slot.now().mimeType();
    }

    /** The URL that answered, after redirects: what a style sheet's relative links resolve against. */
    public String answeredBy() {
        String answered = slot.now().answeredBy();
        return answered == null ? slot.url : answered;
    }

    /**
     * Makes it more urgent, such as a picture laid out and now drawn; never less.
     *
     * <pre>{@code
     * CgWebResource art = CgWeb.fetch(url).priority(CgWeb.Priority.SOON).start();
     * art.raise(CgWeb.Priority.VISIBLE);               // it is on screen now
     * }</pre>
     */
    public CgWebResource raise(CgWeb.Priority wanted) {
        if (wanted.ordinal() < priority.ordinal()) priority = wanted;
        return this;
    }

    /** Records a picture's size against its URL, so {@link CgWeb#cachedPicture} answers it before its bytes are read. */
    public void picture(int width, int height, int frames) {
        if (!released) scheduler.picture(this, width, height, frames);
    }

    /** Runs once, with the first bytes. */
    public CgWebResource whenReady(Consumer<byte[]> ready) {
        return listen(READY, ready, 0);
    }

    /**
     * Runs with every version newer than the one there is now; added before any has arrived, with every one after the
     * first, which {@link #whenReady} is for.
     */
    public CgWebResource onChange(Consumer<byte[]> changed) {
        return listen(CHANGE, changed, Math.max(1, version()));
    }

    /** Runs when it fails, with why. */
    public CgWebResource onFailure(Consumer<String> failed) {
        return listen(FAILURE, failed, 0);
    }

    private CgWebResource listen(int kind, Consumer<?> call, int seen) {
        synchronized (this) {
            if (released) return this;
            listeners.add(new Listener(kind, call, seen));
        }
        if (state() != State.LOADING) signal();
        return this;
    }

    /** Nobody here wants it any more: no listener runs again, and a fetch nobody else waits on stops. */
    public void release() {
        synchronized (this) {
            if (released) return;
            released = true;
            listeners.clear();
        }
        scheduler.released(this);
    }

    /** There is news: tell the listeners on their thread. */
    void signal() {
        if (loop == null) deliver();
        else loop.post(this::deliver);
    }

    private void deliver() {
        CgWebScheduler.News news = slot.now();
        List<Runnable> calls = new ArrayList<>();
        synchronized (this) {
            for (int i = 0; i < listeners.size(); i++) {
                Listener each = listeners.get(i);
                if (each.kind == FAILURE) {
                    if (news.state() != State.FAILED) continue;
                    listeners.remove(i--);
                    calls.add(() -> each.call.accept(news.failure()));
                } else if (news.state() == State.READY && news.version() > each.seen) {
                    each.seen = news.version();
                    if (each.kind == READY) listeners.remove(i--);
                    calls.add(() -> each.call.accept(news.bytes()));
                }
            }
        }
        // A listener may release this: no later one runs then
        for (Runnable call : calls) {
            if (released) return;
            try {
                call.run();
            } catch (RuntimeException e) {
                LOG.error("A listener for {} failed", url(), e);
            }
        }
    }
}
