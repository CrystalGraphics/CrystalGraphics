package com.crystalgraphics.svg.style;

import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.paint.CgPaint;

/**
 * One layer of a {@code mask-image}, laid: {@code paint} drawn over the tile {@code x, y, width, height} in the node's
 * units, and again every {@code stepX} and {@code stepY} where those are not 0.
 *
 * <pre>{@code
 * // A dot every 20 units across one row
 * new SvgMaskLayer(dot, 0, 0, 20, 20, 20, 0, CgBlendMode.PREMULTIPLIED);
 * }</pre>
 *
 * {@code composite} is how it meets the layers under it: {@code mask-composite}.
 */
public record SvgMaskLayer(CgPaint paint, float x, float y, float width, float height, float stepX, float stepY,
                           CgBlendMode composite) {
}
