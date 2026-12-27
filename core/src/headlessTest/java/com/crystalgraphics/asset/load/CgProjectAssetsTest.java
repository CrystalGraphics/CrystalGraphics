package com.crystalgraphics.asset.load;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.crystalgraphics.api.material.CgMaterialDefinition;
import com.crystalgraphics.asset.kind.CgLookKinds;
import com.crystalgraphics.asset.kind.CgParticleKinds;
import com.crystalgraphics.asset.registry.CgAssetRegistry;
import com.crystalgraphics.asset.tree.CgAssetData;
import com.crystalgraphics.job.CgJobLoop;
import com.crystalgraphics.util.io.CgIO;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** An editor project's assets are the registry's while it is mounted, and a save finds them by the project's folder. */
public class CgProjectAssetsTest {

    private static final String PROJECT = "@orbits", ID = PROJECT + ":core", FILE = "vfx/emitters/core.yaml";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final CgAssetRegistry registry = new CgAssetRegistry();
    private final CgVfxAssets assets = new CgVfxAssets(registry, CgJobLoop.create("project-assets-test"));

    @After
    public void unmount() {
        CgIO.unmount(PROJECT);
    }

    @Test
    public void itsAssetsLoadReloadAndGo() throws Exception {
        Path one = tmp.newFolder("one").toPath();
        CgVfxAssetsTest.write(one, FILE, "_v: 1\nproperties: { capacity: 100 }\n");
        CgIO.mount(PROJECT, one);
        CgAssetRef<CgAssetData> core = assets.declare(CgParticleKinds.EMITTER, ID);
        // Asked for before it is scanned, as a script does on its first frame: it fails, and starts again
        core.request(CgLoadPriority.MOVE);
        waitFor(() -> core.loaded() != null);
        assertEquals(100, capacity(core));

        CgVfxAssetsTest.write(one, FILE, "_v: 1\nproperties: { capacity: 200 }\n");
        assets.saved(PROJECT + ":" + FILE);
        waitFor(() -> capacity(core) == 200);

        // Another world's project of the same name, whose files the watch reports as saved
        Path two = tmp.newFolder("two").toPath();
        CgVfxAssetsTest.write(two, FILE, "_v: 1\nproperties: { capacity: 300 }\n");
        CgIO.mount(PROJECT, two);
        assets.saved(PROJECT + ":" + FILE);
        waitFor(() -> capacity(core) == 300);
        assertEquals(two.resolve(FILE), registry.entry(CgParticleKinds.EMITTER, ID).file());

        CgIO.unmount(PROJECT);
        assets.drain();
        assertNull(registry.entry(CgParticleKinds.EMITTER, ID));
        assertTrue(registry.entries(PROJECT).isEmpty());
    }

    @Test
    public void theFirstAssetOfAProjectIsFoundAsItIsSaved() throws Exception {
        Path folder = tmp.getRoot().toPath().resolve("later/src/main/resources");
        CgIO.mount(PROJECT, folder);
        assets.drain();
        CgVfxAssetsTest.write(folder, FILE, "_v: 1\nproperties: { capacity: 7 }\n");
        assets.saved(PROJECT + ":" + FILE);
        CgAssetRef<CgAssetData> core = assets.declare(CgParticleKinds.EMITTER, ID);
        core.request(CgLoadPriority.MOVE);
        waitFor(() -> core.loaded() != null);
        assertEquals(7, capacity(core));
    }

    /** What a stylesheet's {@code material(@orbits:plain)} draws with. */
    @Test
    public void aMaterialsValuesFollowItsFile() throws Exception {
        Path folder = tmp.newFolder("materials").toPath();
        String file = "materials/plain.yaml", text = "_v: 1\nshader: crystalgraphics:shaders/reference/ui.shader\nvalues: { _Top: [%s, 0.5, 0.5, 1.0] }\n";
        CgVfxAssetsTest.write(folder, file, String.format(Locale.ROOT, text, 0.25));
        CgIO.mount(PROJECT, folder);
        CgAssetRef<CgMaterialDefinition> plain = assets.declare(CgLookKinds.MATERIAL, PROJECT + ":plain");
        plain.request(CgLoadPriority.MOVE);
        waitFor(() -> plain.loaded() != null);
        CgMaterialDefinition was = plain.loaded();
        int generation = plain.generation();
        CgVfxAssetsTest.write(folder, file, String.format(Locale.ROOT, text, 0.75));
        assets.saved(PROJECT + ":" + file);
        waitFor(() -> plain.generation() > generation);
        assertNotSame(was, plain.loaded());
    }

    private static int capacity(CgAssetRef<CgAssetData> core) {
        Object properties = core.loaded().resolved().get("properties");
        return ((Number) ((Map<?, ?>) properties).get("capacity")).intValue();
    }

    private void waitFor(BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 4000 && !done.getAsBoolean(); i++) {
            CgJobLoop.current().drain();
            assets.drain();
            assets.publish();
            Thread.sleep(1);
        }
        assertTrue(done.getAsBoolean());
    }
}
