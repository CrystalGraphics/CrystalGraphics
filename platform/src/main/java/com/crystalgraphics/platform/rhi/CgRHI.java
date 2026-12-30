package com.crystalgraphics.platform.rhi;

import com.crystalgraphics.platform.rhi.memory.CgTransientMemory;
import com.crystalgraphics.platform.rhi.memory.CgTransientAllocator;
import com.crystalgraphics.platform.rhi.command.CgCommandList;
import com.crystalgraphics.platform.rhi.command.CgRenderPass;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.platform.rhi.binding.CgBindingLayout;
import com.crystalgraphics.platform.rhi.binding.CgBindingSet;
import com.crystalgraphics.platform.rhi.binding.CgBindings;
import com.crystalgraphics.platform.rhi.pipeline.CgPipelineLayout;
import com.crystalgraphics.platform.rhi.pipeline.CgComputePipeline;
import com.crystalgraphics.platform.rhi.pipeline.CgGraphicsPipeline;
import com.crystalgraphics.platform.rhi.pipeline.CgGraphicsPipelineDesc;
import com.crystalgraphics.platform.rhi.nulldrv.CgNullRHI;
import com.crystalgraphics.platform.rhi.resource.CgGpuBuffer;
import com.crystalgraphics.platform.rhi.resource.CgGpuSampler;
import com.crystalgraphics.platform.rhi.resource.CgGpuTexture;
import com.crystalgraphics.platform.rhi.resource.CgTextureView;
import com.crystalgraphics.platform.rhi.sync.CgTimerQuery;
import com.crystalgraphics.platform.rhi.shader.CgGlslCompiler;
import com.crystalgraphics.platform.rhi.shader.CgShaderModule;
import com.crystalgraphics.variable.CgVar;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.function.BiConsumer;
import com.crystalgraphics.platform.rhi.resource.CgRHIResource;

/**
 * The device API the engine draws and dispatches through (Unreal's {@code FDynamicRHI}): resources, pipelines, the
 * frame's command list and frames in flight. One implementation runs at a time, reached through {@link #get()}:
 * Vulkan's ({@code CgVulkanDevice}), GL 4.6's ({@code CgGLDevice}), and {@link CgNullRHI}, which records and validates,
 * for tests and headless runs.
 *
 * <pre>{@code
 * CgRHI rhi = CgRHI.get();
 * CgGpuBuffer vertices = rhi.createBuffer(new CgGpuBuffer.Desc("quad", 96, CgGpuBuffer.Usage.ALL, true));
 * vertices.mapped().putFloat(0, -1f);                 // host-visible: written in place, no upload call
 *
 * CgRenderPass pass = rhi.encoder().beginPass(desc);  // targets and their load and store actions
 * pass.setPipeline(pipeline);
 * pass.setVertexBuffer(0, vertices, 0);
 * pass.draw(6, 1, 0, 0);
 * pass.end();
 *
 * rhi.endFrame();                                     // owned: submits; hosted: the host does
 * rhi.release(vertices);                              // destroyed once the frame current now has retired
 * }</pre>
 *
 * <p>Whether something is there to use: {@link #globals()} and {@link #supports}.</p>
 *
 * <pre>{@code
 * if (rhi.globals().indirectCount()) pass.drawIndexedIndirectCount(...);
 * if (rhi.supports(CgFormat.RGBA16F, CgGpuTexture.Usage.STORAGE)) ...
 * }</pre>
 *
 * <ul>
 *   <li>Record on the owner thread only ({@link #ownedByCurrentThread()}); creation may run on any thread where
 *   {@link #createsOnAnyThread()} says so.</li>
 *   <li>Every pass ends before {@link #endFrame()}, which throws otherwise.</li>
 *   <li>A released object may still be read by frames in flight; using it after the release is a bug the device
 *   may not catch.</li>
 *   <li>{@link #get()} throws until a host has called {@link #install}.</li>
 * </ul>
 */
public interface CgRHI {

    /** How a Vulkan device runs async() compute, read when its host makes its queues. */
    CgVar.Text ASYNC_COMPUTE = CgVar.text("crystalgraphics.vulkan.asyncCompute", "", CgVar.DEV | CgVar.RESTART,
            "Empty: async() compute passes on a compute-only queue family where there is one (an owned device), in order"
                    + " on a hosted one. false: in order everywhere. graphics: a second queue of the frame's family. true:"
                    + " a hosted device (Minecraft) runs async on its host's compute queue, waiting only on the host's"
                    + " end-of-frame submit, which serialised the GPU.");
    CgVar.Bool TRANSFER = CgVar.bool("crystalgraphics.vulkan.transfer", true, CgVar.DEV | CgVar.RESTART,
            "New textures' copies and the mesh store's run on a transfer queue where there is one; false keeps them on the"
                    + " frame's queue (ENGINE_API.md, Async).");
    CgVar.Bool SYNC_VALIDATION = CgVar.bool("crystalgraphics.vulkan.syncValidation", false, CgVar.DEV | CgVar.RESTART,
            "With the validation layer on, its synchronization checks too.");
    CgVar.Bool GPU_VALIDATION = CgVar.bool("crystalgraphics.vulkan.gpuValidation", false, CgVar.DEV | CgVar.RESTART,
            "With the validation layer on, its GPU-assisted checks too: shaders are instrumented and a read out of a"
                    + " buffer or through a dead descriptor is reported as it runs. Slow.");
    CgVar.Bool CRASH_REPORT = CgVar.bool("crystalgraphics.vulkan.crashReport", true, CgVar.DEV | CgVar.RESTART,
            "A marker before each draw, dispatch and copy, and on a lost device a report of the ones it was on and the"
                    + " driver's fault, written to gpu-crash-<time>.txt (an owned device, where the driver offers it).");
    CgVar.Text PRESENT_MODE = CgVar.text("crystalgraphics.vulkan.presentMode", "", CgVar.DEV | CgVar.RESTART,
            "immediate, mailbox or fifo: forces one the surface offers (an owned device); empty lets the host choose.");

    CgVar.Bool BINDLESS = CgVar.bool("crystalgraphics.bindless", true, CgVar.DEV | CgVar.RESTART,
            "Shaders read textures by index from the device's bindless heap wherever it has one (Vulkan's descriptor "
                    + "indexing, GL's ARB_bindless_texture); false binds them to units, for testing that path on a GPU "
                    + "with a heap.");

    /** The RHI installed now (Unreal's {@code GDynamicRHI}). */
    static CgRHI get() {
        CgRHI rhi = Current.rhi;
        if (rhi == null) throw new IllegalStateException("no CgRHI installed: a host installs one as it starts");
        return rhi;
    }

    /** Whether a host installed one: {@link #get()} answers rather than throws. */
    static boolean installed() {
        return Current.rhi != null;
    }

    /** Makes {@code rhi} the one {@link #get()} returns; the host that made it calls this, null when it goes. */
    static void install(CgRHI rhi) {
        Current.rhi = rhi;
        CgDeviceSection.installed(rhi);
    }

    /** Whether a device is installed and the calling thread drives it: where resources are made and work recorded. */
    static boolean onDeviceThread() {
        CgRHI rhi = Current.rhi;
        return rhi != null && rhi.ownedByCurrentThread();
    }

    /** What the device is and what it can do. */
    Globals globals();

    /**
     * What the device can do beyond {@link #globals()}, as {@code CgGpuReport} facts under its keys: features
     * ({@code compute}, {@code subgroups}, {@code indirectCount}), limits ({@code computeInvocations}) and queues.
     */
    void describe(BiConsumer<String, String> fact);

    boolean supports(CgFormat format, CgGpuTexture.Usage usage);

    /** Whether the calling thread may record: the device's owner, hosted or owned. */
    boolean ownedByCurrentThread();

    // ── objects ───────────────────────────────────────────────────────────────

    CgGpuBuffer createBuffer(CgGpuBuffer.Desc desc);

    CgGpuTexture createTexture(CgGpuTexture.Desc desc);

    /** Whether {@link #textureName} answers: a device whose textures another API can be told about, as OpenGL's. */
    default boolean namesTextures() {
        return false;
    }

    /** {@code texture}'s own name in the device's API, for native code writing into it: a GL texture name. 0 where none. */
    default int textureName(CgGpuTexture texture) {
        return 0;
    }

    /**
     * The LUID of the graphics card a D3D11 device must be made on for {@link #importD3D11} to take its textures; 0
     * where this device takes none. A Vulkan device on Windows, with {@code VK_KHR_external_memory_win32}.
     */
    default long d3d11Adapter() {
        return 0;
    }

    /**
     * A D3D11 texture as a texture of this device, over the same memory: nothing is copied. Only a copy source
     * ({@link CgCommandList#copyTexture}); {@link #release} it as any other.
     *
     * <pre>{@code
     * // D3D11: D3D11_RESOURCE_MISC_SHARED | SHARED_NTHANDLE, then IDXGIResource1::CreateSharedHandle
     * CgGpuTexture shared = rhi.importD3D11(handle, new CgGpuTexture.Desc("video", CgGpuTexture.Kind.D2,
     *         CgFormat.R8_UNORM, width, height, 1, 1, 1, EnumSet.of(CgGpuTexture.Usage.SAMPLED)));
     * rhi.encoder().copyTexture(shared, region, plane, region);
     * }</pre>
     *
     * <p>The handle stays the caller's to close. D3D11 must have finished writing (an event query waited for) before
     * the copy is recorded, and must not write again until that frame has retired.</p>
     */
    default CgGpuTexture importD3D11(long handle, CgGpuTexture.Desc desc) {
        throw new UnsupportedOperationException("This device takes no D3D11 textures");
    }

    CgGpuSampler createSampler(CgGpuSampler.Desc desc);

    /** One stage's SPIR-V, from a {@link CgGlslCompiler}. */
    CgShaderModule createShaderModule(CgShaderModule.Stage stage, ByteBuffer spirv, String label);

    /** @param pushed filled per draw by {@code pushBindings}; otherwise made into {@link CgBindingSet}s */
    CgBindingLayout createBindingLayout(String label, List<CgBindingLayout.Slot> slots, boolean pushed);

    /** {@code contents} fixed into a set of {@code layout}, which is not pushed and is given every slot. */
    CgBindingSet createBindingSet(String label, CgBindingLayout layout, CgBindings contents);

    CgGraphicsPipeline createPipeline(CgGraphicsPipelineDesc desc);

    CgComputePipeline createComputePipeline(String label, CgShaderModule module, CgPipelineLayout layout);

    /**
     * Starts building what every pipeline of {@code modules} under {@code layout} shares whatever state it adds (GL's
     * linked program), and answers whether it is built: a precache polls it until true, so no draw waits for it. True
     * where a pipeline carries its whole build, as on Vulkan. Owner's thread.
     *
     * <pre>{@code
     * boolean built = rhi.prepareProgram(layout, vertex, fragment);   // each frame until true
     * }</pre>
     */
    default boolean prepareProgram(CgPipelineLayout layout, CgShaderModule... modules) {
        return true;
    }

    CgTimerQuery createTimerQuery(String label);

    /** Destroys {@code object} once the frame current now has retired. */
    void release(CgRHIResource object);

    /**
     * Heaps and textures placed in them, for textures alive during part of a frame to share memory
     * ({@link CgTransientAllocator}); null where the device cannot place, as GL cannot, where the frame graph pools them
     * instead (Unreal's {@code RHICreateTransientResourceAllocator}).
     */
    default CgTransientMemory transientMemory() {
        return null;
    }

    // ── the bindless heap ─────────────────────────────────────────────────────

    /** The set a pipeline reads the bindless heap at ({@code rhi.md} §2.3). */
    int BINDLESS_SET = 3;

    /**
     * The bindless heap's layout, for a pipeline's set {@link #BINDLESS_SET}: at binding 0 every texture view a shader
     * reads, each with its sampler, by index, as Unreal's RHIs bind through one heap and GL's bindless handles name a
     * texture with its sampler. Null where {@link Globals#bindless()} is false.
     *
     * <pre>{@code
     * // layout(set = 3, binding = 0) uniform sampler2D cg_Textures2D[];   ...texture(cg_Textures2D[index], uv)
     * CgBindingLayout none = rhi.createBindingLayout("none", List.of(), false);
     * CgPipelineLayout layout = new CgPipelineLayout(List.of(view, none, none, rhi.bindlessLayout()), 4);
     * pass.setBindingSet(CgRHI.BINDLESS_SET, rhi.bindlessSet());       // once a command list
     * pass.pushConstants(0, rhi.bindlessIndex(CgTextureView.whole(albedo), sampler));
     * }</pre>
     *
     * <ul>
     *   <li>A view is read in its texture's sampled layout: transition it there, as for a bound one.</li>
     *   <li>An index holds until its texture is released, and is then given to another pair.</li>
     * </ul>
     */
    default CgBindingLayout bindlessLayout() {
        return null;
    }

    /** The heap's one set, of {@link #bindlessLayout()}; null without one. */
    default CgBindingSet bindlessSet() {
        return null;
    }

    /**
     * The heap's index of {@code view} read through {@code sampler}, made on the first ask: the texture's own handle, as
     * Unreal's {@code FRHITexture::GetDefaultBindlessHandle}, given back as the texture is released. The texture needs
     * {@code SAMPLED} usage.
     */
    default int bindlessIndex(CgTextureView view, CgGpuSampler sampler) {
        throw new UnsupportedOperationException(globals().name() + " has no bindless heap");
    }

    /**
     * A heap slot of its own reading {@code view} through {@code sampler}, kept while what it reads is replaced: Unreal's
     * {@code FRHITextureReference}. A texture whose storage moves keeps its slot, so a block naming the index is never
     * rewritten for it.
     *
     * <pre>{@code
     * int slot = rhi.bindlessReference(CgTextureView.whole(atlas), sampler);   // written into a material's block once
     * rhi.updateBindlessReference(slot, CgTextureView.whole(grown), sampler);  // the atlas grew: the same index reads it
     * rhi.releaseBindlessReference(slot);                                       // free once this frame retires
     * }</pre>
     *
     * <ul>
     *   <li>The texture needs {@code SAMPLED} usage, and is read in its sampled layout.</li>
     *   <li>A slot never outlives the texture it reads: update or release it before releasing that texture.</li>
     * </ul>
     */
    default int bindlessReference(CgTextureView view, CgGpuSampler sampler) {
        throw new UnsupportedOperationException(globals().name() + " has no bindless heap");
    }

    /**
     * Points {@code slot} at {@code view} through {@code sampler}: Unreal's {@code RHIUpdateTextureReference}. Frames in
     * flight may still read what it pointed at: keep that alive until this frame retires (releasing it does).
     */
    default void updateBindlessReference(int slot, CgTextureView view, CgGpuSampler sampler) {
        throw new UnsupportedOperationException(globals().name() + " has no bindless heap");
    }

    /** Gives {@code slot} back once this frame retires: no frame in flight reads it written again. */
    default void releaseBindlessReference(int slot) {
        throw new UnsupportedOperationException(globals().name() + " has no bindless heap");
    }

    /**
     * Whether a texture read through the heap may never change its storage or sampling again: GL's
     * {@code ARB_bindless_texture} freezes a texture once it has a handle. A host's own textures, which the host
     * reallocates as it pleases (Minecraft's lightmap, its depth target), then stay bound to units.
     */
    default boolean bindlessFreezesTextures() {
        return false;
    }

    // ── commands ──────────────────────────────────────────────────────────────

    /** The current frame's encoder; the same object until {@link #endFrame}. */
    CgCommandList encoder();

    /** The default framebuffer's colour image, this frame. A resize may hand out a new one. */
    CgGpuTexture surfaceColor();

    /** The default framebuffer's depth-stencil image, or {@code null} when it has none. */
    CgGpuTexture surfaceDepth();

    // ── frames ────────────────────────────────────────────────────────────────

    /** The frame being recorded. */
    long frameIndex();

    /** The newest frame the GPU has finished; -1 before any. */
    long retiredFrame();

    /** Runs {@code action} once {@code frame} has retired — at once when it already has. */
    void whenRetired(long frame, Runnable action);

    /**
     * Ends the frame: every pass must be ended. Owned, it submits; hosted, the host does.
     *
     * @throws IllegalStateException with a pass open
     */
    void endFrame();

    /** Whether this device submits its own frames. A hosted device's host does. */
    boolean ownsSubmission();

    /**
     * Whether every transition must be stated, layouts and attachments included (Vulkan). False where the device orders
     * all but what a kernel's writes need itself (GL), so a frame graph states only those.
     */
    default boolean takesTransitions() {
        return false;
    }

    /**
     * Whether binding layouts, shader modules and compute pipelines may be created on a thread other than the owner's,
     * as Vulkan allows: a kernel's pipeline is then built on a compile worker, off the frame. False unless
     * the device says so.
     */
    default boolean createsOnAnyThread() {
        return false;
    }

    /**
     * Runs {@code task} first as the device closes, before anything of it is destroyed: where what makes objects on it
     * from other threads drains (Unreal's {@code PipelineStateCache::Shutdown} at RHI exit). Any thread.
     *
     * <pre>{@code
     * CgPipelineCache cache = new CgPipelineCache(device);   // registers its close: builds under way finish first
     * }</pre>
     */
    void onClose(Runnable task);

    /**
     * The host hands us its frame, as a host section opens ({@link CgDeviceSection}). Nothing to do for a device that
     * owns its frames.
     */
    default void fromHost() {}

    /**
     * We hand the frame back, as the host section closes, with no pass open: a hosted device gives the
     * host what it recorded since {@link #fromHost()}, in the order recorded.
     */
    default void toHost() {}

    /**
     * Blocks until {@code frame} has retired, submitting it first if it is the current one.
     *
     * @throws IllegalStateException when the device does not own submission: the host submits, and waiting
     *         for it would deadlock
     */
    void waitRetired(long frame);

    /**
     * What the device is and what it can do (Unreal's {@code FRHIGlobals}): read through {@link #globals()}.
     *
     * @param timestamps            timer queries return results
     * @param nonSolidFill          a polygon mode of lines or points
     * @param multiDrawIndirect     an indirect draw may take more than one command
     * @param indirectCount         a draw's count may come from a buffer
     * @param indirectFirstInstance an indirect command's first instance may be other than 0
     * @param asyncCompute          a compute queue beside the frame's, so async work overlaps the frame's other work
     * @param drawParameters        {@code gl_DrawID} and a draw's base vertex and instance in a shader
     * @param independentBlend      a pipeline's colour attachments may differ in blend and write mask
     * @param bindless              a heap of texture views and samplers read by index ({@link #bindlessLayout()})
     */
    record Globals(String name, String vendor, String driver, Limits limits,
                   boolean timestamps, boolean anisotropy, boolean nonSolidFill,
                   boolean multiDrawIndirect, boolean indirectCount, boolean indirectFirstInstance,
                   boolean asyncCompute, boolean drawParameters, boolean independentBlend, boolean bindless) {

        /**
         * @param maxTextureUnits          sampled textures one stage of a program binds, where textures are bound: the
         *                                 GPU's own ceiling ({@code GL_MAX_TEXTURE_IMAGE_UNITS}, Vulkan's per-stage
         *                                 sampled images and samplers)
         * @param maxBindlessTextures      slots of the bindless heap; 0 without one
         * @param maxDynamicUniformBuffers dynamic uniform slots a pipeline's sets may hold together (Vulkan's
         *                                 {@code maxDescriptorSetUniformBuffersDynamic}, at least 8)
         * @param maxDynamicStorageBuffers the same of storage slots ({@code maxDescriptorSetStorageBuffersDynamic}, at
         *                                 least 4)
         */
        public record Limits(int maxTextureSize, int max3DTextureSize, int maxArrayLayers, int maxColorAttachments,
                             int maxSamples, int maxVertexAttributes, int maxTextureUnits, int maxBindlessTextures,
                             int maxUniformBlockSize,
                             int maxUniformBufferBindings, int maxDynamicUniformBuffers, int maxStorageBufferBindings,
                             int maxDynamicStorageBuffers, int maxTexelBufferElements,
                             int uniformOffsetAlignment, int storageOffsetAlignment, int texelOffsetAlignment,
                             int maxViewportSize, float maxAnisotropy, Compute compute) {}

        /**
         * What a kernel may ask for: shared memory in bytes, invocations in a work group, the work group's size and a
         * dispatch's group count per axis, and the subgroup operations a compute stage has.
         *
         * @param subgroupOperations {@code VkSubgroupFeatureFlags} for the compute stage; 0 where compute has
         *                           none
         */
        public record Compute(int sharedMemory, int invocations, int sizeX, int sizeY, int sizeZ, int countX, int countY,
                              int countZ, int subgroupSize, int subgroupOperations) {

            /** Vulkan's guaranteed minimums. */
            public static final Compute MINIMUM = new Compute(16384, 128, 128, 128, 64, 65535, 65535, 65535, 1, 0x1);
        }
    }

    /** Where {@link #get()} reads from; written by {@link #install} alone. */
    final class Current {
        static volatile CgRHI rhi;

        private Current() {}
    }
}
