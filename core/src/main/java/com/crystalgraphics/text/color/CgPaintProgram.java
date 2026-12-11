package com.crystalgraphics.text.color;

/**
 * A colour glyph's painting at one size, as data the GPU runs for each pixel: outlines flattened into line segments,
 * and the clips, fills and groups over them. {@link CgPaintKernel} draws it.
 *
 * <pre>{@code
 * CgPaintProgram.Builder out = new CgPaintProgram.Builder(width, height);
 * out.moveTo(1, 1);  out.lineTo(9, 1);  out.quadTo(9, 9, 1, 9);  out.pushClip(false);   // pixels, y down
 * out.solid(0xFFFF0000);
 * out.popClip();
 * CgPaintProgram program = out.build();       // null: it nests deeper than the kernel's stacks
 * }</pre>
 *
 * <p>The words are laid out for {@code shaders/ui/color_glyph.compute}: change both together.</p>
 */
public final class CgPaintProgram {

    /** The kernel's stacks and loops. */
    static final int MAX_CLIPS = 16, MAX_GROUPS = 8, MAX_OPS = 8192, MAX_BAND_SEGMENTS = 8192;
    /** Rows a band of segments covers. */
    private static final int BAND = 8;

    static final int OP_CLIP = 0, OP_POP_CLIP = 1, OP_SOLID = 2, OP_GRADIENT = 3, OP_PUSH_GROUP = 4, OP_POP_GROUP = 5;
    /** How a gradient places a point on its line; its arguments are in {@link Builder#gradient}. */
    static final int LINEAR = 0, EDGE = 1, RADIAL = 2, SWEEP = 3, CIRCLE = 4;

    static final int OP_WORDS = 16, SEGMENT_WORDS = 4, BAND_WORDS = 4, STOP_WORDS = 8;

    final int width, height, opCount;
    final int[] ops, segments, bands, stops;

    private CgPaintProgram(int width, int height, int opCount, int[] ops, int[] segments, int[] bands, int[] stops) {
        this.width = width;
        this.height = height;
        this.opCount = opCount;
        this.ops = ops;
        this.segments = segments;
        this.bands = bands;
        this.stops = stops;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    /** Words in all, for a frame's upload budget. */
    public int words() {
        return ops.length + segments.length + bands.length + stops.length;
    }

    private static final class Words {
        int[] data = new int[64];
        int size;

        void add(int word) {
            if (size == data.length) data = java.util.Arrays.copyOf(data, size * 2);
            data[size++] = word;
        }

        void add(float value) {
            add(Float.floatToRawIntBits(value));
        }

        int[] trimmed() {
            return java.util.Arrays.copyOf(data, size);
        }
    }

    /** Collects a painting in paint order. A path is built with {@code moveTo} and the rest, then {@link #pushClip}. */
    public static final class Builder {

        /** How far a flattened curve may stray from the curve, in pixels. */
        private static final float TOLERANCE = 0.1f;

        private final int width, height;
        private final Words ops = new Words(), segments = new Words(), bands = new Words(), stops = new Words();
        private int opCount, clips, groups;
        private boolean tooDeep;

        private float[] path = new float[256];
        private int pathSize;
        private float startX, startY, x, y;
        private boolean open;
        private float minX, minY, maxX, maxY;

        public Builder(int width, int height) {
            this.width = width;
            this.height = height;
            empty();
        }

        public void moveTo(float toX, float toY) {
            close();
            startX = x = toX;
            startY = y = toY;
            open = true;
            reach(toX, toY);
        }

        public void lineTo(float toX, float toY) {
            reach(toX, toY);
            if (Math.abs(y - toY) > 1e-6f) {
                if (pathSize + 4 > path.length) path = java.util.Arrays.copyOf(path, path.length * 2);
                path[pathSize++] = x;
                path[pathSize++] = y;
                path[pathSize++] = toX;
                path[pathSize++] = toY;
            }
            x = toX;
            y = toY;
        }

        public void quadTo(float cx, float cy, float toX, float toY) {
            float dx = x - 2f * cx + toX, dy = y - 2f * cy + toY;
            int n = Math.max(1, (int) Math.ceil(Math.sqrt(Math.sqrt(dx * dx + dy * dy) / (4f * TOLERANCE))));
            float fromX = x, fromY = y;
            for (int i = 1; i <= n; i++) {
                float t = i / (float) n, u = 1f - t;
                lineTo(u * u * fromX + 2f * u * t * cx + t * t * toX, u * u * fromY + 2f * u * t * cy + t * t * toY);
            }
        }

        public void cubicTo(float ax, float ay, float bx, float by, float toX, float toY) {
            float d1x = x - 2f * ax + bx, d1y = y - 2f * ay + by;
            float d2x = ax - 2f * bx + toX, d2y = ay - 2f * by + toY;
            double most = Math.max(Math.hypot(d1x, d1y), Math.hypot(d2x, d2y));
            int n = Math.max(1, (int) Math.ceil(Math.sqrt(3.0 * most / (4.0 * TOLERANCE))));
            float fromX = x, fromY = y;
            for (int i = 1; i <= n; i++) {
                float t = i / (float) n, u = 1f - t;
                float a = u * u * u, b = 3f * u * u * t, c = 3f * u * t * t, d = t * t * t;
                lineTo(a * fromX + b * ax + c * bx + d * toX, a * fromY + b * ay + c * by + d * toY);
            }
        }

        public void close() {
            if (open && (x != startX || y != startY)) lineTo(startX, startY);
        }

        private void empty() {
            pathSize = 0;
            open = false;
            minX = minY = Float.POSITIVE_INFINITY;
            maxX = maxY = Float.NEGATIVE_INFINITY;
        }

        private void reach(float toX, float toY) {
            minX = Math.min(minX, toX);
            minY = Math.min(minY, toY);
            maxX = Math.max(maxX, toX);
            maxY = Math.max(maxY, toY);
        }

        private static int within(float at, int most) {
            return (int) Math.max(0f, Math.min(most, at));
        }

        /** Clips what follows to the path built since the last clip, within whatever already clips. */
        public void pushClip(boolean evenOdd) {
            close();
            int x0 = within((float) Math.floor(minX), width), y0 = within((float) Math.floor(minY), height);
            int x1 = within((float) Math.ceil(maxX), width), y1 = within((float) Math.ceil(maxY), height);
            if (x1 <= x0 || y1 <= y0) x0 = y0 = x1 = y1 = 0;
            int firstBand = bands.size / BAND_WORDS;
            int count = (y1 - y0 + BAND - 1) / BAND;
            for (int band = 0; band < count; band++) {
                float top = y0 + band * BAND, bottom = Math.min(y1, top + BAND);
                int first = segments.size / SEGMENT_WORDS;
                for (int i = 0; i < pathSize; i += 4) {
                    if (Math.max(path[i + 1], path[i + 3]) <= top || Math.min(path[i + 1], path[i + 3]) >= bottom) continue;
                    for (int k = 0; k < 4; k++) segments.add(path[i + k]);
                }
                int inBand = segments.size / SEGMENT_WORDS - first;
                if (inBand > MAX_BAND_SEGMENTS) tooDeep = true;
                bands.add(first);
                bands.add(inBand);
                bands.add(0);
                bands.add(0);
            }
            if (++clips > MAX_CLIPS) tooDeep = true;
            op(OP_CLIP, firstBand, count, evenOdd ? 1 : 0);
            for (int i = 0; i < 4; i++) ops.add(0f);
            ops.add((float) x0);
            ops.add((float) y0);
            ops.add((float) x1);
            ops.add((float) y1);
            for (int i = 0; i < 4; i++) ops.add(0f);
            empty();
        }

        public void popClip() {
            clips--;
            op(OP_POP_CLIP, 0, 0, 0);
            pad();
        }

        public void solid(int argb) {
            op(OP_SOLID, argb, 0, 0);
            pad();
        }

        /**
         * A gradient fill. {@code inverse} is {xx, yx, xy, yy, dx, dy}, pixels to paint space as its inverse and the
         * translation taken off first. Stops are straight RGBA, offsets ascending. By {@code kind}, {@code args} are:
         * {@code LINEAR} origin and axis; {@code EDGE} origin, direction and the offset of the edge; {@code RADIAL} the
         * first circle's centre and radius, then the change to the second; {@code SWEEP} centre, start angle and turn;
         * {@code CIRCLE} centre and radius.
         */
        void gradient(int kind, int extend, float[] inverse, float[] args, float[] offsets, float[][] colours) {
            int first = stops.size / STOP_WORDS;
            for (int i = 0; i < offsets.length; i++) {
                for (int c = 0; c < 4; c++) stops.add(colours[i][c]);
                stops.add(offsets[i]);
                for (int c = 0; c < 3; c++) stops.add(0f);
            }
            op(OP_GRADIENT, kind | extend << 8, first, offsets.length);
            for (int i = 0; i < 4; i++) ops.add(inverse[i]);
            ops.add(inverse[4]);
            ops.add(inverse[5]);
            for (int i = 0; i < 6; i++) ops.add(i < args.length ? args[i] : 0f);
        }

        public void pushGroup() {
            if (++groups > MAX_GROUPS) tooDeep = true;
            op(OP_PUSH_GROUP, 0, 0, 0);
            pad();
        }

        /** Composites the group onto what is under it, by {@code hb_paint_composite_mode_t}. */
        public void popGroup(int mode) {
            groups--;
            op(OP_POP_GROUP, mode, 0, 0);
            pad();
        }

        private void op(int type, int a, int b, int c) {
            opCount++;
            ops.add(type);
            ops.add(a);
            ops.add(b);
            ops.add(c);
        }

        private void pad() {
            for (int i = 4; i < OP_WORDS; i++) ops.add(0);
        }

        /** The program, or null where it nests or crosses more than the kernel holds. */
        public CgPaintProgram build() {
            if (tooDeep || opCount > MAX_OPS) return null;
            return new CgPaintProgram(width, height, opCount, ops.trimmed(), segments.trimmed(), bands.trimmed(),
                    stops.trimmed());
        }
    }
}
