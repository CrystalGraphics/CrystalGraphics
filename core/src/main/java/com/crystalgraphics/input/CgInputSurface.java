package com.crystalgraphics.input;

import com.crystalgraphics.platform.input.CgSystemInput;
import com.crystalgraphics.platform.service.CgCursorService;

import javax.annotation.Nullable;

/**
 * Anything that takes input: a document, one application's picture inside another, its popups, a panel in the world.
 * {@link CgInputRouter} finds it, and it receives events in its own pixels. It never forwards them to another.
 *
 * <pre>{@code
 * CgInputSurface panel = new CgInputSurface() {
 *     public void pick(float x, float y, CgPick out) {
 *         if (x >= 0 && y >= 0 && x < width && y < height) out.here();
 *     }
 *     public void pointer(CgSystemInput.Mouse.Event event, CgPointerSource source) {
 *         if (event.button() == CgMouseCodes.LEFT_BUTTON && event.state()) pressAt(event.x(), event.y());
 *     }
 * };
 * }</pre>
 *
 * <ul>
 *   <li>Every method is called on the host's thread. One whose document runs elsewhere posts the event and answers
 *       {@link #pick}, {@link #claims}, {@link #cursor} and {@link #textInputArea} from what its last frame left.</li>
 *   <li>A press that reaches a surface stays with it, moves and release, until every button is up.</li>
 * </ul>
 */
public interface CgInputSurface {

    /**
     * What is at ({@code x}, {@code y}) of this surface: this surface ({@link CgPick#here}), a surface inside it
     * ({@link CgPick#child}), something that is not the router's ({@link CgPick#block}), or, left alone, nothing.
     */
    void pick(float x, float y, CgPick out);

    /** A move, a press, a release or a wheel, in this surface's pixels; during a capture, possibly outside it. */
    default void pointer(CgSystemInput.Mouse.Event event, CgPointerSource source) {
    }

    /** The pointer is no longer over this surface or anything inside it. */
    default void pointerLeft(CgPointerSource source) {
    }

    /** What was pressed is taken away with no release, and so no click: the window lost focus, or this surface went. */
    default void cancel(CgPointerSource source) {
    }

    /** A press went to a surface inside this one: raise what holds it, close menus of this surface's own. */
    default void childPressed() {
    }

    /** Whether it would use this key, for a host that must be told before the key is dispatched. */
    default boolean claims(CgSystemInput.Keyboard.Event key) {
        return false;
    }

    /**
     * A key or a typed character. False where it was not used, and it goes on to the surface outside; one that only
     * learns that later answers true and then calls {@link CgInputRouter#unused}.
     */
    default boolean key(CgSystemInput.Keyboard.Event key) {
        return false;
    }

    /** An input method's text so far; empty ends it. */
    default boolean composition(String text, int caret) {
        return false;
    }

    /** The text caret as {@code {x, y, width, height}} in this surface's pixels, into {@code out}; false with none. */
    default boolean textInputArea(float[] out) {
        return false;
    }

    /** The pointer it asks for where its pointer is, as of its last frame; null leaves it to the surface outside. */
    @Nullable
    default CgCursorService.Image cursor() {
        return null;
    }

    /** The keyboard arrived ({@code true}) or left. What is focused inside it is its own to keep. */
    default void focus(boolean held) {
    }

    /** Whether a press on it takes the keyboard; false leaves the keyboard to the surface holding it. */
    default boolean focusable() {
        return true;
    }

    /** Whether the crosshair reaches it, which only a surface in the world does. */
    default boolean aimable() {
        return false;
    }

    /** Whether keys nothing is focused for come to it: a screen's own shortcuts. */
    default boolean takesKeys() {
        return false;
    }
}
