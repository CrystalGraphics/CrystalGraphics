package com.crystalgraphics.render.scene.component;

import com.crystalgraphics.api.canvas.CgCanvas;

/**
 * What a {@link CgCanvasComponent} shows: drawn on a canvas in the component's own pixels, {@code (0, 0)} its top left.
 *
 * <pre>{@code
 * CgCanvasPainter plate = (canvas, width, height) -> {
 *     canvas.box(0, 0, width, height).fill(0xC0101418).radius(12).draw();
 *     canvas.text(title, 16, 16);
 * };
 * }</pre>
 */
@FunctionalInterface
public interface CgCanvasPainter {

    void paint(CgCanvas canvas, float width, float height);
}
