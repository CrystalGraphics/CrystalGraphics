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
        // Elsewhere a maximised window takes no new size, and the one to come back to is its restored one
        if (maximised && !WINDOWS) GLFW.glfwRestoreWindow(handle);
        int[] x = new int[1], y = new int[1], width = new int[1], height = new int[1];
        GLFW.glfwGetWindowPos(handle, x, y);
        GLFW.glfwGetWindowSize(handle, width, height);
        long monitor = monitorOf(x[0] + width[0] / 2, y[0] + height[0] / 2);
        GLFWVidMode mode = monitor == 0L ? null : GLFW.glfwGetVideoMode(monitor);
        if (mode == null) return () -> { };
        if (WINDOWS) return Win32Frameless.fill(handle, monitor, mode, x[0], y[0], width[0], height[0]);
        GLFW.glfwSetWindowMonitor(handle, monitor, 0, 0, mode.width(), mode.height(), mode.refreshRate());
        return () -> {
            // Out of it since: the place is not ours to set
            if (GLFW.glfwGetWindowMonitor(handle) == 0L) return;
            GLFW.glfwSetWindowMonitor(handle, 0L, x[0], y[0], width[0], height[0], GLFW.GLFW_DONT_CARE);
            if (maximised) GLFW.glfwMaximizeWindow(handle);
        };
    }

    @Override
    public Runnable cover() {
        long handle = window.getAsLong();
        if (handle == 0L || !WINDOWS) return () -> { };
        int[] x = new int[1], y = new int[1], width = new int[1], height = new int[1];
        GLFW.glfwGetWindowPos(handle, x, y);
        GLFW.glfwGetWindowSize(handle, width, height);
        long monitor = monitorOf(x[0] + width[0] / 2, y[0] + height[0] / 2);
        GLFWVidMode mode = monitor == 0L ? null : GLFW.glfwGetVideoMode(monitor);
        return mode == null ? () -> { } : Win32Frameless.cover(monitor, mode);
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
