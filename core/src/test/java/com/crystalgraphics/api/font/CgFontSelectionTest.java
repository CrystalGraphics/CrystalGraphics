package com.crystalgraphics.api.font;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

/** CSS Fonts 4's matching order, from the specification's own descriptions of each case. */
public class CgFontSelectionTest {

    private static final List<CgFontCapabilities> WEIGHTS = List.of(
            CgFontCapabilities.of(100, 0), CgFontCapabilities.of(300, 0), CgFontCapabilities.of(500, 0),
            CgFontCapabilities.of(700, 0), CgFontCapabilities.of(900, 0));

    private static float chosen(List<CgFontCapabilities> faces, float weight, float slope) {
        return faces.get(CgFontSelection.best(faces, weight, slope)).minWeight();
    }

    @Test
    public void fromFourHundredItLooksUpToFiveHundredFirst() {
        assertEquals(500f, chosen(WEIGHTS, 400, 0), 0f);
        assertEquals(500f, chosen(WEIGHTS, 450, 0), 0f);
    }

    @Test
    public void belowFourHundredItLooksLighterFirst() {
        assertEquals(300f, chosen(WEIGHTS, 350, 0), 0f);
        assertEquals(100f, chosen(WEIGHTS, 200, 0), 0f);
    }

    @Test
    public void aboveFiveHundredItLooksHeavierFirst() {
        assertEquals(700f, chosen(WEIGHTS, 600, 0), 0f);
        assertEquals(900f, chosen(WEIGHTS, 1000, 0), 0f);
    }

    @Test
    public void withNothingHeavierItTakesTheHeaviestBelow() {
        List<CgFontCapabilities> faces = List.of(CgFontCapabilities.of(300, 0), CgFontCapabilities.of(400, 0));
        assertEquals(400f, chosen(faces, 800, 0), 0f);
    }

    @Test
    public void aRangeHoldingTheWeightWins() {
        List<CgFontCapabilities> faces = List.of(CgFontCapabilities.of(400, 0), new CgFontCapabilities(100, 900, 0, 0));
        assertEquals(100f, chosen(faces, 650, 0), 0f);
    }

    @Test
    public void slantComesBeforeWeight() {
        List<CgFontCapabilities> faces = List.of(CgFontCapabilities.of(400, 0), CgFontCapabilities.of(700, 14));
        assertEquals("italic at the wrong weight beats upright at the right one", 700f, chosen(faces, 400, 14), 0f);
        assertEquals(400f, chosen(faces, 700, 0), 0f);
    }

    @Test
    public void italicFallsToAnObliqueBeforeAnUprightFace() {
        List<CgFontCapabilities> faces = List.of(CgFontCapabilities.of(400, 0), CgFontCapabilities.of(500, 20));
        assertEquals(500f, chosen(faces, 400, 14), 0f);
    }

    @Test
    public void everyFaceAbsentIsMinusOne() {
        ArrayList<CgFontCapabilities> none = new ArrayList<>();
        none.add(null);
        assertEquals(-1, CgFontSelection.best(none, 400, 0));
    }
}
