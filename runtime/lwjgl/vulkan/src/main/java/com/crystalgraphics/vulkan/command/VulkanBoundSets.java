package com.crystalgraphics.vulkan.command;

import com.crystalgraphics.platform.rhi.binding.CgBindingSet;
import com.crystalgraphics.vulkan.binding.VulkanBindingSet;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.Arrays;

import static org.lwjgl.vulkan.VK10.nvkCmdBindDescriptorSets;

/**
 * The descriptor sets a pass has bound by index, and their dynamic offsets: kept by the encoder and reused by each
 * pass, and bound through {@link VulkanScratch}, so neither a pass nor a bind allocates.
 *
 * <pre>{@code
 * bound.clear();                                              // a pass begins
 * bound.put(set, bindings, dynamicOffsets, count);
 * bound.bind(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, set);
 * }</pre>
 */
final class VulkanBoundSets {

    static final int SETS = 8, MAX_DYNAMIC = 16;

    final VulkanBindingSet[] sets = new VulkanBindingSet[SETS];
    private final int[] offsets = new int[SETS * MAX_DYNAMIC];
    private final int[] counts = new int[SETS];

    void clear() {
        Arrays.fill(sets, null);
    }

    void put(int set, CgBindingSet bindings, int[] dynamicOffsets, int count) {
        int dynamic = bindings.layout().dynamicCount();
        if (count != dynamic || count > MAX_DYNAMIC) {
            throw new IllegalArgumentException(bindings.label() + " takes " + dynamic + " dynamic offsets; " + count + " given");
        }
        sets[set] = (VulkanBindingSet) bindings;
        System.arraycopy(dynamicOffsets, 0, offsets, set * MAX_DYNAMIC, count);
        counts[set] = count;
    }

    void bind(VkCommandBuffer cmd, int bindPoint, long layout, int index) {
        int n = counts[index];
        VulkanScratch s = VulkanScratch.get(8 + MAX_DYNAMIC * 4);
        s.bytes.putLong(0, sets[index].set);
        for (int i = 0; i < n; i++) s.bytes.putInt(8 + i * 4, offsets[index * MAX_DYNAMIC + i]);
        nvkCmdBindDescriptorSets(cmd, bindPoint, layout, index, 1, s.address, n, n == 0 ? 0L : s.address + 8);
    }
}
