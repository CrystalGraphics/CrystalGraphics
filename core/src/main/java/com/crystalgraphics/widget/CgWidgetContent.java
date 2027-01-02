package com.crystalgraphics.widget;

import com.crystalgraphics.api.texture.CgTexture;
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

    /** Releases what it holds: its component was removed. */
    default void close() {
    }
}
