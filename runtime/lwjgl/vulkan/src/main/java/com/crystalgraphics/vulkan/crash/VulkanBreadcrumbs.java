package com.crystalgraphics.vulkan.crash;

import com.crystalgraphics.vulkan.host.CgVulkanHost;
import org.lwjgl.vulkan.VkCommandBuffer;

import static org.lwjgl.vulkan.NVDeviceDiagnosticCheckpoints.vkCmdSetCheckpointNV;

/**
 * What the GPU was given, in order: a marker before each pass, draw, dispatch and copy, so that after a lost device
 * {@link VulkanCrashReport} can say which one it was on. Does nothing on a device without
 * {@code VK_NV_device_diagnostic_checkpoints}.
 *
 * <pre>{@code
 * crumbs.mark(cmd, "draw", pipelineLabel, vertexCount, instanceCount);
 * vkCmdDraw(cmd, ...);
 * }</pre>
 *
 * <p>Names are kept by reference and nothing is allocated, so pass labels that already exist. Owner thread only.</p>
 */
public final class VulkanBreadcrumbs {

    /** A power of two, past what the frames in flight record. */
    private static final int SIZE = 1 << 16, MASK = SIZE - 1;

    private final CgVulkanHost host;
    private final boolean on;
    private final long[] seqs, frames;
    private final String[] kinds, names;
    private final int[] first, second;
    private long seq;

    public VulkanBreadcrumbs(CgVulkanHost host) {
        this.host = host;
        on = host.checkpoints();
        int n = on ? SIZE : 0;
        seqs = new long[n];
        frames = new long[n];
        kinds = new String[n];
        names = new String[n];
        first = new int[n];
        second = new int[n];
    }

    public boolean on() {
        return on;
    }

    public void mark(VkCommandBuffer cmd, String kind, String name, int a, int b) {
        if (!on) return;
        // From 1: a zero marker is a null pointer
        long s = ++seq;
        int i = (int) (s & MASK);
        seqs[i] = s;
        frames[i] = host.frameIndex();
        kinds[i] = kind;
        names[i] = name;
        first[i] = a;
        second[i] = b;
        vkCmdSetCheckpointNV(cmd, s);
    }

    /** The newest marker recorded; 0 before any. */
    long newest() {
        return seq;
    }

    /** Marker {@code s} as a line, or null once the ring has passed it. */
    String describe(long s) {
        if (!on || s <= 0 || s > seq) return null;
        int i = (int) (s & MASK);
        if (seqs[i] != s) return null;
        return "#" + s + " frame " + frames[i] + "  " + kinds[i] + " '" + names[i] + "' " + first[i] + ", " + second[i];
    }
}
