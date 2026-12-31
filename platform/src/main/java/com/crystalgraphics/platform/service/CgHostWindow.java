package com.crystalgraphics.platform.service;

import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.platform.CgService;

/**
 * The host's window: made to fill its monitor, for a film watched full screen, and shown or hidden, for a run nobody
 * watches (the docs' picture studio), which keeps drawing and reading back as before.
 *
 * <pre>{@code
 * CgHostWindow.hide();                        // at a run's start, on the client thread
 * if (!CgHostWindow.visible()) log("running hidden");
 * CgHostWindow.show();
 *
 * Runnable back = CgHostWindow.fillMonitor();   // on the client thread
 * ...
 * back.run();                                   // as it was, unless the player changed it since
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
 *   <li>{@link #fillMonitor} changes nothing where the window already fills it, and neither does what it returns.</li>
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

        /** Fills the window's monitor; answers what puts it back. */
        Runnable fillMonitor();

        /** Covers the window's monitor; answers what takes the cover away. Nothing where the host cannot. */
        default Runnable cover() {
            return () -> { };
        }

        /** A host that cannot: nothing is hidden, and the window counts as shown. */
        Host NONE = new Host() {
            @Override public void hide() { }
            @Override public void show() { }
            @Override public boolean visible() { return true; }
            @Override public Runnable fillMonitor() { return () -> { }; }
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

    /**
     * Makes the window fill its monitor, leaving other windows able to come over it where the desktop allows.
     *
     * @return what puts it back: nothing where it already filled the monitor
     */
    public static Runnable fillMonitor() {
        return host().fillMonitor();
    }

    /**
     * Covers the window's monitor, above everything, for a change to the window that would otherwise be seen half made:
     * the operating system shows a resized window's old frame until the first picture at its new size. The cover is a
     * still of the screen as it is, black where the host cannot copy it. Clicks go through it, and it takes no focus.
     *
     * <pre>{@code
     * Runnable uncover = CgHostWindow.cover();    // on the client thread
     * Runnable back = CgHostWindow.fillMonitor();
     * ...                                         // frames at the new size
     * uncover.run();
     * }</pre>
     *
     * @return what takes it away; <b>it stays until that runs</b>
     */
    public static Runnable cover() {
        return host().cover();
    }

    /** Whether the window is on the screen; true where the host cannot hide it. */
    public static boolean visible() {
        return host().visible();
    }
}
