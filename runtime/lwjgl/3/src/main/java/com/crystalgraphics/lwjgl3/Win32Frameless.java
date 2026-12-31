package com.crystalgraphics.lwjgl3;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.glfw.GLFWVidMode;
import org.lwjgl.system.APIUtil;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.Pointer;
import org.lwjgl.system.SharedLibrary;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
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
    /**
     * No z-order change, the frame recalculated, the old picture not copied into the new window, and no size limit: a
     * window bigger than the screen is otherwise clamped.
     */
    private static final int SWP_FLAGS = 0x0004 | 0x0020 | 0x0100 | 0x0200 | 0x0400;

    // WS_EX_TOPMOST | TRANSPARENT | TOOLWINDOW | LAYERED | NOACTIVATE: above all, clicks through, no taskbar button
    private static final int COVER_EX_STYLE = 0x00000008 | 0x00000020 | 0x00000080 | 0x00080000 | 0x08000000;
    /**
     * WS_POPUP | WS_VISIBLE | SS_OWNERDRAW: a control that draws nothing of its own, so the black filled into it stays.
     * {@code SS_BLACKRECT} is the theme's window frame colour, a gray on Windows 10.
     */
    private static final int COVER_STYLE = 0x80000000 | 0x10000000 | 0x000D;
    private static final int BLACK_BRUSH = 4;
    // Without CAPTUREBLT: the composed screen has layered windows already
    private static final int SRCCOPY = 0x00CC0020;
    // ITaskbarList2's place in its vtable: after IUnknown's three and ITaskbarList's five
    private static final int RELEASE = 2, HR_INIT = 3, MARK_FULLSCREEN = 8;

    /** The shell's taskbar list, or 0; made at the first full screen and kept. On the thread that pumps events. */
    private static long taskbar;
    private static boolean taskbarAsked;

    private Win32Frameless() {
    }

    /**
     * A window over {@code monitor} holding a still of it, black where the copy fails; answers what destroys it. On the
     * thread that pumps events.
     */
    static Runnable cover(long monitor, GLFWVidMode mode) {
        int[] x = new int[1], y = new int[1];
        GLFW.glfwGetMonitorPos(monitor, x, y);
        return cover(x[0], y[0], mode.width(), mode.height());
    }

    private static Runnable cover(int x, int y, int width, int height) {
        long cover = (Long) user32("CreateWindowEx", new Class<?>[] {int.class, CharSequence.class, CharSequence.class,
                        int.class, int.class, int.class, int.class, int.class, long.class, long.class, long.class, long.class},
                COVER_EX_STYLE, "STATIC", "", COVER_STYLE, x, y, width, height, 0L, 0L, 0L, 0L);
        if (cover == 0L) return () -> { };
        // Unseen while it is painted, so the copy of the screen is not of itself
        alpha(cover, 0);
        user32("UpdateWindow", new Class<?>[] {long.class}, cover);
        if (!copyScreen(cover, x, y, width, height)) fillBlack(cover, width, height);
        // Short of solid: under a solid cover Windows stops taking the window's pictures, and lifting it showed the
        // last one it had, at the old size
        alpha(cover, 254);
        // On the screen before the window under it moves
        compose();
        return () -> {
            // What was drawn under it first
            compose();
            user32("DestroyWindow", new Class<?>[] {long.class}, cover);
        };
    }

    /** {@code DwmFlush}: returns once Windows has composed what it has been given. */
    private static void compose() {
        call("I", new Class<?>[] {long.class}, address("dwmapi", "DwmFlush"));
    }

    /** A layered window shows nothing until told how opaque it is. */
    private static void alpha(long hwnd, int alpha) {
        user32("SetLayeredWindowAttributes", new Class<?>[] {long.class, int.class, byte.class, int.class},
                hwnd, 0, (byte) alpha, 0x2);
    }

    /**
     * {@code BitBlt} of the screen into the window. LWJGL binds no such call, so through a raw one with arguments to
     * spare: 64-bit Windows passes whole numbers and handles alike, and the callee reads only its nine.
     */
    private static boolean copyScreen(long hwnd, int x, int y, int width, int height) {
        if (Pointer.POINTER_SIZE != 8) return false;
        long screen = (Long) user32("GetDC", new Class<?>[] {long.class}, 0L);
        long into = (Long) user32("GetDC", new Class<?>[] {long.class}, hwnd);
        // HDC, x, y, width, height, HDC, x, y, ROP, then three unread
        int copied = (Integer) call("PPPPPPPI",
                new Class<?>[] {long.class, long.class, long.class, int.class, int.class, long.class, long.class,
                        int.class, long.class, int.class, long.class, int.class, long.class},
                into, 0L, 0L, width, height, screen, (long) x, y, (long) SRCCOPY, 0, 0L, 0,
                address("gdi32", "BitBlt"));
        // Raw, with an argument to spare: LWJGL refuses the screen's null window
        call("PPI", new Class<?>[] {long.class, long.class, int.class, long.class},
                0L, screen, 0, address("user32", "ReleaseDC"));
        user32("ReleaseDC", new Class<?>[] {long.class, long.class}, hwnd, into);
        return copied != 0;
    }

    /** Fills {@code monitor} with the window; answers what puts it back at {@code x, y} with that inside size. */
    static Runnable fill(long window, long monitor, GLFWVidMode mode, int x, int y, int width, int height) {
        int[] left = new int[1], top = new int[1], right = new int[1], bottom = new int[1];
        GLFW.glfwGetWindowFrameSize(window, left, top, right, bottom);
        int[] monitorX = new int[1], monitorY = new int[1];
        GLFW.glfwGetMonitorPos(monitor, monitorX, monitorY);
        long hwnd = GLFWNativeWin32.glfwGetWin32Window(window);
        long style = (Long) user32("GetWindowLongPtr", new Class<?>[] {long.class, int.class}, hwnd, GWL_STYLE);
        int fillX = monitorX[0], fillY = monitorY[0];
        // A pixel taller than the monitor, or a driver takes it as exclusive full screen
        int fillWidth = mode.width(), fillHeight = mode.height() + 1;
        // Grown first with the frame hanging off the screen, and the frame taken off there: Windows paints its old frame
        // as one is removed, which shows for a frame over a window still in its place
        int outerX = fillX - left[0], outerY = fillY - top[0];
        int outerWidth = fillWidth + left[0] + right[0], outerHeight = fillHeight + top[0] + bottom[0];
        move(hwnd, outerX, outerY, outerWidth, outerHeight);
        style(hwnd, style & ~WS_OVERLAPPEDWINDOW);
        move(hwnd, fillX, fillY, fillWidth, fillHeight);
        markFullScreen(hwnd, true);
        return () -> {
            markFullScreen(hwnd, false);
            // Gone to the game's own full screen since: the frame is owed, the place is not ours to set
            boolean taken = GLFW.glfwGetWindowMonitor(window) != 0L;
            if (!taken) move(hwnd, outerX, outerY, outerWidth, outerHeight);
            style(hwnd, style);
            if (taken) return;
            move(hwnd, outerX, outerY, outerWidth, outerHeight);
            move(hwnd, x - left[0], y - top[0], width + left[0] + right[0], height + top[0] + bottom[0]);
        };
    }

    /**
     * {@code ITaskbarList2::MarkFullscreenWindow}, as Chromium does: the taskbar goes behind at once. Left to notice for
     * itself, the shell lowers it a frame after the cover lifts, and it shows over the black.
     */
    private static void markFullScreen(long hwnd, boolean full) {
        long list = taskbarList();
        if (list == 0L) return;
        call("PPI", new Class<?>[] {long.class, long.class, int.class, long.class},
                list, hwnd, full ? 1 : 0, method(list, MARK_FULLSCREEN));
    }

    private static long taskbarList() {
        if (taskbarAsked) return taskbar;
        taskbarAsked = true;
        // An apartment already set up answers so, and either kind will do
        call("PI", new Class<?>[] {long.class, int.class, long.class}, 0L, 0x2, address("ole32", "CoInitializeEx"));
        ByteBuffer ids = ByteBuffer.allocateDirect(40).order(ByteOrder.nativeOrder());
        // CLSID_TaskbarList, IID_ITaskbarList2, then room for the pointer
        ids.putInt(0x56FDF344).putShort((short) 0xFD6D).putShort((short) 0x11D0)
                .put(new byte[] {(byte) 0x95, (byte) 0x8A, 0x00, 0x60, (byte) 0x97, (byte) 0xC9, (byte) 0xA0, (byte) 0x90});
        ids.putInt(0x602D4995).putShort((short) 0xB13A).putShort((short) 0x429B)
                .put(new byte[] {(byte) 0xA6, 0x6E, 0x19, 0x35, (byte) 0xE4, 0x4F, 0x43, 0x17});
        ids.clear();
        long at = MemoryUtil.memAddress(ids);
        int failed = (Integer) call("PPPPI",
                new Class<?>[] {long.class, long.class, int.class, long.class, long.class, long.class},
                at, 0L, 0x1, at + 16, at + 32, address("ole32", "CoCreateInstance"));
        if (failed < 0) return 0L;
        long list = MemoryUtil.memGetAddress(at + 32);
        if ((Integer) call("PI", new Class<?>[] {long.class, long.class}, list, method(list, HR_INIT)) < 0) {
            call("PI", new Class<?>[] {long.class, long.class}, list, method(list, RELEASE));
            return 0L;
        }
        return taskbar = list;
    }

    /** The address of method {@code index} of the COM object at {@code object}. */
    private static long method(long object, int index) {
        return MemoryUtil.memGetAddress(MemoryUtil.memGetAddress(object) + (long) index * Long.BYTES);
    }

    /** {@code FillRect} with the black brush: LWJGL binds neither, so through its raw calls. */
    private static void fillBlack(long hwnd, int width, int height) {
        ByteBuffer rect = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
        rect.putInt(0).putInt(0).putInt(width).putInt(height).flip();
        long dc = (Long) user32("GetDC", new Class<?>[] {long.class}, hwnd);
        long brush = (Long) call("P", new Class<?>[] {int.class, long.class}, BLACK_BRUSH, address("gdi32", "GetStockObject"));
        call("PPPI", new Class<?>[] {long.class, long.class, long.class, long.class},
                dc, MemoryUtil.memAddress(rect), brush, address("user32", "FillRect"));
        user32("ReleaseDC", new Class<?>[] {long.class, long.class}, hwnd, dc);
    }

    private static long address(String library, String function) {
        try (SharedLibrary loaded = APIUtil.apiCreateLibrary(library)) {
            return loaded.getFunctionAddress(function);
        }
    }

    /** {@code JNI.callXxx}, named {@code invokeXxx} before LWJGL 3.3. */
    private static Object call(String kind, Class<?>[] types, Object... arguments) {
        try {
            Class<?> jni = Class.forName("org.lwjgl.system.JNI");
            Method method;
            try {
                method = jni.getMethod("call" + kind, types);
            } catch (NoSuchMethodException older) {
                method = jni.getMethod("invoke" + kind, types);
            }
            return method.invoke(null, arguments);
        } catch (ReflectiveOperationException failed) {
            throw new IllegalStateException("JNI " + kind + " could not be called", failed);
        }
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
