package com.crystalgraphics.platform;

import java.util.ServiceLoader;
import java.util.function.LongSupplier;

/**
 * A native library that does more for the desktop than the window toolkit: the clipboard in every format, and drags
 * from other programs. It is found on the classpath, so a build without it keeps the toolkit's clipboard.
 *
 * <pre>{@code
 * CgPlatform.provide(CgClipboard.HOST, new ClipboardGlfw(window));   // the toolkit's first
 * CgDesktopLibrary.installIfPresent(() -> nativeHandle);             // then the library's over it
 * }</pre>
 *
 * <ul>
 *   <li>The handle is the operating system's (a Windows {@code HWND}), not the toolkit's, and 0 until there is one.</li>
 *   <li>An implementation provides only the slots it can fill on this system.</li>
 * </ul>
 */
public interface CgDesktopLibrary {

    void install(LongSupplier nativeWindow);

    static void installIfPresent(LongSupplier nativeWindow) {
        for (CgDesktopLibrary library : ServiceLoader.load(CgDesktopLibrary.class, CgDesktopLibrary.class.getClassLoader())) {
            library.install(nativeWindow);
            return;
        }
    }
}
