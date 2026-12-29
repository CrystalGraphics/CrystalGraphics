package com.crystalgraphics.lwjgl3;

import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.glfw.GLFWNativeX11;
import org.lwjgl.system.Platform;

import java.util.function.LongSupplier;

/**
 * The operating system's handle of a GLFW window, for a {@code CgDesktopLibrary}:
 *
 * <pre>{@code
 * CgDesktopLibrary.installIfPresent(GlfwNativeWindow.of(() -> window), GlfwNativeWindow::display);
 * }</pre>
 *
 * <p>An {@code HWND} or an X11 {@code Window}; 0 with no window yet, on macOS, and on a native Wayland window.</p>
 */
public final class GlfwNativeWindow {

    public static LongSupplier of(LongSupplier window) {
        return () -> {
            long glfw = window.getAsLong();
            if (glfw == 0) return 0;
            if (Platform.get() == Platform.WINDOWS) return GLFWNativeWin32.glfwGetWin32Window(glfw);
            return Platform.get() == Platform.LINUX ? GLFWNativeX11.glfwGetX11Window(glfw) : 0;
        };
    }

    /** GLFW's X11 {@code Display*}; 0 elsewhere and on Wayland. */
    public static long display() {
        return Platform.get() == Platform.LINUX ? GLFWNativeX11.glfwGetX11Display() : 0;
    }

    private GlfwNativeWindow() {
    }
}
