package com.crystalgraphics.lwjgl2;

import org.lwjgl.opengl.Display;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.LongSupplier;

/**
 * The operating system's handle of LWJGL 2's {@code Display}, for a {@code CgDesktopLibrary}:
 *
 * <pre>{@code
 * CgDesktopLibrary.installIfPresent(Lwjgl2NativeWindow.INSTANCE, Lwjgl2NativeWindow::display);
 * }</pre>
 *
 * <p>LWJGL 2 has no call for it, so it is read off its display: an {@code HWND} or an X11 {@code Window}. 0 on macOS,
 * with no window yet, and where the {@code Display} is another library's.</p>
 */
public enum Lwjgl2NativeWindow implements LongSupplier {
    INSTANCE;

    /** The X11 {@code Display*} LWJGL 2 opened; 0 elsewhere. */
    public static long display() {
        try {
            Method implementation = Display.class.getDeclaredMethod("getImplementation");
            implementation.setAccessible(true);
            Object display = implementation.invoke(null);
            if (!display.getClass().getSimpleName().equals("LinuxDisplay")) return 0;
            Method connection = display.getClass().getDeclaredMethod("getDisplay");
            connection.setAccessible(true);
            return (Long) connection.invoke(null);
        } catch (ReflectiveOperationException | RuntimeException none) {
            return 0;
        }
    }

    @Override
    public long getAsLong() {
        try {
            Method implementation = Display.class.getDeclaredMethod("getImplementation");
            implementation.setAccessible(true);
            Object display = implementation.invoke(null);
            if (display.getClass().getSimpleName().equals("LinuxDisplay")) {
                Method window = display.getClass().getDeclaredMethod("getWindow");
                window.setAccessible(true);
                return (Long) window.invoke(null);
            }
            Field handle = display.getClass().getDeclaredField("hwnd");
            handle.setAccessible(true);
            return handle.getLong(display);
        } catch (ReflectiveOperationException | RuntimeException none) {
            return 0;
        }
    }
}
