package com.crystalgraphics.text.render;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class CgSubPixelSnapTest {

    private static final float NOISE = 1e-4f;

    @Test
    public void aBaselineOnAWholePixelFloorsThereThroughFloatNoise() {
        assertEquals(72, CgResolvedGlyphs.floorPixel(72f - NOISE));
        assertEquals(72, CgResolvedGlyphs.floorPixel(72f + NOISE));
        assertEquals(71, CgResolvedGlyphs.floorPixel(71.9f));
    }

    @Test
    public void aGlyphOnAQuarterBoundaryKeepsItsQuarterThroughFloatNoise() {
        // 10.125 px is half way between the 10.0 and 10.25 lines
        assertEquals(CgResolvedGlyphs.subPixelQuarters(10.125f), CgResolvedGlyphs.subPixelQuarters(10.125f - NOISE));
        assertEquals(CgResolvedGlyphs.subPixelQuarters(10.125f), CgResolvedGlyphs.subPixelQuarters(10.125f + NOISE));
        assertEquals(41, CgResolvedGlyphs.subPixelQuarters(10.2f));
        assertEquals(-1, CgResolvedGlyphs.subPixelQuarters(-0.2f));
    }
}
