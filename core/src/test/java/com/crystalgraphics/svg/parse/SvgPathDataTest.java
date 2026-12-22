package com.crystalgraphics.svg.parse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.crystalgraphics.api.vector.CgVectorPath;
import com.crystalgraphics.api.vector.CgVectorPath.Verb;

/** SVG path data, read into a path that keeps its curves. */
public class SvgPathDataTest {

    @Test
    public void aTriangleIsAMoveTwoLinesAndAClose() {
        CgVectorPath p = SvgPathData.parse("M10 10 L 50,10 L30 40 Z");
        assertEquals(4, p.verbCount());
        assertEquals(Verb.MOVE, p.verb(0));
        assertEquals(Verb.CLOSE, p.verb(3));
        assertEquals(50f, p.maxX(), 0f);
        assertEquals(40f, p.maxY(), 0f);
    }

    @Test
    public void relativeCommandsAndTheShortLinesWork() {
        CgVectorPath p = SvgPathData.parse("m10 10 h40 v30 l-40 0 z");
        assertEquals(10f, p.minX(), 0f);
        assertEquals(50f, p.maxX(), 0f);
        assertEquals(40f, p.maxY(), 0f);
    }

    @Test
    public void extraPairsAfterAMoveAreLines() {
        CgVectorPath p = SvgPathData.parse("M0 0 10 0 10 10");
        assertEquals(3, p.verbCount());
        assertEquals(Verb.LINE, p.verb(2));
    }

    @Test
    public void curvesStayCurvesAndASmoothOneReflects() {
        CgVectorPath cubic = SvgPathData.parse("M0 0 C10 0 20 10 20 20 S30 40 40 40");
        assertEquals(Verb.CUBIC, cubic.verb(1));
        assertEquals(Verb.CUBIC, cubic.verb(2));
        assertEquals(40f, cubic.maxX(), 0f);
        CgVectorPath quad = SvgPathData.parse("M0 0 Q10 10 20 0 T40 0");
        assertEquals(Verb.QUAD, quad.verb(2));
    }

    @Test
    public void anArcTakesItsFlagsWithNoSeparator() {
        CgVectorPath p = SvgPathData.parse("M0 0 a10 10 0 0110 10");
        assertTrue(p.verbCount() >= 2);
        assertEquals(10f, p.maxX(), 1e-3f);
    }

    @Test
    public void dataThatGoesWrongKeepsWhatCameBefore() {
        CgVectorPath p = SvgPathData.parse("M0 0 L10 0 L10 oops L20 20");
        assertEquals(2, p.verbCount());
        assertTrue(SvgPathData.parse("L10 10").isEmpty());
        assertTrue(SvgPathData.parse("   ").isEmpty());
        assertTrue(SvgPathData.parse(null).isEmpty());
    }

    @Test
    public void aCommandAfterACloseStartsFromTheStart() {
        CgVectorPath p = SvgPathData.parse("M10 10 L20 10 L20 20 Z L30 30");
        // M L L Z M L: the second contour starts where the first began
        assertEquals(6, p.verbCount());
        assertEquals(Verb.MOVE, p.verb(4));
    }

    @Test
    public void numbersRunTogetherWhereTheyCanBeTold() {
        CgVectorPath p = SvgPathData.parse("M.5.5L1e1-2.5e0");
        assertEquals(10f, p.maxX(), 0f);
        assertEquals(0.5f, p.maxY(), 0f);
        assertEquals(-2.5f, p.minY(), 0f);
    }

    @Test
    public void lengthSumsTheContours() {
        assertEquals(50f, CgVectorPath.builder().moveTo(0, 0).lineTo(30, 40).build().length(), 1e-3f);
        assertEquals(40f, SvgPathData.parse("M0 0 H10 V10 H0 Z").length(), 1e-3f);
        // a circle of radius 10, by sixteen pieces to the cubic, is close to 2 pi r
        assertEquals(62.83f, CgVectorPath.builder().addCircle(0, 0, 10).build().length(), 0.3f);
    }

    /** An arc's flags are single characters, so a mix that wrote one as {@code 1.0} lost the rest of the arc. */
    @Test
    public void aMixKeepsItsArcs() {
        String low = "M30 68 Q45 60 60 68 T90 68 A31 31 0 1 1 30 68 Z", high = "M30 68Q45 76 60 68T90 68A31 31 0 1130 68Z";
        CgVectorPath mixed = SvgPathData.parse(SvgPathData.mix(low, high, 0.25f));
        CgVectorPath start = SvgPathData.parse(low);
        assertEquals(start.verbCount(), mixed.verbCount());
        assertEquals("the round bottom", start.maxY(), mixed.maxY(), 0.01f);
    }

    @Test
    public void aFlagSwitchesHalfwayAndOtherCommandsDoNotMix() {
        assertEquals("M0.0 0.0A5.0 5.0 0.0 0 1 10.0 0.0", SvgPathData.mix("M0 0 A5 5 0 0 1 10 0", "M0 0 A5 5 0 1 1 10 0", 0.4f));
        assertEquals("M0.0 0.0A5.0 5.0 0.0 1 1 10.0 0.0", SvgPathData.mix("M0 0 A5 5 0 0 1 10 0", "M0 0 A5 5 0 1 1 10 0", 0.6f));
        assertEquals("M0.0 0.0L5.0 4.0L6.0 6.0", SvgPathData.mix("M0 0 L5 0 6 6", "M0 0 5 8 L6 6", 0.5f));
        assertNull(SvgPathData.mix("M0 0 L10 0", "M0 0 H10", 0.5f));
        assertNull(SvgPathData.mix("M0 0 L10 0", "M0 0 L10 0 Z", 0.5f));
    }
}
