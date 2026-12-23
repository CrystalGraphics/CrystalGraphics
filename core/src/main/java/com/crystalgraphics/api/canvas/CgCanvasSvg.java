package com.crystalgraphics.api.canvas;

import com.crystalgraphics.svg.SvgPictureEngine;
import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.api.paint.brush.CgBrush;
import com.crystalgraphics.api.paint.brush.CgFit;
import com.crystalgraphics.render.ui.path.CgPathCache;
import com.crystalgraphics.svg.render.SvgPainter;
import com.crystalgraphics.svg.SvgPicture;

/**
 * A canvas's SVG brushes: the picture's shapes drawn through the canvas as any path is, so small ones come from the path
 * cache's atlas of exact-area coverage and larger ones are rasterised for the frame. Placed as the brush says (fitted
 * and centred, or stretched), with the origin on the pixel grid where the transform allows, so an icon is sharp.
 */
final class CgCanvasSvg {

    private final CgCanvas canvas;
    /** How deep pictures nest, a picture that shows itself included. */
    private static final int MAX_DEPTH = 8;

    /** A painter for each depth a picture is drawn at, since one may hold another in an {@code <image>}. */
    private final SvgPainter[] painters = new SvgPainter[MAX_DEPTH];
    private int depth;

    CgCanvasSvg(CgCanvas canvas) {
        this.canvas = canvas;
    }

    /** An SVG brush over a rect, fitted as the brush says, tinted by {@code tint}. */
    void draw(CgBrush brush, float x, float y, float w, float h, int tint) {
        CgCanvas cv = canvas;
        SvgPicture doc = brush.svg();
        // A path not readable draws nothing, as a texture not yet loaded does
        if (doc == null) return;
        float dw = doc.width(), dh = doc.height();
        if (doc.isEmpty() || !(dw > 0f && dh > 0f && w > 0f && h > 0f) || cv.opacity <= 0f) return;
        if (depth == MAX_DEPTH) return;
        SvgPainter painter = painters[depth];
        if (painter == null) painter = painters[depth] = new SvgPainter(cv);
        float sx = w / dw, sy = h / dh, ox = x, oy = y;
        if (brush.fit() == CgFit.CONTAIN) {
            sx = sy = Math.min(sx, sy);
            ox = x + (w - dw * sx) * 0.5f;
            oy = y + (h - dh * sy) * 0.5f;
        }
        float a = cv.a, b = cv.b, c = cv.c, d = cv.d;
        float da = a * sx, dd = d * sy;
        float devicePx = Math.max(dw * (float) Math.hypot(a * sx, b * sx), dh * (float) Math.hypot(c * sy, d * sy));
        if (cv.snap && b == 0f && c == 0f && da > 0f && dd > 0f && devicePx <= CgPathCache.MAX_PX) {
            // Onto the pixel grid: the picture's origin moves to a whole device pixel
            float dtx = a * ox + cv.tx, dty = d * oy + cv.ty;
            ox += (Math.round(dtx) - dtx) / a;
            oy += (Math.round(dty) - dty) / d;
        }
        // A flat brush's stroke width is the canvas's units
        float stroke = brush.flat() && brush.strokeWidth() > 0f ? brush.strokeWidth() : 0f;
        cv.save();
        boolean subpixel = cv.subpixelPaths;
        cv.subpixelPaths = true;
        depth++;
        try {
            cv.translate(ox - doc.minX() * sx, oy - doc.minY() * sy);
            cv.scale(sx, sy);
            if (doc.outgrows()) cv.clip(doc.minX(), doc.minY(), dw, dh);
            SvgPictureEngine.Live live = doc.live();
            SvgDocument shown = doc.document();
            if (live != null) {
                shown = live.frame(w, h);
                if (doc.animates()) cv.live();
            }
            painter.document(shown).colors(brush.color(), brush.flat(), tint, stroke)
                    .paintUnits(dw, dh, sx, sy);
        } finally {
            depth--;
            cv.subpixelPaths = subpixel;
            cv.restore();
        }
    }
}
