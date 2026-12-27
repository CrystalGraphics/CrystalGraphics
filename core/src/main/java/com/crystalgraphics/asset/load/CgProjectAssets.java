package com.crystalgraphics.asset.load;

import com.crystalgraphics.asset.registry.CgAssetRegistry;
import com.crystalgraphics.asset.registry.CgAssetSource;
import com.crystalgraphics.util.io.CgIO;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Keeps a registry holding the assets of every mounted editor project ({@link CgIO#isProject}), so its materials and
 * emoji packs are found as a mod's are: scanned when it is mounted, dropped when it is not. {@link CgVfxAssets#drain}
 * calls it; {@link CgAssetMounts} is the same for what is there at start-up.
 */
final class CgProjectAssets {

    private static final Logger LOGGER = LogManager.getLogger("CrystalGraphics");

    private final CgAssetRegistry registry;
    private final Map<String, Path> held = new HashMap<>();
    private final Set<String> scanning = new HashSet<>();
    private int revision = -1;

    CgProjectAssets(CgAssetRegistry registry) {
        this.registry = registry;
    }

    /** One compare while nothing was mounted or taken back. {@code scanned} runs after each project's scan. */
    void follow(Runnable scanned) {
        int now = CgIO.mountRevision();
        if (now == revision) return;
        revision = now;
        Map<String, Path> mounts = CgIO.mounts();
        held.entrySet().removeIf(project -> {
            if (project.getValue().equals(mounts.get(project.getKey()))) return false;
            registry.forget(project.getKey(), project.getValue());
            return true;
        });
        mounts.forEach((namespace, folder) -> {
            if (!CgIO.isProject(namespace) || held.containsKey(namespace)) return;
            held.put(namespace, folder);
            // Made later, its files arrive as saves
            if (Files.isDirectory(folder)) scan(namespace, folder, scanned);
        });
    }

    private void scan(String namespace, Path folder, Runnable scanned) {
        scanning.add(namespace);
        registry.scanAsync(namespace, folder, CgAssetSource.DEV).then(() -> {
            // Taken back, or mounted from elsewhere, while it was read
            if (!folder.equals(held.get(namespace))) {
                registry.forget(namespace, folder);
                return;
            }
            scanning.remove(namespace);
            scanned.run();
        }).onError(e -> {
            if (folder.equals(held.get(namespace))) scanning.remove(namespace);
            LOGGER.warn("[crystalgraphics] assets: {} is not scanned: {}", namespace, e.detail());
        });
    }

    /** Whether {@code id}'s project is being scanned, so a save of it has nothing to be compared with yet. */
    boolean isScanning(String id) {
        return !scanning.isEmpty() && scanning.contains(id.substring(0, Math.max(0, id.indexOf(':'))));
    }
}
