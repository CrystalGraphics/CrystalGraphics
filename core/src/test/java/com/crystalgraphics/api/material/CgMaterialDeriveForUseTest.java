package com.crystalgraphics.api.material;

import java.util.Map;

import org.junit.BeforeClass;
import org.junit.Test;

import com.crystalgraphics.render.CgFrameClock;
import com.crystalgraphics.asset.kind.CgAssetKinds;

import static org.junit.Assert.*;

/** A child made for a use is dropped, its material with it, once nothing asks; a {@code derive} child never is. */
public class CgMaterialDeriveForUseTest {

    private static final long IDLE = CgMaterialDefinitions.IDLE_FRAMES;

    @BeforeClass
    public static void kinds() {
        CgAssetKinds.register();
    }

    private static CgMaterialDefinition parent(String name) {
        return CgMaterialDefinition.of("test:materials/" + name, "cgtest:shaders/args.shader").keyword("GLOW").build();
    }

    private static Map<String, Object> speed(double v) {
        return Map.of("values", Map.of("_Speed", v));
    }

    /** What a frame tick does with what it drops. */
    private static void tick(long frame) {
        for (CgMaterialDefinition d : CgMaterialDefinitions.dropIdle(frame)) CgMaterialRegistry.get().release(d);
    }

    @Test
    public void anIdleChildForAUseIsDroppedWithItsMaterial() {
        CgMaterialDefinition p = parent("idle");
        CgMaterialDefinition child = CgMaterialDefinitions.deriveForUse(p, speed(2));
        CgMaterialDefinition kept = CgMaterialDefinitions.derive(p, speed(3));
        assertSame("held: one child a set", child, CgMaterialDefinitions.deriveForUse(p, speed(2)));
        CgMaterial drawn = CgMaterial.of(child);
        CgMaterial renderers = CgMaterial.of(kept);
        long now = CgFrameClock.frameIndex();   // asked at the clock's frame, which other classes move

        tick(now + IDLE);
        assertSame("not idle long enough", drawn, CgMaterial.of(child));

        tick(now + IDLE + 1);
        assertNotSame("interned no longer", child, CgMaterialDefinitions.deriveForUse(p, speed(2)));
        assertSame("a derive child stays", kept, CgMaterialDefinitions.derive(p, speed(3)));
        assertSame("with its material", renderers, CgMaterial.of(kept));
    }

    @Test
    public void aDroppedChildDrawnAgainIsMadeAndDroppedAgain() {
        CgMaterialDefinition child = CgMaterialDefinitions.deriveForUse(parent("again"), speed(2));
        CgMaterial first = CgMaterial.of(child);
        long now = CgFrameClock.frameIndex();
        tick(now + IDLE + 1);
        CgMaterial second = CgMaterial.of(child);
        assertNotSame(first, second);
        assertTrue(CgMaterialDefinitions.dropIdle(now + 2 * IDLE + 2).contains(child));
    }

    @Test
    public void aChildTurnsItsParentsKeywordsOffByListingTheRest() {
        CgMaterialDefinition child = CgMaterialDefinitions.deriveForUse(parent("keywords"),
                Map.of("keywords", java.util.List.of("SHAPE_HARD")));
        assertFalse(CgMaterial.of(child).isKeywordEnabled("GLOW"));
        assertTrue(CgMaterial.of(child).isKeywordEnabled("SHAPE_HARD"));
    }
}
