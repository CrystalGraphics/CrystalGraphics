package com.crystalgraphics.api.vector.svg;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.crystalgraphics.api.vector.CgVectorPath;
import com.crystalgraphics.api.vector.CgVectorPath.Verb;

/** SVG path data, read into a path that keeps its curves. */
public class CgSvgPathDataTest {

    @Test
    public void aTriangleIsAMoveTwoLinesAndAClose() {
        CgVectorPath p = CgSvgPathData.parse("M10 10 L 50,10 L30 40 Z");
        assertEquals(4, p.verbCount());
        assertEquals(Verb.MOVE, p.verb(0));
        assertEquals(Verb.CLOSE, p.verb(3));
        assertEquals(50f, p.maxX(), 0f);
        assertEquals(40f, p.maxY(), 0f);
    }

    @Test
    public void relativeCommandsAndTheShortLinesWork() {
        CgVectorPath p = CgSvgPathData.parse("m10 10 h40 v30 l-40 0 z");
        assertEquals(10f, p.minX(), 0f);
        assertEquals(50f, p.maxX(), 0f);
        assertEquals(40f, p.maxY(), 0f);
    }

    @Test
    public void extraPairsAfterAMoveAreLines() {
        CgVectorPath p = CgSvgPathData.parse("M0 0 10 0 10 10");
        assertEquals(3, p.verbCount());
        assertEquals(Verb.LINE, p.verb(2));
    }

    @Test
    public void curvesStayCurvesAndASmoothOneReflects() {
        CgVectorPath cubic = CgSvgPathData.parse("M0 0 C10 0 20 10 20 20 S30 40 40 40");
        assertEquals(Verb.CUBIC, cubic.verb(1));
        assertEquals(Verb.CUBIC, cubic.verb(2));
        assertEquals(40f, cubic.maxX(), 0f);
        CgVectorPath quad = CgSvgPathData.parse("M0 0 Q10 10 20 0 T40 0");
        assertEquals(Verb.QUAD, quad.verb(2));
    }

    @Test
    public void anArcTakesItsFlagsWithNoSeparator() {
        CgVectorPath p = CgSvgPathData.parse("M0 0 a10 10 0 0110 10");
        assertTrue(p.verbCount() >= 2);
        assertEquals(10f, p.maxX(), 1e-3f);
    }

    @Test
    public void dataThatGoesWrongKeepsWhatCameBefore() {
        CgVectorPath p = CgSvgPathData.parse("M0 0 L10 0 L10 oops L20 20");
        assertEquals(2, p.verbCount());
        assertTrue(CgSvgPathData.parse("L10 10").isEmpty());
        assertTrue(CgSvgPathData.parse("   ").isEmpty());
        assertTrue(CgSvgPathData.parse(null).isEmpty());
    }

    @Test
    public void aCommandAfterACloseStartsFromTheStart() {
        CgVectorPath p = CgSvgPathData.parse("M10 10 L20 10 L20 20 Z L30 30");
        // M L L Z M L: the second contour starts where the first began
        assertEquals(6, p.verbCount());
        assertEquals(Verb.MOVE, p.verb(4));
    }

    @Test
    public void numbersRunTogetherWhereTheyCanBeTold() {
        CgVectorPath p = CgSvgPathData.parse("M.5.5L1e1-2.5e0");
        assertEquals(10f, p.maxX(), 0f);
        assertEquals(0.5f, p.maxY(), 0f);
        assertEquals(-2.5f, p.minY(), 0f);
    }

    @Test
    public void lengthSumsTheContours() {
        assertEquals(50f, CgVectorPath.builder().moveTo(0, 0).lineTo(30, 40).build().length(), 1e-3f);
        assertEquals(40f, CgSvgPathData.parse("M0 0 H10 V10 H0 Z").length(), 1e-3f);
        // a circle of radius 10, by sixteen pieces to the cubic, is close to 2 pi r
        assertEquals(62.83f, CgVectorPath.builder().addCircle(0, 0, 10).build().length(), 0.3f);
    }
}
