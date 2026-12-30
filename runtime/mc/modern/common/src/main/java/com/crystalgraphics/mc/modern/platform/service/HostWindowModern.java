package com.crystalgraphics.mc.modern.platform.service;

import com.crystalgraphics.platform.service.CgHostWindow;
import net.minecraft.client.Minecraft;
//? if <26.3 {
import com.crystalgraphics.mc.modern.platform.Windows;
import com.mojang.blaze3d.platform.Window;
//?}

/**
 * {@link CgHostWindow} in the modern game: full screen is Minecraft's own, so the game knows its window's state, and
 * showing and hiding is the toolkit's.
 *
 * <pre>{@code
 * CgPlatform.provide(CgHostWindow.HOST, new HostWindowModern(new GlfwHostWindow(PlatformServiceModern::windowHandle)));
 * }</pre>
 *
 * <p>The player's saved fullscreen option is left as it is: this is for as long as a film is up.</p>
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
        Minecraft mc = Minecraft.getInstance();
        //? if >=26.3 {
        /*// The window keeps no public state from here on: the option is what F11 reads and writes
        if (mc.options.fullscreen().get()) return () -> { };
        mc.getWindow().setFullscreen(true);
        return () -> {
            if (!mc.options.fullscreen().get()) mc.getWindow().setFullscreen(false);
        };
        *///?} else {
        Window window = Windows.of(mc);
        if (window.isFullscreen()) return () -> { };
        window.toggleFullScreen();
        return () -> {
            if (window.isFullscreen()) window.toggleFullScreen();
        };
        //?}
    }
}
