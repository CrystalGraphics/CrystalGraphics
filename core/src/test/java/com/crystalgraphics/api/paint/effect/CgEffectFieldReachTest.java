package com.crystalgraphics.api.paint.effect;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** A field has to hold distances as deep inside the shape as an effect works, not only as far as it draws outside. */
public class CgEffectFieldReachTest {

    @Test
    public void anInnerEffectAsksForItsDepth() {
        assertEquals(40f, CgEffect.bevel(CgBevel.inner(40f)).fieldReach(), 0f);
        assertEquals(0f, CgEffect.bevel(CgBevel.inner(40f)).reach(), 0f);
        assertEquals(10f, CgEffect.bevel(CgBevel.emboss(20f)).fieldReach(), 0f);
        assertEquals(30f, CgEffect.of(CgEffect.satin("s").blur(10f).build()).fieldReach(), 0f);
        // A blurred inset needs only its spread of the field; drawn from the field, the blur reads it too
        assertEquals(4f, CgEffect.of(CgEffect.innerGlow("g").spread(4f).blur(10f).build()).fieldReach(), 0f);
        assertEquals(34f, CgEffect.of(CgEffect.innerGlow("g").spread(4f).blur(10f).fromCentre(true).build()).fieldReach(), 0f);
    }

    @Test
    public void whatReachesOutwardStillCounts() {
        CgEffect glow = CgEffect.of(CgEffect.outerGlow("g").blur(5f).build());
        assertEquals(glow.reach(), glow.fieldReach(), 0f);
    }
}
