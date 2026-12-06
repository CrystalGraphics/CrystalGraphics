package com.crystalgraphics.lwjgl3;

import com.crystalgraphics.platform.service.CgHostWindow;

import org.lwjgl.glfw.GLFW;

import java.util.function.LongSupplier;

/**
 * {@link CgHostWindow} over GLFW's window: shown or hidden, never closed, so the context keeps drawing.
 *
 * <pre>{@code
 * CgPlatform.provide(CgHostWindow.HOST, new GlfwHostWindow(PlatformServiceModern::windowHandle));
 * }</pre>
 *
 * <p>The window is a supplier: it is not open when the service is built. Before it is, every call does nothing.</p>
 */
public final class GlfwHostWindow implements CgHostWindow.Host {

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

    @Override
    public boolean visible() {
        long handle = window.getAsLong();
        return handle == 0L || GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_VISIBLE) == GLFW.GLFW_TRUE;
    }
}
