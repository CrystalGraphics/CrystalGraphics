package com.crystalgraphics.image;

import com.crystalgraphics.image.codec.CgDecodeRequest;
import com.crystalgraphics.image.codec.CgImageCaps;
import com.crystalgraphics.image.codec.CgImageCodecs;
import com.crystalgraphics.image.codec.CgImageException;
import com.crystalgraphics.image.codec.CgImageInfo;
import com.crystalgraphics.mc.CgAssetReloader;
import com.crystalgraphics.mc.CgReloadable;
import com.crystalgraphics.storage.web.CgDataUrl;
import com.crystalgraphics.util.io.CgIO;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

/** One file, whatever sizes it is decoded at: its header, its handles and how many hold it. */
final class CgImageSource implements CgReloadable {

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    /** What it was asked as: a path, a data: URL, or the name given with its bytes. */
    final String path;
    /** What errors and logs call it: {@link #path}, a data: URL shortened. */
    final String name;
    @Nullable
    private final byte[] given;
    /** Under {@link CgImages}' lock. */
    int refs;
    volatile boolean disposed;
    @Nullable
    volatile CgImageInfo info;
    @Nullable
    volatile String error;
    private boolean headerAsked;

    final CgImagePlayback playback = new CgImagePlayback();
    private final CgImage full = new CgImage(this, CgImage.FULL);
    /** By bucket, made when first asked for; under this object's lock for writes. */
    private final CgImage[] buckets = new CgImage[CgImage.BUCKETS];

    CgImageSource(String path) {
        this.path = path;
        this.name = CgDataUrl.is(path) ? CgDataUrl.describe(path) : path;
        this.given = null;
    }

    CgImageSource(String name, byte[] file) {
        this.path = name;
        this.name = name;
        this.given = file;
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

    CgDecodeRequest request() {
        return CgDecodeRequest.of(name).caps(CgImageCaps.local()).cancelled(() -> disposed);
    }

    /** The file's bytes, recorded for reload. */
    byte[] read() throws IOException {
        if (given != null) return given;
        try (CgIO.Reads reads = CgIO.recordReads()) {
            byte[] file = CgImages.read(path);
            CgAssetReloader.track(this, reads.paths());
            return file;
        }
    }

    /** Reads the header on a worker, once, for a size asked before anything decodes. */
    synchronized void askHeader() {
        if (headerAsked || info != null) return;
        headerAsked = true;
        CgImages.workers.execute(() -> {
            try {
                CgImageInfo read = CgImageCodecs.info(read(), request());
                info = read;
            } catch (IOException | CancellationException e) {
                fail(e);
            }
        });
    }

    void fail(Exception e) {
        if (e instanceof CancellationException || disposed) return;
        String message = e instanceof CgImageException ? e.getMessage() : name + ": " + e.getMessage();
        if (error == null) LOG.warn("Picture not loaded: {}", message);
        error = message;
    }

    @Override
    public void refresh() {
        if (disposed) return;
        List<CgImage> loaded = new ArrayList<>();
        synchronized (this) {
            headerAsked = false;
            info = null;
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

    void dispose() {
        disposed = true;
        CgAssetReloader.untrack(this);
        full.drop();
        synchronized (this) {
            for (CgImage image : buckets) {
                if (image != null) image.drop();
            }
        }
    }
}
