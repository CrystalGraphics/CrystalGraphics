package com.crystalgraphics.sdl;

import org.lwjgl.PointerBuffer;
import org.lwjgl.sdl.SDLProperties;
import org.lwjgl.sdl.SDLStdinc;
import org.lwjgl.sdl.SDLVideo;

import java.util.function.LongSupplier;

/**
 * The operating system's handle of the host's SDL3 window, its first, for a {@code CgDesktopLibrary}:
 *
 * <pre>{@code
 * CgDesktopLibrary.installIfPresent(SdlNativeWindow.INSTANCE);
 * }</pre>
 *
 * <p>0 with no window yet, and off Windows.</p>
 */
public enum SdlNativeWindow implements LongSupplier {
    INSTANCE;

    @Override
    public long getAsLong() {
        PointerBuffer windows = SDLVideo.SDL_GetWindows();
        if (windows == null) return 0;
        try {
            if (windows.remaining() == 0) return 0;
            int properties = SDLVideo.SDL_GetWindowProperties(windows.get(0));
            return SDLProperties.SDL_GetPointerProperty(properties, SDLVideo.SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0L);
        } finally {
            SDLStdinc.SDL_free(windows);
        }
    }
}
