package com.crystalgraphics.render.ui.effect;

import com.crystalgraphics.api.paint.effect.CgBevel;
import com.crystalgraphics.api.paint.effect.CgEffect;
import com.crystalgraphics.api.paint.effect.CgContour;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import com.crystalgraphics.api.paint.effect.CgEffectPaint;
import com.crystalgraphics.api.paint.gradient.CgGradient;
import com.crystalgraphics.image.CgImage;

/**
 * What a glyph or picture quad carries for a gradient or picture paint: the step record it names, and how its corners
 * map onto what the paint spans ({@code CgQuadRecord.PAINT_RECT} and {@code PAINT_ASPECT}). Shared by text and picture
 * effects; {@code Effect.primitive} is the reader.
 *
 * <pre>{@code
 * int step = CgEffectPaintQuads.gradient(paint);
 * CgEffectPaintQuads.map(paint, boxX, boxY, boxW, boxH, quadX, quadY, quadW, quadH, out);   // out[0..4]
 * q[at + CgQuadRecord.STEP] = step;
 * for (int i = 0; i < 4; i++) q[at + CgQuadRecord.PAINT_RECT + i] = out[i];
 * q[at + CgQuadRecord.PAINT_ASPECT] = out[4];
 * }</pre>
 *
 * <ul>
 *   <li>A gradient along a line (linear, reflected, two points) maps to t = a + b*u + c*v over the quad; any other, and
 *       a stretched picture, to the quad's rect in fractions of the box; a tiled picture to its rect in units.</li>
 *   <li>Over the distance from the edge nothing is mapped: the shader reads the field.</li>
 * </ul>
 */
public final class CgEffectPaintQuads {

    private static final Map<CgEffectPaint, Integer> STEPS = new HashMap<>();
    private static final Map<ImageStep, Integer> IMAGE_STEPS = new HashMap<>();
    private static final float[] RECORD = new float[CgEffectSteps.FLOATS];

    private CgEffectPaintQuads() {
    }

    private static final Map<Falloff, Integer> FALLOFFS = new HashMap<>();

    private record Falloff(int paint, CgContour contour, boolean smooth, float noise, boolean ends, float range,
                           float jitter, int flags) {
    }

    /**
     * The step record for {@code step}'s quads: {@code paint}, its paint's record or 0, with its contour and noise
     * where it has either.
     *
     * <pre>{@code
     * int record = CgEffectPaintQuads.falloff(0, step);   // 0 still, for a plain coloured step
     * }</pre>
     */
    public static synchronized int falloff(int paint, CgEffect.Step step) {
        if (step.bevel() != null) return bevel(paint, step);
        int flags = (step.precise() ? 1 : 0) | (step.fromCentre() ? 2 : 0) | (step.knockout() ? 4 : 0);
        if (step.contour() == null && step.noise() <= 0f && step.range() == 1f && step.jitter() <= 0f && flags == 0) {
            return paint;
        }
        // An outer one still ends where its falloff ends; an inner one's curve says what its middle is
        Falloff key = new Falloff(paint, step.contour(), step.contourSmooth(), step.noise(), !step.inset(), step.range(),
                step.jitter(), flags);
        Integer record = FALLOFFS.get(key);
        if (record == null) {
            CgEffectSteps.read(paint, RECORD);
            RECORD[CgEffectSteps.FALLOFF] = key.contour() == null ? 0f : CgEffectRamps.row(key.contour());
            RECORD[CgEffectSteps.FALLOFF + 1] = key.noise();
            RECORD[CgEffectSteps.FALLOFF + 2] = key.smooth() ? 1f : 0f;
            RECORD[CgEffectSteps.FALLOFF + 3] = key.ends() ? 1f : 0f;
            // A shadow's second vec4, which a bevel's light uses: (range, jitter, 1 precise + 2 centre + 4 knockout)
            RECORD[CgEffectSteps.LIGHT] = key.range();
            RECORD[CgEffectSteps.LIGHT + 1] = key.jitter();
            RECORD[CgEffectSteps.LIGHT + 2] = key.flags();
            record = CgEffectSteps.add(RECORD);
            FALLOFFS.put(key, record);
        }
        return record;
    }

    private static final Map<Bevel, Integer> BEVELS = new HashMap<>();

    private record Bevel(int paint, CgBevel bevel, float angle, float altitude) {
    }

    private static int bevel(int paint, CgEffect.Step step) {
        Bevel key = new Bevel(paint, step.bevel(), step.lightAngle(), step.lightAltitude());
        Integer record = BEVELS.get(key);
        if (record == null) {
            CgBevel bevel = key.bevel();
            CgEffectSteps.read(paint, RECORD);
            double angle = Math.toRadians(key.angle()), altitude = Math.toRadians(key.altitude());
            RECORD[CgEffectSteps.LIGHT] = (float) (Math.cos(angle) * Math.cos(altitude));
            RECORD[CgEffectSteps.LIGHT + 1] = (float) (-Math.sin(angle) * Math.cos(altitude));
            RECORD[CgEffectSteps.LIGHT + 2] = (float) Math.sin(altitude);
            RECORD[CgEffectSteps.LIGHT + 3] = bevel.up() ? bevel.depth() : -bevel.depth();
            RECORD[CgEffectSteps.BEVEL] = bevel.style().ordinal();
            RECORD[CgEffectSteps.BEVEL + 1] = bevel.smooth() ? 1f : 0f;
            RECORD[CgEffectSteps.BEVEL + 2] = bevel.gloss() == null ? 0f : CgEffectRamps.row(bevel.gloss());
            RECORD[CgEffectSteps.BEVEL + 3] = bevel.profile() == null ? 0f : CgEffectRamps.row(bevel.profile());
            record = CgEffectSteps.add(RECORD);
            BEVELS.put(key, record);
        }
        return record;
    }

    /** A picture paint's record depends on the file's size, known once its header is read. */
    private record ImageStep(CgEffectPaint paint, int width, int height, boolean premultiplied) {
    }

    /** The step record of gradient {@code paint}, made the first time. */
    public static synchronized int gradient(CgEffectPaint paint) {
        Integer step = STEPS.get(paint);
        if (step == null) {
            Arrays.fill(RECORD, 0f);
            CgGradient g = paint.gradient();
            RECORD[CgEffectSteps.PAINT] = paint.space() == CgEffectPaint.Space.DISTANCE
                    ? CgEffectSteps.PAINT_DISTANCE : CgEffectSteps.PAINT_GRADIENT;
            RECORD[CgEffectSteps.PAINT + 1] = CgEffectRamps.row(g);
            RECORD[CgEffectSteps.PAINT + 2] = g.shape().ordinal();
            RECORD[CgEffectSteps.PAINT + 3] = g.spread().ordinal();
            for (int i = 0; i < 4; i++) RECORD[CgEffectSteps.GEOMETRY + i] = g.geometry(i);
            RECORD[CgEffectSteps.EXTRA] = g.position(0);
            RECORD[CgEffectSteps.EXTRA + 1] = g.position(g.stopCount() - 1);
            RECORD[CgEffectSteps.EXTRA + 2] = g.dithered() ? 1f : 0f;
            RECORD[CgEffectSteps.EXTRA + 3] = 0f;
            step = CgEffectSteps.add(RECORD);
            STEPS.put(paint, step);
        }
        return step;
    }

    /** The step record of picture {@code paint} for {@code image}'s size, made the first time. */
    public static synchronized int image(CgEffectPaint paint, CgImage image) {
        return image(paint, image.width(), image.height(), false);
    }

    /**
     * The step record of picture {@code paint} for a file of {@code width x height}, whose texels are premultiplied or
     * not: a vector tile's are ({@code CgVectorTiles}).
     */
    public static synchronized int image(CgEffectPaint paint, int width, int height, boolean premultiplied) {
        ImageStep key = new ImageStep(paint, width, height, premultiplied);
        Integer step = IMAGE_STEPS.get(key);
        if (step == null) {
            Arrays.fill(RECORD, 0f);
            CgEffectPaint.Tile tile = paint.tile();
            RECORD[CgEffectSteps.PAINT] = CgEffectSteps.PAINT_IMAGE;
            RECORD[CgEffectSteps.PAINT + 1] = tile == null ? 0f : 1f;
            RECORD[CgEffectSteps.PAINT + 2] = key.premultiplied() ? 1f : 0f;
            RECORD[CgEffectSteps.PAINT + 3] = 0f;
            RECORD[CgEffectSteps.GEOMETRY] = tile == null ? 1f : Math.max(1, key.width()) * tile.scale();
            RECORD[CgEffectSteps.GEOMETRY + 1] = tile == null ? 1f : Math.max(1, key.height()) * tile.scale();
            RECORD[CgEffectSteps.GEOMETRY + 2] = tile == null ? 0f : (float) Math.toRadians(tile.angle());
            RECORD[CgEffectSteps.GEOMETRY + 3] = 0f;
            RECORD[CgEffectSteps.EXTRA] = tile == null ? 0f : tile.phaseX();
            RECORD[CgEffectSteps.EXTRA + 1] = tile == null ? 0f : tile.phaseY();
            RECORD[CgEffectSteps.EXTRA + 2] = 0f;
            RECORD[CgEffectSteps.EXTRA + 3] = 0f;
            step = CgEffectSteps.add(RECORD);
            IMAGE_STEPS.put(key, step);
        }
        return step;
    }

    /**
     * Writes into {@code out} the quad's {@code PAINT_RECT} (0 to 3) and {@code PAINT_ASPECT} (4) for {@code paint}
     * spanning the box, in the same units as the quad. For a picture fixed to the canvas, pass the box (0, 0, any, any)
     * and the quad where it lands on the canvas.
     */
    public static void map(CgEffectPaint paint, float bx, float by, float bw, float bh,
                           float qx, float qy, float qw, float qh, float[] out) {
        bw = Math.max(bw, 1e-6f);
        bh = Math.max(bh, 1e-6f);
        out[4] = bw / bh;
        if (paint.kind() == CgEffectPaint.Kind.IMAGE && paint.tile() != null) {
            out[0] = qx - bx;
            out[1] = qy - by;
            out[2] = qw;
            out[3] = qh;
            return;
        }
        CgGradient g = paint.gradient();
        if (g != null && paint.space() != CgEffectPaint.Space.DISTANCE) {
            switch (g.shape()) {
                case LINEAR, REFLECTED -> {
                    // CSS's gradient line: 0 up, clockwise; t is 0 at the nearest corner, 1 at the farthest
                    double radians = Math.toRadians(g.geometry(0));
                    float dx = (float) Math.sin(radians), dy = (float) -Math.cos(radians);
                    float min = Math.min(0f, bw * dx) + Math.min(0f, bh * dy);
                    float range = Math.max(Math.abs(bw * dx) + Math.abs(bh * dy), 1e-6f);
                    out[0] = ((qx - bx) * dx + (qy - by) * dy - min) / range;
                    out[1] = qw * dx / range;
                    out[2] = qh * dy / range;
                    out[3] = 0f;
                    return;
                }
                case TWO_POINT -> {
                    float x0 = g.geometry(0) * bw, y0 = g.geometry(1) * bh;
                    float dx = g.geometry(2) * bw - x0, dy = g.geometry(3) * bh - y0;
                    float length = Math.max(dx * dx + dy * dy, 1e-8f);
                    out[0] = ((qx - bx - x0) * dx + (qy - by - y0) * dy) / length;
                    out[1] = qw * dx / length;
                    out[2] = qh * dy / length;
                    out[3] = 0f;
                    return;
                }
                default -> {
                }
            }
        }
        out[0] = (qx - bx) / bw;
        out[1] = (qy - by) / bh;
        out[2] = qw / bw;
        out[3] = qh / bh;
    }

    /** Forgets every record and ramp: the context is going. */
    public static synchronized void releaseAll() {
        STEPS.clear();
        IMAGE_STEPS.clear();
        FALLOFFS.clear();
        BEVELS.clear();
        CgEffectRamps.releaseAll();
        CgEffectSteps.releaseAll();
    }
}
