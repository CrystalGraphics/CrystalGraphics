package com.crystalgraphics.lwjgl3;

import com.crystalgraphics.platform.service.CgHostWindow;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWVidMode;

import org.lwjgl.PointerBuffer;

import java.util.function.LongSupplier;

/**
 * {@link CgHostWindow} over GLFW's window: shown or hidden, never closed, so the context keeps drawing, and made to fill
 * the monitor most of it is on. A game that keeps its own full screen state answers {@link #fillMonitor} itself.
 *
 * <pre>{@code
 * CgPlatform.provide(CgHostWindow.HOST, new GlfwHostWindow(PlatformServiceModern::windowHandle));
 * }</pre>
 *
 * <p>The window is a supplier: it is not open when the service is built. Before it is, every call does nothing.</p>
 */
public final class GlfwHostWindow implements CgHostWindow.Host {

    private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");

    private final LongSupplier window;

    public GlfwHostWindow(LongSupplier window) {
        this.window = window;
    }

    @Override
    public void hide() {
        long handle = window.getAsLong();
        if (handle != 0L) GLFW.glfwHideWindow(handle);
    }

    @Override
    public void show() {
        long handle = window.getAsLong();
        if (handle != 0L) GLFW.glfwShowWindow(handle);
    }

    /**
     * Borderless on Windows, so another window can be brought over it; the monitor's own full screen elsewhere, where
     * that is what the desktop already does.
     */
    @Override
    public Runnable fillMonitor() {
        long handle = window.getAsLong();
        if (handle == 0L || GLFW.glfwGetWindowMonitor(handle) != 0L) return () -> { };
        boolean maximised = GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_MAXIMIZED) == GLFW.GLFW_TRUE;
        // A maximised window takes no new size, and the one to come back to is its restored one
        if (maximised) GLFW.glfwRestoreWindow(handle);
        int[] x = new int[1], y = new int[1], width = new int[1], height = new int[1];
        GLFW.glfwGetWindowPos(handle, x, y);
        GLFW.glfwGetWindowSize(handle, width, height);
        long monitor = monitorOf(x[0] + width[0] / 2, y[0] + height[0] / 2);
        GLFWVidMode mode = monitor == 0L ? null : GLFW.glfwGetVideoMode(monitor);
        if (mode == null) return () -> { };
        boolean borderless = WINDOWS && decorated(handle, false);
        if (WINDOWS && !borderless) {
            Runnable back = Win32Frameless.fill(handle, monitor, mode, x[0], y[0], width[0], height[0]);
            return () -> {
                back.run();
                if (maximised) GLFW.glfwMaximizeWindow(handle);
            };
        }
        if (borderless) {
            int[] left = new int[1], top = new int[1];
            GLFW.glfwGetMonitorPos(monitor, left, top);
            // A pixel taller than the monitor: at exactly its size a driver makes the window exclusive full screen, and
            // whatever then takes the focus, such as a screen snip, shows a stale frame. Godot's full screen does this
            GLFW.glfwSetWindowMonitor(handle, 0L, left[0], top[0], mode.width(), mode.height() + 1, GLFW.GLFW_DONT_CARE);
        } else {
            GLFW.glfwSetWindowMonitor(handle, monitor, 0, 0, mode.width(), mode.height(), mode.refreshRate());
        }
        return () -> {
            // Gone to the game's own full screen since: the frame is owed, the place is not ours to set
            boolean taken = GLFW.glfwGetWindowMonitor(handle) != 0L;
            if (borderless) decorated(handle, true);
            if (borderless && taken) return;
            if (!borderless && !taken) return;
            GLFW.glfwSetWindowMonitor(handle, 0L, x[0], y[0], width[0], height[0], GLFW.GLFW_DONT_CARE);
            if (maximised) GLFW.glfwMaximizeWindow(handle);
        };
    }

    /** Gives the window its title bar and border, or takes them; false on a GLFW too old to (Minecraft 1.13's). */
    private static boolean decorated(long handle, boolean on) {
        try {
            GLFW.glfwSetWindowAttrib(handle, GLFW.GLFW_DECORATED, on ? GLFW.GLFW_TRUE : GLFW.GLFW_FALSE);
            return true;
        } catch (NoSuchMethodError old) {
            return false;
        }
    }

    /** The monitor holding {@code (x, y)}, else the primary one. */
    private static long monitorOf(int x, int y) {
        PointerBuffer monitors = GLFW.glfwGetMonitors();
        for (int i = 0; monitors != null && i < monitors.limit(); i++) {
            long monitor = monitors.get(i);
            GLFWVidMode mode = GLFW.glfwGetVideoMode(monitor);
            int[] left = new int[1], top = new int[1];
            GLFW.glfwGetMonitorPos(monitor, left, top);
            if (mode != null && x >= left[0] && x < left[0] + mode.width() && y >= top[0] && y < top[0] + mode.height()) {
                return monitor;
            }
        }
        return GLFW.glfwGetPrimaryMonitor();
    }

    @Override
    public boolean visible() {
        long handle = window.getAsLong();
        return handle == 0L || GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_VISIBLE) == GLFW.GLFW_TRUE;
    }
}
