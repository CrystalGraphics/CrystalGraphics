package com.crystalgraphics.platform.service;

import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.platform.CgService;

/**
 * The host's window, shown or hidden: for a run nobody watches (the docs' picture studio), so it draws without a
 * window on the player's screen. A hidden window keeps drawing and reading back as before.
 *
 * <pre>{@code
 * CgHostWindow.hide();                        // at a run's start, on the client thread
 * if (!CgHostWindow.visible()) log("running hidden");
 * CgHostWindow.show();
 * }</pre>
 *
 * A host, once on the client, as it registers its slots:
 *
 * <pre>{@code
 * CgPlatform.provide(CgHostWindow.HOST, new GlfwHostWindow(PlatformServiceModern::windowHandle));
 * }</pre>
 *
 * <ul>
 *   <li>Where a host cannot hide its window (legacy Forge, 1.7.10, and Minecraft 26.3's SDL window), nothing is hidden:
 *       {@link #hide} does nothing and {@link #visible} says true.</li>
 *   <li>Client thread.</li>
 * </ul>
 */
public final class CgHostWindow {

    /** What a host answers. One class per toolkit. Client only. */
    public interface Host {
        /** Takes the window off the screen. */
        void hide();

        /** Puts the window back on the screen. */
        void show();

        /** Whether the window is on the screen. */
        boolean visible();

        /** A host that cannot: nothing is hidden, and the window counts as shown. */
        Host NONE = new Host() {
            @Override public void hide() { }
            @Override public void show() { }
            @Override public boolean visible() { return true; }
        };
    }

    /** The slot a host fills. */
    public static final CgService<Host> HOST = CgService.of("crystalgraphics:host_window", Host.NONE);

    private CgHostWindow() {
    }

    private static Host host() {
        return CgPlatform.get(HOST);
    }

    /** Takes the window off the screen. */
    public static void hide() {
        host().hide();
    }

    /** Puts the window back on the screen. */
    public static void show() {
        host().show();
    }

    /** Whether the window is on the screen; true where the host cannot hide it. */
    public static boolean visible() {
        return host().visible();
    }
}
