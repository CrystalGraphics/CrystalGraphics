package com.crystalgraphics.text.color;

import com.crystalgraphics.harfbuzz.HBFont;
import com.crystalgraphics.harfbuzz.HBPaintList;
import com.crystalgraphics.render.ui.path.CgPathCoverage;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Draws a colour glyph's paint list ({@code COLR} version 1) into pixels, on any thread.
 *
 * <pre>{@code
 * byte[] rgba = new CgPaintRaster(font, width, height, scale, left, top).draw(font.paintGlyph(glyph, 0, argb, null));
 * }</pre>
 *
 * <p>{@code font} is sized in font units; {@code scale} is pixels a unit, and {@code left}/{@code top} the picture's
 * top-left from the glyph's origin in pixels, y up. The answer is RGBA8, straight alpha, rows top first.</p>
 *
 * <p>Gradients follow the OpenType {@code COLR} table, as Chromium draws them: stops are interpolated without
 * premultiplying, and a gradient with no span draws nothing where it would repeat. Compositing is W3C Compositing and
 * Blending.</p>
 *
 * <p>Colour-line normalisation and the linear gradient's anchors are ported from HarfBuzz's {@code hb-cairo-utils.cc}
 * ("Old MIT").</p>
 *
 * <p>Contours of one outline that abut and wind opposite ways leave a faint seam where they meet: a signed-area
 * rasteriser sums them. Fonts keep one direction.</p>
 */
final class CgPaintRaster {

    private final HBFont font;
    private final int width, height, pixels;
    private final CgPathCoverage path;

    /** Affine maps {xx, yx, xy, yy, dx, dy}: paint space to pixels, innermost last. */
    private final List<float[]> transforms = new ArrayList<>();
    private final List<Clip> clips = new ArrayList<>();
    /** Premultiplied RGBA, one per open group, bottom first. */
    private final List<float[]> layers = new ArrayList<>();
    private final List<float[]> spare = new ArrayList<>();

    /** A clip's coverage, and the pixels outside which it is 0. */
    private record Clip(float[] mask, int[] bounds) {
    }

    CgPaintRaster(HBFont font, int width, int height, float scale, float left, float top) {
        this.font = font;
        this.width = width;
        this.height = height;
        this.pixels = width * height;
        this.path = new CgPathCoverage(width, height);
        transforms.add(new float[] {scale, 0f, 0f, -scale, -left, top});
        layers.add(new float[pixels * 4]);
    }

    byte[] draw(HBPaintList paint) {
        int[] ops = paint.ops();
        for (int i = 0; i < ops.length; ) {
            switch (ops[i++]) {
                case HBPaintList.PUSH_TRANSFORM -> {
                    transforms.add(compose(top(transforms), floats(ops, i, 6)));
                    i += 6;
                }
                case HBPaintList.POP_TRANSFORM -> pop(transforms);
                case HBPaintList.PUSH_CLIP_GLYPH -> clipGlyph(ops[i++]);
                case HBPaintList.PUSH_CLIP_RECT -> {
                    clipRect(floats(ops, i, 4));
                    i += 4;
                }
                case HBPaintList.POP_CLIP -> spare.add(pop(clips).mask());
                case HBPaintList.SOLID -> {
                    fill(ops[i + 1]);
                    i += 2;
                }
                case HBPaintList.LINEAR -> i = linear(ops, i);
                case HBPaintList.RADIAL -> i = radial(ops, i);
                case HBPaintList.SWEEP -> i = sweep(ops, i);
                case HBPaintList.PUSH_GROUP -> layers.add(new float[pixels * 4]);
                case HBPaintList.POP_GROUP -> {
                    float[] source = pop(layers);
                    CgPaintBlend.composite(ops[i++], source, top(layers));
                }
                // A stored picture inside a paint list: not part of COLR, and strikes are drawn on their own path
                case HBPaintList.IMAGE -> i += 10;
                default -> throw new IllegalStateException("Unknown paint op " + ops[i - 1]);
            }
        }
        return straight(layers.get(0));
    }

    private static <T> T top(List<T> stack) {
        return stack.get(stack.size() - 1);
    }

    private static <T> T pop(List<T> stack) {
        return stack.remove(stack.size() - 1);
    }

    private static float[] floats(int[] ops, int at, int count) {
        float[] out = new float[count];
        for (int i = 0; i < count; i++) out[i] = Float.intBitsToFloat(ops[at + i]);
        return out;
    }

    /** {@code inner} then {@code outer}. */
    private static float[] compose(float[] outer, float[] inner) {
        return new float[] {
                outer[0] * inner[0] + outer[2] * inner[1], outer[1] * inner[0] + outer[3] * inner[1],
                outer[0] * inner[2] + outer[2] * inner[3], outer[1] * inner[2] + outer[3] * inner[3],
                outer[0] * inner[4] + outer[2] * inner[5] + outer[4], outer[1] * inner[4] + outer[3] * inner[5] + outer[5]};
    }

    private void clipGlyph(int glyph) {
        float[] m = top(transforms);
        float[] outline;
        // HarfBuzz is built without threads: the font's monitor, held for the call alone, so layout is not kept
        // waiting on a rasterising worker
        synchronized (font) {
            outline = font.drawGlyph(glyph);
        }
        for (int i = 0; i < outline.length; ) {
            int verb = (int) outline[i++];
            switch (verb) {
                case 0 -> {
                    path.moveTo(x(m, outline, i), y(m, outline, i));
                    i += 2;
                }
                case 1 -> {
                    path.lineTo(x(m, outline, i), y(m, outline, i));
                    i += 2;
                }
                case 2 -> {
                    path.quadTo(x(m, outline, i), y(m, outline, i), x(m, outline, i + 2), y(m, outline, i + 2));
                    i += 4;
                }
                case 3 -> {
                    path.cubicTo(x(m, outline, i), y(m, outline, i), x(m, outline, i + 2), y(m, outline, i + 2),
                            x(m, outline, i + 4), y(m, outline, i + 4));
                    i += 6;
                }
                default -> path.close();
            }
        }
        pushClip();
    }

    private void clipRect(float[] r) {
        float[] m = top(transforms);
        float[] corners = {r[0], r[1], r[2], r[1], r[2], r[3], r[0], r[3]};
        path.moveTo(x(m, corners, 0), y(m, corners, 0));
        for (int i = 2; i < 8; i += 2) path.lineTo(x(m, corners, i), y(m, corners, i));
        pushClip();
    }

    private static float x(float[] m, float[] points, int at) {
        return m[0] * points[at] + m[2] * points[at + 1] + m[4];
    }

    private static float y(float[] m, float[] points, int at) {
        return m[1] * points[at] + m[3] * points[at + 1] + m[5];
    }

    /** The path's coverage, within whatever already clips. */
    private void pushClip() {
        float[] mask = spare.isEmpty() ? new float[pixels] : pop(spare);
        int[] bounds = new int[4];
        path.resolve(mask, bounds, false);
        if (!clips.isEmpty()) {
            Clip outer = top(clips);
            for (int i = 0; i < pixels; i++) mask[i] *= outer.mask()[i];
            bounds[0] = Math.max(bounds[0], outer.bounds()[0]);
            bounds[1] = Math.max(bounds[1], outer.bounds()[1]);
            bounds[2] = Math.min(bounds[2], outer.bounds()[2]);
            bounds[3] = Math.min(bounds[3], outer.bounds()[3]);
        }
        clips.add(new Clip(mask, bounds));
    }

    /** Source-over of one pixel of {@code argb}, {@code coverage} of it. */
    private static void over(float[] layer, int pixel, int argb, float coverage) {
        float a = (argb >>> 24) / 255f * coverage;
        float keep = 1f - a;
        int at = pixel * 4;
        layer[at] = (argb >> 16 & 255) / 255f * a + layer[at] * keep;
        layer[at + 1] = (argb >> 8 & 255) / 255f * a + layer[at + 1] * keep;
        layer[at + 2] = (argb & 255) / 255f * a + layer[at + 2] * keep;
        layer[at + 3] = a + layer[at + 3] * keep;
    }

    /** The clip everything painted goes through; the whole picture where nothing clips. */
    private Clip clip() {
        if (!clips.isEmpty()) return top(clips);
        float[] mask = new float[pixels];
        Arrays.fill(mask, 1f);
        return new Clip(mask, new int[] {0, 0, width, height});
    }

    private void fill(int argb) {
        float[] layer = top(layers);
        Clip clip = clip();
        int[] b = clip.bounds();
        for (int row = b[1]; row < b[3]; row++) {
            for (int i = row * width + b[0], end = row * width + b[2]; i < end; i++) {
                float coverage = clip.mask()[i];
                if (coverage > 0f) over(layer, i, argb, coverage);
            }
        }
    }

    /** Where along the gradient a point of paint space is; NaN for a point it does not paint. */
    private interface Shade {
        float at(float x, float y);
    }

    private void fill(Shade shade, ColourLine line) {
        float[] m = top(transforms);
        float det = m[0] * m[3] - m[2] * m[1];
        if (det == 0f) return;
        float ixx = m[3] / det, iyx = -m[1] / det, ixy = -m[2] / det, iyy = m[0] / det;
        float[] layer = top(layers);
        Clip clip = clip();
        int[] b = clip.bounds();
        for (int row = b[1]; row < b[3]; row++) {
            for (int col = b[0]; col < b[2]; col++) {
                int i = row * width + col;
                float coverage = clip.mask()[i];
                if (!(coverage > 0f)) continue;
                float dx = col + 0.5f - m[4], dy = row + 0.5f - m[5];
                float t = shade.at(ixx * dx + ixy * dy, iyx * dx + iyy * dy);
                if (!Float.isNaN(t)) over(layer, i, line.at(t), coverage);
            }
        }
    }

    /** A colour line's stops in offset order, rescaled to run from 0 to 1; {@code min}/{@code max} where they ran. */
    private static final class ColourLine {
        final int extend;
        final float[] offsets;
        final int[] argb;
        final float min, max;
        final int next;

        ColourLine(int[] ops, int at) {
            extend = ops[at];
            int count = ops[at + 1];
            at += 2;
            float[] raw = new float[count];
            for (int i = 0; i < count; i++) raw[i] = Float.intBitsToFloat(ops[at + i * 3]);
            Integer[] sorted = new Integer[count];
            for (int i = 0; i < count; i++) sorted[i] = i;
            // Stable: two stops at one offset keep their order, which is the hard edge between them
            Arrays.sort(sorted, (a, b) -> Float.compare(raw[a], raw[b]));
            min = count == 0 ? 0f : raw[sorted[0]];
            max = count == 0 ? 0f : raw[sorted[count - 1]];
            offsets = new float[count];
            argb = new int[count];
            for (int i = 0; i < count; i++) {
                int from = sorted[i];
                offsets[i] = max > min ? (raw[from] - min) / (max - min) : 0f;
                argb[i] = ops[at + from * 3 + 2];
            }
            next = at + count * 3;
        }

        int at(float t) {
            int count = offsets.length;
            if (count == 0) return 0;
            if (extend == HBPaintList.EXTEND_REPEAT) {
                t -= (float) Math.floor(t);
            } else if (extend == HBPaintList.EXTEND_REFLECT) {
                t = Math.abs(t - 2f * (float) Math.floor(t * 0.5f + 0.5f));
            }
            if (t <= offsets[0]) return argb[0];
            for (int i = 1; i < count; i++) {
                if (t < offsets[i]) {
                    float span = offsets[i] - offsets[i - 1];
                    return mix(argb[i - 1], argb[i], span > 0f ? (t - offsets[i - 1]) / span : 1f);
                }
            }
            return argb[count - 1];
        }

        /** Between two colours, channel by channel without premultiplying, as Chromium draws COLR. */
        private static int mix(int a, int b, float t) {
            int out = 0;
            for (int shift = 24; shift >= 0; shift -= 8) {
                int from = a >>> shift & 255, to = b >>> shift & 255;
                out |= Math.round(from + (to - from) * t) << shift;
            }
            return out;
        }
    }

    /** x0 y0 x1 y1 x2 y2: along p0 to p1, constant parallel to p0 to p2. */
    private int linear(int[] ops, int at) {
        float[] p = floats(ops, at, 6);
        ColourLine line = new ColourLine(ops, at + 6);
        float x0 = p[0], y0 = p[1], x1 = p[2], y1 = p[3];
        float rx = p[4] - x0, ry = p[5] - y0, rr = rx * rx + ry * ry;
        if (rr > 1e-6f) {
            float k = (rx * (x1 - x0) + ry * (y1 - y0)) / rr;
            x1 -= k * rx;
            y1 -= k * ry;
        }
        float dx = x1 - x0, dy = y1 - y0;
        float ax = x0 + line.min * dx, ay = y0 + line.min * dy;
        float ux = (line.max - line.min) * dx, uy = (line.max - line.min) * dy;
        float uu = ux * ux + uy * uy;
        if (line.max <= line.min) {
            // Every stop at one offset: a hard edge there, and nothing where it would repeat
            float lengthSquared = dx * dx + dy * dy;
            float edge = line.min;
            if (lengthSquared > 0f && line.extend == HBPaintList.EXTEND_PAD) {
                fill((x, y) -> ((x - x0) * dx + (y - y0) * dy) / lengthSquared < edge ? -1f : 2f, line);
            }
        } else if (uu > 0f) {
            fill((x, y) -> ((x - ax) * ux + (y - ay) * uy) / uu, line);
        }
        return line.next;
    }

    /** x0 y0 r0 x1 y1 r1: circles from the first to the second. */
    private int radial(int[] ops, int at) {
        float[] p = floats(ops, at, 6);
        ColourLine line = new ColourLine(ops, at + 6);
        float span = line.max > line.min ? line.max - line.min : 1f;
        float cx = p[0] + line.min * (p[3] - p[0]), cy = p[1] + line.min * (p[4] - p[1]);
        float r0 = p[2] + line.min * (p[5] - p[2]);
        float dx = span * (p[3] - p[0]), dy = span * (p[4] - p[1]), dr = span * (p[5] - p[2]);
        float a = dx * dx + dy * dy - dr * dr;
        if (line.max <= line.min && line.extend != HBPaintList.EXTEND_PAD) return line.next;
        // Pad and the others alike reach past both ends, where the circle's radius is still positive
        fill((x, y) -> {
            float qx = x - cx, qy = y - cy;
            float b = qx * dx + qy * dy + r0 * dr;
            float c = qx * qx + qy * qy - r0 * r0;
            if (Math.abs(a) < 1e-4f) {
                if (b == 0f) return Float.NaN;
                float t = c / (2f * b);
                return r0 + t * dr >= 0f ? t : Float.NaN;
            }
            float under = b * b - a * c;
            if (under < 0f) return Float.NaN;
            float root = (float) Math.sqrt(under);
            float t1 = (b + root) / a, t2 = (b - root) / a;
            float big = Math.max(t1, t2), small = Math.min(t1, t2);
            if (r0 + big * dr >= 0f) return big;
            return r0 + small * dr >= 0f ? small : Float.NaN;
        }, line);
        return line.next;
    }

    /** x y start end, in radians anticlockwise from the positive x axis. */
    private int sweep(int[] ops, int at) {
        float[] p = floats(ops, at, 4);
        ColourLine line = new ColourLine(ops, at + 4);
        float from = p[2] + line.min * (p[3] - p[2]);
        float to = line.max > line.min ? p[2] + line.max * (p[3] - p[2]) : from;
        float turn = to - from;
        if (turn == 0f && line.extend != HBPaintList.EXTEND_PAD) return line.next;
        fill((x, y) -> {
            float angle = (float) Math.atan2(y - p[1], x - p[0]);
            if (angle < 0f) angle += (float) (Math.PI * 2);
            if (turn == 0f) return angle < from ? -1f : 2f;
            return (angle - from) / turn;
        }, line);
        return line.next;
    }

    private byte[] straight(float[] layer) {
        byte[] out = new byte[pixels * 4];
        for (int i = 0; i < pixels; i++) {
            float a = layer[i * 4 + 3];
            if (a <= 0f) continue;
            for (int c = 0; c < 3; c++) out[i * 4 + c] = (byte) Math.round(Math.min(1f, layer[i * 4 + c] / a) * 255f);
            out[i * 4 + 3] = (byte) Math.round(Math.min(1f, a) * 255f);
        }
        return out;
    }
}
