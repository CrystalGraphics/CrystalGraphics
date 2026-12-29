package com.crystalgraphics.media.image.cache;

import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;
import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.webp.CgWebpMux;
import com.crystalgraphics.platform.io.CgAtomicFile;
import com.crystalgraphics.platform.service.CgCacheDirectory;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

/**
 * Pictures converted to lossless animated WebP, which holds what a GIF does in fewer bytes: each file converted once,
 * kept on disk under its contents' hash.
 *
 * <pre>{@code
 * byte[] webp = CgWebpConversions.of(gif, CgDecodeRequest.of("party.gif"));   // looks and plays the same
 * }</pre>
 *
 * <ul>
 *   <li>Any thread but the frame's: a long animation takes a while the first time.</li>
 *   <li>Under {@code <cache>/images/webp}, bounded by {@link CgCacheDirectory#prune}; nothing kept where caching is
 *       off.</li>
 * </ul>
 */
public final class CgWebpConversions {

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    private CgWebpConversions() {
    }

    /** {@code file} as animated WebP, from the cache where it was converted before. */
    public static byte[] of(byte[] file, CgDecodeRequest request) throws CgImageException {
        return of(file, request, directory());
    }

    static byte[] of(byte[] file, CgDecodeRequest request, @Nullable Path directory) throws CgImageException {
        Path kept = directory == null ? null : directory.resolve(CgDecodedCache.sha256(file) + ".webp");
        if (kept != null) {
            byte[] webp = read(kept, request);
            if (webp != null) return webp;
        }
        byte[] webp;
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.IMAGE, "image.encode")) {
            webp = CgWebpMux.convert(file, request);
        }
        if (kept != null) {
            try {
                Files.createDirectories(directory);
                CgAtomicFile.write(kept, webp);
            } catch (IOException e) {
                LOG.warn("[crystalgraphics] images: cannot keep {}: {}", kept, e.toString());
            }
        }
        return webp;
    }

    /** The conversion kept at {@code kept}, or null; one that does not read back is converted again over it. */
    @Nullable
    private static byte[] read(Path kept, CgDecodeRequest request) {
        try {
            byte[] webp = Files.readAllBytes(kept);
            CgImageCodecs.info(webp, request);
            return webp;
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException e) {
            LOG.debug("[crystalgraphics] images: {} does not read: {}", kept, e.toString());
            return null;
        }
    }

    @Nullable
    private static Path directory() {
        Path images = CgCacheDirectory.of("images");
        return images == null ? null : images.resolve("webp");
    }
}
