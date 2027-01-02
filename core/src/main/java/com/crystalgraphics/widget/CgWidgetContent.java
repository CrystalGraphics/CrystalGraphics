package com.crystalgraphics.widget;

import com.crystalgraphics.world.placement.CgPlacement;
import com.crystalgraphics.api.canvas.CgCanvas;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.platform.input.CgSystemInput;
import com.crystalgraphics.render.stage.CgStageFrame;

import javax.annotation.Nullable;

/**
 * What a widget in the world shows: anything that can draw itself into a picture, a CrystalGUI document among them.
 * UMG's Slate widget to a {@code UWidgetComponent}.
 *
 * <pre>{@code
 * CgWidgetComponent sign = CgWidgetComponent.world(new CgDocumentContent(document, 960), placement).backdrop(true);
 * ...
 * sign.remove();   // closes the content
 * }</pre>
 *
 * <ul>
 *   <li>The picture is premultiplied and composited in sRGB, as CSS is. Clear parts show the world.</li>
 *   <li>Render thread, inside the world's frame.</li>
 * </ul>
 */
public interface CgWidgetContent {

    /**
     * Draws this frame at {@code width} by {@code height} pixels and answers the picture; null while there is nothing to
     * show. {@code backdrop} is what is behind it, mapped into its own shape, its first row at the top; null unless the
     * component asked for it. Draw it first for glass and blends to read.
     */
    @Nullable
    CgTexture draw(CgStageFrame frame, int width, int height, @Nullable CgTexture backdrop);

    /**
     * Draws this frame straight onto its panel in the world: {@code canvas} stands on the panel's plane, clipped to its
     * shape, x and y in the picture's pixels, so text and boxes are exact however near it is seen. False, drawing
     * nothing, to be shown as a picture ({@link #draw}), which is also what a far panel is.
     *
     * <pre>{@code
     * public boolean paint(CgStageFrame frame, CgCanvas canvas, int width, int height) {
     *     canvas.box(0, 0, width, height).fill(0xC0101418).draw();
     *     return true;
     * }
     * }</pre>
     *
     * <ul>
     *   <li>What has no form on a plane throws {@link com.crystalgraphics.api.canvas.CgNotOnPlane}: let it pass, and the
     *       panel is a picture from then on.</li>
     * </ul>
     */
    default boolean paint(CgStageFrame frame, CgCanvas canvas, int width, int height) {
        return false;
    }

    /**
     * The pointer on it: its place, button or wheel, {@code x} and {@code y} in its picture's pixels from the top left.
     * A move is an event with no button and no wheel. True where it was used.
     */
    default boolean mouse(CgSystemInput.Mouse.Event event) {
        return false;
    }

    /** A key or a typed character, while the panel has focus. True where it was used. */
    default boolean key(CgSystemInput.Keyboard.Event event) {
        return false;
    }

    /** An input method's text so far, while the panel has focus. */
    default boolean composition(String text, int caret) {
        return false;
    }

    /** Where its panel stands, as it is spawned and each time it moves: for what comes from it, such as sound. */
    default void placed(CgPlacement at) {
    }

    /** Releases what it holds: its component was removed. */
    default void close() {
    }
}
