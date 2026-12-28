package com.crystalgraphics.lwjgl3;

import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.system.Platform;

import java.util.function.LongSupplier;

/**
 * The operating system's handle of a GLFW window, for a {@code CgDesktopLibrary}:
 *
 * <pre>{@code
 * CgDesktopLibrary.installIfPresent(GlfwNativeWindow.of(() -> window));
 * }</pre>
 *
 * <p>0 with no window yet, and off Windows.</p>
 */
public final class GlfwNativeWindow {

    public static LongSupplier of(LongSupplier window) {
        return () -> {
            long glfw = window.getAsLong();
            if (glfw == 0 || Platform.get() != Platform.WINDOWS) return 0;
            return GLFWNativeWin32.glfwGetWin32Window(glfw);
        };
    }

    private GlfwNativeWindow() {
    }
}
