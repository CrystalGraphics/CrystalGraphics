package com.crystalgraphics.lwjgl3;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.glfw.GLFWVidMode;

import java.lang.reflect.Method;

/**
 * A GLFW window's frame taken off by Windows itself, for a GLFW too old to (Minecraft 1.13's, on LWJGL 3.1). By
 * reflection: LWJGL changed these methods' signatures after that version.
 */
final class Win32Frameless {

    private static final int GWL_STYLE = -16;
    private static final long WS_OVERLAPPEDWINDOW = 0x00CF0000L;
    /** No z-order change, and the frame recalculated. */
    private static final int SWP_FLAGS = 0x0004 | 0x0020;

    private Win32Frameless() {
    }

    /** Fills {@code monitor} with the window; answers what puts it back at {@code x, y} with that inside size. */
    static Runnable fill(long window, long monitor, GLFWVidMode mode, int x, int y, int width, int height) {
        int[] left = new int[1], top = new int[1], right = new int[1], bottom = new int[1];
        GLFW.glfwGetWindowFrameSize(window, left, top, right, bottom);
        int[] monitorX = new int[1], monitorY = new int[1];
        GLFW.glfwGetMonitorPos(monitor, monitorX, monitorY);
        long hwnd = GLFWNativeWin32.glfwGetWin32Window(window);
        long style = (Long) user32("GetWindowLongPtr", new Class<?>[] {long.class, int.class}, hwnd, GWL_STYLE);
        style(hwnd, style & ~WS_OVERLAPPEDWINDOW);
        // A pixel taller than the monitor, or a driver takes it as exclusive full screen
        move(hwnd, monitorX[0], monitorY[0], mode.width(), mode.height() + 1);
        return () -> {
            style(hwnd, style);
            move(hwnd, x - left[0], y - top[0], width + left[0] + right[0], height + top[0] + bottom[0]);
        };
    }

    private static void style(long hwnd, long style) {
        user32("SetWindowLongPtr", new Class<?>[] {long.class, int.class, long.class}, hwnd, GWL_STYLE, style);
    }

    private static void move(long hwnd, int x, int y, int width, int height) {
        user32("SetWindowPos", new Class<?>[] {long.class, long.class, int.class, int.class, int.class, int.class, int.class},
                hwnd, 0L, x, y, width, height, SWP_FLAGS);
    }

    private static Object user32(String name, Class<?>[] types, Object... arguments) {
        try {
            Method method = Class.forName("org.lwjgl.system.windows.User32").getMethod(name, types);
            return method.invoke(null, arguments);
        } catch (ReflectiveOperationException missing) {
            throw new IllegalStateException("No User32." + name + " in this LWJGL", missing);
        }
    }
}
