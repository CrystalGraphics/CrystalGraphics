package com.crystalgraphics.sdl;

import com.crystalgraphics.platform.service.CgHostWindow;

import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_Rect;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;
import java.util.function.LongSupplier;

/**
 * {@link CgHostWindow} over SDL3's window: on Windows it fills the monitor as a borderless window, so another window can
 * be brought over it; elsewhere it takes SDL's desktop full screen. It is never hidden.
 *
 * <pre>{@code
 * CgPlatform.provide(CgHostWindow.HOST, new SdlHostWindow(PlatformServiceModern::windowHandle));
 * }</pre>
 */
public final class SdlHostWindow implements CgHostWindow.Host {

    private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");

    private final LongSupplier window;

    public SdlHostWindow(LongSupplier window) {
        this.window = window;
    }

    @Override
    public void hide() {
    }

    @Override
    public void show() {
    }

    @Override
    public boolean visible() {
        return true;
    }

    @Override
    public Runnable fillMonitor() {
        long handle = window.getAsLong();
        if (handle == 0L || full(handle)) return () -> { };
        if (!WINDOWS) {
            SDLVideo.SDL_SetWindowFullscreen(handle, true);
            return () -> SDLVideo.SDL_SetWindowFullscreen(handle, false);
        }
        boolean maximised = (SDLVideo.SDL_GetWindowFlags(handle) & SDLVideo.SDL_WINDOW_MAXIMIZED) != 0;
        // A maximised window takes no new size, and the one to come back to is its restored one
        if (maximised) {
            SDLVideo.SDL_RestoreWindow(handle);
            SDLVideo.SDL_SyncWindow(handle);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer x = stack.mallocInt(1), y = stack.mallocInt(1), width = stack.mallocInt(1), height = stack.mallocInt(1);
            SDLVideo.SDL_GetWindowPosition(handle, x, y);
            SDLVideo.SDL_GetWindowSize(handle, width, height);
            SDL_Rect monitor = SDL_Rect.malloc(stack);
            if (!SDLVideo.SDL_GetDisplayBounds(SDLVideo.SDL_GetDisplayForWindow(handle), monitor)) return () -> { };
            int left = x.get(0), top = y.get(0), wide = width.get(0), tall = height.get(0);
            SDLVideo.SDL_SetWindowBordered(handle, false);
            SDLVideo.SDL_SetWindowPosition(handle, monitor.x(), monitor.y());
            // A pixel taller than the monitor, or a driver takes it as exclusive full screen
            SDLVideo.SDL_SetWindowSize(handle, monitor.w(), monitor.h() + 1);
            return () -> {
                SDLVideo.SDL_SetWindowBordered(handle, true);
                // Gone to the game's own full screen since: the place is not ours to set
                if (full(handle)) return;
                SDLVideo.SDL_SetWindowSize(handle, wide, tall);
                SDLVideo.SDL_SetWindowPosition(handle, left, top);
                if (maximised) SDLVideo.SDL_MaximizeWindow(handle);
            };
        }
    }

    private static boolean full(long handle) {
        return (SDLVideo.SDL_GetWindowFlags(handle) & SDLVideo.SDL_WINDOW_FULLSCREEN) != 0;
    }
}
