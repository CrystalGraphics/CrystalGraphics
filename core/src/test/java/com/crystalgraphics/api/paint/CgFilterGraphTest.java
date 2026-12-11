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

    @Test
    public void shaderNodesCarryTheNumbersTheShaderReads() {
        CgFilterGraph.Builder g = CgFilterGraph.builder();
        int noise = g.turbulence(0.05f, 0.1f, 3, 7f, true);
        int shifted = g.displace(CgFilterGraph.SOURCE_GRAPHIC, noise, 12f, 0, 1);
        g.convolve(shifted, 3, 3, new float[] {0, -1, 0, -1, 5, -1, 0, -1, 0}, 1f, 0f, 1, 1, 0, false);
        CgFilterGraph graph = g.build();
        float[] t = graph.nodes().get(0).values();
        assertEquals(CgFilterGraph.SHADER_VALUES, t.length);
        assertEquals(0.1f, t[1], 0f);
        assertEquals(3f, t[2], 0f);
        assertEquals(12f, graph.nodes().get(1).values()[0], 0f);
        assertEquals(5f, graph.nodes().get(2).values()[20 + 4], 0f);
        float[] reach = new float[4];
        graph.reach(1f, 0f, 0f, 1f, reach);
        assertEquals("a displacement reaches half its scale", 6f, reach[0], 1e-4f);
    }

    @Test
    public void aTableLongerThanEightIsSampledDown() {
        float[] table = new float[16];
        for (int i = 0; i < 16; i++) table[i] = i;
        CgFilterGraph.Transfer t = new CgFilterGraph.Transfer(CgFilterGraph.TransferType.TABLE, table, 0f, 0f, 0f);
        CgFilterGraph.Builder g = CgFilterGraph.builder();
        g.transfer(CgFilterGraph.SOURCE_GRAPHIC, t, CgFilterGraph.Transfer.IDENTITY, CgFilterGraph.Transfer.IDENTITY,
                CgFilterGraph.Transfer.IDENTITY);
        float[] v = g.build().nodes().get(0).values();
        assertEquals(8f, v[4], 0f);
        assertEquals(0f, v[20], 0f);
        assertEquals(15f, v[27], 0f);
    }
}
