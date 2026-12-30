package com.crystalgraphics.vulkan;

import com.crystalgraphics.platform.rhi.shader.CgGlslCompiler;
import com.crystalgraphics.platform.rhi.CgHostImports;
import org.lwjgl.vulkan.VkMemoryRequirements;
import com.crystalgraphics.vulkan.resource.VulkanHeap;
import com.crystalgraphics.platform.rhi.resource.CgGpuHeap;
import com.crystalgraphics.platform.rhi.memory.CgTransientMemory;
import com.crystalgraphics.platform.rhi.CgRHI;
import com.crystalgraphics.platform.service.CgCacheDirectory;
import com.crystalgraphics.platform.rhi.resource.CgRHIResource;
import com.crystalgraphics.platform.rhi.command.CgCommandList;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.platform.rhi.binding.CgBindingLayout;
import com.crystalgraphics.platform.rhi.binding.CgBindingSet;
import com.crystalgraphics.platform.rhi.binding.CgBindings;
import com.crystalgraphics.platform.rhi.pipeline.CgPipelineLayout;
import com.crystalgraphics.platform.rhi.pipeline.CgComputePipeline;
import com.crystalgraphics.platform.rhi.pipeline.CgGraphicsPipeline;
import com.crystalgraphics.platform.rhi.pipeline.CgGraphicsPipelineDesc;
import com.crystalgraphics.platform.rhi.resource.CgGpuBuffer;
import com.crystalgraphics.platform.rhi.resource.CgGpuSampler;
import com.crystalgraphics.platform.rhi.resource.CgGpuTexture;
import com.crystalgraphics.platform.rhi.resource.CgTextureView;
import com.crystalgraphics.platform.rhi.sync.CgTimerQuery;
import com.crystalgraphics.platform.rhi.shader.CgShaderModule;
import com.crystalgraphics.vulkan.command.VulkanEncoder;
import com.crystalgraphics.vulkan.format.VulkanFormats;
import com.crystalgraphics.vulkan.binding.VulkanBindingLayout;
import com.crystalgraphics.vulkan.binding.VulkanBindingSet;
import com.crystalgraphics.vulkan.binding.VulkanBindless;
import com.crystalgraphics.vulkan.binding.VulkanDescriptorPools;
import com.crystalgraphics.vulkan.sync.VulkanEvents;
import com.crystalgraphics.vulkan.sync.VulkanQueryPools;
import com.crystalgraphics.vulkan.resource.VulkanBuffer;
import com.crystalgraphics.vulkan.resource.VulkanComputePipeline;
import com.crystalgraphics.vulkan.resource.VulkanPipeline;
import com.crystalgraphics.vulkan.resource.VulkanSampler;
import com.crystalgraphics.vulkan.resource.VulkanShaderModule;
import com.crystalgraphics.vulkan.memory.VulkanStaging;
import com.crystalgraphics.vulkan.resource.VulkanTexture;
import com.crystalgraphics.vulkan.sync.VulkanTimerQuery;
import com.crystalgraphics.vulkan.shader.ShadercGlslCompiler;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.util.vma.VmaAllocatorCreateInfo;
import org.lwjgl.util.vma.VmaVulkanFunctions;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDebugUtilsObjectNameInfoEXT;
import org.lwjgl.vulkan.VkBufferViewCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceIDProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceExternalImageFormatInfo;
import org.lwjgl.vulkan.VkPhysicalDeviceImageFormatInfo2;
import org.lwjgl.vulkan.VkExternalImageFormatProperties;
import org.lwjgl.vulkan.VkImageFormatProperties2;
import org.lwjgl.vulkan.VkExternalMemoryImageCreateInfo;
import org.lwjgl.vulkan.VkMemoryWin32HandlePropertiesKHR;
import org.lwjgl.vulkan.VkMemoryDedicatedAllocateInfo;
import org.lwjgl.vulkan.VkImportMemoryWin32HandleInfoKHR;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDeviceLimits;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;
import org.lwjgl.vulkan.VkPhysicalDeviceSubgroupProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDevicePushDescriptorPropertiesKHR;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationLineStateCreateInfoEXT;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRenderingCreateInfoKHR;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkStencilOpState;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import com.crystalgraphics.vulkan.host.CgVulkanHost;
import com.crystalgraphics.vulkan.host.CgVulkanImage;
import com.crystalgraphics.vulkan.host.VulkanReport;

import com.crystalgraphics.vulkan.crash.VulkanBreadcrumbs;
import com.crystalgraphics.vulkan.crash.VulkanBufferAddresses;
import com.crystalgraphics.vulkan.crash.VulkanCrashReport;
import com.crystalgraphics.vulkan.format.VulkanCheck;

import static com.crystalgraphics.vulkan.format.VulkanCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.system.MemoryUtil.memAlloc;
import static org.lwjgl.system.MemoryUtil.memByteBuffer;
import static org.lwjgl.system.MemoryUtil.memFree;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
import static org.lwjgl.vulkan.EXTDebugUtils.vkSetDebugUtilsObjectNameEXT;
import static org.lwjgl.vulkan.EXTLineRasterization.VK_LINE_RASTERIZATION_MODE_BRESENHAM_EXT;
import static org.lwjgl.vulkan.KHRPushDescriptor.VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR;
import static org.lwjgl.vulkan.KHRExternalMemoryWin32.vkGetMemoryWin32HandlePropertiesKHR;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.VK_EXTERNAL_MEMORY_FEATURE_IMPORTABLE_BIT;
import static org.lwjgl.vulkan.VK11.VK_EXTERNAL_MEMORY_HANDLE_TYPE_D3D11_TEXTURE_BIT;
import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceImageFormatProperties2;
import static org.lwjgl.vulkan.VK11.VK_FORMAT_FEATURE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK11.VK_FORMAT_FEATURE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceProperties2;

/**
 * {@code CgRHI} over Vulkan 1.2 with dynamic rendering and push descriptors (plan/device-vulkan.md). Everything from
 * outside comes through its {@link CgVulkanHost}.
 *
 * <pre>{@code
 * CgVulkanDevice device = new CgVulkanDevice(host, width, height);
 * device.install(new ShadercGlslCompiler(CgCacheDirectory.of("spirv")));   // the process's device
 * ... the engine draws ...
 * device.endFrame();              // the host submits and presents
 * device.resize(w, h);            // the window's framebuffer changed
 * device.close();                 // before the host closes
 * }</pre>
 *
 * <p>Given a folder, the device keeps its pipeline cache there across launches, one file per driver:</p>
 * <pre>{@code
 * new CgVulkanDevice(host, width, height, CgCacheDirectory.of("vulkan"));   // read here, written at close()
 * }</pre>
 *
 * <p>The default framebuffer is an image of the device's own, RGBA8 with depth-stencil, which the host presents;
 * its row 0 is GL's bottom. Owner thread only.</p>
 */
public final class CgVulkanDevice implements CgRHI, AutoCloseable {

    /** {@link CgRHI#onClose}'s tasks: run first as it closes. */
    private final List<Runnable> closing = new ArrayList<>();

    @Override
    public void onClose(Runnable task) {
        synchronized (closing) {
            closing.add(task);
        }
    }

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    private final CgVulkanHost host;
    private final VkDevice device;
    private final long vma;
    private final long pipelineCache;
    /** Where the pipeline cache is kept across launches, or null. */
    private final Path pipelineCacheFile;
    private final VulkanFormats formats;
    private final CgRHI.Globals info;
    private final float timestampPeriod;
    /** The card's LUID where D3D11 textures can be imported, else 0. */
    private final long d3d11Adapter;
    private final int maxPushDescriptors;
    private final Thread owner = Thread.currentThread();
    private final Map<CgGpuSampler.Desc, VulkanSampler> samplers = new HashMap<>();
    /** Every object made and not yet released: synchronized, since kernels' are made on the compile worker. */
    private final Set<Object> live = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    private final Map<CgPipelineLayout, Long> pipelineLayouts = new HashMap<>();
    private final Map<VulkanBuffer, Map<Long, Long>> texelViews = new IdentityHashMap<>();
    private final VulkanStaging staging;
    private final VulkanDescriptorPools descriptorPools;
    private final VulkanQueryPools queryPools;
    private final VulkanEvents events;
    /** The bindless heap, where the host enabled descriptor indexing; null otherwise. */
    private final VulkanBindless bindless;
    private final VulkanEncoder encoder;
    private final VulkanBreadcrumbs crumbs;
    private final VulkanBufferAddresses addresses = new VulkanBufferAddresses();
    private VulkanTexture surfaceColor, surfaceDepth;
    private final CgTransientMemory transientMemory = new TransientMemory();
    private VulkanBuffer scratch;
    /** Every queue family a buffer or image is used on, when more than the frame's: they are made CONCURRENT. */
    private final int[] sharedFamilies;
    public int barriers;
    /** Descriptor pushes sent, the descriptors they wrote, and pushes skipped as what their bind point already held. */
    public long pushes, pushWrites, pushesSkipped;
    /** Copies recorded on the transfer queue, and of those the buffer copies (a {@code cgBeginTransfer} bracket's). */
    public int transferCopies, transferBufferCopies;
    /** Copies into textures recorded on the frame's queue, and the calls they were batched into. */
    public int frameCopies, frameCopyCalls;

    /** A device that keeps no pipeline cache across launches. */
    public CgVulkanDevice(CgVulkanHost host, int width, int height) {
        this(host, width, height, null);
    }

    /** @param cacheDir where the pipeline cache is read from and written at {@link #close}, or null */
    public CgVulkanDevice(CgVulkanHost host, int width, int height, Path cacheDir) {
        this.host = host;
        this.device = host.device();
        this.formats = new VulkanFormats(host.physicalDevice());
        this.sharedFamilies = sharedFamilies(host);
        try (MemoryStack stack = stackPush()) {
            PointerBuffer pp = stack.mallocPointer(1);
            VmaAllocatorCreateInfo ci = VmaAllocatorCreateInfo.calloc(stack)
                    .physicalDevice(host.physicalDevice()).device(device).instance(host.instance())
                    .vulkanApiVersion(host.apiVersion())
                    .pVulkanFunctions(VmaVulkanFunctions.calloc(stack).set(host.instance(), device));
            if (host.bufferAddresses()) ci.flags(VMA_ALLOCATOR_CREATE_BUFFER_DEVICE_ADDRESS_BIT);
            if (CRASH_REPORT.get()) {
                System.out.println("[crystalgraphics] vulkan crash report: buffer addresses "
                        + (host.bufferAddresses() ? "on" : "off"));
            }
            check(vmaCreateAllocator(ci, pp), "vmaCreateAllocator");
            vma = pp.get(0);

            VkPhysicalDevicePushDescriptorPropertiesKHR push = VkPhysicalDevicePushDescriptorPropertiesKHR.calloc(stack)
                    .sType$Default();
            VkPhysicalDeviceIDProperties id = VkPhysicalDeviceIDProperties.calloc(stack).sType$Default()
                    .pNext(push.address());
            VkPhysicalDeviceSubgroupProperties subgroups = VkPhysicalDeviceSubgroupProperties.calloc(stack)
                    .sType$Default().pNext(id.address());
            VkPhysicalDeviceProperties2 props2 = VkPhysicalDeviceProperties2.calloc(stack).sType$Default()
                    .pNext(subgroups.address());
            vkGetPhysicalDeviceProperties2(host.physicalDevice(), props2);
            maxPushDescriptors = push.maxPushDescriptors();
            VkPhysicalDeviceProperties props = props2.properties();
            timestampPeriod = props.limits().timestampPeriod();
            info = info(props, subgroups, host);
            d3d11Adapter = host.externalMemoryWin32() && id.deviceLUIDValid() && importsD3D11Format(stack)
                    ? id.deviceLUID().order(ByteOrder.nativeOrder()).getLong(0) : 0;

            pipelineCacheFile = cacheDir == null ? null : cacheDir.resolve("pipelines-" + hex(props.pipelineCacheUUID()) + ".bin");
            ByteBuffer kept = readPipelineCache(props);
            VkPipelineCacheCreateInfo cci = VkPipelineCacheCreateInfo.calloc(stack).sType$Default();
            if (kept != null) cci.pInitialData(kept);
            LongBuffer lp = stack.mallocLong(1);
            try {
                check(vkCreatePipelineCache(device, cci, null, lp), "vkCreatePipelineCache");
            } finally {
                if (kept != null) memFree(kept);
            }
            pipelineCache = lp.get(0);
        }
        staging = new VulkanStaging(this);
        descriptorPools = new VulkanDescriptorPools(device);
        queryPools = new VulkanQueryPools(device);
        events = new VulkanEvents(device);
        bindless = host.bindless() ? new VulkanBindless(device, host.framesInFlight()) : null;
        crumbs = new VulkanBreadcrumbs(host);
        if (CRASH_REPORT.get()) VulkanCheck.onDeviceLost(() -> VulkanCrashReport.write(host, crumbs, addresses));
        encoder = new VulkanEncoder(this);
        resize(width, height);
    }

    /** The frame's family, then async compute's and the transfer queue's where they are others. */
    private static int[] sharedFamilies(CgVulkanHost host) {
        int frame = host.queueFamily(), async = host.asyncFamily(), transfer = host.transferFamily();
        int[] all = {frame, async, transfer};
        int n = 1;
        for (int i = 1; i < all.length; i++) {
            boolean seen = all[i] < 0;
            for (int j = 0; j < n && !seen; j++) seen = all[j] == all[i];
            if (!seen) all[n++] = all[i];
        }
        return Arrays.copyOf(all, n);
    }

    private static CgRHI.Globals info(VkPhysicalDeviceProperties props, VkPhysicalDeviceSubgroupProperties subgroups,
                                     CgVulkanHost host) {
        VkPhysicalDeviceLimits l = props.limits();
        int samples = Integer.highestOneBit(l.framebufferColorSampleCounts() & l.framebufferDepthSampleCounts());
        // Binding counts at GL's scale: the tracker sizes its tables by them, and Vulkan's are in the millions. Storage
        // points are names CgBindingModel maps to sets, not a stage's descriptors: the tracker's 32, which holds the
        // engine's and the materials'
        CgRHI.Globals.Limits limits = new CgRHI.Globals.Limits(l.maxImageDimension2D(), l.maxImageDimension3D(),
                l.maxImageArrayLayers(), l.maxColorAttachments(), samples, Math.min(16, l.maxVertexInputAttributes()),
                Math.min(l.maxPerStageDescriptorSampledImages(), l.maxPerStageDescriptorSamplers()),
                host.bindless() ? VulkanBindless.SLOTS : 0, l.maxUniformBufferRange(),
                Math.min(24, l.maxPerStageDescriptorUniformBuffers()), l.maxDescriptorSetUniformBuffersDynamic(), 32,
                l.maxDescriptorSetStorageBuffersDynamic(), l.maxTexelBufferElements(), (int) l.minUniformBufferOffsetAlignment(),
                (int) l.minStorageBufferOffsetAlignment(), (int) l.minTexelBufferOffsetAlignment(),
                l.maxViewportDimensions(0), l.maxSamplerAnisotropy(), new CgRHI.Globals.Compute(
                        l.maxComputeSharedMemorySize(), l.maxComputeWorkGroupInvocations(),
                        l.maxComputeWorkGroupSize(0), l.maxComputeWorkGroupSize(1), l.maxComputeWorkGroupSize(2),
                        l.maxComputeWorkGroupCount(0), l.maxComputeWorkGroupCount(1), l.maxComputeWorkGroupCount(2),
                        subgroups.subgroupSize(), (subgroups.supportedStages() & VK_SHADER_STAGE_COMPUTE_BIT) != 0
                                ? subgroups.supportedOperations() : 0));
        int v = props.driverVersion();
        return new CgRHI.Globals(props.deviceNameString(), "vendor 0x" + Integer.toHexString(props.vendorID()),
                (v >>> 22) + "." + ((v >>> 12) & 0x3FF) + "." + (v & 0xFFF), limits,
                l.timestampComputeAndGraphics(), l.maxSamplerAnisotropy() > 1f, true,
                host.multiDrawIndirect(), host.indirectCount(), host.indirectFirstInstance(), host.asyncCompute(),
                host.drawParameters(), host.independentBlend(), host.bindless());
    }

    @Override
    public void describe(BiConsumer<String, String> fact) {
        VulkanReport.describe(host, fact);
    }

    // ── what the encoder and pass reach ────────────────────────────────────────

    public VkDevice vk() { return device; }
    public CgVulkanHost host() { return host; }

    /** The markers a crash report reads: every draw, dispatch and copy leaves one. */
    public VulkanBreadcrumbs crumbs() { return crumbs; }
    VulkanFormats formats() { return formats; }
    public VulkanStaging staging() { return staging; }
    public float timestampPeriod() { return timestampPeriod; }

    /** A host-visible buffer for {@link VulkanStaging}, outside the object count a caller sees. */
    public VulkanBuffer stagingBuffer(long size) {
        return (VulkanBuffer) createBuffer(new CgGpuBuffer.Desc("staging", size,
                EnumSet.of(CgGpuBuffer.Usage.COPY_SRC, CgGpuBuffer.Usage.COPY_DST), true));
    }

    /** Device-local memory a copy between images passes through; grown, and the old one released. */
    public VulkanBuffer copyScratch(long size) {
        if (scratch == null || scratch.size() < size) {
            if (scratch != null) release(scratch);
            scratch = (VulkanBuffer) createBuffer(new CgGpuBuffer.Desc("copy scratch", size,
                    EnumSet.of(CgGpuBuffer.Usage.COPY_SRC, CgGpuBuffer.Usage.COPY_DST), false));
        }
        return scratch;
    }

    /** A {@code VkBufferView} over a range, kept until the buffer goes. */
    public long texelView(VulkanBuffer buffer, long offset, long size, CgFormat format) {
        Map<Long, Long> views = texelViews.computeIfAbsent(buffer, b -> new HashMap<>());
        long key = offset * 31 + size * 7 + format.ordinal();
        Long view = views.get(key);
        if (view != null) return view;
        try (MemoryStack stack = stackPush()) {
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateBufferView(device, VkBufferViewCreateInfo.calloc(stack).sType$Default().buffer(buffer.buffer)
                    .format(formats.vk(format)).offset(offset).range(size), null, lp), "vkCreateBufferView");
            views.put(key, lp.get(0));
            return lp.get(0);
        }
    }

    // ── CgRHI: objects ──────────────────────────────────────────────────────

    @Override public CgRHI.Globals globals() { return info; }

    @Override public boolean ownedByCurrentThread() { return Thread.currentThread() == owner; }

    @Override
    public boolean supports(CgFormat format, CgGpuTexture.Usage usage) {
        if (format.compressed() && !host.textureCompressionBC()) return false;
        int f = formats.features(formats.vk(format));
        switch (usage) {
            case SAMPLED: return (f & VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT) != 0;
            case STORAGE: return (f & VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT) != 0;
            case ATTACHMENT: return (f & (format.aspect() == CgFormat.Aspect.COLOR ? VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT
                    : VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT)) != 0;
            default: return (f & (VK_FORMAT_FEATURE_TRANSFER_SRC_BIT | VK_FORMAT_FEATURE_TRANSFER_DST_BIT)) != 0;
        }
    }

    @Override
    public CgGpuBuffer createBuffer(CgGpuBuffer.Desc desc) {
        try (MemoryStack stack = stackPush()) {
            int usage = 0;
            for (CgGpuBuffer.Usage u : desc.usage()) {
                switch (u) {
                    case VERTEX: usage |= VK_BUFFER_USAGE_VERTEX_BUFFER_BIT; break;
                    case INDEX: usage |= VK_BUFFER_USAGE_INDEX_BUFFER_BIT; break;
                    case UNIFORM: usage |= VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT; break;
                    case STORAGE: usage |= VK_BUFFER_USAGE_STORAGE_BUFFER_BIT; break;
                    case TEXEL: usage |= VK_BUFFER_USAGE_UNIFORM_TEXEL_BUFFER_BIT; break;
                    case INDIRECT: usage |= VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT; break;
                    case COPY_SRC: usage |= VK_BUFFER_USAGE_TRANSFER_SRC_BIT; break;
                    case COPY_DST: usage |= VK_BUFFER_USAGE_TRANSFER_DST_BIT; break;
                }
            }
            if (host.bufferAddresses()) usage |= VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
            long size = Math.max(4, desc.size());
            VkBufferCreateInfo bci = VkBufferCreateInfo.calloc(stack).sType$Default().size(size).usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            if (sharedFamilies.length > 1) {
                bci.sharingMode(VK_SHARING_MODE_CONCURRENT).queueFamilyIndexCount(sharedFamilies.length)
                        .pQueueFamilyIndices(stack.ints(sharedFamilies));
            }
            VmaAllocationCreateInfo aci = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO);
            if (desc.hostReads()) {
                aci.flags(VMA_ALLOCATION_CREATE_HOST_ACCESS_RANDOM_BIT | VMA_ALLOCATION_CREATE_MAPPED_BIT)
                        .requiredFlags(VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)
                        .preferredFlags(VK_MEMORY_PROPERTY_HOST_CACHED_BIT);
            } else if (desc.hostVisible()) {
                aci.flags(VMA_ALLOCATION_CREATE_HOST_ACCESS_SEQUENTIAL_WRITE_BIT | VMA_ALLOCATION_CREATE_MAPPED_BIT)
                        .requiredFlags(VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
                if (desc.streamed()) aci.usage(VMA_MEMORY_USAGE_AUTO_PREFER_HOST);
            }
            LongBuffer lp = stack.mallocLong(1);
            PointerBuffer pp = stack.mallocPointer(1);
            VmaAllocationInfo ai = VmaAllocationInfo.malloc(stack);
            check(vmaCreateBuffer(vma, bci, aci, lp, pp, ai), "vmaCreateBuffer " + desc.label());
            ByteBuffer mapped = desc.hostVisible()
                    ? memByteBuffer(ai.pMappedData(), (int) desc.size()).order(ByteOrder.nativeOrder()) : null;
            name(stack, VK_OBJECT_TYPE_BUFFER, lp.get(0), desc.label());
            VulkanBuffer b = new VulkanBuffer(desc, lp.get(0), pp.get(0), mapped);
            if (host.bufferAddresses()) addresses.created(device, b.buffer, desc.label(), size, host.frameIndex());
            live.add(b);
            return b;
        }
    }

    @Override
    public CgGpuTexture createTexture(CgGpuTexture.Desc desc) {
        int format = formats.vk(desc.format());
        int aspect = formats.aspectOf(desc.format());
        try (MemoryStack stack = stackPush()) {
            VkImageCreateInfo ici = imageInfo(stack, desc, format, aspect);
            VmaAllocationCreateInfo aci = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
            LongBuffer lp = stack.mallocLong(1);
            PointerBuffer pp = stack.mallocPointer(1);
            check(vmaCreateImage(vma, ici, aci, lp, pp, null), "vmaCreateImage " + desc.label());
            name(stack, VK_OBJECT_TYPE_IMAGE, lp.get(0), desc.label());
            VulkanTexture t = new VulkanTexture(desc, lp.get(0), pp.get(0), format, aspect);
            live.add(t);
            if (host.asyncTransfer()) {
                // Left UNDEFINED, so its first upload can take it on the transfer queue; lay() settles the rest.
                t.unlaid = true;
                t.transferOnly = true;
            } else {
                // Its first layout goes ahead of the frame, since a pass may be open in it now.
                barriers += t.transitionAll(host.setupCommandBuffer(), t.resting, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                        VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT);
            }
            return t;
        }
    }

    /** {@code desc} as an image: its usage from the description's, every queue family sharing it. */
    private VkImageCreateInfo imageInfo(MemoryStack stack, CgGpuTexture.Desc desc, int format, int aspect) {
        boolean depth = (aspect & VK_IMAGE_ASPECT_COLOR_BIT) == 0;
        int usage = VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        if (desc.usage().contains(CgGpuTexture.Usage.SAMPLED)) usage |= VK_IMAGE_USAGE_SAMPLED_BIT;
        if (desc.usage().contains(CgGpuTexture.Usage.STORAGE)) {
            if (desc.samples() > 1 || !supports(desc.format(), CgGpuTexture.Usage.STORAGE))
                throw new IllegalArgumentException(desc.label() + ": " + desc.format() + " x" + desc.samples()
                        + " cannot be a storage image on " + info.name());
            usage |= VK_IMAGE_USAGE_STORAGE_BIT;
        }
        if (desc.usage().contains(CgGpuTexture.Usage.ATTACHMENT))
            usage |= depth ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
        boolean volume = desc.kind() == CgGpuTexture.Kind.D3;
        VkImageCreateInfo ici = VkImageCreateInfo.calloc(stack).sType$Default()
                .imageType(volume ? VK_IMAGE_TYPE_3D : VK_IMAGE_TYPE_2D).format(format)
                .mipLevels(desc.mips()).arrayLayers(volume ? 1 : desc.depthOrLayers()).samples(desc.samples())
                .tiling(VK_IMAGE_TILING_OPTIMAL).usage(usage).sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                .flags(desc.kind() == CgGpuTexture.Kind.CUBE ? VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT : 0);
        ici.extent().set(desc.width(), desc.height(), volume ? desc.depthOrLayers() : 1);
        if (sharedFamilies.length > 1) {
            ici.sharingMode(VK_SHARING_MODE_CONCURRENT).queueFamilyIndexCount(sharedFamilies.length)
                    .pQueueFamilyIndices(stack.ints(sharedFamilies));
        }
        return ici;
    }

    @Override
    public CgTransientMemory transientMemory() {
        return transientMemory;
    }

    /**
     * Heaps as dedicated VMA allocations, device-local, and images aliased over them ({@code vmaCreateAliasingImage2}),
     * as Unreal's {@code FVulkanTransientHeap}.
     */
    private final class TransientMemory implements CgTransientMemory {

        @Override
        public Requirements requirements(CgGpuTexture.Desc desc) {
            // Vulkan 1.2 asks an image, not a description (vkGetDeviceImageMemoryRequirements is 1.3's).
            try (MemoryStack stack = stackPush()) {
                LongBuffer lp = stack.mallocLong(1);
                VkImageCreateInfo ici = imageInfo(stack, desc, formats.vk(desc.format()), formats.aspectOf(desc.format()));
                check(vkCreateImage(device, ici, null, lp), "vkCreateImage " + desc.label());
                VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
                vkGetImageMemoryRequirements(device, lp.get(0), req);
                vkDestroyImage(device, lp.get(0), null);
                return new Requirements(req.size(), req.alignment(), req.memoryTypeBits());
            }
        }

        @Override
        public CgGpuHeap createHeap(String label, long size, int memoryTypes) {
            try (MemoryStack stack = stackPush()) {
                VkMemoryRequirements req = VkMemoryRequirements.calloc(stack).size(size).alignment(1)
                        .memoryTypeBits(memoryTypes);
                VmaAllocationCreateInfo aci = VmaAllocationCreateInfo.calloc(stack)
                        .flags(VMA_ALLOCATION_CREATE_DEDICATED_MEMORY_BIT)
                        .requiredFlags(VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
                PointerBuffer pp = stack.mallocPointer(1);
                VmaAllocationInfo ai = VmaAllocationInfo.malloc(stack);
                check(vmaAllocateMemory(vma, req, aci, pp, ai), "vmaAllocateMemory " + label);
                name(stack, VK_OBJECT_TYPE_DEVICE_MEMORY, ai.deviceMemory(), label);
                VulkanHeap h = new VulkanHeap(label, pp.get(0), size, ai.memoryType());
                live.add(h);
                return h;
            }
        }

        @Override
        public CgGpuTexture place(CgGpuHeap heap, long offset, CgGpuTexture.Desc desc) {
            int format = formats.vk(desc.format());
            int aspect = formats.aspectOf(desc.format());
            try (MemoryStack stack = stackPush()) {
                LongBuffer lp = stack.mallocLong(1);
                check(vmaCreateAliasingImage2(vma, ((VulkanHeap) heap).allocation, offset,
                        imageInfo(stack, desc, format, aspect), lp), "vmaCreateAliasingImage2 " + desc.label());
                name(stack, VK_OBJECT_TYPE_IMAGE, lp.get(0), desc.label());
                VulkanTexture t = VulkanTexture.placed(desc, lp.get(0), format, aspect);
                live.add(t);
                return t;
            }
        }

        @Override
        public void discard(CgGpuTexture texture) {
            ((VulkanTexture) texture).discard();
        }
    }

    /**
     * Before a shader reads {@code t} through a descriptor, which takes it as resting: any subresource nothing has
     * touched yet gets its first layout ahead of the frame, and the transfer queue may no longer write it.
     */
    public void lay(VulkanTexture t) {
        if (t.unlaid) {
            barriers += t.layUndefined(host.setupCommandBuffer(), t.resting, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                    VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT);
            t.unlaid = false;
        }
        t.transferOnly = false;
    }

    @Override
    public long d3d11Adapter() {
        return d3d11Adapter;
    }

    private boolean importsD3D11Format(MemoryStack stack) {
        VkPhysicalDeviceExternalImageFormatInfo external = VkPhysicalDeviceExternalImageFormatInfo.calloc(stack)
                .sType$Default().handleType(VK_EXTERNAL_MEMORY_HANDLE_TYPE_D3D11_TEXTURE_BIT);
        VkPhysicalDeviceImageFormatInfo2 asked = VkPhysicalDeviceImageFormatInfo2.calloc(stack).sType$Default()
                .pNext(external.address()).format(VK_FORMAT_R8_UNORM).type(VK_IMAGE_TYPE_2D)
                .tiling(VK_IMAGE_TILING_OPTIMAL).usage(VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
        VkExternalImageFormatProperties answer = VkExternalImageFormatProperties.calloc(stack).sType$Default();
        VkImageFormatProperties2 properties = VkImageFormatProperties2.calloc(stack).sType$Default().pNext(answer.address());
        return vkGetPhysicalDeviceImageFormatProperties2(host.physicalDevice(), asked, properties) == VK_SUCCESS
                && (answer.externalMemoryProperties().externalMemoryFeatures()
                & VK_EXTERNAL_MEMORY_FEATURE_IMPORTABLE_BIT) != 0;
    }

    /** A dedicated allocation of its own, as D3D11 memory is only imported so. */
    @Override
    public CgGpuTexture importD3D11(long handle, CgGpuTexture.Desc desc) {
        if (d3d11Adapter == 0) return CgRHI.super.importD3D11(handle, desc);
        int format = formats.vk(desc.format());
        int aspect = formats.aspectOf(desc.format());
        try (MemoryStack stack = stackPush()) {
            VkExternalMemoryImageCreateInfo external = VkExternalMemoryImageCreateInfo.calloc(stack).sType$Default()
                    .handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_D3D11_TEXTURE_BIT);
            VkImageCreateInfo ici = VkImageCreateInfo.calloc(stack).sType$Default().pNext(external.address())
                    .imageType(VK_IMAGE_TYPE_2D).format(format).mipLevels(1).arrayLayers(1).samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL).usage(VK_IMAGE_USAGE_TRANSFER_SRC_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            ici.extent().set(desc.width(), desc.height(), 1);
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateImage(device, ici, null, lp), "vkCreateImage " + desc.label());
            long image = lp.get(0), memory = 0;
            boolean done = false;
            try {
                VkMemoryRequirements need = VkMemoryRequirements.malloc(stack);
                vkGetImageMemoryRequirements(device, image, need);
                VkMemoryWin32HandlePropertiesKHR of = VkMemoryWin32HandlePropertiesKHR.calloc(stack).sType$Default();
                check(vkGetMemoryWin32HandlePropertiesKHR(device, VK_EXTERNAL_MEMORY_HANDLE_TYPE_D3D11_TEXTURE_BIT,
                        handle, of), "vkGetMemoryWin32HandlePropertiesKHR " + desc.label());
                int types = need.memoryTypeBits() & of.memoryTypeBits();
                if (types == 0) throw new IllegalStateException(desc.label() + ": no memory type takes the D3D11 texture");
                VkMemoryDedicatedAllocateInfo dedicated = VkMemoryDedicatedAllocateInfo.calloc(stack).sType$Default()
                        .image(image);
                VkImportMemoryWin32HandleInfoKHR from = VkImportMemoryWin32HandleInfoKHR.calloc(stack).sType$Default()
                        .pNext(dedicated.address()).handleType(VK_EXTERNAL_MEMORY_HANDLE_TYPE_D3D11_TEXTURE_BIT)
                        .handle(handle);
                VkMemoryAllocateInfo ai = VkMemoryAllocateInfo.calloc(stack).sType$Default().pNext(from.address())
                        .allocationSize(need.size()).memoryTypeIndex(Integer.numberOfTrailingZeros(types));
                check(vkAllocateMemory(device, ai, null, lp), "vkAllocateMemory " + desc.label());
                memory = lp.get(0);
                check(vkBindImageMemory(device, image, memory, 0), "vkBindImageMemory " + desc.label());
                name(stack, VK_OBJECT_TYPE_IMAGE, image, desc.label());
                VulkanTexture t = VulkanTexture.imported(desc, image, memory, format, aspect);
                live.add(t);
                done = true;
                return t;
            } finally {
                if (!done) {
                    vkDestroyImage(device, image, null);
                    if (memory != 0) vkFreeMemory(device, memory, null);
                }
            }
        }
    }

    /**
     * A host's image as a texture this device renders into, samples and copies, and never frees: how a hosted
     * device reaches the host's main target. The host keeps ownership and must outlive every frame using it.
     *
     * <pre>{@code
     * CgGpuTexture main = device.wrap(vkImage, VK_FORMAT_R8G8B8A8_UNORM, new CgGpuTexture.Desc("main",
     *         CgGpuTexture.Kind.D2, CgFormat.RGBA8_UNORM, width, height, 1, 1, 1, CgGpuTexture.Usage.ALL),
     *         VK_IMAGE_LAYOUT_GENERAL);
     * int fbo = device.hostImports().framebuffer(main, depth);   // the target a hook draws into
     * ...
     * device.release(main);                      // when the host replaces the image: its views go
     * }</pre>
     *
     * <p>Every pass and transfer leaves it back in {@code layout}, so the host finds it where it left it.</p>
     */
    public CgGpuTexture wrap(long image, int vkFormat, CgGpuTexture.Desc desc, int layout) {
        VulkanTexture t = VulkanTexture.borrowed(desc, image, vkFormat, formats.aspectOf(desc.format()), layout);
        live.add(t);
        return t;
    }

    @Override
    public CgGpuSampler createSampler(CgGpuSampler.Desc desc) {
        VulkanSampler cached = samplers.get(desc);
        if (cached != null) return cached;
        try (MemoryStack stack = stackPush()) {
            boolean mipped = desc.mip() != CgGpuSampler.MipFilter.NONE;
            float anisotropy = Math.min(desc.maxAnisotropy(), info.limits().maxAnisotropy());
            VkSamplerCreateInfo ci = VkSamplerCreateInfo.calloc(stack).sType$Default()
                    .magFilter(VulkanFormats.filter(desc.mag())).minFilter(VulkanFormats.filter(desc.min()))
                    .mipmapMode(desc.mip() == CgGpuSampler.MipFilter.LINEAR ? VK_SAMPLER_MIPMAP_MODE_LINEAR
                            : VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(VulkanFormats.wrap(desc.u())).addressModeV(VulkanFormats.wrap(desc.v()))
                    .addressModeW(VulkanFormats.wrap(desc.w()))
                    .anisotropyEnable(anisotropy > 1f).maxAnisotropy(Math.max(1f, anisotropy))
                    .compareEnable(desc.compare() != null)
                    .compareOp(desc.compare() == null ? VK_COMPARE_OP_ALWAYS : VulkanFormats.compare(desc.compare()))
                    // A texture without mips samples its base level: Vulkan's spelling of GL's non-mip filters.
                    .minLod(mipped ? Math.max(0f, desc.minLod()) : 0f)
                    .maxLod(mipped ? Math.min(desc.maxLod(), VK_LOD_CLAMP_NONE) : 0.25f)
                    .borderColor(VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK);
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateSampler(device, ci, null, lp), "vkCreateSampler");
            VulkanSampler s = new VulkanSampler(desc, lp.get(0));
            samplers.put(desc, s);
            return s;
        }
    }

    /** Its pipeline cache is internally synchronized and {@code live} is too: modules, layouts and pipelines from any thread. */
    @Override
    public boolean createsOnAnyThread() {
        return true;
    }

    @Override
    public CgShaderModule createShaderModule(CgShaderModule.Stage stage, ByteBuffer spirv, String label) {
        try (MemoryStack stack = stackPush()) {
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateShaderModule(device, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spirv),
                    null, lp), "vkCreateShaderModule " + label);
            name(stack, VK_OBJECT_TYPE_SHADER_MODULE, lp.get(0), label);
            VulkanShaderModule m = new VulkanShaderModule(stage, lp.get(0), label);
            live.add(m);
            return m;
        }
    }

    @Override
    public CgBindingLayout createBindingLayout(String label, List<CgBindingLayout.Slot> slots, boolean pushed) {
        if (pushed && slots.size() > maxPushDescriptors)
            throw new UnsupportedOperationException(label + " has " + slots.size() + " bindings; a push-descriptor set "
                    + "holds " + maxPushDescriptors);
        // A push-descriptor set has no dynamic descriptors: its offsets are pushed with it
        for (int i = 0; pushed && i < slots.size(); i++) {
            if (slots.get(i).dynamic()) throw new IllegalArgumentException(label + ": a pushed set with a dynamic slot");
        }
        try (MemoryStack stack = stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(slots.size(), stack);
            for (int i = 0; i < slots.size(); i++) {
                bindings.get(i).binding(slots.get(i).binding()).descriptorType(descriptorType(slots.get(i)))
                        .descriptorCount(1).stageFlags(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT
                                | VK_SHADER_STAGE_COMPUTE_BIT);
            }
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                    .flags(pushed ? VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR : 0).pBindings(bindings), null, lp),
                    "vkCreateDescriptorSetLayout " + label);
            VulkanBindingLayout l = new VulkanBindingLayout(label, List.copyOf(slots), lp.get(0), pushed);
            live.add(l);
            return l;
        }
    }

    /** A set from the pools, written once; images it samples are laid in their resting layout first. */
    @Override
    public CgBindingSet createBindingSet(String label, CgBindingLayout layout, CgBindings contents) {
        if (layout.pushed()) throw new IllegalArgumentException(label + ": a set of " + layout.label() + ", which is pushed");
        long[] made = descriptorPools.allocate(((VulkanBindingLayout) layout).setLayout, label);
        int n = contents.count();
        try (MemoryStack stack = stackPush()) {
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(n, stack);
            for (int i = 0; i < n; i++) {
                CgBindingLayout.Type type = contents.type(i);
                boolean dynamic = CgBindingLayout.dynamicIndex(layout.slots(), contents.binding(i)) >= 0;
                VkWriteDescriptorSet w = writes.get(i).sType$Default().dstSet(made[1]).dstBinding(contents.binding(i))
                        .descriptorCount(1).descriptorType(descriptorType(type, dynamic));
                if (type == CgBindingLayout.Type.SAMPLED_TEXTURE || type == CgBindingLayout.Type.STORAGE_IMAGE) {
                    boolean sampled = type == CgBindingLayout.Type.SAMPLED_TEXTURE;
                    VulkanTexture t = (VulkanTexture) contents.view(i).texture();
                    if (t.unlaid || t.transferOnly) lay(t);
                    w.pImageInfo(VkDescriptorImageInfo.calloc(1, stack)
                            .sampler(sampled ? ((VulkanSampler) contents.sampler(i)).sampler : 0L)
                            .imageView(t.view(device, contents.view(i), false))
                            .imageLayout(!sampled ? VK_IMAGE_LAYOUT_GENERAL : t.sampledLayout(contents.view(i))));
                } else if (type == CgBindingLayout.Type.TEXEL_BUFFER) {
                    w.pTexelBufferView(stack.longs(texelView((VulkanBuffer) contents.buffer(i), contents.offset(i),
                            contents.size(i), contents.texelFormat(i))));
                } else {
                    // A dynamic slot's offset is the bind's, added to this base
                    w.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(((VulkanBuffer) contents.buffer(i)).buffer)
                            .offset(dynamic ? 0 : contents.offset(i))
                            .range(contents.size(i) > 0 ? contents.size(i) : VK_WHOLE_SIZE));
                }
            }
            vkUpdateDescriptorSets(device, writes, null);
        }
        VulkanBindingSet s = new VulkanBindingSet(label, layout, made[0], made[1]);
        live.add(s);
        return s;
    }

    /**
     * The pipeline layout over {@code layout}'s sets and push constants, made once per distinct value. Destroyed with the
     * first of its set layouts, or at {@link #close}.
     */
    public long pipelineLayout(CgPipelineLayout layout) {
        synchronized (pipelineLayouts) {
            Long made = pipelineLayouts.get(layout);
            if (made != null) return made;
            try (MemoryStack stack = stackPush()) {
                LongBuffer sets = stack.mallocLong(layout.sets().size());
                for (int i = 0; i < layout.sets().size(); i++) sets.put(i, ((VulkanBindingLayout) layout.sets().get(i)).setLayout);
                VkPipelineLayoutCreateInfo ci = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pSetLayouts(sets);
                if (layout.pushConstantBytes() > 0) {
                    ci.pPushConstantRanges(VkPushConstantRange.calloc(1, stack).stageFlags(PUSH_CONSTANT_STAGES)
                            .offset(0).size(layout.pushConstantBytes()));
                }
                LongBuffer lp = stack.mallocLong(1);
                check(vkCreatePipelineLayout(device, ci, null, lp), "vkCreatePipelineLayout");
                pipelineLayouts.put(layout, lp.get(0));
                return lp.get(0);
            }
        }
    }

    /** Every stage a pipeline here has: push constants are visible to all of them. */
    public static final int PUSH_CONSTANT_STAGES = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT
            | VK_SHADER_STAGE_COMPUTE_BIT;

    /** {@code slot}'s descriptor type: a dynamic buffer's own. */
    public static int descriptorType(CgBindingLayout.Slot slot) {
        return descriptorType(slot.type(), slot.dynamic());
    }

    private static int descriptorType(CgBindingLayout.Type type, boolean dynamic) {
        if (!dynamic) return descriptorType(type);
        return type == CgBindingLayout.Type.UNIFORM_BUFFER ? VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC
                : VK_DESCRIPTOR_TYPE_STORAGE_BUFFER_DYNAMIC;
    }

    public static int descriptorType(CgBindingLayout.Type type) {
        switch (type) {
            case UNIFORM_BUFFER: return VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
            case STORAGE_BUFFER: return VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
            case TEXEL_BUFFER: return VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER;
            case STORAGE_IMAGE: return VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
            default: return VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        }
    }

    /** Names an object in the validation layer's messages, which otherwise give only its handle. */
    private void name(MemoryStack stack, int type, long handle, String label) {
        if (!host.namesObjects() || label == null) return;
        vkSetDebugUtilsObjectNameEXT(device, VkDebugUtilsObjectNameInfoEXT.calloc(stack).sType$Default()
                .objectType(type).objectHandle(handle).pObjectName(stack.UTF8(label)));
    }

    @Override
    public CgComputePipeline createComputePipeline(String label, CgShaderModule module, CgPipelineLayout layout) {
        long pipelineLayout = pipelineLayout(layout);
        try (MemoryStack stack = stackPush()) {
            VkComputePipelineCreateInfo.Buffer ci = VkComputePipelineCreateInfo.calloc(1, stack).sType$Default()
                    .layout(pipelineLayout);
            ci.get(0).stage().sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT)
                    .module(((VulkanShaderModule) module).module).pName(stack.UTF8("main"));
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateComputePipelines(device, pipelineCache, ci, null, lp), "vkCreateComputePipelines " + label);
            name(stack, VK_OBJECT_TYPE_PIPELINE, lp.get(0), label);
            VulkanComputePipeline p = new VulkanComputePipeline(label, module, layout, lp.get(0), pipelineLayout);
            live.add(p);
            return p;
        }
    }

    @Override
    public CgGraphicsPipeline createPipeline(CgGraphicsPipelineDesc d) {
        long pipelineLayout = pipelineLayout(d.layout());
        try (MemoryStack stack = stackPush()) {
            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT)
                    .module(((VulkanShaderModule) d.vertex()).module).pName(stack.UTF8("main"));
            stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT)
                    .module(((VulkanShaderModule) d.fragment()).module).pName(stack.UTF8("main"));

            int attribCount = 0;
            for (CgGraphicsPipelineDesc.VertexBuffer vb : d.vertexBuffers()) attribCount += vb.attribs().size();
            VkVertexInputBindingDescription.Buffer vbs = VkVertexInputBindingDescription.calloc(d.vertexBuffers().size(), stack);
            VkVertexInputAttributeDescription.Buffer attrs = VkVertexInputAttributeDescription.calloc(attribCount, stack);
            int a = 0;
            for (int i = 0; i < d.vertexBuffers().size(); i++) {
                CgGraphicsPipelineDesc.VertexBuffer vb = d.vertexBuffers().get(i);
                vbs.get(i).binding(vb.binding()).stride(vb.stride())
                        .inputRate(vb.perInstance() ? VK_VERTEX_INPUT_RATE_INSTANCE : VK_VERTEX_INPUT_RATE_VERTEX);
                for (CgGraphicsPipelineDesc.VertexAttrib at : vb.attribs()) {
                    attrs.get(a++).location(at.location()).binding(vb.binding())
                            .format(VulkanFormats.attrib(at.format())).offset(at.offset());
                }
            }
            VkPipelineVertexInputStateCreateInfo vertexInput = VkPipelineVertexInputStateCreateInfo.calloc(stack)
                    .sType$Default().pVertexBindingDescriptions(vbs).pVertexAttributeDescriptions(attrs);
            VkPipelineInputAssemblyStateCreateInfo assembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                    .sType$Default().topology(VulkanFormats.topology(d.topology()));
            VkPipelineViewportStateCreateInfo viewport = VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default()
                    .viewportCount(1).scissorCount(1);
            CgGraphicsPipelineDesc.Raster r = d.raster();
            VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack)
                    .sType$Default().polygonMode(VulkanFormats.polygonMode(r.polygonMode()))
                    .cullMode(VulkanFormats.cull(r.cull()))
                    // Inverted, and on purpose: Vulkan's winding area carries the opposite sign to GL's, so under
                    // the positive viewport that keeps GL's rows the same triangle winds the other way.
                    .frontFace(r.frontFace() == CgGraphicsPipelineDesc.FrontFace.CCW ? VK_FRONT_FACE_CLOCKWISE
                            : VK_FRONT_FACE_COUNTER_CLOCKWISE)
                    .depthBiasEnable(r.depthBias()).lineWidth(1f);
            boolean lines = d.topology() == CgGraphicsPipelineDesc.Topology.LINES || d.topology() == CgGraphicsPipelineDesc.Topology.LINE_STRIP
                    || r.polygonMode() == CgGraphicsPipelineDesc.PolygonMode.LINE;
            if (lines && host.bresenhamLines()) {
                raster.pNext(VkPipelineRasterizationLineStateCreateInfoEXT.calloc(stack).sType$Default()
                        .lineRasterizationMode(VK_LINE_RASTERIZATION_MODE_BRESENHAM_EXT).address());
            }
            VkPipelineMultisampleStateCreateInfo multisample = VkPipelineMultisampleStateCreateInfo.calloc(stack)
                    .sType$Default().rasterizationSamples(d.samples());

            CgGraphicsPipelineDesc.DepthStencil ds = d.depthStencil();
            VkPipelineDepthStencilStateCreateInfo depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                    .sType$Default().depthTestEnable(ds.depthTest()).depthWriteEnable(ds.depthWrite())
                    .depthCompareOp(VulkanFormats.compare(ds.depthCompare())).stencilTestEnable(ds.stencilTest());
            stencil(depth.front(), ds.front(), ds);
            stencil(depth.back(), ds.back(), ds);

            VkPipelineColorBlendAttachmentState.Buffer blends =
                    VkPipelineColorBlendAttachmentState.calloc(d.colorTargets().size(), stack);
            IntBuffer colorFormats = stack.mallocInt(d.colorTargets().size());
            for (int i = 0; i < d.colorTargets().size(); i++) {
                CgGraphicsPipelineDesc.ColorTarget t = d.colorTargets().get(i);
                colorFormats.put(i, formats.vk(t.format()));
                VkPipelineColorBlendAttachmentState s = blends.get(i).colorWriteMask(t.writeMask());
                if (t.blend() != null) {
                    s.blendEnable(true)
                            .srcColorBlendFactor(VulkanFormats.blendFactor(t.blend().srcColor()))
                            .dstColorBlendFactor(VulkanFormats.blendFactor(t.blend().dstColor()))
                            .colorBlendOp(VulkanFormats.blendOp(t.blend().colorOp()))
                            .srcAlphaBlendFactor(VulkanFormats.blendFactor(t.blend().srcAlpha()))
                            .dstAlphaBlendFactor(VulkanFormats.blendFactor(t.blend().dstAlpha()))
                            .alphaBlendOp(VulkanFormats.blendOp(t.blend().alphaOp()));
                }
            }
            VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                    .sType$Default().pAttachments(blends);
            // Only what the pipeline uses: a declared dynamic state must be set before every draw with it.
            IntBuffer states = stack.mallocInt(4).put(VK_DYNAMIC_STATE_VIEWPORT).put(VK_DYNAMIC_STATE_SCISSOR);
            if (r.depthBias()) states.put(VK_DYNAMIC_STATE_DEPTH_BIAS);
            if (ds.stencilTest()) states.put(VK_DYNAMIC_STATE_STENCIL_REFERENCE);
            VkPipelineDynamicStateCreateInfo dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
                    .pDynamicStates(states.flip());

            int depthFormat = d.depthFormat() == null ? VK_FORMAT_UNDEFINED : formats.vk(d.depthFormat());
            int aspect = d.depthFormat() == null ? 0 : formats.aspectOf(d.depthFormat());
            VkPipelineRenderingCreateInfoKHR rendering = VkPipelineRenderingCreateInfoKHR.calloc(stack).sType$Default()
                    .colorAttachmentCount(d.colorTargets().size()).pColorAttachmentFormats(colorFormats)
                    .depthAttachmentFormat((aspect & VK_IMAGE_ASPECT_DEPTH_BIT) != 0 ? depthFormat : VK_FORMAT_UNDEFINED)
                    .stencilAttachmentFormat((aspect & VK_IMAGE_ASPECT_STENCIL_BIT) != 0 ? depthFormat : VK_FORMAT_UNDEFINED);

            VkGraphicsPipelineCreateInfo.Buffer ci = VkGraphicsPipelineCreateInfo.calloc(1, stack);
            ci.get(0).sType$Default().pNext(rendering.address()).pStages(stages).pVertexInputState(vertexInput)
                    .pInputAssemblyState(assembly).pViewportState(viewport).pRasterizationState(raster)
                    .pMultisampleState(multisample).pDepthStencilState(depth).pColorBlendState(blend)
                    .pDynamicState(dynamic).layout(pipelineLayout);
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateGraphicsPipelines(device, pipelineCache, ci, null, lp), "vkCreateGraphicsPipelines " + d.label());
            VulkanPipeline p = new VulkanPipeline(d, lp.get(0), pipelineLayout);
            live.add(p);
            return p;
        }
    }

    private static void stencil(VkStencilOpState s, CgGraphicsPipelineDesc.StencilFace f, CgGraphicsPipelineDesc.DepthStencil ds) {
        s.failOp(VulkanFormats.stencilOp(f.fail())).passOp(VulkanFormats.stencilOp(f.pass()))
                .depthFailOp(VulkanFormats.stencilOp(f.depthFail())).compareOp(VulkanFormats.compare(f.compare()))
                .compareMask(ds.readMask()).writeMask(ds.writeMask()).reference(0);
    }

    @Override
    public CgTimerQuery createTimerQuery(String label) {
        long[] pair = queryPools.take();
        VulkanTimerQuery q = new VulkanTimerQuery(this, pair[0], (int) pair[1], label);
        live.add(q);
        return q;
    }

    @Override
    public CgBindingLayout bindlessLayout() {
        return bindless == null ? null : bindless.layout;
    }

    @Override
    public CgBindingSet bindlessSet() {
        return bindless == null ? null : bindless.set(host.frameIndex());
    }

    /** A pair's slot, its view written in its texture's sampled layout, which the texture is laid in first. */
    @Override
    public int bindlessIndex(CgTextureView view, CgGpuSampler sampler) {
        if (bindless == null) throw new UnsupportedOperationException(info.name() + " has no bindless heap");
        VulkanTexture t = (VulkanTexture) view.texture();
        if (t.unlaid || t.transferOnly) lay(t);
        return bindless.texture(view, sampler, t.view(device, view, false), t.sampledLayout(view),
                ((VulkanSampler) sampler).sampler);
    }

    @Override
    public int bindlessReference(CgTextureView view, CgGpuSampler sampler) {
        if (bindless == null) throw new UnsupportedOperationException(info.name() + " has no bindless heap");
        int slot = bindless.reference();
        updateBindlessReference(slot, view, sampler);
        return slot;
    }

    /** Frames in flight keep the old pair: the heap has a set per frame. */
    @Override
    public void updateBindlessReference(int slot, CgTextureView view, CgGpuSampler sampler) {
        if (bindless == null) throw new UnsupportedOperationException(info.name() + " has no bindless heap");
        VulkanTexture t = (VulkanTexture) view.texture();
        if (t.unlaid || t.transferOnly) lay(t);
        bindless.write(slot, host.frameIndex(), t.view(device, view, false), t.sampledLayout(view),
                ((VulkanSampler) sampler).sampler);
    }

    @Override
    public void releaseBindlessReference(int slot) {
        if (bindless == null) throw new UnsupportedOperationException(info.name() + " has no bindless heap");
        host.whenFrameRetired(host.frameIndex(), () -> bindless.release(slot));
    }

    @Override
    public void release(CgRHIResource object) {
        if (object instanceof VulkanSampler) return;                   // cached by description, kept
        host.whenFrameRetired(host.frameIndex(), () -> destroy(object));
    }

    /** Destroys at once: the object is known to be out of every frame in flight. Idempotent. */
    public void destroy(Object o) {
        if (!live.remove(o)) return;
        if (o instanceof VulkanBuffer b) {
            Map<Long, Long> views = texelViews.remove(b);
            if (views != null) for (long v : views.values()) vkDestroyBufferView(device, v, null);
            addresses.destroyed(b.buffer, host.frameIndex());
            vmaDestroyBuffer(vma, b.buffer, b.allocation);
        } else if (o instanceof VulkanTexture t) {
            if (bindless != null) bindless.forget(t);
            t.destroyViews(device);
            if (t.placed) vkDestroyImage(device, t.image, null);
            else if (t.importedMemory != 0) {
                vkDestroyImage(device, t.image, null);
                vkFreeMemory(device, t.importedMemory, null);
            } else if (!t.borrowed()) vmaDestroyImage(vma, t.image, t.allocation);
        } else if (o instanceof VulkanHeap h) {
            vmaFreeMemory(vma, h.allocation);
        } else if (o instanceof VulkanShaderModule m) {
            vkDestroyShaderModule(device, m.module, null);
        } else if (o instanceof VulkanBindingLayout l) {
            synchronized (pipelineLayouts) {
                pipelineLayouts.entrySet().removeIf(e -> {
                    if (!e.getKey().sets().contains(l)) return false;
                    vkDestroyPipelineLayout(device, e.getValue(), null);
                    return true;
                });
            }
            vkDestroyDescriptorSetLayout(device, l.setLayout, null);
        } else if (o instanceof VulkanBindingSet s) {
            descriptorPools.free(s.pool, s.set);
        } else if (o instanceof VulkanPipeline p) {
            vkDestroyPipeline(device, p.pipeline, null);
        } else if (o instanceof VulkanComputePipeline p) {
            vkDestroyPipeline(device, p.pipeline, null);
        } else if (o instanceof VulkanTimerQuery q) {
            queryPools.give(q.pool, q.first);
        }
    }

    // ── CgRHI: commands and frames ──────────────────────────────────────────

    @Override public CgCommandList encoder() { return encoder; }
    @Override public CgGpuTexture surfaceColor() { return surfaceColor; }
    @Override public CgGpuTexture surfaceDepth() { return surfaceDepth; }
    @Override public long frameIndex() { return host.frameIndex(); }

    /** The events split transitions set and wait on. */
    public VulkanEvents events() { return events; }

    /**
     * Makes this the process's device, whole (Unreal's {@code RHIInit}, one place): as {@link CgRHI}, {@code compiler},
     * and its {@link CgHostImports} (framebuffer 0 the surface).
     */
    public CgVulkanDevice install(CgGlslCompiler compiler) {
        CgRHI.install(this);
        CgGlslCompiler.install(compiler);
        CgHostImports.install(hostImports);
        return this;
    }

    private final VulkanHostImports hostImports = new VulkanHostImports(this);

    /** The host's images as this device's resources: the surface, and a host's own target named over its images. */
    public VulkanHostImports hostImports() {
        return hostImports;
    }
    @Override public long retiredFrame() { return host.retiredFrame(); }
    @Override public void whenRetired(long frame, Runnable action) { host.whenFrameRetired(frame, action); }
    @Override public boolean ownsSubmission() { return host.ownsSubmission(); }

    @Override public boolean takesTransitions() { return true; }
    @Override public void fromHost() { host.fromHost(); }
    @Override
    public void toHost() {
        encoder.endCopies();
        host.toHost();
    }

    @Override
    public void endFrame() {
        if (encoder.openPass() != null) throw new IllegalStateException("endFrame with a pass open");
        encoder.syncTransfers();
        long frame = host.frameIndex();
        if (host.ownsSubmission()) {
            barriers += surfaceColor.transitionAll(host.commandBuffer(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT);
            host.endFrame(new CgVulkanImage(surfaceColor.image, surfaceColor.format,
                    surfaceColor.desc.width(), surfaceColor.desc.height()));
            // Back to rest in the next frame's command buffer, begun as this one was presented: every user outside a
            // graph leaves an image at rest, and a graph takes it from there.
            barriers += surfaceColor.transitionAll(host.commandBuffer(), surfaceColor.resting,
                    VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT);
        } else {
            host.endFrame(null);                    // the host presents its own picture
        }
        staging.endFrame(frame);
    }

    @Override
    public void waitRetired(long frame) {
        if (!host.ownsSubmission()) throw new IllegalStateException("A hosted device cannot wait for frame " + frame);
        if (frame >= host.frameIndex()) endFrame();
        host.waitRetired(frame);
    }

    /** A new default framebuffer at the window's size; the old images go once the frames using them retire. */
    public void resize(int width, int height) {
        if (surfaceColor != null && surfaceColor.desc.width() == width && surfaceColor.desc.height() == height) return;
        if (surfaceColor != null) release(surfaceColor);
        if (surfaceDepth != null) release(surfaceDepth);
        Set<CgGpuTexture.Usage> usage = EnumSet.of(CgGpuTexture.Usage.ATTACHMENT,
                CgGpuTexture.Usage.COPY_SRC, CgGpuTexture.Usage.COPY_DST);
        surfaceColor = (VulkanTexture) createTexture(new CgGpuTexture.Desc("surface", CgGpuTexture.Kind.D2,
                CgFormat.RGBA8_UNORM, width, height, 1, 1, 1, usage));
        // Sampled too: a pass that tests it read-only samples it in place (rhi-milestones G3).
        Set<CgGpuTexture.Usage> depthUsage = EnumSet.copyOf(usage);
        depthUsage.add(CgGpuTexture.Usage.SAMPLED);
        surfaceDepth = (VulkanTexture) createTexture(new CgGpuTexture.Desc("surfaceDepth", CgGpuTexture.Kind.D2,
                CgFormat.DEPTH32_FLOAT_STENCIL8, width, height, 1, 1, 1, depthUsage));
    }

    /** Barriers recorded since the device began, for {@code CgDeviceStats}. */
    public int barriers() { return barriers; }

    /** Validation errors the host has seen. */
    public int validationErrors() { return host.validationErrors(); }

    /**
     * The kept pipeline cache, where its header names this driver: the vendor, the device and the cache UUID, which a
     * driver changes with every version. Null where there is none, or it is another driver's.
     *
     * <p>Past {@code CgCacheDirectory.MOST} it is deleted and the cache starts empty: Vulkan evicts nothing from a
     * pipeline cache, so it keeps every pipeline ever built, and this is its prune. The recorded list rebuilds what
     * draws while loading (538 MB read at every launch cost more than that rebuild).
     */
    private ByteBuffer readPipelineCache(VkPhysicalDeviceProperties props) {
        if (pipelineCacheFile == null || !Files.isRegularFile(pipelineCacheFile)) return null;
        ByteBuffer data;
        try (FileChannel in = FileChannel.open(pipelineCacheFile, StandardOpenOption.READ)) {
            long size = in.size();
            if (size > CgCacheDirectory.MOST) {
                in.close();
                Files.deleteIfExists(pipelineCacheFile);
                LOG.info("Pipeline cache {} past {} MB ({} MB): started empty", pipelineCacheFile,
                        CgCacheDirectory.MOST >> 20, size >> 20);
                return null;
            }
            data = memAlloc((int) size).order(ByteOrder.LITTLE_ENDIAN);
            while (data.hasRemaining() && in.read(data) >= 0) {
                // until the whole file is in
            }
            data.flip();
        } catch (IOException e) {
            LOG.warn("Pipeline cache {} unread: {}", pipelineCacheFile, e.toString());
            return null;
        }
        boolean ours = data.limit() >= 32 && data.getInt(0) >= 32 && data.getInt(4) == VK_PIPELINE_CACHE_HEADER_VERSION_ONE
                && data.getInt(8) == props.vendorID() && data.getInt(12) == props.deviceID();
        for (int i = 0; ours && i < VK_UUID_SIZE; i++) ours = data.get(16 + i) == props.pipelineCacheUUID().get(i);
        if (ours) return data;
        memFree(data);
        return null;
    }

    /** The pipeline cache written to a temporary file and moved over the kept one. */
    private void writePipelineCache() {
        try (MemoryStack stack = stackPush()) {
            PointerBuffer size = stack.mallocPointer(1);
            check(vkGetPipelineCacheData(device, pipelineCache, size, null), "vkGetPipelineCacheData");
            if (size.get(0) == 0) return;
            ByteBuffer data = memAlloc((int) size.get(0));
            try {
                check(vkGetPipelineCacheData(device, pipelineCache, size, data), "vkGetPipelineCacheData");
                Path temp = pipelineCacheFile.resolveSibling(pipelineCacheFile.getFileName() + ".tmp");
                try (FileChannel out = FileChannel.open(temp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                        StandardOpenOption.TRUNCATE_EXISTING)) {
                    while (data.hasRemaining()) out.write(data);
                }
                Files.move(temp, pipelineCacheFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                LOG.warn("Pipeline cache {} unwritten: {}", pipelineCacheFile, e.toString());
            } finally {
                memFree(data);
            }
        }
    }

    private static String hex(ByteBuffer bytes) {
        StringBuilder s = new StringBuilder(bytes.remaining() * 2);
        for (int i = bytes.position(); i < bytes.limit(); i++) {
            s.append(Character.forDigit(bytes.get(i) >> 4 & 15, 16)).append(Character.forDigit(bytes.get(i) & 15, 16));
        }
        return s.toString();
    }

    /** Waits for the GPU, keeps the pipeline cache where given one, then destroys everything still alive. Close the host after. */
    @Override
    public void close() {
        List<Runnable> tasks;
        synchronized (closing) {
            tasks = new ArrayList<>(closing);
            closing.clear();
        }
        for (Runnable task : tasks) task.run();
        vkDeviceWaitIdle(device);
        if (pipelineCacheFile != null) writePipelineCache();
        staging.destroy();
        for (Object o : new ArrayList<>(live)) destroy(o);
        for (long l : pipelineLayouts.values()) vkDestroyPipelineLayout(device, l, null);   // those over no set
        descriptorPools.destroy();
        queryPools.destroy();
        events.destroy();
        if (bindless != null) bindless.destroy();
        pipelineLayouts.clear();
        for (VulkanSampler s : samplers.values()) vkDestroySampler(device, s.sampler, null);
        samplers.clear();
        vkDestroyPipelineCache(device, pipelineCache, null);
        vmaDestroyAllocator(vma);
    }
}
