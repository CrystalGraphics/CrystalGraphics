package com.crystalgraphics.media.image;

import com.crystalgraphics.media.image.frames.CgImagePlayback;
import com.crystalgraphics.media.image.frames.CgImageTimeline;
import com.crystalgraphics.storage.web.CgWeb;
import com.crystalgraphics.storage.web.CgWebResource;
import com.crystalgraphics.storage.web.CgWebUrl;
import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgImageCaps;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageInfo;
import com.crystalgraphics.mc.CgAssetReloader;
import com.crystalgraphics.mc.CgReloadable;
import com.crystalgraphics.storage.web.CgDataUrl;
import com.crystalgraphics.util.io.CgIO;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

/** One file, whatever sizes it is decoded at: its header, its handles and how many hold it. */
public final class CgImageSource implements CgReloadable {

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    /** What it was asked as: a path, a data: URL, or the name given with its bytes. */
    final String path;
    /** What errors and logs call it: {@link #path}, a data: URL shortened. */
    public final String name;
    @Nullable
    private final byte[] given;
    /** Under {@link CgImages}' lock. */
    int refs;
    public volatile boolean disposed;
    @Nullable
    volatile CgImageInfo info;
    /** When each of an animation's frames shows, whatever size it is drawn at; null for a still and until known. */
    @Nullable
    volatile CgImageTimeline timeline;
    @Nullable
    volatile String error;
    private boolean headerAsked;

    /** How long a drawn web picture goes before it is asked for again: sooner once it has failed. */
    static volatile long recheckNanos = TimeUnit.MINUTES.toNanos(5), retryNanos = TimeUnit.SECONDS.toNanos(30);

    /** When the web was last asked. */
    private volatile long askedAt;

    /** An http(s) path: its bytes come from {@link CgWeb}, and may be replaced by newer ones. */
    private final boolean web;
    /** Under this object's lock. */
    @Nullable
    private volatile CgWebResource resource;
    private boolean fetchStarted;
    private CgWeb.Priority priority = CgWeb.Priority.PREFETCH;
    /** The web's bytes once here. */
    @Nullable
    private volatile byte[] fetched;

    final CgImagePlayback playback = new CgImagePlayback();
    private final CgImage full = new CgImage(this, CgImage.FULL);
    /** By bucket, made when first asked for; under this object's lock for writes. */
    private final CgImage[] buckets = new CgImage[CgImage.BUCKETS];

    CgImageSource(String path) {
        this.path = path;
        this.name = CgDataUrl.is(path) ? CgDataUrl.describe(path) : path;
        this.given = null;
        this.web = CgWebUrl.is(path);
    }

    CgImageSource(String name, byte[] file) {
        this.path = name;
        this.name = name;
        this.given = file;
        this.web = false;
    }

    boolean remote() {
        return web;
    }

    CgImage full() {
        return full;
    }

    CgImage bucket(int bucket) {
        CgImage image = buckets[bucket];
        if (image != null) return image;
        synchronized (this) {
            if (buckets[bucket] == null) buckets[bucket] = new CgImage(this, bucket);
            return buckets[bucket];
        }
    }

    /* The decoded size nearest bucket, but not itself: larger ones first, then the file's own, then smaller */
    @Nullable
    CgImage loadedNear(int bucket) {
        boolean whole = bucket == CgImage.FULL;
        for (int i = whole ? CgImage.BUCKETS : bucket + 1; i < CgImage.BUCKETS; i++) {
            CgImage at = buckets[i];
            if (at != null && at.loaded()) return at;
        }
        if (!whole && full.loaded()) return full;
        for (int i = (whole ? CgImage.BUCKETS : bucket) - 1; i >= 0; i--) {
            CgImage at = buckets[i];
            if (at != null && at.loaded()) return at;
        }
        return null;
    }

    public CgDecodeRequest request() {
        return CgDecodeRequest.of(name).caps(CgImageCaps.forPath(path)).cancelled(() -> disposed);
    }

    /** The file's bytes, recorded for reload. */
    byte[] read() throws IOException {
        if (given != null) return given;
        if (web) {
            byte[] bytes = fetched;
            if (bytes == null) throw new IOException("not fetched yet");
            return bytes;
        }
        try (CgIO.Reads reads = CgIO.recordReads()) {
            byte[] file = CgImages.read(path);
            CgAssetReloader.track(this, reads.paths());
            return file;
        }
    }

    /** Whether its bytes are still to come from the web: what asks for them calls {@link #fetch}. */
    boolean pending() {
        return web && fetched == null;
    }

    /** Asks the web for it, or makes the asking more urgent. */
    synchronized void fetch(CgWeb.Priority wanted) {
        if (disposed || !pending()) return;
        if (wanted.ordinal() < priority.ordinal()) priority = wanted;
        if (resource != null) {
            resource.raise(priority);
            return;
        }
        if (fetchStarted) return;
        fetchStarted = true;
        askedAt = System.nanoTime();
        // From a worker, so its news arrives with no thread's job loop to drain
        CgImages.workers.execute(this::start);
    }

    /**
     * A draw asks about it: a web picture held for long is asked for again, since what holds it may never let go.
     */
    void used() {
        if (!web || resource == null) return;
        if (System.nanoTime() - askedAt < (error != null ? retryNanos : recheckNanos)) return;
        recheck();
    }

    /** Someone else asks for a web picture already held: asked again, which revalidates a stale one, as a page does. */
    synchronized void recheck() {
        // Not asked yet, or being asked: that fetch is as new as any
        if (!web || disposed || resource == null || resource.state() == CgWebResource.State.LOADING) return;
        askedAt = System.nanoTime();
        CgImages.workers.execute(this::start);
    }

    private void start() {
        CgWeb.Priority wanted;
        synchronized (this) {
            if (disposed) return;
            wanted = priority;
        }
        CgWebResource started = CgWeb.fetch(path).priority(wanted).start();
        CgWebResource old;
        synchronized (this) {
            if (disposed) {
                started.release();
                return;
            }
            old = resource;
            resource = started;
            started.raise(priority);
        }
        // Outside the lock: a listener may be told here and now
        started.onChange(this::arrived).whenReady(this::arrived).onFailure(why -> {
            if (fetched == null) fail(new IOException(why));
        });
        // After the new one holds the slot, so it keeps what it has
        if (old != null) old.release();
    }

    /** The first bytes, or newer ones: every size asked for decodes them, keeping what it shows meanwhile. */
    private void arrived(byte[] bytes) {
        // The same bytes again are the same array
        if (disposed || bytes == fetched) return;
        fetched = bytes;
        refresh();
    }

    /** Its size as the web cache last knew it, before any byte is here; null for none. */
    @Nullable
    int[] cachedSize() {
        return web && info == null ? CgWeb.cachedPicture(path) : null;
    }

    /** What the header says, kept against the URL for {@link #cachedSize} next time. */
    void header(CgImageInfo read, byte[] file) throws IOException {
        if (read.animated()) timeline = CgImageTimeline.of(CgImageCodecs.durations(file, request()), read.loopCount());
        info = read;
        CgWebResource now;
        synchronized (this) {
            now = resource;
        }
        if (now != null) now.picture(read.width(), read.height(), read.frames());
    }

    /** Reads the header on a worker, once, for a size asked before anything decodes. */
    synchronized void askHeader() {
        if (info != null) return;
        if (pending()) {
            fetch(CgWeb.Priority.SOON);
            return;
        }
        if (headerAsked) return;
        headerAsked = true;
        CgImages.workers.execute(() -> {
            try {
                byte[] file = read();
                header(CgImageCodecs.info(file, request()), file);
            } catch (IOException | CancellationException e) {
                fail(e);
            } catch (OutOfMemoryError e) {
                outOfMemory();
            }
        });
    }

    public void fail(Exception e) {
        if (e instanceof CancellationException || disposed) return;
        String message = e instanceof CgImageException ? e.getMessage() : name + ": " + e.getMessage();
        if (error == null) LOG.warn("Picture not loaded: {}", message);
        error = message;
    }

    /** A picture that doesn't fit is a broken one, not a load that never ends. */
    void outOfMemory() {
        fail(new IOException("not enough memory to decode it"));
    }

    @Override
    public void refresh() {
        if (disposed) return;
        List<CgImage> loaded = new ArrayList<>();
        synchronized (this) {
            headerAsked = false;
            info = null;
            timeline = null;
            error = null;
            if (full.requested()) loaded.add(full);
            for (CgImage image : buckets) {
                if (image != null && image.requested()) loaded.add(image);
            }
        }
        // Each keeps what it shows until its new frames are in
        for (CgImage image : loaded) image.load();
        if (loaded.isEmpty()) askHeader();
    }

    void keepOnly(CgImage shown) {
        // A handle's lock is taken before this one's, never inside it
        CgImage[] made;
        synchronized (this) {
            made = buckets.clone();
        }
        for (CgImage image : made) {
            if (image != null && image != shown && image.requested()) image.unload();
        }
    }

    void dispose() {
        disposed = true;
        CgAssetReloader.untrack(this);
        CgWebResource held;
        synchronized (this) {
            held = resource;
            resource = null;
        }
        if (held != null) held.release();
        full.drop();
        // A handle's lock is taken before this one's, never inside it
        CgImage[] made;
        synchronized (this) {
            made = buckets.clone();
        }
        for (CgImage image : made) {
            if (image != null) image.drop();
        }
    }
}
