package com.crystalgraphics.vulkan.command;

import com.crystalgraphics.platform.rhi.command.CgAccess;
import com.crystalgraphics.variable.CgVar;

import java.util.Arrays;

import com.crystalgraphics.platform.rhi.command.CgCommandList;
import com.crystalgraphics.platform.rhi.command.CgComputePass;
import com.crystalgraphics.platform.rhi.command.CgPassDesc;
import com.crystalgraphics.platform.rhi.command.CgRenderPass;
import com.crystalgraphics.platform.rhi.command.CgTransition;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.platform.rhi.resource.CgGpuBuffer;
import com.crystalgraphics.platform.rhi.resource.CgGpuSampler;
import com.crystalgraphics.platform.rhi.resource.CgGpuTexture;
import com.crystalgraphics.platform.rhi.resource.CgTextureRegion;
import com.crystalgraphics.platform.rhi.resource.CgTextureView;
import com.crystalgraphics.platform.rhi.sync.CgTimerQuery;
import com.crystalgraphics.vulkan.CgVulkanDevice;
import com.crystalgraphics.vulkan.format.VulkanFormats;
import com.crystalgraphics.vulkan.resource.VulkanBuffer;
import com.crystalgraphics.vulkan.memory.VulkanStaging;
import com.crystalgraphics.vulkan.resource.VulkanTexture;
import com.crystalgraphics.vulkan.sync.VulkanTimerQuery;
import com.crystalgraphics.vulkan.memory.VulkanUploadSplit;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkClearDepthStencilValue;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkExtent2D;
import org.lwjgl.vulkan.VkExtent3D;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageCopy;
import org.lwjgl.vulkan.VkImageResolve;
import org.lwjgl.vulkan.VkImageSubresourceLayers;
import org.lwjgl.vulkan.VkOffset3D;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.KHRDynamicRendering.VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO_KHR;
import static org.lwjgl.vulkan.KHRDynamicRendering.VK_STRUCTURE_TYPE_RENDERING_INFO_KHR;
import static org.lwjgl.vulkan.KHRDynamicRendering.nvkCmdBeginRenderingKHR;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.VK_QUEUE_FAMILY_EXTERNAL;
import static org.lwjgl.vulkan.VK12.vkResetQueryPool;

/**
 * The frame's commands outside a pass. Where the device infers, every transfer is fenced by a global barrier on each
 * side and leaves each texture it touched back in its resting layout: coarse, and correct (plan/device-vulkan.md §5).
 * Explicit ({@link #EXPLICIT}), it records the transitions it is told and no other. Copies into textures
 * one after another share one fence, and one call where they share a source and a texture, until anything else is
 * recorded ({@link #endCopies}).
 *
 * <p>Where the host has a transfer queue, a copy into an image only that queue has used is recorded there instead
 * (plan/crystalgraphics/render-async-uploads.md §4c), as is a buffer copy or write inside {@link #beginTransfer}. The
 * batch is submitted, and the frame's queue made to wait for it, at the first work on the frame's queue that touches
 * an image or buffer it wrote, at the next pass, or at the frame's end; mipmaps asked of one meanwhile are generated
 * then.</p>
 */
public final class VulkanEncoder implements CgCommandList {

    /** The device moves no layout and fences no transfer it was not told to (rhi-milestones G1). */
    public static final CgVar.Bool EXPLICIT = CgVar.bool("crystalgraphics.vulkan.explicit", false, CgVar.DEV | CgVar.RESTART,
            "The Vulkan device records only the transitions it is told: a graph's. False, it also lays attachments,"
                    + " storage images and copies itself.");
    /** Where a texture back at rest may be used next: any shader, as an attachment, or copied. */
    private static final int RESTED_STAGES = VK_PIPELINE_STAGE_VERTEX_SHADER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
            | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
            | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT;
    private static final int RESTED_ACCESS = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT
            | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
            | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT;

    private final boolean explicit = EXPLICIT.get();
    private final VulkanBarriers.Batch moves = new VulkanBarriers.Batch();
    /** Split transitions begun as events and not yet ended, each with its event. */
    private CgTransition[] splitOf = new CgTransition[8];
    private long[] splitEvent = new long[8];
    private int splits;
    /** What {@link #imageBarrier} states, one entry at a time. */
    private final CgTransition single = new CgTransition();

    /** A rested texture's readers. Compute too: an async pass's command buffer keeps only that stage of these. */
    private static final int SHADER_STAGES = VK_PIPELINE_STAGE_VERTEX_SHADER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
            | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;

    private final CgVulkanDevice device;
    private VulkanPass open;
    private VulkanComputePass openCompute;
    /** What each bind point last pushed, forgotten as a pass of its kind begins. */
    final VulkanDescriptors.Pushed graphicsPushed = new VulkanDescriptors.Pushed(),
            computePushed = new VulkanDescriptors.Pushed();
    /* One pass is open at a time, so its bound sets are kept here and reused */
    final VulkanBoundSets graphicsBound = new VulkanBoundSets(), computeBound = new VulkanBoundSets();
    private boolean inAsync;
    /** Inside {@link #beginTransfer}; and whether the bracket's copies there are ordered after earlier ones yet. */
    private boolean inTransfer, transferOrdered;
    /** The transfer batch being recorded, and whether anything has been. */
    private long batch = 1;
    private boolean transfersRecorded;
    private final List<VulkanTexture> mipmapsOwed = new ArrayList<>();

    /** Regions one batched copy call holds at most, and rectangles a run remembers before fencing its own writes. */
    private static final int RUN_REGIONS = 64, RUN_WRITTEN = 256;
    /**
     * The run: texture copies on the frame's queue since its last other command, fenced as one copy is. Copies sharing
     * a source and a texture wait in {@link #regions} to be one call.
     */
    private boolean runOpen;
    private final List<VulkanTexture> runTextures = new ArrayList<>();
    private final ByteBuffer regions = ByteBuffer.allocateDirect(RUN_REGIONS * VkBufferImageCopy.SIZEOF)
            .order(ByteOrder.nativeOrder());
    private final long regionsAddress = MemoryUtil.memAddress(regions);
    private VulkanBuffer pendingSrc;
    private VulkanTexture pendingDst;
    private int pending;
    /** What the run wrote since its last fence: per entry mip, first layer, end layer, then x, y, z and their ends. */
    private final VulkanTexture[] writtenIn = new VulkanTexture[RUN_WRITTEN];
    private final int[] written = new int[RUN_WRITTEN * 9];
    private int writtenCount;
    /**
     * Buffer and memory barriers since the last command, held as one global memory barrier and recorded before the
     * next: Unreal's Vulkan RHI does the same (VulkanBarriers.cpp, GVulkanUseMemoryBarrierOpt), drivers treating a
     * buffer barrier as global anyway. A kernel reading three buffers cost three barrier calls.
     */
    private boolean held;
    private int heldSrcStage, heldSrcAccess, heldDstStage, heldDstAccess;

    public VulkanEncoder(CgVulkanDevice device) {
        this.device = device;
    }

    public VulkanPass openPass() { return open; }

    /** Whether the device moves layouts and fences transfers itself: not explicit. */
    boolean infers() { return !explicit; }

    /** Whether a pass is open: what a host checks before taking its command stream back. */
    public boolean passOpen() { return open != null; }

    void passEnded() { open = null; }

    void computeEnded() { openCompute = null; }

    private VkCommandBuffer cmd() {
        endCopies();
        return device.host().commandBuffer();
    }

    private void outsidePass(String what) {
        if (open != null) throw new IllegalStateException(what + " inside a pass");
    }

    // ── the transfer queue ─────────────────────────────────────────────────────

    /** Before work on the frame's queue touches {@code t}: its copies still being recorded on the transfer queue land first. */
    private void use(VulkanTexture t) {
        if (transfersRecorded && t.transferBatch == batch) syncTransfers();
    }

    private void use(VulkanBuffer b) {
        if (transfersRecorded && b.transferBatch == batch) syncTransfers();
    }

    /**
     * Submits the copies recorded on the transfer queue, makes what the frame's queue records from here wait for
     * them, then generates the mipmaps owed meanwhile. Outside a pass; nothing when none were recorded.
     */
    public void syncTransfers() {
        endCopies();
        if (!transfersRecorded) return;
        transfersRecorded = false;
        transferOrdered = false;
        batch++;
        device.host().waitTransfers(device.host().submitTransfers());
        for (int i = 0; i < mipmapsOwed.size(); i++) {
            VulkanTexture t = mipmapsOwed.get(i);
            t.mipmapsOwed = false;
            mipmaps(t);
        }
        mipmapsOwed.clear();
    }

    /** Whether a copy into {@code t} goes on the transfer queue: one only it has used, a colour image, outside async work. */
    private boolean viaTransfer(VulkanTexture t, long srcOffset) {
        return t.transferOnly && !inAsync && openCompute == null && (srcOffset & 3) == 0
                && copyAspect(t) == VK_IMAGE_ASPECT_COLOR_BIT && device.host().asyncTransfer();
    }

    /** A new texture of the same desc would go through {@link #viaTransfer}; this one no longer does. */
    @Override
    public boolean writeWaitsForFrame(CgGpuTexture texture) {
        VulkanTexture t = (VulkanTexture) texture;
        return !t.transferOnly && !t.borrowed() && !inAsync && openCompute == null
                && copyAspect(t) == VK_IMAGE_ASPECT_COLOR_BIT && device.host().asyncTransfer();
    }

    /** Whether a buffer copy goes on the transfer queue: inside {@link #beginTransfer}, where the host has one. */
    private boolean buffersViaTransfer() {
        return inTransfer && device.host().asyncTransfer();
    }

    /**
     * The transfer queue's command buffer for a buffer copy. The bracket's first is ordered after every copy recorded
     * there before it: kept content, then what lands over it, are two brackets.
     */
    private VkCommandBuffer transferBuffers() {
        VkCommandBuffer cmd = device.host().transferCommandBuffer();
        if (!transferOrdered) {
            VulkanBarriers.global(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT);
            device.barriers++;
            transferOrdered = true;
        }
        return cmd;
    }

    private void wroteOnTransfer(VulkanBuffer dst) {
        dst.transferBatch = batch;
        transfersRecorded = true;
        device.transferCopies++;
        device.transferBufferCopies++;
    }

    @Override
    public void beginTransfer() {
        outsidePass("beginTransfer");
        if (openCompute != null) throw new IllegalStateException("beginTransfer inside a compute pass");
        if (inAsync) throw new IllegalStateException("beginTransfer inside async work");
        outsideTransfer("beginTransfer");
        inTransfer = true;
        transferOrdered = false;
    }

    @Override
    public void endTransfer() {
        if (!inTransfer) throw new IllegalStateException("endTransfer with no transfer open");
        inTransfer = false;
    }

    private void outsideTransfer(String what) {
        if (inTransfer) throw new IllegalStateException(what + " inside a transfer");
    }

    // ── passes ─────────────────────────────────────────────────────────────────

    @Override
    public CgComputePass beginCompute(String label) {
        outsidePass("beginCompute");
        if (openCompute != null) throw new IllegalStateException("beginCompute inside a compute pass");
        outsideTransfer("beginCompute");
        syncTransfers();
        computePushed.forget();
        device.crumbs().mark(cmd(), "compute pass", label, 0, 0);
        openCompute = new VulkanComputePass(device, this);
        return openCompute;
    }

    @Override
    public void bufferBarrier(CgGpuBuffer buffer, int from, int to) {
        outsidePass("bufferBarrier");
        use((VulkanBuffer) buffer);
        hold(from, to);
    }

    /** Into the held barrier, after closing the copy run: what was recorded before it stays before it. */
    private void hold(int from, int to) {
        if (runOpen) endCopies();
        held = true;
        heldSrcStage |= VulkanAccess.stage(from);
        heldSrcAccess |= VulkanAccess.access(from);
        heldDstStage |= VulkanAccess.stage(to);
        heldDstAccess |= VulkanAccess.access(to);
    }

    private void release(VkCommandBuffer cmd) {
        if (!held) return;
        held = false;
        VulkanBarriers.global(cmd, heldSrcStage, heldSrcAccess, heldDstStage, heldDstAccess);
        device.barriers++;
        heldSrcStage = heldSrcAccess = heldDstStage = heldDstAccess = 0;
    }

    @Override
    public void imageBarrier(CgGpuTexture texture, int from, int to) {
        outsidePass("imageBarrier");
        if (explicit) {
            VulkanTexture t = (VulkanTexture) texture;
            transition(single.clear().texture(t, 0, t.desc().mips(), 0, t.layers, from, to));
            single.clear();
            return;
        }
        VulkanTexture t = (VulkanTexture) texture;
        use(t);
        device.barriers += t.barrier(cmd(), VulkanAccess.layout(to, t.resting), VulkanAccess.stage(from),
                VulkanAccess.access(from), (to & CgAccess.RESTING) != 0 ? RESTED_STAGES : VulkanAccess.stage(to),
                (to & CgAccess.RESTING) != 0 ? RESTED_ACCESS : VulkanAccess.access(to));
    }

    @Override
    public void memoryBarrier(int from, int to) {
        outsidePass("memoryBarrier");
        hold(from, to);
    }

    /**
     * Explicit, from the stated layouts as one batch, a texture's record checked against each statement; otherwise each
     * from its recorded layout, as before. {@link CgAccess#RESTING} on either side is the texture's resting layout.
     */
    @Override
    public void transition(CgTransition t) {
        outsidePass("transition");
        if (explicit) {
            // Before the command buffer is taken: landing the transfer queue's copies hands a hosted device's to its host
            for (int i = 0; i < t.count(); i++) {
                if (t.buffer(i) != null) use((VulkanBuffer) t.buffer(i));
                else use((VulkanTexture) t.image(i));
            }
            VkCommandBuffer cmd = cmd();
            fill(t, cmd, true);
            device.barriers += moves.record(cmd);
            return;
        }
        for (int i = 0; i < t.count(); i++) {
            int from = t.from(i), to = t.to(i);
            if (t.buffer(i) != null) {
                bufferBarrier(t.buffer(i), from, to);
                continue;
            }
            VulkanTexture texture = (VulkanTexture) t.image(i);
            use(texture);
            boolean rest = (to & CgAccess.RESTING) != 0;
            device.barriers += texture.depend(cmd(), t.baseMip(i), t.mips(i), t.baseLayer(i), t.layers(i),
                    VulkanAccess.layout(to, texture.resting), VulkanAccess.stage(from), VulkanAccess.access(from),
                    rest ? RESTED_STAGES : VulkanAccess.stage(to), rest ? RESTED_ACCESS : VulkanAccess.access(to));
        }
    }

    /** {@code t} into {@link #moves} as stated; with {@code update}, each texture's record moves with it. */
    private void fill(CgTransition t, VkCommandBuffer cmd, boolean update) {
        moves.clear();
        for (int i = 0; i < t.count(); i++) {
            int from = t.from(i), to = t.to(i);
            if (t.buffer(i) != null) {
                use((VulkanBuffer) t.buffer(i));
                moves.memory(VulkanAccess.stage(from), VulkanAccess.access(from), VulkanAccess.stage(to),
                        VulkanAccess.access(to));
                continue;
            }
            VulkanTexture texture = (VulkanTexture) t.image(i);
            use(texture);
            boolean fromRest = from == 0 || (from & CgAccess.RESTING) != 0, toRest = (to & CgAccess.RESTING) != 0;
            int oldLayout = fromRest ? texture.resting : VulkanAccess.layout(from);
            texture.stated(moves, cmd, t.baseMip(i), t.mips(i), t.baseLayer(i), t.layers(i), oldLayout,
                    fromRest ? VulkanTexture.srcStage(oldLayout) : VulkanAccess.stage(from),
                    fromRest ? VulkanTexture.srcAccess(oldLayout) : VulkanAccess.access(from),
                    toRest ? texture.resting : VulkanAccess.layout(to), toRest ? RESTED_STAGES : VulkanAccess.stage(to),
                    toRest ? RESTED_ACCESS : VulkanAccess.access(to), update);
        }
    }

    /**
     * Explicit under synchronization2, an event set once the work before is done; otherwise nothing here, and the
     * whole transition at {@link #endTransitions}.
     */
    @Override
    public void beginTransitions(CgTransition t) {
        outsidePass("beginTransitions");
        if (!explicit) return;
        VkCommandBuffer cmd = cmd();
        if (!VulkanBarriers.Batch.splits(cmd)) return;
        fill(t, cmd, false);
        long event = device.events().take(device.frameIndex(), device.retiredFrame());
        moves.set(cmd, event);
        if (splits == splitOf.length) {
            splitOf = Arrays.copyOf(splitOf, splits * 2);
            splitEvent = Arrays.copyOf(splitEvent, splits * 2);
        }
        splitOf[splits] = t;
        splitEvent[splits++] = event;
    }

    @Override
    public void endTransitions(CgTransition t) {
        outsidePass("endTransitions");
        for (int i = 0; i < splits; i++) {
            if (splitOf[i] != t) continue;
            long event = splitEvent[i];
            splitOf[i] = splitOf[--splits];
            splitEvent[i] = splitEvent[splits];
            splitOf[splits] = null;
            VkCommandBuffer cmd = cmd();
            fill(t, cmd, true);
            moves.waitFor(cmd, event);
            device.barriers++;
            return;
        }
        transition(t);
    }

    /** Nothing to lift: this device puts no barrier between dispatches it was not asked for. */
    @Override
    public void beginStorageOverlap() {
        outsidePass("beginStorageOverlap");
    }

    @Override
    public void endStorageOverlap() {
        outsidePass("endStorageOverlap");
    }

    @Override
    public CgRenderPass beginPass(CgPassDesc desc) {
        outsidePass("beginPass");
        if (openCompute != null) throw new IllegalStateException("beginPass inside a compute pass");
        outsideTransfer("beginPass");
        syncTransfers();
        VkCommandBuffer cmd = cmd();
        int laid = 0;
        if (infers()) {
            for (int i = 0; i < desc.colors().size(); i++) {
                if (toAttachment(cmd, desc.colors().get(i).view(), VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                        VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                        VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT) > 0) {
                    laid |= 1 << i;
                }
            }
            if (desc.depth() != null && toAttachment(cmd, desc.depth().view(), desc.depth().readOnly()
                            ? VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL,
                    VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
                    desc.depth().readOnly() ? VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                            : VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT) > 0) {
                laid |= VulkanPass.DEPTH_LAID;
            }
        }
        // In VulkanScratch: the rendering info, each colour attachment, then depth and stencil.
        int n = desc.colors().size(), size = VkRenderingAttachmentInfo.SIZEOF;
        int colorsAt = (VkRenderingInfo.SIZEOF + 7) & ~7, depthAt = colorsAt + n * size, stencilAt = depthAt + size;
        VulkanScratch s = VulkanScratch.get(stencilAt + size);
        ByteBuffer m = s.zero(stencilAt + size);
        int extent = VkRenderingInfo.RENDERAREA + VkRect2D.EXTENT;
        m.putInt(VkRenderingInfo.STYPE, VK_STRUCTURE_TYPE_RENDERING_INFO_KHR)
                .putInt(extent + VkExtent2D.WIDTH, desc.width()).putInt(extent + VkExtent2D.HEIGHT, desc.height())
                .putInt(VkRenderingInfo.LAYERCOUNT, 1)
                .putInt(VkRenderingInfo.COLORATTACHMENTCOUNT, n)
                .putLong(VkRenderingInfo.PCOLORATTACHMENTS, n == 0 ? 0L : s.address + colorsAt);
        for (int i = 0; i < n; i++) {
            CgPassDesc.Color c = desc.colors().get(i);
            VulkanTexture t = (VulkanTexture) c.view().texture();
            int at = colorsAt + i * size;
            attachment(m, at, t.view(device.vk(), c.view(), true), VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                    load(c.load()), store(c.store()));
            int color = at + VkRenderingAttachmentInfo.CLEARVALUE + VkClearValue.COLOR;
            if (t.desc().format().numeric() == CgFormat.Numeric.INT) {
                int ints = color + VkClearColorValue.INT32;
                m.putInt(ints, (int) c.r()).putInt(ints + 4, (int) c.g()).putInt(ints + 8, (int) c.b())
                        .putInt(ints + 12, (int) c.a());
            } else {
                int floats = color + VkClearColorValue.FLOAT32;
                m.putFloat(floats, c.r()).putFloat(floats + 4, c.g()).putFloat(floats + 8, c.b())
                        .putFloat(floats + 12, c.a());
            }
        }
        CgPassDesc.Depth d = desc.depth();
        if (d != null) {
            VulkanTexture t = (VulkanTexture) d.view().texture();
            long view = t.view(device.vk(), d.view(), true);
            if ((t.aspect & VK_IMAGE_ASPECT_DEPTH_BIT) != 0) {
                depthStencil(m, depthAt, view, load(d.depthLoad()), store(d.store()), d);
                m.putLong(VkRenderingInfo.PDEPTHATTACHMENT, s.address + depthAt);
            }
            if ((t.aspect & VK_IMAGE_ASPECT_STENCIL_BIT) != 0) {
                depthStencil(m, stencilAt, view, load(d.stencilLoad()), store(d.store()), d);
                m.putLong(VkRenderingInfo.PSTENCILATTACHMENT, s.address + stencilAt);
            }
        }
        device.crumbs().mark(cmd, "pass", desc.label(), desc.width(), desc.height());
        nvkCmdBeginRenderingKHR(cmd, s.address);
        graphicsPushed.forget();
        open = new VulkanPass(device, this, desc, laid);
        return open;
    }

    private static void attachment(ByteBuffer m, int at, long view, int layout, int load, int store) {
        m.putInt(at + VkRenderingAttachmentInfo.STYPE, VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO_KHR)
                .putLong(at + VkRenderingAttachmentInfo.IMAGEVIEW, view)
                .putInt(at + VkRenderingAttachmentInfo.IMAGELAYOUT, layout)
                .putInt(at + VkRenderingAttachmentInfo.LOADOP, load)
                .putInt(at + VkRenderingAttachmentInfo.STOREOP, store);
    }

    private static void depthStencil(ByteBuffer m, int at, long view, int load, int store, CgPassDesc.Depth d) {
        attachment(m, at, view, d.readOnly() ? VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL
                : VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL, load, store);
        int clear = at + VkRenderingAttachmentInfo.CLEARVALUE + VkClearValue.DEPTHSTENCIL;
        m.putFloat(clear + VkClearDepthStencilValue.DEPTH, d.clearDepth())
                .putInt(clear + VkClearDepthStencilValue.STENCIL, d.clearStencil());
    }

    /** Answers the barriers recorded: none where it was laid already. */
    private int toAttachment(VkCommandBuffer cmd, CgTextureView v, int layout, int stage, int access) {
        VulkanTexture t = (VulkanTexture) v.texture();
        int barriers = t.transition(cmd, v.baseMip(), 1, v.baseLayer(), 1, layout, stage, access);
        device.barriers += barriers;
        return barriers;
    }

    static void color(VkClearValue value, CgFormat format, float r, float g, float b, float a) {
        if (format.numeric() == CgFormat.Numeric.INT) {
            value.color().int32(0, (int) r).int32(1, (int) g).int32(2, (int) b).int32(3, (int) a);
        } else {
            value.color().float32(0, r).float32(1, g).float32(2, b).float32(3, a);
        }
    }

    private static int load(CgPassDesc.LoadOp op) {
        switch (op) {
            case CLEAR: return VK_ATTACHMENT_LOAD_OP_CLEAR;
            case DONT_CARE: return VK_ATTACHMENT_LOAD_OP_DONT_CARE;
            default: return VK_ATTACHMENT_LOAD_OP_LOAD;
        }
    }

    private static int store(CgPassDesc.StoreOp op) {
        return op == CgPassDesc.StoreOp.DONT_CARE ? VK_ATTACHMENT_STORE_OP_DONT_CARE : VK_ATTACHMENT_STORE_OP_STORE;
    }

    // ── transfers ──────────────────────────────────────────────────────────────

    private void before(VkCommandBuffer cmd) {
        if (!infers()) return;
        VulkanBarriers.global(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_ACCESS_MEMORY_WRITE_BIT,
                VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT);
        device.barriers++;
    }

    private void after(VkCommandBuffer cmd) {
        if (!infers()) return;
        VulkanBarriers.global(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                VK_PIPELINE_STAGE_ALL_COMMANDS_BIT | VK_PIPELINE_STAGE_HOST_BIT,
                VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT | VK_ACCESS_HOST_READ_BIT);
        device.barriers++;
    }

    private void to(VkCommandBuffer cmd, VulkanTexture t, int mip, int mips, int layer, int layers, int layout) {
        if (!infers()) return;
        int access = layout == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL ? VK_ACCESS_TRANSFER_READ_BIT : VK_ACCESS_TRANSFER_WRITE_BIT;
        device.barriers += t.transition(cmd, mip, mips, layer, layers, layout, VK_PIPELINE_STAGE_TRANSFER_BIT, access);
    }

    private void rest(VkCommandBuffer cmd, VulkanTexture t, int mip, int mips, int layer, int layers) {
        if (!infers()) return;
        device.barriers += t.transition(cmd, mip, mips, layer, layers, t.resting,
                SHADER_STAGES | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT,
                VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                        | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
    }

    /** Takes another API's image from it for a read, or gives it back. It never leaves {@code GENERAL}. */
    private void owns(VkCommandBuffer cmd, VulkanTexture t, boolean take) {
        int ours = device.host().queueFamily();
        VulkanBarriers.external(cmd, t.image, t.aspect, take ? VK_QUEUE_FAMILY_EXTERNAL : ours,
                take ? ours : VK_QUEUE_FAMILY_EXTERNAL, take ? VK_ACCESS_TRANSFER_READ_BIT : 0);
        device.barriers++;
    }

    /** A copy moves one aspect: a depth-stencil texture's depth. */
    private static int copyAspect(VulkanTexture t) {
        return (t.aspect & VK_IMAGE_ASPECT_COLOR_BIT) != 0 ? VK_IMAGE_ASPECT_COLOR_BIT
                : (t.aspect & VK_IMAGE_ASPECT_DEPTH_BIT) != 0 ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_STENCIL_BIT;
    }

    private static boolean volume(VulkanTexture t) {
        return t.desc().kind() == CgGpuTexture.Kind.D3;
    }

    @Override
    public void writeBuffer(CgGpuBuffer dst, long dstOffset, ByteBuffer data) {
        outsidePass("writeBuffer");
        int n = data.remaining();
        if (n > VulkanStaging.CHUNK) {
            for (int from = 0; from < n; from += (int) VulkanStaging.CHUNK) {
                int piece = (int) Math.min(VulkanStaging.CHUNK, n - from);
                ByteBuffer part = data.duplicate();
                part.position(data.position() + from).limit(data.position() + from + piece);
                writeBuffer(dst, dstOffset + from, part);
            }
            return;
        }
        long at = device.staging().put(data, 16);
        VulkanBuffer src = device.staging().chunk();
        VulkanBuffer d = (VulkanBuffer) dst;
        boolean transfer = buffersViaTransfer();
        VkCommandBuffer cmd;
        if (transfer) {
            cmd = transferBuffers();
        } else {
            use(d);
            cmd = cmd();
            before(cmd);
        }
        copyRegion(cmd, src.buffer, d.buffer, at, dstOffset, n);
        if (transfer) wroteOnTransfer(d);
        else after(cmd);
    }

    @Override
    public void fillBuffer(CgGpuBuffer dst, long dstOffset, long size, int value) {
        outsidePass("fillBuffer");
        outsideTransfer("fillBuffer");
        use((VulkanBuffer) dst);
        VkCommandBuffer cmd = cmd();
        before(cmd);
        device.crumbs().mark(cmd, "fill", dst.label(), (int) dstOffset, (int) size);
        vkCmdFillBuffer(cmd, ((VulkanBuffer) dst).buffer, dstOffset, size, value);
        after(cmd);
    }

    @Override
    public void copyBuffer(CgGpuBuffer src, long srcOffset, CgGpuBuffer dst, long dstOffset, long size) {
        outsidePass("copyBuffer");
        VulkanBuffer s = (VulkanBuffer) src, d = (VulkanBuffer) dst;
        boolean transfer = buffersViaTransfer();
        VkCommandBuffer cmd;
        if (transfer) {
            cmd = transferBuffers();
        } else {
            use(s);
            use(d);
            cmd = cmd();
            before(cmd);
        }
        device.crumbs().mark(cmd, "copy buffer", dst.label(), (int) dstOffset, (int) size);
        copyRegion(cmd, s.buffer, d.buffer, srcOffset, dstOffset, size);
        if (transfer) wroteOnTransfer(d);
        else after(cmd);
    }

    @Override
    public void writeTexture(CgGpuTexture dst, CgTextureRegion region, ByteBuffer data) {
        outsidePass("writeTexture");
        VulkanTexture t = (VulkanTexture) dst;
        if (data.remaining() > VulkanStaging.CHUNK) {
            VulkanUploadSplit split = new VulkanUploadSplit(VulkanStaging.CHUNK);
            split.begin(t.desc().format(), region);
            while (split.next()) {
                ByteBuffer part = data.duplicate();
                part.position(data.position() + (int) split.sourceOffset())
                        .limit(data.position() + (int) (split.sourceOffset() + split.bytes()));
                writeTexture(dst, split.region(region.mip()), part);
            }
            return;
        }
        long at = device.staging().put(data, Math.max(16, t.desc().format().bytes()));
        copyIn(device.staging().chunk(), at, t, region);
    }

    @Override
    public void copyBufferToTexture(CgGpuBuffer src, long srcOffset, CgGpuTexture dst, CgTextureRegion region) {
        outsidePass("copyBufferToTexture");
        copyIn((VulkanBuffer) src, srcOffset, (VulkanTexture) dst, region);
    }

    /**
     * A buffer's bytes into a region of {@code t}. On the transfer queue the barriers name the transfer stage
     * themselves: a layout's usual last use is a stage that queue does not have, and two copies into one image
     * there must still be ordered. On the frame's queue it joins the run ({@link #runCopy}).
     */
    /** A {@code VkImageSubresourceLayers} of one layer at {@code at}. */
    private static void layers(ByteBuffer b, int at, int aspect, int mip, int layer) {
        b.putInt(at + VkImageSubresourceLayers.ASPECTMASK, aspect).putInt(at + VkImageSubresourceLayers.MIPLEVEL, mip)
                .putInt(at + VkImageSubresourceLayers.BASEARRAYLAYER, layer).putInt(at + VkImageSubresourceLayers.LAYERCOUNT, 1);
    }

    /** A {@code VkOffset3D} or {@code VkExtent3D}, three ints, at {@code at}. */
    private static void offset(ByteBuffer b, int at, int x, int y, int z) {
        b.putInt(at, x).putInt(at + 4, y).putInt(at + 8, z);
    }

    /** One {@code VkBufferCopy}, written through the scratch: a struct per copy built a segment per field. */
    private static void copyRegion(VkCommandBuffer cmd, long src, long dst, long srcOffset, long dstOffset, long size) {
        VulkanScratch s = VulkanScratch.get(VkBufferCopy.SIZEOF);
        s.bytes.putLong(VkBufferCopy.SRCOFFSET, srcOffset).putLong(VkBufferCopy.DSTOFFSET, dstOffset)
                .putLong(VkBufferCopy.SIZE, size);
        nvkCmdCopyBuffer(cmd, src, dst, 1, s.address);
    }

    private void copyIn(VulkanBuffer src, long srcOffset, VulkanTexture t, CgTextureRegion region) {
        int layer = volume(t) ? 0 : region.z(), layers = volume(t) ? 1 : region.depth();
        if (!viaTransfer(t, srcOffset)) {
            use(t);
            use(src);
            runCopy(src, srcOffset, t, region, layer, layers);
            return;
        }
        VkCommandBuffer cmd = device.host().transferCommandBuffer();
        device.barriers += t.transition(cmd, region.mip(), 1, layer, layers, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                VK_ACCESS_TRANSFER_WRITE_BIT);
        VulkanScratch s = VulkanScratch.get(VkBufferImageCopy.SIZEOF);
        region(s.bytes, 0, srcOffset, t, region, layer, layers);
        device.crumbs().mark(cmd, "transfer upload", t.desc().label(), region.width(), region.height());
        nvkCmdCopyBufferToImage(cmd, src.buffer, t.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, s.address);
        device.barriers += t.transition(cmd, region.mip(), 1, layer, layers, t.resting,
                VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0);
        t.transferBatch = batch;
        transfersRecorded = true;
        device.transferCopies++;
    }

    /**
     * A copy on the frame's queue joins the run: the run's first is fenced from the work before it, and one into a
     * rectangle the run already wrote waits for that write. The call itself waits while the next has the same source
     * and texture.
     */
    private void runCopy(VulkanBuffer src, long srcOffset, VulkanTexture t, CgTextureRegion region, int layer, int layers) {
        VkCommandBuffer cmd = device.host().commandBuffer();
        if (!runOpen) {
            release(cmd);
            before(cmd);
            runOpen = true;
        } else if (writtenCount == RUN_WRITTEN || overlapsWritten(t, region, layer, layers)) {
            emitCopies(cmd);
            VulkanBarriers.global(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT);
            device.barriers++;
            writtenCount = 0;
        }
        if (!runTextures.contains(t)) runTextures.add(t);
        to(cmd, t, region.mip(), 1, layer, layers, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        if (pending > 0 && (pendingSrc != src || pendingDst != t || pending == RUN_REGIONS)) emitCopies(cmd);
        pendingSrc = src;
        pendingDst = t;
        region(regions, pending++ * VkBufferImageCopy.SIZEOF, srcOffset, t, region, layer, layers);
        device.frameCopies++;
        int[] w = written;
        int at = writtenCount * 9;
        writtenIn[writtenCount++] = t;
        w[at] = region.mip(); w[at + 1] = layer; w[at + 2] = layer + layers;
        w[at + 3] = region.x(); w[at + 4] = region.y(); w[at + 5] = volume(t) ? region.z() : 0;
        w[at + 6] = region.x() + region.width(); w[at + 7] = region.y() + region.height();
        w[at + 8] = volume(t) ? region.z() + region.depth() : 1;
    }

    private boolean overlapsWritten(VulkanTexture t, CgTextureRegion region, int layer, int layers) {
        int x0 = region.x(), y0 = region.y(), z0 = volume(t) ? region.z() : 0;
        int x1 = x0 + region.width(), y1 = y0 + region.height(), z1 = volume(t) ? z0 + region.depth() : 1;
        int[] w = written;
        for (int i = 0, at = 0; i < writtenCount; i++, at += 9) {
            if (writtenIn[i] == t && w[at] == region.mip() && layer < w[at + 2] && w[at + 1] < layer + layers
                    && x0 < w[at + 6] && w[at + 3] < x1 && y0 < w[at + 7] && w[at + 4] < y1
                    && z0 < w[at + 8] && w[at + 5] < z1) {
                return true;
            }
        }
        return false;
    }

    /** Records the copies waiting for the next to share their source and texture: one call. */
    private void emitCopies(VkCommandBuffer cmd) {
        if (pending == 0) return;
        device.crumbs().mark(cmd, "upload", pendingDst.desc().label(), pending, 0);
        nvkCmdCopyBufferToImage(cmd, pendingSrc.buffer, pendingDst.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, pending,
                regionsAddress);
        device.frameCopyCalls++;
        pending = 0;
        pendingSrc = null;
        pendingDst = null;
    }

    /**
     * Ends the run of texture copies on the frame's queue, if one is open: records what waits, rests its textures and
     * fences it from what follows; and records the held barrier. Before anything else is recorded into, or done with,
     * the frame's command buffer.
     */
    public void endCopies() {
        if (held) release(device.host().commandBuffer());
        if (!runOpen) return;
        runOpen = false;
        VkCommandBuffer cmd = device.host().commandBuffer();
        emitCopies(cmd);
        int stages = SHADER_STAGES | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT;
        int access = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
        for (int i = 0; infers() && i < runTextures.size(); i++) {
            VulkanTexture t = runTextures.get(i);
            device.barriers += t.transitionFrom(cmd, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, t.resting, stages, access);
        }
        runTextures.clear();
        writtenCount = 0;
        after(cmd);
    }

    /** One {@code VkBufferImageCopy} at {@code at} in {@code b}. */
    private static void region(ByteBuffer b, int at, long bufferOffset, VulkanTexture t, CgTextureRegion region, int layer,
                               int layers) {
        int sub = at + VkBufferImageCopy.IMAGESUBRESOURCE, offset = at + VkBufferImageCopy.IMAGEOFFSET;
        int size = at + VkBufferImageCopy.IMAGEEXTENT;
        boolean volume = volume(t);
        b.putLong(at + VkBufferImageCopy.BUFFEROFFSET, bufferOffset)
                .putInt(at + VkBufferImageCopy.BUFFERROWLENGTH, 0)
                .putInt(at + VkBufferImageCopy.BUFFERIMAGEHEIGHT, 0)
                .putInt(sub + VkImageSubresourceLayers.ASPECTMASK, copyAspect(t))
                .putInt(sub + VkImageSubresourceLayers.MIPLEVEL, region.mip())
                .putInt(sub + VkImageSubresourceLayers.BASEARRAYLAYER, layer)
                .putInt(sub + VkImageSubresourceLayers.LAYERCOUNT, layers)
                .putInt(offset + VkOffset3D.X, region.x())
                .putInt(offset + VkOffset3D.Y, region.y())
                .putInt(offset + VkOffset3D.Z, volume ? region.z() : 0)
                .putInt(size + VkExtent3D.WIDTH, region.width())
                .putInt(size + VkExtent3D.HEIGHT, region.height())
                .putInt(size + VkExtent3D.DEPTH, volume ? region.depth() : 1);
    }

    @Override
    public void copyTexture(CgGpuTexture src, CgTextureRegion sr, CgGpuTexture dst, CgTextureRegion dr) {
        outsidePass("copyTexture");
        VulkanTexture s = (VulkanTexture) src, d = (VulkanTexture) dst;
        inside("copy from", s, sr.mip(), sr.x(), sr.y(), sr.x() + sr.width(), sr.y() + sr.height(), d);
        inside("copy into", d, dr.mip(), dr.x(), dr.y(), dr.x() + sr.width(), dr.y() + sr.height(), s);
        use(s);
        use(d);
        int sl = volume(s) ? 0 : sr.z(), dl = volume(d) ? 0 : dr.z(), layers = volume(s) ? 1 : sr.depth();
        VkCommandBuffer cmd = cmd();
        before(cmd);
        boolean imported = s.importedMemory != 0;
        if (imported) owns(cmd, s, true);
        else to(cmd, s, sr.mip(), 1, sl, layers, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        to(cmd, d, dr.mip(), 1, dl, layers, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        try (MemoryStack stack = stackPush()) {
            VkImageCopy.Buffer c = VkImageCopy.calloc(1, stack);
            c.srcSubresource().aspectMask(copyAspect(s)).mipLevel(sr.mip()).baseArrayLayer(sl).layerCount(layers);
            c.srcOffset().set(sr.x(), sr.y(), volume(s) ? sr.z() : 0);
            c.dstSubresource().aspectMask(copyAspect(d)).mipLevel(dr.mip()).baseArrayLayer(dl).layerCount(layers);
            c.dstOffset().set(dr.x(), dr.y(), volume(d) ? dr.z() : 0);
            c.extent().set(sr.width(), sr.height(), volume(s) ? sr.depth() : 1);
            device.crumbs().mark(cmd, "copy texture into", dst.desc().label(), sr.width(), sr.height());
            vkCmdCopyImage(cmd, s.image, imported ? VK_IMAGE_LAYOUT_GENERAL : VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    d.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, c);
        }
        if (imported) owns(cmd, s, false);
        else rest(cmd, s, sr.mip(), 1, sl, layers);
        rest(cmd, d, dr.mip(), 1, dl, layers);
        after(cmd);
    }

    /**
     * A same-size, unflipped blit between equal formats is a copy, since a depth format need not support blits; from
     * a multisampled image into a single-sampled one it resolves, as GL's blit does.
     */
    @Override
    public void blit(CgTextureView src, int sx0, int sy0, int sx1, int sy1,
                     CgTextureView dst, int dx0, int dy0, int dx1, int dy1, CgGpuSampler.Filter filter) {
        outsidePass("blit");
        VulkanTexture s = (VulkanTexture) src.texture(), d = (VulkanTexture) dst.texture();
        inside("blit from", s, src.baseMip(), sx0, sy0, sx1, sy1, d);
        inside("blit into", d, dst.baseMip(), dx0, dy0, dx1, dy1, s);
        use(s);
        use(d);
        boolean copy = s.format == d.format && sx1 - sx0 == dx1 - dx0 && sy1 - sy0 == dy1 - dy0
                && sx1 > sx0 && sy1 > sy0;
        if ((s.aspect & VK_IMAGE_ASPECT_COLOR_BIT) == 0 && s.format != d.format) {
            depthCopy(src, sx0, sy0, sx1, sy1, dst, dx0, dy0, dx1, dy1);
            return;
        }
        VkCommandBuffer cmd = cmd();
        before(cmd);
        to(cmd, s, src.baseMip(), 1, src.baseLayer(), 1, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        to(cmd, d, dst.baseMip(), 1, dst.baseLayer(), 1, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        device.crumbs().mark(cmd, "blit into", d.desc().label(), dx1 - dx0, dy1 - dy0);
        // Through the scratch, every field written: a struct per blit built a segment per field.
        if (copy) {
            VulkanScratch k = VulkanScratch.get(VkImageCopy.SIZEOF);
            layers(k.bytes, VkImageCopy.SRCSUBRESOURCE, s.aspect, src.baseMip(), src.baseLayer());
            offset(k.bytes, VkImageCopy.SRCOFFSET, sx0, sy0, 0);
            layers(k.bytes, VkImageCopy.DSTSUBRESOURCE, d.aspect, dst.baseMip(), dst.baseLayer());
            offset(k.bytes, VkImageCopy.DSTOFFSET, dx0, dy0, 0);
            offset(k.bytes, VkImageCopy.EXTENT, sx1 - sx0, sy1 - sy0, 1);
            // VkImageResolve is laid out as VkImageCopy is
            if (s.desc.samples() > 1 && d.desc.samples() == 1) {
                nvkCmdResolveImage(cmd, s.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, d.image,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, k.address);
            } else {
                nvkCmdCopyImage(cmd, s.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, d.image,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, k.address);
            }
        } else {
            VulkanScratch k = VulkanScratch.get(VkImageBlit.SIZEOF);
            layers(k.bytes, VkImageBlit.SRCSUBRESOURCE, s.aspect, src.baseMip(), src.baseLayer());
            offset(k.bytes, VkImageBlit.SRCOFFSETS, sx0, sy0, 0);
            offset(k.bytes, VkImageBlit.SRCOFFSETS + VkOffset3D.SIZEOF, sx1, sy1, 1);
            layers(k.bytes, VkImageBlit.DSTSUBRESOURCE, d.aspect, dst.baseMip(), dst.baseLayer());
            offset(k.bytes, VkImageBlit.DSTOFFSETS, dx0, dy0, 0);
            offset(k.bytes, VkImageBlit.DSTOFFSETS + VkOffset3D.SIZEOF, dx1, dy1, 1);
            nvkCmdBlitImage(cmd, s.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, d.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    1, k.address, VulkanFormats.filter(filter));
        }
        rest(cmd, s, src.baseMip(), 1, src.baseLayer(), 1);
        rest(cmd, d, dst.baseMip(), 1, dst.baseLayer(), 1);
        after(cmd);
    }

    /** A region past an image's edge can lose the device, taking the driver with it: refused here, with the caller's stack. */
    private static void inside(String what, VulkanTexture t, int mip, int x0, int y0, int x1, int y1, VulkanTexture other) {
        int w = Math.max(1, t.desc.width() >> mip), h = Math.max(1, t.desc.height() >> mip);
        if (Math.min(x0, x1) >= 0 && Math.min(y0, y1) >= 0 && Math.max(x0, x1) <= w && Math.max(y0, y1) <= h) return;
        throw new IllegalStateException(what + " (" + x0 + ", " + y0 + ")-(" + x1 + ", " + y1 + ") is past mip " + mip
                + " of " + t.desc + ", " + w + "x" + h + "; the other image is " + other.desc);
    }

    /**
     * A depth blit between formats Vulkan will not blit or copy between, when their depth reads back the same way:
     * D24 with and without stencil, D32F with and without. Through a buffer, depth aspect only: GL's
     * {@code DEPTH24_STENCIL8} surface into a {@code DEPTH24} snapshot is the case.
     */
    private void depthCopy(CgTextureView src, int sx0, int sy0, int sx1, int sy1,
                           CgTextureView dst, int dx0, int dy0, int dx1, int dy1) {
        VulkanTexture s = (VulkanTexture) src.texture(), d = (VulkanTexture) dst.texture();
        int w = sx1 - sx0, h = sy1 - sy0;
        if (w != dx1 - dx0 || h != dy1 - dy0 || w <= 0 || h <= 0 || depthLayout(s.format) != depthLayout(d.format)
                || depthLayout(s.format) == 0) {
            throw new UnsupportedOperationException("A depth blit from format " + s.format + " to " + d.format
                    + ", scaled or flipped or between depth layouts that differ");
        }
        VulkanBuffer scratch = device.copyScratch((long) w * h * 4);
        VkCommandBuffer cmd = cmd();
        before(cmd);
        to(cmd, s, src.baseMip(), 1, src.baseLayer(), 1, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        to(cmd, d, dst.baseMip(), 1, dst.baseLayer(), 1, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        try (MemoryStack stack = stackPush()) {
            VkBufferImageCopy.Buffer c = VkBufferImageCopy.calloc(1, stack);
            c.imageSubresource().aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).mipLevel(src.baseMip())
                    .baseArrayLayer(src.baseLayer()).layerCount(1);
            c.imageOffset().set(sx0, sy0, 0);
            c.imageExtent().set(w, h, 1);
            device.crumbs().mark(cmd, "depth copy into", d.desc().label(), w, h);
            vkCmdCopyImageToBuffer(cmd, s.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, scratch.buffer, c);
            VulkanBarriers.global(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT);
            device.barriers++;
            c.imageSubresource().mipLevel(dst.baseMip()).baseArrayLayer(dst.baseLayer());
            c.imageOffset().set(dx0, dy0, 0);
            vkCmdCopyBufferToImage(cmd, scratch.buffer, d.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, c);
        }
        rest(cmd, s, src.baseMip(), 1, src.baseLayer(), 1);
        rest(cmd, d, dst.baseMip(), 1, dst.baseLayer(), 1);
        after(cmd);
    }

    /** How a format's depth aspect lands in a buffer: 1 for 24 bits in 32, 2 for a float; 0 for anything else. */
    private static int depthLayout(int format) {
        switch (format) {
            case VK_FORMAT_D24_UNORM_S8_UINT: case VK_FORMAT_X8_D24_UNORM_PACK32: return 1;
            case VK_FORMAT_D32_SFLOAT: case VK_FORMAT_D32_SFLOAT_S8_UINT: return 2;
            default: return 0;
        }
    }

    @Override
    public void resolve(CgTextureView src, CgTextureView dst) {
        outsidePass("resolve");
        VulkanTexture s = (VulkanTexture) src.texture(), d = (VulkanTexture) dst.texture();
        use(s);
        use(d);
        VkCommandBuffer cmd = cmd();
        before(cmd);
        to(cmd, s, src.baseMip(), 1, src.baseLayer(), 1, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        to(cmd, d, dst.baseMip(), 1, dst.baseLayer(), 1, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        try (MemoryStack stack = stackPush()) {
            VkImageResolve.Buffer r = VkImageResolve.calloc(1, stack);
            r.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(src.baseMip()).baseArrayLayer(src.baseLayer()).layerCount(1);
            r.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(dst.baseMip()).baseArrayLayer(dst.baseLayer()).layerCount(1);
            r.extent().set(src.width(), src.height(), 1);
            device.crumbs().mark(cmd, "resolve into", d.desc().label(), src.width(), src.height());
            vkCmdResolveImage(cmd, s.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, d.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, r);
        }
        rest(cmd, s, src.baseMip(), 1, src.baseLayer(), 1);
        rest(cmd, d, dst.baseMip(), 1, dst.baseLayer(), 1);
        after(cmd);
    }

    /**
     * For an image whose copies are still being recorded on the transfer queue, once they land: so a burst of uploads
     * waits once rather than once per image. It is the frame's queue's from now, so later copies follow in order.
     */
    @Override
    public void generateMipmaps(CgGpuTexture texture) {
        outsidePass("generateMipmaps");
        VulkanTexture t = (VulkanTexture) texture;
        if (transfersRecorded && t.transferBatch == batch) {
            t.transferOnly = false;
            if (!t.mipmapsOwed) {
                t.mipmapsOwed = true;
                mipmapsOwed.add(t);
            }
            return;
        }
        mipmaps(t);
    }

    private void mipmaps(VulkanTexture t) {
        VkCommandBuffer cmd = cmd();
        int w = t.desc().width(), h = t.desc().height(), z = volume(t) ? t.desc().depthOrLayers() : 1;
        device.crumbs().mark(cmd, "mipmaps", t.desc().label(), w, h);
        try (MemoryStack stack = stackPush()) {
            for (int mip = 1; mip < t.desc().mips(); mip++) {
                device.barriers += t.transition(cmd, mip - 1, 1, 0, t.layers, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT);
                device.barriers += t.transition(cmd, mip, 1, 0, t.layers, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
                VkImageBlit.Buffer b = VkImageBlit.calloc(1, stack);
                b.srcSubresource().aspectMask(t.aspect).mipLevel(mip - 1).layerCount(t.layers);
                b.srcOffsets(1).set(Math.max(1, w >> (mip - 1)), Math.max(1, h >> (mip - 1)), Math.max(1, z >> (mip - 1)));
                b.dstSubresource().aspectMask(t.aspect).mipLevel(mip).layerCount(t.layers);
                b.dstOffsets(1).set(Math.max(1, w >> mip), Math.max(1, h >> mip), Math.max(1, z >> mip));
                vkCmdBlitImage(cmd, t.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, t.image,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, b, VK_FILTER_LINEAR);
            }
        }
        // Self-contained, as an upload is: the texture is found and left at rest, whoever states the rest.
        device.barriers += t.transition(cmd, 0, t.desc().mips(), 0, t.layers, t.resting, RESTED_STAGES, RESTED_ACCESS);
    }

    @Override
    public void readTexture(CgGpuTexture src, CgTextureRegion region, ByteBuffer out) {
        outsidePass("readTexture");
        VulkanTexture t = (VulkanTexture) src;
        long size = t.desc().format().bytes(region.width(), region.height(), region.depth());
        VulkanStaging.Region r = device.staging().take(size, 16);
        copyOut(t, region, r.buffer(), r.offset());
        device.host().submitAndWait();
        out.put(r.bytes());
    }

    @Override
    public void readBuffer(CgGpuBuffer src, long srcOffset, ByteBuffer out) {
        outsidePass("readBuffer");
        int size = out.remaining();
        VulkanStaging.Region r = device.staging().take(size, 16);
        copyBuffer(src, srcOffset, r.buffer(), r.offset(), size);
        device.host().submitAndWait();
        out.put(r.bytes());
    }

    @Override
    public void copyTextureToBuffer(CgGpuTexture src, CgTextureRegion region, CgGpuBuffer dst, long dstOffset) {
        outsidePass("copyTextureToBuffer");
        copyOut((VulkanTexture) src, region, (VulkanBuffer) dst, dstOffset);
    }

    @Override
    public void finish() {
        outsidePass("finish");
        syncTransfers();
        device.host().submitAndWait();
    }

    @Override
    public void beginAsync() {
        outsidePass("beginAsync");
        if (openCompute != null) throw new IllegalStateException("beginAsync inside a compute pass");
        outsideTransfer("beginAsync");
        syncTransfers();
        device.host().beginAsync();
        inAsync = true;
    }

    @Override
    public long endAsync() {
        if (openCompute != null) throw new IllegalStateException("endAsync inside a compute pass");
        endCopies();
        inAsync = false;
        return device.host().endAsync();
    }

    @Override
    public void waitAsync(long point) {
        outsidePass("waitAsync");
        if (openCompute != null) throw new IllegalStateException("waitAsync inside a compute pass");
        endCopies();
        device.host().waitAsync(point);
    }

    private void copyOut(VulkanTexture t, CgTextureRegion region, VulkanBuffer dst, long dstOffset) {
        use(t);
        use(dst);
        int layer = volume(t) ? 0 : region.z(), layers = volume(t) ? 1 : region.depth();
        VkCommandBuffer cmd = cmd();
        before(cmd);
        to(cmd, t, region.mip(), 1, layer, layers, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        VulkanScratch s = VulkanScratch.get(VkBufferImageCopy.SIZEOF);
        region(s.bytes, 0, dstOffset, t, region, layer, layers);
        device.crumbs().mark(cmd, "readback", t.desc().label(), region.width(), region.height());
        nvkCmdCopyImageToBuffer(cmd, t.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, dst.buffer, 1, s.address);
        rest(cmd, t, region.mip(), 1, layer, layers);
        after(cmd);
    }

    // ── timers ─────────────────────────────────────────────────────────────────

    @Override
    public void beginTimer(CgTimerQuery query) {
        VulkanTimerQuery q = (VulkanTimerQuery) query;
        vkResetQueryPool(device.vk(), q.pool, q.first, 2);
        q.frame = -1;
        vkCmdWriteTimestamp(cmd(), VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, q.pool, q.first);
    }

    @Override
    public void endTimer(CgTimerQuery query) {
        VulkanTimerQuery q = (VulkanTimerQuery) query;
        vkCmdWriteTimestamp(cmd(), VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, q.pool, q.first + 1);
        q.frame = device.frameIndex();
        q.stamp = false;
    }

    @Override
    public void timestamp(CgTimerQuery query) {
        VulkanTimerQuery q = (VulkanTimerQuery) query;
        vkResetQueryPool(device.vk(), q.pool, q.first, 2);
        vkCmdWriteTimestamp(cmd(), VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, q.pool, q.first + 1);
        q.frame = device.frameIndex();
        q.stamp = true;
    }
}
