package com.crystalgraphics.svg.render;

import static org.junit.Assert.assertEquals;

import java.util.List;

import org.junit.Test;

import com.crystalgraphics.api.vector.CgVectorPath;

/** Where markers go on a path, and which way they face. */
public class SvgPathsTest {

    @Test
    public void aLineBendsAtItsMiddleVertex() {
        CgVectorPath path = CgVectorPath.builder().moveTo(0, 0).lineTo(10, 0).lineTo(10, 10).build();
        List<SvgPaths.Vertex> v = SvgPaths.vertices(path);
        assertEquals(3, v.size());
        assertEquals(0f, v.get(0).out(), 1e-5f);
        assertEquals(0f, v.get(1).in(), 1e-5f);
        assertEquals(Math.PI / 2, v.get(1).out(), 1e-5f);
        assertEquals(Math.PI / 2, v.get(2).in(), 1e-5f);
    }

    @Test
    public void aCurveLeavesAlongItsControlPoint() {
        CgVectorPath path = CgVectorPath.builder().moveTo(0, 0).cubicTo(0, 10, 10, 10, 10, 0).build();
        List<SvgPaths.Vertex> v = SvgPaths.vertices(path);
        assertEquals(2, v.size());
        assertEquals(Math.PI / 2, v.get(0).out(), 1e-5f);
        assertEquals(-Math.PI / 2, v.get(1).in(), 1e-5f);
    }

    @Test
    public void aClosedShapeEndsOnItsStart() {
        CgVectorPath path = CgVectorPath.builder().moveTo(0, 0).lineTo(5, 0).lineTo(5, 5).close().build();
        List<SvgPaths.Vertex> v = SvgPaths.vertices(path);
        assertEquals(4, v.size());
        assertEquals(0f, v.get(3).x(), 0f);
        assertEquals(0f, v.get(3).y(), 0f);
        // Both ends of the loop bend from the closing line, up and left, into the first, rightward
        assertEquals(v.get(3).in(), v.get(0).in(), 1e-5f);
        assertEquals(v.get(0).out(), v.get(3).out(), 1e-5f);
        assertEquals(-3 * Math.PI / 4, v.get(0).in(), 1e-5f);
    }

    /** An arc is one segment in as many cubics as it takes, however the path was moved or joined. */
    @Test
    public void anArcHasNoVertexInsideIt() {
        CgVectorPath arc = CgVectorPath.builder().moveTo(0, 0).arcTo(10, 10, 0, true, true, 10, -10).lineTo(20, -10).build();
        CgVectorPath joined = CgVectorPath.builder().moveTo(-5, 0).lineTo(-1, 0).add(arc.transformed(2, 2, 0, 0)).build();

        assertEquals(3, SvgPaths.vertices(arc).size());
        List<SvgPaths.Vertex> v = SvgPaths.vertices(joined);
        assertEquals(5, v.size());
        // Three quarters of a turn: leaves leftward, arrives heading down
        assertEquals(Math.PI, Math.abs(v.get(2).out()), 1e-4f);
        assertEquals(Math.PI / 2, v.get(3).in(), 1e-4f);
        assertEquals(20f, v.get(3).x(), 1e-4f);
    }

    @Test
    public void closingWhereItStartedArrivesAsItLeft() {
        CgVectorPath path = CgVectorPath.builder().moveTo(0, 0).lineTo(5, 0).lineTo(0, 0).close().build();
        List<SvgPaths.Vertex> v = SvgPaths.vertices(path);
        assertEquals(0f, v.get(3).in(), 1e-5f);
    }
}
