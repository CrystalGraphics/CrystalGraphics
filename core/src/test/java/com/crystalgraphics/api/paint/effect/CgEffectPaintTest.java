package com.crystalgraphics.api.paint.effect;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.file.Paths;

import com.crystalgraphics.api.material.CgMaterialDefinition;
import com.crystalgraphics.asset.kind.CgLookKinds;
import com.crystalgraphics.asset.load.CgAssetRef;
import com.crystalgraphics.asset.load.CgVfxAssets;
import com.crystalgraphics.asset.registry.CgAssetSource;
import com.crystalgraphics.demo.CgTextDemo;
import com.crystalgraphics.text.style.CgTextStyle;

import org.junit.BeforeClass;
import org.junit.Test;

/** What an effect's paint draws with: a material named by id loads where it draws, as a style built from CSS needs. */
public class CgEffectPaintTest {

    /** The engine's own materials, registered from source as a dev run mounts them. */
    @BeforeClass
    public static void mountTheEngine() {
        CgVfxAssets.instance().registry().scan("crystalgraphics", Paths.get("src/main/resources/assets/crystalgraphics"),
                CgAssetSource.DEV);
    }

    @Test
    public void aMaterialByIdIsAskedForAndDrawsOnceLoaded() {
        CgEffectPaint byId = CgEffectPaint.material("crystalgraphics:materials/not_loaded_here");
        assertNull("still loading: the draw skips the step and comes back", byId.drawnMaterial());
        assertNull("asked once, never thrown while it loads", byId.drawnMaterial());
        assertNull("a colour has no material", CgEffectPaint.colour(0xFFFFFFFF).drawnMaterial());
    }

    @Test
    public void everyDemoMaterialNamesAnAssetThatLoads() {
        int materials = 0;
        for (CgTextStyle style : CgTextDemo.stations()) {
            if (style == null) continue;   // the critical's word, an asset of its own
            for (CgEffect.Step step : style.effect().steps()) {
                CgEffectPaint paint = step.paint();
                if (paint.kind() != CgEffectPaint.Kind.MATERIAL) continue;
                materials++;
                assertNull("painted by id, as CSS paints", paint.definition());
                CgAssetRef<CgMaterialDefinition> ref = CgVfxAssets.ref(CgLookKinds.MATERIAL, paint.material());
                ref.get();
                CgMaterialDefinition d = paint.drawable();
                assertFalse(paint.material() + ": " + ref.failure(), paint.failed());
                assertNotNull(paint.material() + " loaded", d);
            }
        }
        assertTrue("the demo paints with its materials", materials >= 7);
    }

    @Test
    public void aMaterialThatFailsDrawsNothingAndSaysSo() {
        String id = "crystalgraphics:demo/no_such_text_material";
        CgEffectPaint missing = CgEffectPaint.material(id);
        CgVfxAssets.ref(CgLookKinds.MATERIAL, id).get();
        assertNull("draws nothing rather than failing the frame", missing.drawable());
        assertTrue("told apart from still loading", missing.failed());
        assertNull("and stays so", missing.drawable());
    }
}
