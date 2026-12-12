package com.crystalgraphics.lifecycle;

import com.crystalgraphics.NativeLoader;
import com.crystalgraphics.job.progress.CgProgress;
import com.crystalgraphics.platform.service.CgCacheDirectory;
import com.crystalgraphics.storage.cache.CgCacheFiles;
import com.crystalgraphics.storage.download.CgDownloads;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The text library's native file, made present before anything loads it: found in the classpath (a dev run, the
 * harness), else fetched once into the cache and pointed at with {@code freetype.harfbuzz.native.path}, the first of
 * {@link NativeLoader}'s search paths.
 *
 * <pre>{@code
 * CgFontNatives.ensure(CgProgress.NONE);   // a worker, the first thing a client's start does
 * NativeLoader.ensureLoaded();
 * }</pre>
 *
 * <ul>
 *   <li>The jar carries none: it is pinned in {@code download/locations.json} per platform, and a file already in
 *       the cache is only checked against its pin, so a launch after the first never touches the network.</li>
 *   <li>Blocking, and on the network the first time: never the render thread.</li>
 *   <li>Never throws. A failure is logged with where to put the file by hand, and the text library then fails at its
 *       first use, naming the paths it searched.</li>
 *   <li>A folder for each pin: a loaded library cannot be replaced on Windows, so a new release lands beside the old.</li>
 * </ul>
 */
final class CgFontNatives {

    private static final Logger LOGGER = LogManager.getLogger("CrystalGraphics");
    private static final String PROPERTY = "freetype.harfbuzz.native.path";

    private CgFontNatives() {
    }

    static void ensure(CgProgress progress) {
        String set = System.getProperty(PROPERTY);
        if (set != null && !set.isEmpty()) return;
        try {
            String platform = NativeLoader.getPlatformIdentifier();
            String file = NativeLoader.getLibraryFileName();
            if (NativeLoader.class.getResource("/natives/" + platform + "/" + file) != null) return;
            String id = "font-natives/" + platform + "/" + file;
            CgDownloads.Request request = CgDownloads.located(id);
            String digest = request.digest();
            Path root = CgCacheDirectory.of("font-natives");
            if (root == null) root = Files.createTempDirectory("cg-font-natives");
            String hex = digest.substring(digest.indexOf(':') + 1);
            Path directory = Files.createDirectories(root.resolve(hex.substring(0, Math.min(12, hex.length()))));
            Path target = directory.resolve(file);
            if (!CgCacheFiles.isValid(target, digest)
                    && !request.named("Downloading the text library").reporting(progress).into(target)) {
                LOGGER.error("[start] the text library could not be downloaded. Download {} and put it at {}, or set -D{}=<a folder holding {}>",
                        CgDownloads.LOCATIONS.find(id).urls(), target, PROPERTY, file);
                return;
            }
            System.setProperty(PROPERTY, directory.toString());
        } catch (IOException | RuntimeException e) {
            LOGGER.error("[start] the text library could not be made ready: {}", CgDownloads.describe(e));
        }
    }
}
