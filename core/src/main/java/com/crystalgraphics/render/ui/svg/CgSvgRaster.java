package com.crystalgraphics.render.ui.svg;

import com.crystalgraphics.render.ui.path.CgPathCoverage;

import java.util.List;

/**
 * A resolved SVG scene drawn into pixels on the CPU, on any thread: a colour font's {@code SVG} glyphs.
 *
 * <pre>{@code
 * CgSvgScene scene = CgSvgResolver.resolve(CgSvgScanner.scan(svg), 24, "glyph42");
 * byte[] rgba = CgSvgRaster.draw(scene, new CgSvgTransform(s, 0, 0, s, -left, top), width, height, 0xFF000000);
 * }</pre>
 *
 * <p>RGBA8, straight alpha, rows top first. Drop shadows are not drawn.</p>
 */
public final class CgSvgRaster {

    /** Segments per quarter turn of a round join or cap. */
    private static final int ROUND_STEPS = 12;

    private final int width, height;
    private final CgPathCoverage path;
    private final float[] coverage, layer;
    private final int[] bounds = new int[4];
    private final CgSvgTransform toPixels;
    private final int currentColor;

    private CgSvgRaster(CgSvgTransform toPixels, int width, int height, int currentColor) {
        this.width = width;
        this.height = height;
        this.path = new CgPathCoverage(width, height);
        this.coverage = new float[width * height];
        this.layer = new float[width * height * 4];
        this.toPixels = toPixels;
        this.currentColor = currentColor;
    }

    /** {@code scene} through {@code toPixels}; {@code currentColor} paints what asks for it. */
    public static byte[] draw(CgSvgScene scene, CgSvgTransform toPixels, int width, int height, int currentColor) {
        CgSvgRaster raster = new CgSvgRaster(toPixels, width, height, currentColor);
        for (CgSvgScene.Node node : scene.nodes()) raster.node(node);
        return raster.straight();
    }

    private void node(CgSvgScene.Node node) {
        if (node.fill() != null) {
            trace(node.contours());
            paint(node.fill().paint(), node.fill().evenOdd());
        }
        CgSvgScene.Stroke stroke = node.stroke();
        if (stroke != null) {
            trace(CgSvgStroker.outline(node.contours(), stroke.halfWidth(), stroke.cap(), ROUND_STEPS));
            paint(stroke.paint(), false);
        }
    }

    private void trace(List<CgSvgPath.Polyline> contours) {
        for (CgSvgPath.Polyline contour : contours) {
            boolean first = true;
            for (float[] point : contour.points()) {
                float x = toPixels.applyX(point[0], point[1]), y = toPixels.applyY(point[0], point[1]);
                if (first) path.moveTo(x, y);
                else path.lineTo(x, y);
                first = false;
            }
            path.close();
        }
    }

    private void paint(CgSvgScene.Paint paint, boolean evenOdd) {
        path.resolve(coverage, bounds, evenOdd);
        CgSvgScene.Gradient gradient = paint instanceof CgSvgScene.Gradient g ? g : null;
        int solid = paint.currentColor() ? currentColor
                : paint instanceof CgSvgScene.Solid s ? s.argb() : 0;
        // Pixel to the ramp's own space
        CgSvgTransform inverse = gradient == null ? null : invert(gradient.transform().then(toPixels));
        if (gradient != null && inverse == null) return;
        for (int row = bounds[1]; row < bounds[3]; row++) {
            for (int col = bounds[0]; col < bounds[2]; col++) {
                int i = row * width + col;
                float covered = coverage[i];
                if (!(covered > 0f)) continue;
                int argb = solid;
                if (gradient != null) {
                    float px = col + 0.5f, py = row + 0.5f;
                    argb = gradient.gradient().colourAt(gradient.gradient()
                            .parameterAt(inverse.applyX(px, py), inverse.applyY(px, py), null));
                    covered *= gradient.alpha();
                }
                float a = (argb >>> 24) / 255f * covered, keep = 1f - a;
                int at = i * 4;
                layer[at] = (argb >> 16 & 255) / 255f * a + layer[at] * keep;
                layer[at + 1] = (argb >> 8 & 255) / 255f * a + layer[at + 1] * keep;
                layer[at + 2] = (argb & 255) / 255f * a + layer[at + 2] * keep;
                layer[at + 3] = a + layer[at + 3] * keep;
            }
        }
    }

    private static CgSvgTransform invert(CgSvgTransform t) {
        float det = t.a() * t.d() - t.b() * t.c();
        if (Math.abs(det) < 1e-12f) return null;
        float a = t.d() / det, b = -t.b() / det, c = -t.c() / det, d = t.a() / det;
        return new CgSvgTransform(a, b, c, d, -(a * t.e() + c * t.f()), -(b * t.e() + d * t.f()));
    }

    private byte[] straight() {
        byte[] out = new byte[width * height * 4];
        for (int i = 0; i < width * height; i++) {
            float a = layer[i * 4 + 3];
            if (a <= 0f) continue;
            for (int c = 0; c < 3; c++) out[i * 4 + c] = (byte) Math.round(Math.min(1f, layer[i * 4 + c] / a) * 255f);
            out[i * 4 + 3] = (byte) Math.round(Math.min(1f, a) * 255f);
        }
        return out;
    }
}
