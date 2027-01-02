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
 * <h2>A panel in the world is shown one of two ways</h2>
 *
 * <p>Both are kept and both are supported; neither replaces the other. A content that implements only {@link #draw} is
 * always a picture; one that also implements {@link #paint} is drawn straight on while near.</p>
 *
 * <table>
 *   <tr><th></th><th>Straight onto the wall ({@link #paint}), the default near</th><th>A picture ({@link #draw})</th></tr>
 *   <tr><td>Sharpness</td><td>Exact at any distance: text and shapes evaluated per screen pixel</td>
 *       <td>The picture's pixels, up to 4096 wide: a little soft very close</td></tr>
 *   <tr><td>Translucency</td><td>Blended in the scene's linear light: lighter than on a screen</td>
 *       <td>Blended as on a screen</td></tr>
 *   <tr><td>Effects</td><td>Layers, and plain glass. CSS 3D, glass chains and glass in a layer are not supported:
 *       the panel becomes a picture by itself</td><td>All</td></tr>
 *   <tr><td>Repainted</td><td>Every frame</td><td>When it changes, where it needs nothing behind it; a panel over the
 *       redraw budget keeps its last picture</td></tr>
 *   <tr><td>Far away</td><td>Not used: a picture with mips takes over, which does not shimmer</td><td>Mips</td></tr>
 * </table>
 *
 * <p>Measured on a still CrystalGUI window (1600x900, RTX 4070 SUPER), both cost the same frame time.</p>
 *
 * <p>Choosing: every panel, {@code -Dcrystalgraphics.world.direct=false}; one panel, at any time,
 * {@link CgWidgetComponent#asPicture}. A user setting would call the latter on each panel.</p>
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
