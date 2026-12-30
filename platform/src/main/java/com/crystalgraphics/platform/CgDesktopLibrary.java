package com.crystalgraphics.platform;

import java.util.ServiceLoader;
import java.util.function.LongSupplier;

/**
 * The plug point for a native library that does what a window toolkit can't: the clipboard in every format, and drops
 * from other programs. An implementation on the classpath takes over {@code CgClipboard} and {@code CgDragDrop};
 * without one, or where its library can't load, the toolkit's clipboard stays and no drops arrive.
 *
 * <p>A host installs its toolkit's clipboard, then asks for the library:</p>
 *
 * <pre>{@code
 * CgPlatform.provide(CgClipboard.HOST, new ClipboardGlfw(() -> window));   // the fallback
 * CgDesktopLibrary.installIfPresent(nativeWindow, nativeDisplay);          // the library's over it, if there is one
 * }</pre>
 *
 * <p>An implementation is named in {@code META-INF/services/com.crystalgraphics.platform.CgDesktopLibrary}, and
 * provides only the slots it can fill on this system:</p>
 *
 * <pre>{@code
 * public void install(LongSupplier nativeWindow, LongSupplier nativeDisplay) {
 *     if (!MyLibrary.loaded()) return;                     // leave the toolkit's in place
 *     CgPlatform.provide(CgClipboard.HOST, new MyClipboard());
 * }
 * }</pre>
 *
 * <ul>
 *   <li>The window handle is the operating system's (a Windows {@code HWND}), not the toolkit's, and 0 until there is
 *       one, so ask it when it's needed rather than at install.</li>
 *   <li>The display is the X11 {@code Display*} the toolkit made the window on, and 0 everywhere else. An X11 window's
 *       drags reach only that connection.</li>
 *   <li>Only the first implementation found is installed.</li>
 * </ul>
 */
public interface CgDesktopLibrary {

    void install(LongSupplier nativeWindow, LongSupplier nativeDisplay);

    static void installIfPresent(LongSupplier nativeWindow, LongSupplier nativeDisplay) {
        for (CgDesktopLibrary library : ServiceLoader.load(CgDesktopLibrary.class, CgDesktopLibrary.class.getClassLoader())) {
            library.install(nativeWindow, nativeDisplay);
            return;
        }
    }
}
