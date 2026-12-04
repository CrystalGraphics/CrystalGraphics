package com.crystalgraphics.vulkan.command;

import java.nio.IntBuffer;
import com.crystalgraphics.platform.rhi.binding.CgBindingLayout;
import com.crystalgraphics.platform.rhi.command.CgPassDesc;
import com.crystalgraphics.platform.rhi.command.CgRenderPass;
import com.crystalgraphics.platform.rhi.binding.CgBindingSet;
import com.crystalgraphics.platform.rhi.binding.CgBindings;
import com.crystalgraphics.platform.rhi.pipeline.CgGraphicsPipeline;
import com.crystalgraphics.platform.rhi.resource.CgGpuBuffer;
import com.crystalgraphics.vulkan.CgVulkanDevice;
import com.crystalgraphics.vulkan.binding.VulkanBindingSet;
import com.crystalgraphics.vulkan.resource.VulkanBuffer;
import com.crystalgraphics.vulkan.resource.VulkanPipeline;
import com.crystalgraphics.vulkan.resource.VulkanTexture;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkClearAttachment;
import org.lwjgl.vulkan.VkClearRect;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkExtent2D;
import org.lwjgl.vulkan.VkOffset2D;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkViewport;

import java.nio.ByteBuffer;
import java.util.List;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.KHRDynamicRendering.vkCmdEndRenderingKHR;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.vkCmdDrawIndexedIndirectCount;
import static org.lwjgl.vulkan.VK12.vkCmdDrawIndirectCount;

/**
 * One {@code vkCmdBeginRenderingKHR} instance. Bindings are pushed per draw into set 0, unless they are what set 0 already
 * holds ({@link VulkanDescriptors}); the viewport is positive, so
 * GL's clip space lands on the same memory rows it does on GL (plan/device-vulkan.md §6).
 */
final class VulkanPass implements CgRenderPass {

    private final CgVulkanDevice device;
    private final VulkanEncoder encoder;
    private final CgPassDesc desc;
    /** The attachments its begin moved, which its end returns to rest: bit i a colour, {@link #DEPTH_LAID} the depth. */
    private final int laid;
    static final int DEPTH_LAID = 1 << 31;
    private VulkanPipeline pipeline;
    /** Sets bound by index, bound again with each pipeline: a new layout may disturb them. */
    private final VulkanBindingSet[] sets = new VulkanBindingSet[8];
    /** Each set's dynamic offsets as bound, and how many: given again at each bind. */
    private final int[][] offsets = new int[8][MAX_DYNAMIC];
    private final int[] offsetCounts = new int[8];
    private static final int MAX_DYNAMIC = 16;

    VulkanPass(CgVulkanDevice device, VulkanEncoder encoder, CgPassDesc desc, int laid) {
        this.laid = laid;
        this.device = device;
        this.encoder = encoder;
        this.desc = desc;
    }

    private VkCommandBuffer cmd() {
        return device.host().commandBuffer();
    }

    @Override
    public void setPipeline(CgGraphicsPipeline p) {
        pipeline = (VulkanPipeline) p;
        vkCmdBindPipeline(cmd(), VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.pipeline);
        // A set made for another layout is the caller's to set again: binding it here would be invalid
        List<CgBindingLayout> layouts = pipeline.desc.layout().sets();
        for (int i = 0; i < sets.length; i++) {
            if (sets[i] == null) continue;
            if (i < layouts.size() && sets[i].layout() == layouts.get(i)) bind(i);
            else sets[i] = null;
        }
    }

    private void bind(int index) {
        if (index >= pipeline.desc.layout().sets().size()) return;
        try (MemoryStack stack = stackPush()) {
            vkCmdBindDescriptorSets(cmd(), VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.pipelineLayout, index,
                    stack.longs(sets[index].set), dynamicOffsets(stack, index));
        }
    }

    @Override
    public void pushBindings(CgBindings b) {
        if (b.count() == 0) return;
        if (pipeline == null) throw new IllegalStateException("Bindings pushed before a pipeline");
        VulkanDescriptors.push(device, cmd(), VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.pipelineLayout, pipeline.pushSet, b,
                encoder.graphicsPushed);
    }

    /** Set {@code index}'s dynamic offsets on {@code stack}; null where it has none. */
    private IntBuffer dynamicOffsets(MemoryStack stack, int index) {
        int n = offsetCounts[index];
        if (n == 0) return null;
        IntBuffer b = stack.mallocInt(n);
        for (int i = 0; i < n; i++) b.put(i, offsets[index][i]);
        return b;
    }

    @Override
    public void setBindingSet(int set, CgBindingSet bindings, int[] dynamicOffsets, int count) {
        int dynamic = bindings.layout().dynamicCount();
        if (count != dynamic || count > MAX_DYNAMIC) {
            throw new IllegalArgumentException(bindings.label() + " takes " + dynamic + " dynamic offsets; " + count + " given");
        }
        sets[set] = (VulkanBindingSet) bindings;
        System.arraycopy(dynamicOffsets, 0, offsets[set], 0, count);
        offsetCounts[set] = count;
        if (pipeline != null) bind(set);
    }

    @Override
    public void pushConstants(int offset, int value) {
        if (pipeline == null) throw new IllegalStateException("Push constants before a pipeline");
        try (MemoryStack stack = stackPush()) {
            vkCmdPushConstants(cmd(), pipeline.pipelineLayout, CgVulkanDevice.PUSH_CONSTANT_STAGES, offset, stack.ints(value));
        }
    }

    @Override
    public void pushConstants(int offset, ByteBuffer data) {
        if (pipeline == null) throw new IllegalStateException("Push constants before a pipeline");
        vkCmdPushConstants(cmd(), pipeline.pipelineLayout, CgVulkanDevice.PUSH_CONSTANT_STAGES, offset, data);
    }

    // Per draw: filled in VulkanScratch.

    @Override
    public void setVertexBuffer(int binding, CgGpuBuffer buffer, long offset) {
        VulkanScratch s = VulkanScratch.get(16);
        s.bytes.putLong(0, ((VulkanBuffer) buffer).buffer).putLong(8, offset);
        nvkCmdBindVertexBuffers(cmd(), binding, 1, s.address, s.address + 8);
    }

    @Override
    public void setIndexBuffer(CgGpuBuffer buffer, long offset, boolean wide) {
        vkCmdBindIndexBuffer(cmd(), ((VulkanBuffer) buffer).buffer, offset, wide ? VK_INDEX_TYPE_UINT32 : VK_INDEX_TYPE_UINT16);
    }

    @Override
    public void setViewport(float x, float y, float width, float height, float minDepth, float maxDepth) {
        VulkanScratch s = VulkanScratch.get(VkViewport.SIZEOF);
        s.bytes.putFloat(VkViewport.X, x).putFloat(VkViewport.Y, y).putFloat(VkViewport.WIDTH, width)
                .putFloat(VkViewport.HEIGHT, height).putFloat(VkViewport.MINDEPTH, minDepth)
                .putFloat(VkViewport.MAXDEPTH, maxDepth);
        nvkCmdSetViewport(cmd(), 0, 1, s.address);
    }

    @Override
    public void setScissor(int x, int y, int width, int height) {
        if (x < 0) { width += x; x = 0; }
        if (y < 0) { height += y; y = 0; }
        VulkanScratch s = VulkanScratch.get(VkRect2D.SIZEOF);
        s.bytes.putInt(VkRect2D.OFFSET + VkOffset2D.X, x).putInt(VkRect2D.OFFSET + VkOffset2D.Y, y)
                .putInt(VkRect2D.EXTENT + VkExtent2D.WIDTH, Math.max(0, width))
                .putInt(VkRect2D.EXTENT + VkExtent2D.HEIGHT, Math.max(0, height));
        nvkCmdSetScissor(cmd(), 0, 1, s.address);
    }

    @Override
    public void setDepthBias(float constant, float slope) {
        vkCmdSetDepthBias(cmd(), constant, 0f, slope);
    }

    @Override
    public void setStencilReference(int reference) {
        vkCmdSetStencilReference(cmd(), VK_STENCIL_FACE_FRONT_AND_BACK, reference);
    }

    @Override
    public void clearColor(int attachment, float r, float g, float b, float a, int x, int y, int width, int height) {
        try (MemoryStack stack = stackPush()) {
            VkClearAttachment.Buffer ca = VkClearAttachment.calloc(1, stack).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .colorAttachment(attachment);
            VulkanEncoder.color(ca.get(0).clearValue(), desc.colors().get(attachment).view().texture().desc().format(),
                    r, g, b, a);
            clear(stack, ca, x, y, width, height);
        }
    }

    @Override
    public void clearDepthStencil(boolean depth, float clearDepth, boolean stencil, int clearStencil,
                                  int x, int y, int width, int height) {
        int aspect = (depth ? VK_IMAGE_ASPECT_DEPTH_BIT : 0) | (stencil ? VK_IMAGE_ASPECT_STENCIL_BIT : 0);
        try (MemoryStack stack = stackPush()) {
            VkClearAttachment.Buffer ca = VkClearAttachment.calloc(1, stack).aspectMask(aspect);
            ca.get(0).clearValue().depthStencil().depth(clearDepth).stencil(clearStencil);
            clear(stack, ca, x, y, width, height);
        }
    }

    /** A clear rectangle inside the render area; an empty one is no clear. */
    private void clear(MemoryStack stack, VkClearAttachment.Buffer what, int x, int y, int width, int height) {
        int x0 = Math.max(0, x), y0 = Math.max(0, y);
        int x1 = Math.min(desc.width(), x + width), y1 = Math.min(desc.height(), y + height);
        if (x1 <= x0 || y1 <= y0) return;
        VkClearRect.Buffer rect = VkClearRect.calloc(1, stack).baseArrayLayer(0).layerCount(1);
        rect.get(0).rect().offset().set(x0, y0);
        rect.get(0).rect().extent().set(x1 - x0, y1 - y0);
        vkCmdClearAttachments(cmd(), what, rect);
    }

    @Override
    public void draw(int vertexCount, int instanceCount, int firstVertex, int firstInstance) {
        mark("draw", vertexCount, instanceCount);
        vkCmdDraw(cmd(), vertexCount, instanceCount, firstVertex, firstInstance);
    }

    @Override
    public void drawIndexed(int indexCount, int instanceCount, int firstIndex, int baseVertex, int firstInstance) {
        mark("draw indexed", indexCount, instanceCount);
        vkCmdDrawIndexed(cmd(), indexCount, instanceCount, firstIndex, baseVertex, firstInstance);
    }

    @Override
    public void drawIndirect(CgGpuBuffer buffer, long offset, int drawCount, int stride) {
        requireMultiDraw(drawCount);
        mark("draw indirect", drawCount, stride);
        vkCmdDrawIndirect(cmd(), ((VulkanBuffer) buffer).buffer, offset, drawCount, stride);
    }

    @Override
    public void drawIndexedIndirect(CgGpuBuffer buffer, long offset, int drawCount, int stride) {
        requireMultiDraw(drawCount);
        mark("draw indexed indirect", drawCount, stride);
        vkCmdDrawIndexedIndirect(cmd(), ((VulkanBuffer) buffer).buffer, offset, drawCount, stride);
    }

    @Override
    public void drawIndirectCount(CgGpuBuffer buffer, long offset, CgGpuBuffer count, long countOffset, int maxDraws,
                                  int stride) {
        requireIndirectCount();
        mark("draw indirect count", maxDraws, stride);
        vkCmdDrawIndirectCount(cmd(), ((VulkanBuffer) buffer).buffer, offset, ((VulkanBuffer) count).buffer, countOffset,
                maxDraws, stride);
    }

    @Override
    public void drawIndexedIndirectCount(CgGpuBuffer buffer, long offset, CgGpuBuffer count, long countOffset,
                                         int maxDraws, int stride) {
        requireIndirectCount();
        mark("draw indexed indirect count", maxDraws, stride);
        vkCmdDrawIndexedIndirectCount(cmd(), ((VulkanBuffer) buffer).buffer, offset, ((VulkanBuffer) count).buffer,
                countOffset, maxDraws, stride);
    }

    private void mark(String kind, int a, int b) {
        device.crumbs().mark(cmd(), kind, pipeline == null ? null : pipeline.desc.label(), a, b);
    }

    private void requireMultiDraw(int drawCount) {
        if (drawCount > 1 && !device.globals().multiDrawIndirect()) {
            throw new IllegalStateException("drawIndirect of " + drawCount + " commands: the device was created without "
                    + "multiDrawIndirect");
        }
    }

    private void requireIndirectCount() {
        if (!device.globals().indirectCount()) {
            throw new IllegalStateException("drawIndirectCount: the device was created without drawIndirectCount");
        }
    }

    /** Ends rendering; an attachment its begin laid goes back to rest for the next pass to read. */
    @Override
    public void end() {
        VkCommandBuffer cmd = cmd();
        vkCmdEndRenderingKHR(cmd);
        List<CgPassDesc.Color> colors = desc.colors();
        for (int i = 0; i < colors.size(); i++) {
            if ((laid & (1 << i)) != 0) settle(cmd, (VulkanTexture) colors.get(i).view().texture(), colors.get(i));
        }
        if (desc.depth() != null && (laid & DEPTH_LAID) != 0) {
            VulkanTexture t = (VulkanTexture) desc.depth().view().texture();
            device.barriers += t.transition(cmd, desc.depth().view().baseMip(), 1, desc.depth().view().baseLayer(), 1,
                    t.resting, VK_PIPELINE_STAGE_VERTEX_SHADER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
                            | VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT);
        }
        encoder.passEnded();
    }

    private void settle(VkCommandBuffer cmd, VulkanTexture t, CgPassDesc.Color c) {
        device.barriers += t.transition(cmd, c.view().baseMip(), 1, c.view().baseLayer(), 1, t.resting,
                VK_PIPELINE_STAGE_VERTEX_SHADER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT);
    }
}
