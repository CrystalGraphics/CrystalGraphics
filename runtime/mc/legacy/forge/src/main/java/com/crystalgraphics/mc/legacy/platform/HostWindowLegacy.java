package com.crystalgraphics.mc.legacy.platform;

import com.crystalgraphics.platform.service.CgHostWindow;
import net.minecraft.client.Minecraft;

/**
 * {@link CgHostWindow} on Forge 1.8 to 1.12: full screen is Minecraft's own. LWJGL 2's window cannot be hidden, so it counts as shown.
 *
 * <pre>{@code
 * CgPlatform.provide(CgHostWindow.HOST, new HostWindowLegacy());
 * }</pre>
 */
public final class HostWindowLegacy implements CgHostWindow.Host {

    @Override
    public void hide() {
    }

    @Override
    public void show() {
    }

    @Override
    public boolean visible() {
        return true;
    }

    @Override
    public Runnable fillMonitor() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.isFullScreen()) return () -> { };
        mc.toggleFullscreen();
        return () -> {
            if (mc.isFullScreen()) mc.toggleFullscreen();
        };
    }
}
