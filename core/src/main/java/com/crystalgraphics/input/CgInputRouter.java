package com.crystalgraphics.input;

import com.crystalgraphics.platform.input.CgKeyCodes;
import com.crystalgraphics.platform.input.CgMouseCodes;
import com.crystalgraphics.platform.input.CgSystemInput;
import com.crystalgraphics.platform.service.CgCursorService;

import javax.annotation.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The one place input is decided above a single surface: where a pointer goes, who holds a press, who has the keyboard.
 * Chromium's {@code RenderWidgetHostInputEventRouter}, ported: capture only while a button is down, a wheel stays with
 * the surface it began on, a key's character and release follow its press.
 *
 * <pre>{@code
 * CgInputRouter router = CgInputRouter.host();
 * CgInputRouter.Registration desktop = router.layer(0, desktopSurface);   // lower orders are in front
 * router.layer(100, worldSurface);                                       // behind every screen
 *
 * router.pointer(CgPointerSource.MOUSE, event);   // from the host; true where a surface took it
 * router.key(key);                                // false: the game's
 * router.frame();                                 // once a frame: what moved under a still pointer
 * }</pre>
 *
 * <ul>
 *   <li>Host's thread only.</li>
 *   <li>Call {@link #removed} for a surface that goes, or it keeps the capture or the keyboard.</li>
 * </ul>
 */
public final class CgInputRouter {

    /** A layer's place: closing it takes the layer out, cancelling what it held. */
    public interface Registration extends AutoCloseable {
        @Override
        void close();
    }

    private static final CgInputRouter HOST = new CgInputRouter();

    /** The router the hosts feed. */
    public static CgInputRouter host() {
        return HOST;
    }

    private record Layer(int order, CgInputSurface surface) {
    }

    /* One step down a path: a surface, and how its parent's pixels map into its own */
    private record Step(CgInputSurface surface, CgSurfaceMapping into) {
    }

    private static final class Pointer {
        float x, y;
        boolean known;
        /* The chain under it, outermost first, and the one holding a press */
        List<Step> over = new ArrayList<>(), held;
        /* Buttons down that the surfaces have, and that were pressed where there was none, a bit each */
        int down, elsewhere;
        @Nullable
        List<Step> wheel;
    }

    private final List<Layer> layers = new ArrayList<>();
    private final Map<CgPointerSource, Pointer> pointers = new EnumMap<>(CgPointerSource.class);
    private final Map<CgInputSurface, CgInputSurface> parents = new IdentityHashMap<>();
    /* Keys down and who took each; null is a shortcut or the game, whose release is not a surface's either */
    private final Map<Integer, CgInputSurface> keys = new HashMap<>();
    private final List<Predicate<CgSystemInput.Keyboard.Event>> shortcuts = new ArrayList<>();
    private final CgPick pick = new CgPick();
    @Nullable
    private CgInputSurface focused;
    /* Where a typed character goes: with the last key pressed, as Chromium suppresses it with that key */
    private boolean characterSwallowed;
    private boolean composing;
    private Consumer<CgSystemInput.Keyboard.Event> unclaimed = event -> { };

    public Registration layer(int order, CgInputSurface surface) {
        Layer layer = new Layer(order, surface);
        int at = 0;
        while (at < layers.size() && layers.get(at).order <= order) at++;
        layers.add(at, layer);
        return () -> {
            if (layers.remove(layer)) removed(surface);
        };
    }

    /**
     * Offered every key before any surface, unless an input method is composing; true takes the press, its character
     * and its release.
     */
    public Registration shortcut(Predicate<CgSystemInput.Keyboard.Event> listener) {
        shortcuts.add(listener);
        return () -> shortcuts.remove(listener);
    }

    /** Where a key no surface used goes, once it is known late: back to the host. */
    public void onUnclaimed(Consumer<CgSystemInput.Keyboard.Event> sink) {
        unclaimed = sink;
    }

    // ── The pointer ─────────────────────────────────────────────────────────────────────────────

    /**
     * A move, press, release or wheel from {@code source}, in window pixels. True where a surface has it: the host and
     * the screen in front leave it alone.
     */
    public boolean pointer(CgPointerSource source, CgSystemInput.Mouse.Event event) {
        Pointer pointer = pointers.computeIfAbsent(source, s -> new Pointer());
        pointer.x = event.x();
        pointer.y = event.y();
        pointer.known = true;
        if (event.wheelDelta() != 0f) return wheel(source, pointer, event);
        if (event.button() < 0) {
            pointer.wheel = null;
            return move(source, pointer, event);
        }
        int bit = 1 << event.button();
        return event.state() ? press(source, pointer, event, bit) : release(source, pointer, event, bit);
    }

    private boolean move(CgPointerSource source, Pointer pointer, CgSystemInput.Mouse.Event event) {
        if (pointer.held != null) {
            send(source, pointer.held, pointer, event);
            return true;
        }
        if (pointer.elsewhere != 0) return false;
        List<Step> path = path(source, pointer.x, pointer.y);
        hover(source, pointer, path);
        if (path.isEmpty()) return false;
        send(source, path, pointer, event);
        return true;
    }

    private boolean press(CgPointerSource source, Pointer pointer, CgSystemInput.Mouse.Event event, int bit) {
        if (pointer.held == null) {
            List<Step> path = pointer.elsewhere != 0 ? List.of() : path(source, pointer.x, pointer.y);
            if (path.isEmpty()) {
                pointer.elsewhere |= bit;
                // A press on nothing takes the keyboard back from a surface that only has it from a press
                if (source == CgPointerSource.MOUSE) focus(null);
                return false;
            }
            hover(source, pointer, path);
            pointer.held = path;
            for (int i = 0; i < path.size() - 1; i++) path.get(i).surface.childPressed();
            // The crosshair clicks and never types
            if (source == CgPointerSource.MOUSE) {
                lastFocusPath = path;
                int taker = path.size() - 1;
                while (taker > 0 && !path.get(taker).surface.focusable()) taker--;
                focus(path.get(taker).surface);
            }
        }
        pointer.down |= bit;
        send(source, pointer.held, pointer, event);
        return true;
    }

    private boolean release(CgPointerSource source, Pointer pointer, CgSystemInput.Mouse.Event event, int bit) {
        if (pointer.held == null || (pointer.down & bit) == 0) {
            pointer.elsewhere &= ~bit;
            return false;
        }
        List<Step> held = pointer.held;
        pointer.down &= ~bit;
        if (pointer.down == 0) pointer.held = null;
        send(source, held, pointer, event);
        // Where the pointer is now that the drag is over
        if (pointer.held == null) hover(source, pointer, path(source, pointer.x, pointer.y));
        return true;
    }

    private boolean wheel(CgPointerSource source, Pointer pointer, CgSystemInput.Mouse.Event event) {
        List<Step> path = pointer.held != null ? pointer.held : pointer.wheel;
        if (path == null) {
            path = path(source, pointer.x, pointer.y);
            if (path.isEmpty()) return false;
            pointer.wheel = path;
        }
        send(source, path, pointer, event);
        return true;
    }

    /* The event into the path's last surface, in its pixels */
    private void send(CgPointerSource source, List<Step> path, Pointer pointer, CgSystemInput.Mouse.Event event) {
        float[] at = {pointer.x, pointer.y};
        for (Step step : path) {
            if (!step.into.in(at[0], at[1], at)) return;
        }
        deliver(source, path.get(path.size() - 1).surface, at, event);
    }

    private static void deliver(CgPointerSource source, CgInputSurface surface, float[] at,
                                CgSystemInput.Mouse.Event event) {
        surface.pointer(new CgSystemInput.Mouse.Event(Math.round(at[0]), Math.round(at[1]), event.dx(), event.dy(),
                event.button(), event.state(), event.wheelDelta(), event.millis()), source);
    }

    /* Surfaces the pointer left hear it; those it is newly inside hear where it is, so what holds the new one hovers */
    private void hover(CgPointerSource source, Pointer pointer, List<Step> path) {
        List<Step> was = pointer.over;
        int same = 0;
        while (same < was.size() && same < path.size() && was.get(same).surface == path.get(same).surface) same++;
        for (int i = was.size() - 1; i >= same; i--) {
            // One reached by another way in is still under the pointer
            if (!has(path, was.get(i).surface)) was.get(i).surface.pointerLeft(source);
        }
        pointer.over = path;
        if (same == path.size()) return;
        float[] at = {pointer.x, pointer.y};
        CgSystemInput.Mouse.Event move = new CgSystemInput.Mouse.Event(0, 0, 0, 0, CgMouseCodes.NONE, false, 0f, -1L);
        for (int i = 0; i < path.size() - 1; i++) {
            if (!path.get(i).into.in(at[0], at[1], at)) return;
            if (i >= same - 1) deliver(source, path.get(i).surface, at, move);
        }
    }

    /* The surfaces at a window point, outermost first; empty where there is none, or something else is in front */
    private List<Step> path(CgPointerSource source, float x, float y) {
        for (Layer layer : layers) {
            if (source == CgPointerSource.CROSSHAIR && !layer.surface.aimable()) continue;
            List<Step> path = new ArrayList<>(2);
            CgInputSurface surface = layer.surface;
            CgSurfaceMapping into = CgSurfaceMapping.SAME;
            float[] at = {x, y};
            while (surface != null) {
                pick.clear();
                surface.pick(at[0], at[1], pick);
                switch (pick.kind) {
                    case HERE -> {
                        path.add(new Step(surface, into));
                        parents(path);
                        return path;
                    }
                    case CHILD -> {
                        path.add(new Step(surface, into));
                        surface = pick.child;
                        into = pick.into;
                        if (!into.in(at[0], at[1], at)) surface = null;
                    }
                    case BLOCK -> {
                        return List.of();
                    }
                    case NONE -> surface = null;
                }
            }
        }
        return List.of();
    }

    private void parents(List<Step> path) {
        for (int i = 1; i < path.size(); i++) parents.put(path.get(i).surface, path.get(i - 1).surface);
    }

    /** Once a frame: hover follows surfaces that moved, appeared or went under a still pointer. */
    public void frame() {
        for (Map.Entry<CgPointerSource, Pointer> entry : pointers.entrySet()) {
            Pointer pointer = entry.getValue();
            if (!pointer.known || pointer.held != null || pointer.elsewhere != 0) continue;
            List<Step> path = path(entry.getKey(), pointer.x, pointer.y);
            if (same(pointer.over, path)) continue;
            hover(entry.getKey(), pointer, path);
            if (!path.isEmpty()) {
                send(entry.getKey(), path, pointer, new CgSystemInput.Mouse.Event((int) pointer.x, (int) pointer.y, 0, 0,
                        CgMouseCodes.NONE, false, 0f, -1L));
            }
        }
    }

    private static boolean same(List<Step> a, List<Step> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i).surface != b.get(i).surface) return false;
        }
        return true;
    }

    /** {@code source} points nowhere: it went back to the game, or ceased. Anything held is cancelled, not released. */
    public void leave(CgPointerSource source) {
        Pointer pointer = pointers.remove(source);
        if (pointer == null) return;
        if (pointer.held != null) pointer.held.get(pointer.held.size() - 1).surface.cancel(source);
        for (int i = pointer.over.size() - 1; i >= 0; i--) pointer.over.get(i).surface.pointerLeft(source);
    }

    /** The window lost focus or the screen changed: releases that may never come are cancelled, keys forgotten. */
    public void cancelAll() {
        for (CgPointerSource source : CgPointerSource.values()) leave(source);
        keys.clear();
        focus(null);
    }

    /** {@code surface} is gone: its press is cancelled and the keyboard goes back to what held it. */
    public void removed(CgInputSurface surface) {
        for (Map.Entry<CgPointerSource, Pointer> entry : pointers.entrySet()) {
            Pointer pointer = entry.getValue();
            if (pointer.held != null && has(pointer.held, surface)) {
                pointer.held.get(pointer.held.size() - 1).surface.cancel(entry.getKey());
                pointer.held = null;
                pointer.down = 0;
            }
            if (pointer.wheel != null && has(pointer.wheel, surface)) pointer.wheel = null;
            for (int i = 0; i < pointer.over.size(); i++) {
                if (pointer.over.get(i).surface == surface) {
                    pointer.over = new ArrayList<>(pointer.over.subList(0, i));
                    break;
                }
            }
        }
        if (focused == surface) focus(parents.get(surface));
        keys.values().removeIf(taker -> taker == surface);
        parents.remove(surface);
    }

    private static boolean has(List<Step> path, CgInputSurface surface) {
        for (Step step : path) {
            if (step.surface == surface) return true;
        }
        return false;
    }

    /** Whether a press is held by a surface. */
    public boolean holds(CgPointerSource source) {
        Pointer pointer = pointers.get(source);
        return pointer != null && pointer.held != null;
    }

    /** The surface {@code source} holds or is over, innermost; null on none. */
    @Nullable
    public CgInputSurface at(CgPointerSource source) {
        Pointer pointer = pointers.get(source);
        if (pointer == null) return null;
        List<Step> path = pointer.held != null ? pointer.held : pointer.over;
        return path.isEmpty() ? null : path.get(path.size() - 1).surface;
    }

    /** The pointer to show for {@code source}: what its surface asks, else what holds it does; null where none does. */
    @Nullable
    public CgCursorService.Image cursor(CgPointerSource source) {
        Pointer pointer = pointers.get(source);
        if (pointer == null) return null;
        List<Step> path = pointer.held != null ? pointer.held : pointer.over;
        for (int i = path.size() - 1; i >= 0; i--) {
            CgCursorService.Image image = path.get(i).surface.cursor();
            if (image != null) return image;
        }
        return null;
    }

    // ── The keyboard ────────────────────────────────────────────────────────────────────────────

    @Nullable
    public CgInputSurface focused() {
        return focused;
    }

    /** Gives {@code surface} the keyboard; null gives it back to the game, or to the screen that takes keys. */
    public void focus(@Nullable CgInputSurface surface) {
        if (focused == surface) return;
        CgInputSurface was = focused;
        focused = surface;
        if (was != null) {
            if (composing) was.composition("", 0);
            composing = false;
            was.focus(false);
        }
        if (surface != null) surface.focus(true);
    }

    /** A key or a character from the host. False where no shortcut or surface has it. */
    public boolean key(CgSystemInput.Keyboard.Event event) {
        boolean character = event.key() == CgKeyCodes.KEY_NONE;
        if (character) {
            return characterSwallowed || offer(keyTarget(), event) != null;
        }
        if (!event.pressed()) {
            if (!keys.containsKey(event.key())) return false;
            CgInputSurface taker = keys.remove(event.key());
            if (taker != null) taker.key(event);
            return true;
        }
        characterSwallowed = false;
        if (!composing) {
            for (Predicate<CgSystemInput.Keyboard.Event> shortcut : shortcuts) {
                if (shortcut.test(event)) {
                    keys.put(event.key(), null);
                    characterSwallowed = true;
                    return true;
                }
            }
        }
        CgInputSurface taker = offer(keyTarget(), event);
        if (taker == null) return false;
        keys.put(event.key(), taker);
        return true;
    }

    /**
     * Whether a host that must answer now should keep {@code key} from the game: some surface on the keyboard's chain
     * claims it.
     */
    public boolean claims(CgSystemInput.Keyboard.Event key) {
        for (CgInputSurface surface = keyTarget(); surface != null; surface = parents.get(surface)) {
            if (surface.claims(key)) return true;
        }
        return false;
    }

    /** {@code surface} was given {@code event}, answered true, and did not use it after all: it goes on outward. */
    public void unused(CgInputSurface surface, CgSystemInput.Keyboard.Event event) {
        if (offer(parents.get(surface), event) == null) unclaimed.accept(event);
    }

    /* The first surface from {@code from} outward that takes it */
    @Nullable
    private CgInputSurface offer(@Nullable CgInputSurface from, CgSystemInput.Keyboard.Event event) {
        for (CgInputSurface surface = from; surface != null; surface = parents.get(surface)) {
            if (surface.key(event)) return surface;
        }
        return null;
    }

    @Nullable
    private CgInputSurface keyTarget() {
        if (focused != null) return focused;
        for (Layer layer : layers) {
            if (layer.surface.takesKeys()) return layer.surface;
        }
        return null;
    }

    /** An input method's text so far; empty ends it. */
    public boolean composition(String text, int caret) {
        CgInputSurface target = keyTarget();
        if (target == null || !target.composition(text, caret)) return false;
        composing = !text.isEmpty();
        return true;
    }

    /** The focused surface's caret in window pixels, for an input method's list; false with none. */
    public boolean textInputArea(float[] out) {
        CgInputSurface surface = keyTarget();
        if (surface == null || !surface.textInputArea(out)) return false;
        float[] corner = new float[2], far = new float[2];
        Pointer mouse = pointers.get(CgPointerSource.MOUSE);
        List<Step> path = pathTo(surface, mouse);
        corner[0] = out[0];
        corner[1] = out[1];
        far[0] = out[0] + out[2];
        far[1] = out[1] + out[3];
        for (int i = path.size() - 1; i >= 0; i--) {
            CgSurfaceMapping into = path.get(i).into;
            if (!into.out(corner[0], corner[1], corner) || !into.out(far[0], far[1], far)) return false;
        }
        out[0] = corner[0];
        out[1] = corner[1];
        out[2] = far[0] - corner[0];
        out[3] = far[1] - corner[1];
        return true;
    }

    /* The mappings down to a surface, remembered from when it was pressed or hovered */
    private List<Step> pathTo(CgInputSurface surface, @Nullable Pointer pointer) {
        if (pointer == null) return List.of();
        if (pointer.held != null && has(pointer.held, surface)) return upTo(pointer.held, surface);
        if (has(pointer.over, surface)) return upTo(pointer.over, surface);
        return lastFocusPath;
    }

    private List<Step> lastFocusPath = List.of();

    private static List<Step> upTo(List<Step> path, CgInputSurface surface) {
        for (int i = 0; i < path.size(); i++) {
            if (path.get(i).surface == surface) return path.subList(0, i + 1);
        }
        return path;
    }
}
