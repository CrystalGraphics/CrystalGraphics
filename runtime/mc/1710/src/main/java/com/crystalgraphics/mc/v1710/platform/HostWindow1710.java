package com.crystalgraphics.mc.v1710.platform;

import com.crystalgraphics.platform.service.CgHostWindow;
import net.minecraft.client.Minecraft;

/**
 * {@link CgHostWindow} on Forge 1.7.10: full screen is Minecraft's own. LWJGL 2's window cannot be hidden, so it counts as shown.
 *
 * <pre>{@code
 * CgPlatform.provide(CgHostWindow.HOST, new HostWindow1710());
 * }</pre>
 */
public final class HostWindow1710 implements CgHostWindow.Host {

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
