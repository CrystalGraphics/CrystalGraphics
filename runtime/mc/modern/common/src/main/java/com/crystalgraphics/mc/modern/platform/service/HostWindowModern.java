package com.crystalgraphics.mc.modern.platform.service;

import com.crystalgraphics.platform.service.CgHostWindow;
//? if >=26.3 {
/*import net.minecraft.client.Minecraft;
*///?}

/**
 * {@link CgHostWindow} in the modern game: the toolkit's, which on Minecraft 26.3 also leaves a window the game has full
 * screen as it is.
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
    public Runnable cover() {
        return toolkit.cover();
    }

    @Override
    public Runnable fillMonitor() {
        //? if >=26.3 {
        /*// The window keeps no public state from here on: the option is what F11 reads and writes
        if (Minecraft.getInstance().options.fullscreen().get()) return () -> { };
        *///?}
        return toolkit.fillMonitor();
    }
}
