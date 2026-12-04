package com.crystalgraphics.vulkan.crash;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferDeviceAddressInfo;
import org.lwjgl.vulkan.VkDevice;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK12.vkGetBufferDeviceAddress;

/**
 * Where each buffer sits in the GPU's address space, the last destroyed ones included, so a crash report can say what
 * a faulting address was in. The device records only where the host enabled {@code bufferDeviceAddress}.
 *
 * <pre>{@code
 * addresses.created(device, handle, "quad records", size, frame);   // the buffer has SHADER_DEVICE_ADDRESS usage
 * addresses.destroyed(handle, frame);
 * addresses.describe(0x2d7c07000L, 0x1000, report);                 // from VkDeviceFaultAddressInfoEXT
 * }</pre>
 *
 * <p>Images have no address, so a fault in one finds no buffer.</p>
 */
public final class VulkanBufferAddresses {

    private static final int KEPT = 8192, LISTED = 12;

    private static final class Span {
        final long start, size, created;
        final String label;
        long destroyed = -1;

        Span(long start, long size, String label, long created) {
            this.start = start;
            this.size = size;
            this.label = label;
            this.created = created;
        }
    }

    private final Map<Long, Span> live = new HashMap<>();
    private final ArrayDeque<Span> gone = new ArrayDeque<>();

    public synchronized void created(VkDevice device, long buffer, String label, long size, long frame) {
        try (MemoryStack stack = stackPush()) {
            long start = vkGetBufferDeviceAddress(device,
                    VkBufferDeviceAddressInfo.calloc(stack).sType$Default().buffer(buffer));
            live.put(buffer, new Span(start, size, label, frame));
        }
    }

    public synchronized void destroyed(long buffer, long frame) {
        Span span = live.remove(buffer);
        if (span == null) return;
        span.destroyed = frame;
        gone.addLast(span);
        if (gone.size() > KEPT) gone.removeFirst();
    }

    /** The buffers overlapping the page the driver reported, or the nearest ones either side of it. */
    synchronized void describe(long address, long precision, StringBuilder out) {
        long mask = Math.max(1, precision) - 1;
        long from = address & ~mask, to = address | mask;
        int found = 0;
        for (Span s : live.values()) {
            if (s.start <= to && s.start + s.size > from && found++ < LISTED) line("    in live ", s, address, out);
        }
        // Newest first: an address is reused, and the last buffer there is the likelier one
        for (Iterator<Span> i = gone.descendingIterator(); i.hasNext(); ) {
            Span s = i.next();
            if (s.start <= to && s.start + s.size > from && found++ < LISTED) line("    in destroyed ", s, address, out);
        }
        if (found > 0) return;
        Span below = null, above = null;
        for (Span s : live.values()) {
            if (s.start + s.size <= from && (below == null || s.start > below.start)) below = s;
            if (s.start > to && (above == null || s.start < above.start)) above = s;
        }
        out.append("    in no buffer: an image's memory, or nothing\n");
        if (below != null) line("    nearest below: ", below, address, out);
        if (above != null) line("    nearest above: ", above, address, out);
    }

    private static void line(String lead, Span s, long address, StringBuilder out) {
        out.append(lead).append('\'').append(s.label).append("' 0x").append(Long.toHexString(s.start))
                .append(" + ").append(s.size).append(" B, fault at offset ").append(address - s.start)
                .append(", created frame ").append(s.created);
        if (s.destroyed >= 0) out.append(", destroyed frame ").append(s.destroyed);
        out.append('\n');
    }
}
