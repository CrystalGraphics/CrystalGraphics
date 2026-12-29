package com.crystalgraphics.media.image;

import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;
import com.crystalgraphics.media.image.codec.CgImageCaps;
import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;
import com.crystalgraphics.util.io.CgIO;
import com.crystalgraphics.storage.web.CgDataUrl;
import com.crystalgraphics.variable.CgVar;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * The front door to pictures: still or animated, any format {@code CgImageCodecs} reads, shared by everyone who asks
 * for the same one. A handle answers at once and fills in on a worker.
 *
 * <pre>{@code
 * CgImage flame = CgImages.of("mymod:textures/flame.webp");   // a resource, or a file's absolute path
 * CgImage remote = CgImages.of("https://example.com/a.webp"); // fetched through CgWeb, cached, and swapped for newer
 * if (flame.ready()) { ... flame.frames() ... }                // false until decoded
 * flame.release();                                             // when done; the last release frees it
 * }</pre>
 *
 * <p>Drawn small, a picture is decoded small: ask the handle for the size drawn.</p>
 *
 * <pre>{@code
 * CgImage icon = CgImages.of("mymod:textures/emoji/party.gif");
 * CgImage drawn = icon.sized(32, 32);         // the same picture at its 32 px bucket; released with icon
 * }</pre>
 *
 * <p>Bytes of your own are a picture too, shared with nobody:</p>
 *
 * <pre>{@code
 * CgImage preview = CgImages.of("pasted.png", bytes);
 * }</pre>
 *
 * <ul>
 *   <li>Release each handle you got from {@code of}, once; never one from {@link CgImage#sized}.</li>
 *   <li>A file that cannot be read gives a handle whose {@link CgImage#error()} says why; it is logged once.</li>
 *   <li>A file saved over reloads in place: {@link CgImage#version()} changes.</li>
 *   <li>A web picture not fetched yet draws nothing and counts as loading; give it a size, or it lays out at 0 the
 *       first time it is ever seen.</li>
 *   <li>Safe from any thread; works on a dedicated server.</li>
 * </ul>
 */
public final class CgImages {

    /** Decoded bytes an animation may hold whole; past it, it streams. */
    static final CgVar.Int RESIDENT_BYTES = CgVar.integer("crystalgraphics.image.residentBytes", 16 << 20, 0,
            Integer.MAX_VALUE, "The most decoded bytes an animation keeps whole; a larger one streams its frames.");

    /** Tests run it on the caller. */
    public static volatile Executor workers = CgJob.executor(CgJobLane.LATENCY);

    private static final Map<String, CgImageSource> SHARED = new HashMap<>();

    private CgImages() {
    }

    /** The engine's, once a frame: how much is decoded, on the {@code crystalgraphics.image} channel. */
    public static void traceCounters() {
        CgTrace.counter(CgChannels.IMAGE, "image-frames-resident", CgImage.FRAMES_RESIDENT.get());
        CgTrace.counter(CgChannels.IMAGE, "image-bytes-resident", CgImage.BYTES_RESIDENT.get());
        CgTrace.counter(CgChannels.IMAGE, "image-streamed", CgImage.STREAMED.get());
    }

    /** The picture at {@code path}: a resource id, a file, a {@code data:} or an http(s) URL; at its own size. */
    public static CgImage of(String path) {
        return acquire(path).full();
    }

    /** The picture at {@code path}, decoded no larger than drawing it {@code width x height} needs. */
    public static CgImage of(String path, float width, float height) {
        return acquire(path).full().sized(width, height);
    }

    /** A picture from {@code file}'s bytes, which must not change; {@code name} is what errors call it. */
    public static CgImage of(String name, byte[] file) {
        CgImageSource source = new CgImageSource(name, file);
        source.refs = 1;
        return source.full();
    }

    private static synchronized CgImageSource acquire(String path) {
        CgImageSource source = SHARED.get(path);
        if (source == null) {
            source = new CgImageSource(path);
            SHARED.put(path, source);
        } else {
            source.recheck();
        }
        source.refs++;
        return source;
    }

    static synchronized void release(CgImageSource source) {
        if (source.refs <= 0) throw new IllegalStateException(source.name + " released more often than it was got");
        if (--source.refs > 0) return;
        SHARED.remove(source.path, source);
        source.dispose();
    }

    /**
     * The whole file behind a picture's address (a resource id, a file or a {@code data:} URL), read within the caps.
     * A web address is not read here.
     *
     * <pre>{@code byte[] file = CgImages.read("mymod:textures/wolf.png");   // off the frame thread }</pre>
     */
    public static byte[] read(String path) throws IOException {
        int most = CgImageCaps.forPath(path).maxEncodedBytes();
        if (CgDataUrl.is(path)) return CgDataUrl.parse(path, most).body();
        try (InputStream in = CgIO.openStream(path)) {
            if (in == null) throw new IOException("no such file");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] chunk = new byte[16384];
            for (int n = in.read(chunk); n >= 0; n = in.read(chunk)) {
                if (out.size() + (long) n > most) throw new IOException("over " + most + " bytes");
                out.write(chunk, 0, n);
            }
            return out.toByteArray();
        }
    }
}
