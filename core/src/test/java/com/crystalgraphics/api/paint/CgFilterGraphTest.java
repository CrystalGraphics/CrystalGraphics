package com.crystalgraphics.api.paint;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.crystalgraphics.api.paint.effect.CgFilter;
import com.crystalgraphics.api.paint.effect.CgFilterGraph;

/** The filter graph's building, equality and reach. */
public class CgFilterGraphTest {

    private static CgFilterGraph shadow() {
        CgFilterGraph.Builder g = CgFilterGraph.builder();
        int blur = g.blur(CgFilterGraph.SOURCE_ALPHA, 4f, 4f);
        int off = g.offset(blur, 3f, 5f);
        int tinted = g.composite(g.flood(0xAA000000), off, CgFilterGraph.Operator.IN);
        g.merge(tinted, CgFilterGraph.SOURCE_GRAPHIC);
        return g.build();
    }

    @Test
    public void nodesKeepTheirOrderAndInputs() {
        CgFilterGraph graph = shadow();
        assertEquals(5, graph.nodes().size());
        assertEquals(CgFilterGraph.Kind.MERGE, graph.nodes().get(4).kind());
        assertEquals(CgFilterGraph.SOURCE_GRAPHIC, graph.nodes().get(4).inputs()[1]);
    }

    @Test
    public void equalGraphsAreEqualAndOneFilterStep() {
        assertEquals(shadow(), shadow());
        assertEquals(shadow().hashCode(), shadow().hashCode());
        assertEquals(CgFilter.graph(shadow()), CgFilter.graph(shadow()));
        assertEquals(1, CgFilter.graph(shadow()).ops().size());
    }

    @Test
    public void reachCoversBlurAndOffset() {
        float[] out = new float[4];
        CgFilter.graph(shadow()).reach(1f, 0f, 0f, 1f, out);
        // 3 sigmas of 4 on every side, and 3 right, 5 down more
        assertEquals(12f, out[0], 1e-3f);
        assertEquals(15f, out[2], 1e-3f);
        assertEquals(17f, out[3], 1e-3f);
    }

    @Test(expected = IllegalArgumentException.class)
    public void aNodeReadsOnlyWhatIsMadeBeforeIt() {
        CgFilterGraph.builder().offset(3, 1f, 1f);
    }

    @Test(expected = IllegalStateException.class)
    public void anEmptyGraphIsRefused() {
        assertTrue(CgFilterGraph.builder().build() == null);
    }
}
