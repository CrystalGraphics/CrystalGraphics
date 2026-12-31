package com.crystalgraphics.lwjgl3;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.glfw.GLFWVidMode;

import java.lang.reflect.Method;
import java.nio.IntBuffer;
import java.util.Arrays;

/**
 * A GLFW window made to fill a monitor by Windows itself: the frame off and the new place in one step, so nothing shows
 * between, and a maximised window stays maximised rather than being restored and maximised again. By reflection, since
 * LWJGL has changed these methods' signatures.
 *
 * <pre>{@code
 * Runnable back = Win32Frameless.fill(window, monitor, mode, x, y, width, height);
 * }</pre>
 */
final class Win32Frameless {

    private static final int GWL_STYLE = -16;
    private static final long WS_OVERLAPPEDWINDOW = 0x00CF0000L;
    /** No z-order change, the frame recalculated, and the old picture not copied into the new window. */
    private static final int SWP_FLAGS = 0x0004 | 0x0020 | 0x0100 | 0x0200;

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
            // Gone to the game's own full screen since: the place is not ours to set
            if (GLFW.glfwGetWindowMonitor(window) != 0L) return;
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

    /** {@code User32.name(arguments)}, on an LWJGL whose method takes them as they are or after an error buffer. */
    private static Object user32(String name, Class<?>[] types, Object... arguments) {
        try {
            Class<?> user32 = Class.forName("org.lwjgl.system.windows.User32");
            for (Method method : user32.getMethods()) {
                if (!method.getName().equals(name)) continue;
                Class<?>[] takes = method.getParameterTypes();
                int extra = takes.length - types.length;
                if (extra < 0 || extra > 1 || extra == 1 && takes[0] != IntBuffer.class) continue;
                if (!Arrays.equals(Arrays.copyOfRange(takes, extra, takes.length), types)) continue;
                if (extra == 0) return method.invoke(null, arguments);
                Object[] withError = new Object[takes.length];
                System.arraycopy(arguments, 0, withError, 1, arguments.length);
                return method.invoke(null, withError);
            }
            throw new IllegalStateException("No User32." + name + " in this LWJGL");
        } catch (ReflectiveOperationException failed) {
            throw new IllegalStateException("User32." + name + " could not be called", failed);
        }
    }
}
