package com.crystalgraphics.lwjgl2;

import org.lwjgl.opengl.Display;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.LongSupplier;

/**
 * The operating system's handle of LWJGL 2's {@code Display}, for a {@code CgDesktopLibrary}:
 *
 * <pre>{@code
 * CgDesktopLibrary.installIfPresent(Lwjgl2NativeWindow.INSTANCE);
 * }</pre>
 *
 * <p>LWJGL 2 has no call for it, so it is read off its Windows display; 0 off Windows, with no window yet, and where
 * the {@code Display} is another library's.</p>
 */
public enum Lwjgl2NativeWindow implements LongSupplier {
    INSTANCE;

    @Override
    public long getAsLong() {
        try {
            Method implementation = Display.class.getDeclaredMethod("getImplementation");
            implementation.setAccessible(true);
            Object display = implementation.invoke(null);
            Field handle = display.getClass().getDeclaredField("hwnd");
            handle.setAccessible(true);
            return handle.getLong(display);
        } catch (ReflectiveOperationException | RuntimeException notWindows) {
            return 0;
        }
    }
}
