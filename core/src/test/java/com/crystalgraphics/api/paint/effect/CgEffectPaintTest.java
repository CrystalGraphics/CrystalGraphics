package com.crystalgraphics.text.style;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import com.crystalgraphics.demo.CgTextDemo;

import org.junit.Test;

/** What a text paint draws with: a material named by id loads where it draws, as a style built from CSS needs. */
public class CgTextPaintTest {

    @Test
    public void aMaterialByIdIsAskedForAndDrawsOnceLoaded() {
        CgTextPaint byId = CgTextPaint.material("crystalgraphics:materials/not_loaded_here");
        assertNull("still loading: the draw skips the layer and comes back", byId.drawnMaterial());
        assertNull("asked once, never thrown while it loads", byId.drawnMaterial());
        assertNull("a colour has no material", CgTextPaint.colour(0xFFFFFFFF).drawnMaterial());

        CgTextPaint galaxy = CgTextDemo.stations().get(3).layers().get(2).paint();
        assertNotNull(galaxy.definition());
        assertSame("compiled in Java: its own definition", galaxy.definition(), galaxy.drawnMaterial());
    }
}
