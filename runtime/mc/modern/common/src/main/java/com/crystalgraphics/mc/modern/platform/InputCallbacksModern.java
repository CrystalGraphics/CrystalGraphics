package com.crystalgraphics.mc.modern.platform;

// 26.3 ships SDL3 and no GLFW.
//? if >=26.3 {
/*import org.lwjgl.PointerBuffer;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLMouse;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_EventFilter;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
*///?} else {
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWCharModsCallback;
import org.lwjgl.glfw.GLFWKeyCallback;
import org.lwjgl.glfw.GLFWMouseButtonCallback;
import org.lwjgl.glfw.GLFWScrollCallback;
//?}
//? if >=26.3 {
/*import java.util.ArrayList;
import java.util.List;
*///?}

/**
 * Chains onto the window's own input callbacks, ahead of whatever is there: what a sink takes, nothing after it sees.
 * One way in on every loader with no mixin, before 26.3 through GLFW and from it through SDL's event filter.
 *
 * <pre>{@code
 * InputCallbacksModern.chain(Windows.handle(mc), sink);
 * }</pre>
 *
 * <p>Call it once for a sink, on the render thread. Numbers are the host's own, translated by the sink.</p>
 */
public final class InputCallbacksModern {

    /** Who hears it; each method says whether it took the event. */
    public interface Sink {
        boolean mouseButton(int hostButton, boolean pressed);

        /** A key without its repeats' distinction: down or up. */
        boolean key(int hostKey, boolean pressed);

        boolean character(int codepoint);

        /** The wheel, the host's delta, positive up. */
        boolean scrolled(double delta);
    }

    private InputCallbacksModern() {}

    //? if >=26.3 {
    /*// Held: SDL keeps only the native pointer, and a collected callback is a crash.
    private static final List<SDL_EventFilter> HELD = new ArrayList<>();
    private static Thread renderThread;

    public static void chain(long window, Sink into) {
        renderThread = Thread.currentThread();
        SDL_EventFilter previous;
        long previousData;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer function = stack.mallocPointer(1);
            PointerBuffer data = stack.mallocPointer(1);
            boolean had = SDLEvents.SDL_GetEventFilter(function, data) && function.get(0) != MemoryUtil.NULL;
            previous = had ? SDL_EventFilter.createSafe(function.get(0)) : null;
            previousData = had ? data.get(0) : MemoryUtil.NULL;
        }
        SDL_EventFilter filter = SDL_EventFilter.create((userdata, event) -> {
            if (Thread.currentThread() == renderThread && consumed(into, SDL_Event.create(event))) return false;
            return previous == null || previous.invoke(previousData, event);
        });
        HELD.add(filter);
        SDLEvents.SDL_SetEventFilter(filter, MemoryUtil.NULL);
    }

    private static boolean consumed(Sink into, SDL_Event event) {
        switch (event.type()) {
            case SDLEvents.SDL_EVENT_MOUSE_BUTTON_DOWN:
            case SDLEvents.SDL_EVENT_MOUSE_BUTTON_UP:
                return into.mouseButton(event.button().button() & 0xFF, event.button().down());
            case SDLEvents.SDL_EVENT_KEY_DOWN:
            case SDLEvents.SDL_EVENT_KEY_UP:
                return into.key(event.key().scancode(), event.key().down());
            case SDLEvents.SDL_EVENT_TEXT_INPUT: {
                String text = event.text().textString();
                boolean taken = false;
                for (int i = 0; text != null && i < text.length(); i++) {
                    taken |= into.character(text.charAt(i));
                }
                return taken;
            }
            case SDLEvents.SDL_EVENT_MOUSE_WHEEL: {
                float y = event.wheel().y();
                if (event.wheel().direction() == SDLMouse.SDL_MOUSEWHEEL_FLIPPED) y = -y;
                return into.scrolled(y);
            }
            default:
                return false;
        }
    }
    *///?} else {
    public static void chain(long window, Sink into) {
        // GLFW hands the previous callback to the setter and offers no getter: read it back by setting null.
        GLFWMouseButtonCallback prevButton = GLFW.glfwSetMouseButtonCallback(window, null);
        GLFW.glfwSetMouseButtonCallback(window, (win, button, action, mods) -> {
            if (action != GLFW.GLFW_REPEAT && into.mouseButton(button, action == GLFW.GLFW_PRESS)) return;
            if (prevButton != null) prevButton.invoke(win, button, action, mods);
        });

        GLFWKeyCallback prevKey = GLFW.glfwSetKeyCallback(window, null);
        GLFW.glfwSetKeyCallback(window, (win, key, scancode, action, mods) -> {
            if (into.key(key, action != GLFW.GLFW_RELEASE)) return;
            if (prevKey != null) prevKey.invoke(win, key, scancode, action, mods);
        });

        GLFWCharModsCallback prevChar = GLFW.glfwSetCharModsCallback(window, null);
        GLFW.glfwSetCharModsCallback(window, (win, codepoint, mods) -> {
            if (into.character(codepoint)) return;
            if (prevChar != null) prevChar.invoke(win, codepoint, mods);
        });

        GLFWScrollCallback prevScroll = GLFW.glfwSetScrollCallback(window, null);
        GLFW.glfwSetScrollCallback(window, (win, dx, dy) -> {
            if (into.scrolled(dy)) return;
            if (prevScroll != null) prevScroll.invoke(win, dx, dy);
        });
    }
    //?}
}
