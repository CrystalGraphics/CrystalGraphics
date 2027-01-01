package com.crystalgraphics.lwjgl2;

import com.crystalgraphics.platform.service.CgHostWindow;

import org.lwjgl.LWJGLException;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.DisplayMode;

import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.util.function.BooleanSupplier;

/**
 * {@link CgHostWindow} over LWJGL 2's window: on Windows it fills the monitor as a frameless window, so another window can
 * be brought over it; elsewhere it takes the game's own full screen. The window cannot be hidden, so it counts as shown.
 *
 * <pre>{@code
 * CgPlatform.provide(CgHostWindow.HOST, new Lwjgl2HostWindow(
 *         () -> Minecraft.getMinecraft().isFullScreen(), () -> Minecraft.getMinecraft().toggleFullscreen()));
 * }</pre>
 *
 * <ul>
 *   <li>The window is rebuilt, with the same context; the game sees {@code Display.wasResized()}.</li>
 *   <li>Under lwjgl3ify, whose window is not LWJGL 2's, it takes the game's own full screen.</li>
 * </ul>
 */
public final class Lwjgl2HostWindow implements CgHostWindow.Host {

    private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");
    /** Read by LWJGL each time it makes its window. */
    private static final String FRAMELESS = "org.lwjgl.opengl.Window.undecorated";

    private final BooleanSupplier gameFullScreen;
    private final Runnable toggleGameFullScreen;

    public Lwjgl2HostWindow(BooleanSupplier gameFullScreen, Runnable toggleGameFullScreen) {
        this.gameFullScreen = gameFullScreen;
        this.toggleGameFullScreen = toggleGameFullScreen;
    }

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
        if (gameFullScreen.getAsBoolean()) return () -> { };
        // lwjgl3ify renames this class as it loads, and answers it with a window of its own
        if (!WINDOWS || !Display.class.getName().startsWith("org.lwjgl.opengl.")) return gamesOwn();
        int x = Display.getX(), y = Display.getY(), width = Display.getWidth(), height = Display.getHeight();
        String frameless = System.getProperty(FRAMELESS);
        Rectangle monitor = monitorAt(x + width / 2, y + height / 2);
        System.setProperty(FRAMELESS, "true");
        // A pixel taller than the monitor, or a driver takes it as exclusive full screen
        place(monitor.x, monitor.y, monitor.width, monitor.height + 1);
        return () -> {
            if (frameless == null) System.clearProperty(FRAMELESS);
            else System.setProperty(FRAMELESS, frameless);
            // Gone to the game's own full screen since: the place is not ours to set
            if (!gameFullScreen.getAsBoolean()) place(x, y, width, height);
        };
    }

    private Runnable gamesOwn() {
        toggleGameFullScreen.run();
        return () -> {
            if (gameFullScreen.getAsBoolean()) toggleGameFullScreen.run();
        };
    }

    private static void place(int x, int y, int width, int height) {
        try {
            boolean resizable = Display.isResizable();
            Display.setResizable(false);
            Display.setLocation(x, y);
            Display.setDisplayMode(new DisplayMode(width, height));
            Display.setResizable(resizable);
        } catch (LWJGLException failed) {
            throw new IllegalStateException("The window could not be remade at " + width + "x" + height, failed);
        }
    }

    /** The monitor holding {@code (x, y)}, else the primary one, in the desktop's pixels. */
    private static Rectangle monitorAt(int x, int y) {
        GraphicsEnvironment screens = GraphicsEnvironment.getLocalGraphicsEnvironment();
        GraphicsDevice found = screens.getDefaultScreenDevice();
        for (GraphicsDevice each : screens.getScreenDevices()) {
            if (each.getDefaultConfiguration().getBounds().contains(x, y)) found = each;
        }
        Rectangle bounds = found.getDefaultConfiguration().getBounds();
        // The mode's size is in real pixels, where the bounds of a scaled desktop may not be
        return new Rectangle(bounds.x, bounds.y, found.getDisplayMode().getWidth(), found.getDisplayMode().getHeight());
    }
}
