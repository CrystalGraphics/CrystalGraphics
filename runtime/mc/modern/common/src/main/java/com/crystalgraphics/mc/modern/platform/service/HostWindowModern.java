package com.crystalgraphics.mc.modern.platform.service;

import com.crystalgraphics.platform.service.CgHostWindow;
//? if >=26.3 {
/*import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
*///?}

/**
 * {@link CgHostWindow} in the modern game: the toolkit's, but for Minecraft 26.3, whose SDL window only Minecraft holds
 * and whose own borderless full screen {@link #fillMonitor} uses.
 *
 * <pre>{@code
 * CgPlatform.provide(CgHostWindow.HOST, new HostWindowModern(new GlfwHostWindow(PlatformServiceModern::windowHandle)));
 * }</pre>
 *
 * <p>The player's saved fullscreen options are left as they are: this is for as long as a film is up.</p>
 */
public final class HostWindowModern implements CgHostWindow.Host {

    private final CgHostWindow.Host toolkit;

    public HostWindowModern(CgHostWindow.Host toolkit) {
        this.toolkit = toolkit;
    }

    @Override
    public void hide() {
        toolkit.hide();
    }

    @Override
    public void show() {
        toolkit.show();
    }

    @Override
    public boolean visible() {
        return toolkit.visible();
    }

    @Override
    public Runnable fillMonitor() {
        //? if >=26.3 {
        /*Minecraft mc = Minecraft.getInstance();
        // The window keeps no public state from here on: the option is what F11 reads and writes
        if (mc.options.fullscreen().get()) return () -> { };
        Window window = mc.getWindow();
        boolean exclusive = window.isExclusiveFullscreen();
        window.setExclusiveFullscreen(false);
        window.setFullscreen(true);
        return () -> {
            window.setExclusiveFullscreen(exclusive);
            if (!mc.options.fullscreen().get()) window.setFullscreen(false);
        };
        *///?} else {
        return toolkit.fillMonitor();
        //?}
    }
}
