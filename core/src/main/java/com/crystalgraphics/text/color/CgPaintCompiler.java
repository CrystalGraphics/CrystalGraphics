package com.crystalgraphics.text.color;

import com.crystalgraphics.harfbuzz.HBFont;
import com.crystalgraphics.harfbuzz.HBPaintList;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A {@code COLR} version 1 paint list as a {@link CgPaintProgram}, on any thread.
 *
 * <pre>{@code
 * CgPaintProgram program = new CgPaintCompiler(font, width, height, scale, left, top)
 *         .compile(font.paintGlyph(glyph, 0, argb, null));
 * }</pre>
 *
 * <p>{@code font} is sized in font units; {@code scale} is pixels a unit, and {@code left}/{@code top} the picture's
 * top-left from the glyph's origin in pixels, y up.</p>
 *
 * <p>Gradients follow the OpenType {@code COLR} table, as Chromium draws them: stops are interpolated without
 * premultiplying, and a gradient with no span draws nothing where it would repeat. Colour-line normalisation and the
 * linear gradient's anchors are ported from HarfBuzz's {@code hb-cairo-utils.cc} ("Old MIT").</p>
 */
final class CgPaintCompiler {

    private final HBFont font;
    private final CgPaintProgram.Builder out;
    /** Affine maps {xx, yx, xy, yy, dx, dy}: paint space to pixels, innermost last. */
    private final List<float[]> transforms = new ArrayList<>();

    CgPaintCompiler(HBFont font, int width, int height, float scale, float left, float top) {
        this.font = font;
        this.out = new CgPaintProgram.Builder(width, height);
        transforms.add(new float[] {scale, 0f, 0f, -scale, -left, top});
    }

    @Nullable
    CgPaintProgram compile(HBPaintList paint) {
        int[] ops = paint.ops();
        for (int i = 0; i < ops.length; ) {
            switch (ops[i++]) {
                case HBPaintList.PUSH_TRANSFORM -> {
                    transforms.add(compose(top(), floats(ops, i, 6)));
                    i += 6;
                }
                case HBPaintList.POP_TRANSFORM -> transforms.remove(transforms.size() - 1);
                case HBPaintList.PUSH_CLIP_GLYPH -> clipGlyph(ops[i++]);
                case HBPaintList.PUSH_CLIP_RECT -> {
                    clipRect(floats(ops, i, 4));
                    i += 4;
                }
                case HBPaintList.POP_CLIP -> out.popClip();
                case HBPaintList.SOLID -> {
                    out.solid(ops[i + 1]);
                    i += 2;
                }
                case HBPaintList.LINEAR -> i = linear(ops, i);
                case HBPaintList.RADIAL -> i = radial(ops, i);
                case HBPaintList.SWEEP -> i = sweep(ops, i);
                case HBPaintList.PUSH_GROUP -> out.pushGroup();
                case HBPaintList.POP_GROUP -> out.popGroup(ops[i++]);
                // A stored picture inside a paint list: not part of COLR, and strikes are drawn on their own path
                case HBPaintList.IMAGE -> i += 10;
                default -> throw new IllegalStateException("Unknown paint op " + ops[i - 1]);
            }
        }
        return out.build();
    }

    private float[] top() {
        return transforms.get(transforms.size() - 1);
    }

    private static float[] floats(int[] ops, int at, int count) {
        float[] values = new float[count];
        for (int i = 0; i < count; i++) values[i] = Float.intBitsToFloat(ops[at + i]);
        return values;
    }

    /** {@code inner} then {@code outer}. */
    private static float[] compose(float[] outer, float[] inner) {
        return new float[] {
                outer[0] * inner[0] + outer[2] * inner[1], outer[1] * inner[0] + outer[3] * inner[1],
                outer[0] * inner[2] + outer[2] * inner[3], outer[1] * inner[2] + outer[3] * inner[3],
                outer[0] * inner[4] + outer[2] * inner[5] + outer[4], outer[1] * inner[4] + outer[3] * inner[5] + outer[5]};
    }

    private void clipGlyph(int glyph) {
        float[] m = top();
        float[] outline;
        // HarfBuzz is built without threads: the font's monitor, held for the call alone, so layout is not kept
        // waiting on a compiling worker
        synchronized (font) {
            outline = font.drawGlyph(glyph);
        }
        for (int i = 0; i < outline.length; ) {
            int verb = (int) outline[i++];
            switch (verb) {
                case 0 -> {
                    out.moveTo(x(m, outline, i), y(m, outline, i));
                    i += 2;
                }
                case 1 -> {
                    out.lineTo(x(m, outline, i), y(m, outline, i));
                    i += 2;
                }
                case 2 -> {
                    out.quadTo(x(m, outline, i), y(m, outline, i), x(m, outline, i + 2), y(m, outline, i + 2));
                    i += 4;
                }
                case 3 -> {
                    out.cubicTo(x(m, outline, i), y(m, outline, i), x(m, outline, i + 2), y(m, outline, i + 2),
                            x(m, outline, i + 4), y(m, outline, i + 4));
                    i += 6;
                }
                default -> out.close();
            }
        }
        out.pushClip(false);
    }

    private void clipRect(float[] r) {
        float[] m = top();
        float[] corners = {r[0], r[1], r[2], r[1], r[2], r[3], r[0], r[3]};
        out.moveTo(x(m, corners, 0), y(m, corners, 0));
        for (int i = 2; i < 8; i += 2) out.lineTo(x(m, corners, i), y(m, corners, i));
        out.pushClip(false);
    }

    private static float x(float[] m, float[] points, int at) {
        return m[0] * points[at] + m[2] * points[at + 1] + m[4];
    }

    private static float y(float[] m, float[] points, int at) {
        return m[1] * points[at] + m[3] * points[at + 1] + m[5];
    }

    /** A colour line's stops in offset order, rescaled to run from 0 to 1; {@code min}/{@code max} where they ran. */
    private static final class ColourLine {
        final int extend;
        final float[] offsets;
        final float[][] colours;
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
            colours = new float[count][];
            for (int i = 0; i < count; i++) {
                int from = sorted[i];
                offsets[i] = max > min ? (raw[from] - min) / (max - min) : 0f;
                colours[i] = rgba(ops[at + from * 3 + 2]);
            }
            next = at + count * 3;
        }
    }

    static float[] rgba(int argb) {
        return new float[] {(argb >> 16 & 255) / 255f, (argb >> 8 & 255) / 255f, (argb & 255) / 255f,
                (argb >>> 24) / 255f};
    }

    /** Pixels to the paint's own space; null where the transform flattens it, which paints nothing. */
    @Nullable
    private float[] inverse() {
        float[] m = top();
        float det = m[0] * m[3] - m[2] * m[1];
        if (det == 0f) return null;
        return new float[] {m[3] / det, -m[1] / det, -m[2] / det, m[0] / det, m[4], m[5]};
    }

    private void gradient(int kind, ColourLine line, float... args) {
        float[] inverse = inverse();
        if (inverse == null || line.offsets.length == 0) return;
        out.gradient(kind, line.extend, inverse, args, line.offsets, line.colours);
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
        float ux = (line.max - line.min) * dx, uy = (line.max - line.min) * dy;
        if (line.max <= line.min) {
            // Every stop at one offset: a hard edge there, and nothing where it would repeat
            if (dx * dx + dy * dy > 0f && line.extend == HBPaintList.EXTEND_PAD) {
                gradient(CgPaintProgram.EDGE, line, x0, y0, dx, dy, line.min);
            }
        } else if (ux * ux + uy * uy > 0f) {
            gradient(CgPaintProgram.LINEAR, line, x0 + line.min * dx, y0 + line.min * dy, ux, uy);
        }
        return line.next;
    }

    /** x0 y0 r0 x1 y1 r1: circles from the first to the second. */
    private int radial(int[] ops, int at) {
        float[] p = floats(ops, at, 6);
        ColourLine line = new ColourLine(ops, at + 6);
        if (line.max <= line.min && line.extend != HBPaintList.EXTEND_PAD) return line.next;
        float span = line.max > line.min ? line.max - line.min : 1f;
        gradient(CgPaintProgram.RADIAL, line,
                p[0] + line.min * (p[3] - p[0]), p[1] + line.min * (p[4] - p[1]), p[2] + line.min * (p[5] - p[2]),
                span * (p[3] - p[0]), span * (p[4] - p[1]), span * (p[5] - p[2]));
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
        gradient(CgPaintProgram.SWEEP, line, p[0], p[1], from, turn);
        return line.next;
    }
}
