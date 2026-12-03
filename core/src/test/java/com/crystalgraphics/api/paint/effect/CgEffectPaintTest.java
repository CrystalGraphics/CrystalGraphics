package com.crystalgraphics.api.paint.effect;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import com.crystalgraphics.demo.CgTextDemo;

import org.junit.Test;

/** What an effect's paint draws with: a material named by id loads where it draws, as a style built from CSS needs. */
public class CgEffectPaintTest {

    @Test
    public void aMaterialByIdIsAskedForAndDrawsOnceLoaded() {
        CgEffectPaint byId = CgEffectPaint.material("crystalgraphics:materials/not_loaded_here");
        assertNull("still loading: the draw skips the step and comes back", byId.drawnMaterial());
        assertNull("asked once, never thrown while it loads", byId.drawnMaterial());
        assertNull("a colour has no material", CgEffectPaint.colour(0xFFFFFFFF).drawnMaterial());

        CgEffectPaint galaxy = CgTextDemo.stations().get(3).effect().steps().get(2).paint();
        assertNotNull(galaxy.definition());
        assertSame("compiled in Java: its own definition", galaxy.definition(), galaxy.drawnMaterial());
    }
}
