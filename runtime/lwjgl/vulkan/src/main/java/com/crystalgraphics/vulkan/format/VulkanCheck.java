package com.crystalgraphics.vulkan.format;

import static org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

/** A {@code VkResult} other than success, as an exception naming the call. */
public final class VulkanCheck {

    private static Runnable deviceLost;

    private VulkanCheck() {}

    /** Runs {@code report} at the first call that finds the device lost, before it throws; null for none. */
    public static void onDeviceLost(Runnable report) {
        deviceLost = report;
    }

    public static void check(int result, String call) {
        if (result == VK_SUCCESS) return;
        Runnable report = deviceLost;
        if (result == VK_ERROR_DEVICE_LOST && report != null) {
            deviceLost = null;
            report.run();
        }
        throw new IllegalStateException(call + " failed: VkResult " + result);
    }
}
