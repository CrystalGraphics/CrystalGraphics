package com.crystalgraphics.vulkan.binding;

import com.crystalgraphics.platform.rhi.binding.CgBindingLayout;
import com.crystalgraphics.platform.rhi.resource.CgGpuSampler;
import com.crystalgraphics.platform.rhi.resource.CgGpuTexture;
import com.crystalgraphics.platform.rhi.resource.CgTextureView;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBindingFlagsCreateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.*;

/**
 * The bindless heap (set 3): a texture view with a sampler in each slot, read by index, bound once a command list.
 * Descriptor indexing, as Unreal's Vulkan RHI keeps its heap: slots partially bound and written after bind, so a pair
 * takes a slot while frames using older slots are in flight. There is one set per frame in flight, holding the same
 * slots, because Vulkan forbids rewriting a descriptor a pending frame reads: a reference that moves is rewritten in
 * the current frame's set at once, and in each other set when its frame comes round.
 *
 * <pre>{@code
 * int slot = heap.texture(view, sampler, imageView, imageLayout, vkSampler);   // the pair's slot, written on first ask
 * heap.forget(texture);                                                       // destroyed: its frames have retired
 *
 * int ref = heap.reference();                                                 // a slot of its own (a texture reference)
 * heap.write(ref, frame, imageView, imageLayout, vkSampler);                  // pointed at a pair, again as it moves
 * pass.bind(heap.set(frame));                                                 // the set this frame's commands read
 * heap.release(ref);                                                          // its frames have retired
 * }</pre>
 *
 * <p>A slot holds a view and a sampler together, as {@code ARB_bindless_texture}'s handle does: GLSL passes only a
 * whole sampler to a function, never one built from a texture and a sampler. A slot is given back only from
 * {@link #forget}, which the device calls as it destroys the texture, so no frame in flight reads a slot after it is
 * written again. Render thread.</p>
 */
public final class VulkanBindless {

    /** Slots: past any scene's live textures, within every descriptor-indexing device's limits. */
    public static final int SLOTS = 16384;

    public final VulkanBindingLayout layout;
    /** One per frame in flight, all holding the same slots. */
    private final VulkanBindingSet[] sets;
    /** Per set, the rewrites it takes when its frame comes round. */
    private final Map<Integer, Written>[] owed;
    /** The references written at least once: another write to one moves it, under frames that read it. */
    private final BitSet written = new BitSet();
    private long frame = -1;
    private final VkDevice device;
    private final long pool;
    /**
     * Each view's slots by sampler and the layout it is sampled in: a depth target sampled where it is attached
     * (read-only depth) and sampled after (shader read) are two descriptors, as a bound set keyed by its layout is.
     */
    private final Map<CgTextureView, Map<SampledAs, Integer>> slots = new HashMap<>();

    private record SampledAs(CgGpuSampler sampler, int layout) {}
    private record Written(long imageView, int imageLayout, long vkSampler) {}
    private final Map<CgGpuTexture, List<CgTextureView>> viewsOf = new IdentityHashMap<>();
    private int[] free = new int[64];
    private int freeCount, next;

    @SuppressWarnings("unchecked")
    public VulkanBindless(VkDevice device, int framesInFlight) {
        this.device = device;
        try (MemoryStack stack = stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(1, stack);
            bindings.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(SLOTS)
                    .stageFlags(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT | VK_SHADER_STAGE_COMPUTE_BIT);
            VkDescriptorSetLayoutBindingFlagsCreateInfo flags = VkDescriptorSetLayoutBindingFlagsCreateInfo.calloc(stack)
                    .sType$Default().pBindingFlags(stack.ints(VK_DESCRIPTOR_BINDING_PARTIALLY_BOUND_BIT
                            | VK_DESCRIPTOR_BINDING_UPDATE_AFTER_BIND_BIT | VK_DESCRIPTOR_BINDING_UPDATE_UNUSED_WHILE_PENDING_BIT));
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                    .pNext(flags.address()).flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_UPDATE_AFTER_BIND_POOL_BIT)
                    .pBindings(bindings), null, lp), "vkCreateDescriptorSetLayout bindless");
            layout = new VulkanBindingLayout("bindless", List.of(
                    new CgBindingLayout.Slot(0, CgBindingLayout.Type.SAMPLED_TEXTURE)), lp.get(0), false);

            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(1, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(SLOTS * framesInFlight);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                    .flags(VK_DESCRIPTOR_POOL_CREATE_UPDATE_AFTER_BIND_BIT).maxSets(framesInFlight)
                    .pPoolSizes(sizes), null, lp),
                    "vkCreateDescriptorPool bindless");
            pool = lp.get(0);
            sets = new VulkanBindingSet[framesInFlight];
            owed = new Map[framesInFlight];
            for (int i = 0; i < framesInFlight; i++) {
                check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                        .descriptorPool(pool).pSetLayouts(stack.longs(layout.setLayout)), lp),
                        "vkAllocateDescriptorSets bindless");
                sets[i] = new VulkanBindingSet("bindless", layout, pool, lp.get(0));
                owed[i] = new HashMap<>();
            }
        }
    }

    /**
     * The slot of {@code view} sampled by {@code sampler}, written on the first ask with {@code imageView} in
     * {@code imageLayout} and {@code vkSampler}.
     */
    public int texture(CgTextureView view, CgGpuSampler sampler, long imageView, int imageLayout, long vkSampler) {
        Map<SampledAs, Integer> bySampler = slots.get(view);
        SampledAs as = new SampledAs(sampler, imageLayout);
        Integer slot = bySampler == null ? null : bySampler.get(as);
        if (slot != null) return slot;
        int s = take();
        if (bySampler == null) {
            slots.put(view, bySampler = new HashMap<>(2));
            viewsOf.computeIfAbsent(view.texture(), k -> new ArrayList<>(1)).add(view);
        }
        bySampler.put(as, s);
        Written pair = new Written(imageView, imageLayout, vkSampler);
        for (VulkanBindingSet set : sets) put(set, s, pair);
        return s;
    }

    /** A slot of its own, written by {@link #write} and given back by {@link #release}: Unreal's texture reference. */
    public int reference() {
        return take();
    }

    /**
     * The set frame {@code frame}'s commands bind: its owed rewrites are made at the first ask, when the frame that
     * last bound it has retired.
     */
    public VulkanBindingSet set(long frame) {
        int s = (int) (frame % sets.length);
        if (frame != this.frame) {
            this.frame = frame;
            if (!owed[s].isEmpty()) {
                owed[s].forEach((slot, pair) -> put(sets[s], slot, pair));
                owed[s].clear();
            }
        }
        return sets[s];
    }

    /**
     * Points reference {@code slot} at a view in {@code imageLayout} with {@code vkSampler}, in frame {@code frame}.
     * Frames in flight keep reading what it pointed at, so that must stay alive until they retire.
     */
    public void write(int slot, long frame, long imageView, int imageLayout, long vkSampler) {
        Written pair = new Written(imageView, imageLayout, vkSampler);
        boolean moved = written.get(slot);
        written.set(slot);
        VulkanBindingSet now = set(frame);
        for (int i = 0; i < sets.length; i++) {
            if (!moved || sets[i] == now) {
                owed[i].remove(slot);
                put(sets[i], slot, pair);
            } else {
                owed[i].put(slot, pair);
            }
        }
    }

    private void put(VulkanBindingSet set, int slot, Written pair) {
        try (MemoryStack stack = stackPush()) {
            VkWriteDescriptorSet.Buffer w = VkWriteDescriptorSet.calloc(1, stack);
            w.get(0).sType$Default().dstSet(set.set).dstBinding(0).dstArrayElement(slot).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(pair.vkSampler()).imageView(pair.imageView())
                            .imageLayout(pair.imageLayout()));
            vkUpdateDescriptorSets(device, w, null);
        }
    }

    /** A reference's slot back to the heap: every frame that read it has retired. */
    public void release(int slot) {
        give(slot);
    }

    private int take() {
        int s = freeCount > 0 ? free[--freeCount] : next++;
        if (s >= SLOTS) throw new IllegalStateException("the bindless heap's " + SLOTS + " slots are full");
        return s;
    }

    private void give(int s) {
        written.clear(s);
        for (Map<Integer, Written> pending : owed) pending.remove(s);
        if (freeCount == free.length) free = Arrays.copyOf(free, free.length * 2);
        free[freeCount++] = s;
    }

    /** The slots of {@code texture}'s views back to the heap, as it is destroyed: every frame that read them has retired. */
    public void forget(CgGpuTexture texture) {
        List<CgTextureView> views = viewsOf.remove(texture);
        if (views == null) return;
        for (CgTextureView v : views) {
            for (int s : slots.remove(v).values()) give(s);
        }
    }

    public void destroy() {
        vkDestroyDescriptorPool(device, pool, null);
        vkDestroyDescriptorSetLayout(device, layout.setLayout, null);
    }

    private static void check(int result, String what) {
        if (result != VK_SUCCESS) throw new IllegalStateException(what + ": " + result);
    }
}
