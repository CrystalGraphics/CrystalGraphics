package com.crystalgraphics.vulkan.crash;

import com.crystalgraphics.vulkan.host.CgVulkanHost;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCheckpointDataNV;
import org.lwjgl.vulkan.VkDeviceFaultAddressInfoEXT;
import org.lwjgl.vulkan.VkDeviceFaultCountsEXT;
import org.lwjgl.vulkan.VkDeviceFaultInfoEXT;
import org.lwjgl.vulkan.VkDeviceFaultVendorInfoEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkQueue;

import java.io.File;
import java.io.IOException;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.system.MemoryUtil.memPutAddress;
import static org.lwjgl.vulkan.EXTDeviceFault.vkGetDeviceFaultInfoEXT;
import static org.lwjgl.vulkan.NVDeviceDiagnosticCheckpoints.vkGetQueueCheckpointDataNV;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceProperties;

/**
 * Written once when the device is lost, to stderr and to {@code gpu-crash-<time>.txt} in the working directory: the
 * driver's fault report ({@code VK_EXT_device_fault}), and per queue the last marker the GPU finished and the last it
 * started, with what lies between them. The work that hung it is in that range. A faulting read or write also lists the
 * buffers at its address ({@link VulkanBufferAddresses}).
 *
 * <p>Follows Godot's {@code RenderingDeviceDriverVulkan::on_device_lost} (MIT).</p>
 */
public final class VulkanCrashReport {

    /** Listed before the last finished marker, for context, and the most listed in all. */
    private static final int BEFORE = 12, MOST = 80;

    private static final String[] ADDRESS = {"none", "invalid read", "invalid write", "invalid execute",
            "instruction pointer", "invalid instruction pointer", "faulting instruction pointer"};

    private VulkanCrashReport() {}

    public static void write(CgVulkanHost host, VulkanBreadcrumbs crumbs, VulkanBufferAddresses addresses) {
        StringBuilder out = new StringBuilder("[vulkan] DEVICE LOST at frame " + host.frameIndex() + '\n');
        try (MemoryStack stack = stackPush()) {
            VkPhysicalDeviceProperties p = VkPhysicalDeviceProperties.malloc(stack);
            vkGetPhysicalDeviceProperties(host.physicalDevice(), p);
            out.append(p.deviceNameString()).append(", driver ").append(Integer.toHexString(p.driverVersion())).append('\n');
        }
        // Each part on its own: a lost device may refuse one and still answer the other
        try {
            fault(host, addresses, out);
        } catch (RuntimeException e) {
            out.append("fault report failed: ").append(e).append('\n');
        }
        try {
            if (!crumbs.on()) out.append("no checkpoints: the device has no VK_NV_device_diagnostic_checkpoints\n");
            else {
                out.append("newest marker recorded: ").append(crumbs.describe(crumbs.newest())).append('\n');
                for (VkQueue queue : host.queues()) queue(queue, crumbs, out);
            }
        } catch (RuntimeException e) {
            out.append("checkpoints failed: ").append(e).append('\n');
        }
        System.err.print(out);
        File file = new File("gpu-crash-" + new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()) + ".txt");
        try {
            Files.write(file.toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
            System.err.println("[vulkan] crash report written to " + file.getAbsolutePath());
        } catch (IOException e) {
            System.err.println("[vulkan] crash report not written: " + e);
        }
    }

    private static void fault(CgVulkanHost host, VulkanBufferAddresses buffers, StringBuilder out) {
        if (!host.deviceFault()) {
            out.append("no fault report: the device has no VK_EXT_device_fault\n");
            return;
        }
        try (MemoryStack stack = stackPush()) {
            VkDeviceFaultCountsEXT counts = VkDeviceFaultCountsEXT.calloc(stack).sType$Default();
            int result = vkGetDeviceFaultInfoEXT(host.device(), counts, null);
            if (result != VK_SUCCESS) {
                out.append("fault report: VkResult ").append(result).append('\n');
                return;
            }
            counts.vendorBinarySize(0);
            int addresses = counts.addressInfoCount(), vendors = counts.vendorInfoCount();
            VkDeviceFaultAddressInfoEXT.Buffer address = addresses == 0 ? null
                    : VkDeviceFaultAddressInfoEXT.calloc(addresses, stack);
            VkDeviceFaultVendorInfoEXT.Buffer vendor = vendors == 0 ? null
                    : VkDeviceFaultVendorInfoEXT.calloc(vendors, stack);
            VkDeviceFaultInfoEXT info = VkDeviceFaultInfoEXT.calloc(stack).sType$Default();
            // LWJGL has no setters for the two arrays the driver fills
            if (address != null) memPutAddress(info.address() + VkDeviceFaultInfoEXT.PADDRESSINFOS, address.address());
            if (vendor != null) memPutAddress(info.address() + VkDeviceFaultInfoEXT.PVENDORINFOS, vendor.address());
            result = vkGetDeviceFaultInfoEXT(host.device(), counts, info);
            out.append("fault: ").append(info.descriptionString()).append(" (VkResult ").append(result).append(")\n");
            for (int i = 0; address != null && i < counts.addressInfoCount(); i++) {
                VkDeviceFaultAddressInfoEXT a = address.get(i);
                out.append("  ").append(a.addressType() < ADDRESS.length ? ADDRESS[a.addressType()] : "address")
                        .append(" at 0x").append(Long.toHexString(a.reportedAddress()))
                        .append(", precision 0x").append(Long.toHexString(a.addressPrecision())).append('\n');
                // A read or a write: the other kinds are shader code addresses
                if (host.bufferAddresses() && (a.addressType() == 1 || a.addressType() == 2)) {
                    buffers.describe(a.reportedAddress(), a.addressPrecision(), out);
                }
            }
            for (int i = 0; vendor != null && i < counts.vendorInfoCount(); i++) {
                VkDeviceFaultVendorInfoEXT v = vendor.get(i);
                out.append("  ").append(v.descriptionString()).append(": code ").append(v.vendorFaultCode())
                        .append(", data ").append(v.vendorFaultData()).append('\n');
            }
        }
    }

    private static void queue(VkQueue queue, VulkanBreadcrumbs crumbs, StringBuilder out) {
        try (MemoryStack stack = stackPush()) {
            IntBuffer n = stack.mallocInt(1);
            vkGetQueueCheckpointDataNV(queue, n, null);
            out.append("queue 0x").append(Long.toHexString(queue.address())).append(": ");
            if (n.get(0) == 0) {
                out.append("no markers\n");
                return;
            }
            VkCheckpointDataNV.Buffer data = VkCheckpointDataNV.calloc(n.get(0), stack);
            for (VkCheckpointDataNV d : data) d.sType$Default();
            vkGetQueueCheckpointDataNV(queue, n, data);
            // The stages report different markers: the oldest is what finished, the newest what the GPU had started
            long finished = Long.MAX_VALUE, started = 0;
            out.append('\n');
            for (int i = 0; i < n.get(0); i++) {
                long marker = data.get(i).pCheckpointMarker();
                out.append("  stage 0x").append(Integer.toHexString(data.get(i).stage())).append(": ")
                        .append(crumbs.describe(marker)).append('\n');
                finished = Math.min(finished, marker);
                started = Math.max(started, marker);
            }
            out.append("  around them, oldest first (> from the last finished to the last started):\n");
            long from = Math.max(1, finished - BEFORE), to = Math.min(crumbs.newest(), started + BEFORE);
            if (to - from >= MOST) to = from + MOST - 1;
            for (long s = from; s <= to; s++) {
                String line = crumbs.describe(s);
                if (line != null) out.append(s >= finished && s <= started ? "  > " : "    ").append(line).append('\n');
            }
            if (started > to) out.append("    ... last started: ").append(crumbs.describe(started)).append('\n');
        }
    }
}
