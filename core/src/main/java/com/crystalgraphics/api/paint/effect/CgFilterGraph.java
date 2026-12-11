package com.crystalgraphics.api.paint.effect;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import com.crystalgraphics.api.material.CgBlendMode;

/**
 * A filter as a graph: nodes that read the picture or an earlier node's result, as SVG's {@code <filter>} does with
 * {@code in}, {@code in2} and {@code result}. A value: built once with {@link #builder()}, shared, compared by value.
 * {@link CgFilter#graph} runs it as one step of a filter chain.
 *
 * <pre>{@code
 * CgFilterGraph.Builder g = CgFilterGraph.builder();
 * int shadow = g.blur(CgFilterGraph.SOURCE_ALPHA, 4f, 4f);
 * shadow = g.offset(shadow, 3f, 3f);
 * shadow = g.composite(g.flood(0xAA000000), shadow, CgFilterGraph.Operator.IN);     // the shadow, tinted
 * g.merge(shadow, CgFilterGraph.SOURCE_GRAPHIC);                                      // the shadow, then the picture
 * CgFilter filter = CgFilter.graph(g.build());
 * }</pre>
 *
 * <ul>
 *   <li>A node names its inputs by {@link #SOURCE_GRAPHIC}, {@link #SOURCE_ALPHA} or the number a builder call
 *       returned for an earlier node. The last node added is the result.</li>
 *   <li>Lengths are the layer's units, as a blur's are, and turn and scale with the canvas's transform.</li>
 *   <li>Colours and pictures are premultiplied, as a layer's are; a flood's colour is straight {@code 0xAARRGGBB}.</li>
 *   <li>{@link Builder#morphology} works on the alpha: its result is that alpha as white.</li>
 * </ul>
 */
public final class CgFilterGraph {

    /** The picture the filter is applied to. */
    public static final int SOURCE_GRAPHIC = -1;
    /** The picture's alpha alone, its colour black. */
    public static final int SOURCE_ALPHA = -2;

    /** {@code feComposite}'s operators besides {@code arithmetic}. */
    public enum Operator { OVER, IN, OUT, ATOP, XOR, LIGHTER }

    /** What a node does. */
    public enum Kind {
        BLUR, OFFSET, FLOOD, MERGE, BLEND, COMPOSITE, MORPHOLOGY, MATRIX, DROP_SHADOW,
        /** The shader primitives, whose {@link Node#values()} are the {@link #SHADER_VALUES} numbers the shader reads. */
        TURBULENCE, CONVOLVE, DISPLACE, TRANSFER, ARITHMETIC, LIGHT
    }

    /** The numbers a shader primitive carries: five vec4 of parameters, then eight of kernel or table. */
    public static final int SHADER_VALUES = 52;

    /** One colour channel's {@code feComponentTransfer} function. */
    public enum TransferType { IDENTITY, TABLE, DISCRETE, LINEAR, GAMMA }

    /**
     * One channel's function: {@code table} for {@link TransferType#TABLE} and {@code DISCRETE} (at most 8 values; more
     * are resampled), {@code a}, {@code b}, {@code c} for linear (slope, intercept) and gamma (amplitude, exponent, offset).
     */
    public record Transfer(TransferType type, float[] table, float a, float b, float c) {
        public static final Transfer IDENTITY = new Transfer(TransferType.IDENTITY, new float[0], 0f, 0f, 0f);
    }

    /** A lighting primitive's light source. */
    public enum LightType { DISTANT, POINT, SPOT }

    /**
     * One node: its kind, inputs (earlier results or the sources), numbers and colour.
     *
     * @param inputs the picture or results it reads, in order
     * @param values blur's sigmas, an offset, a morphology's radii (negative erodes), a matrix's twenty, a shadow's
     *               offset, sigmas and spread
     * @param color  a flood's or a shadow's colour
     * @param blend  a blend node's mode, a composite node's operator ordinal
     */
    public record Node(Kind kind, int[] inputs, float[] values, int color, CgBlendMode blend, int operator) {

        @Override
        public boolean equals(Object o) {
            return o instanceof Node n && kind == n.kind && Arrays.equals(inputs, n.inputs) && Arrays.equals(values, n.values)
                    && color == n.color && blend == n.blend && operator == n.operator;
        }

        @Override
        public int hashCode() {
            return Objects.hash(kind, Arrays.hashCode(inputs), Arrays.hashCode(values), color, blend, operator);
        }
    }

    private final List<Node> nodes;

    private CgFilterGraph(List<Node> nodes) {
        this.nodes = Collections.unmodifiableList(nodes);
    }

    public static Builder builder() {
        return new Builder();
    }

    /** The nodes in the order they run. */
    public List<Node> nodes() {
        return nodes;
    }

    /**
     * How far the graph can put the picture past its rect, in device pixels left, top, right and bottom: every blur's
     * three sigmas and every offset's distance, added, which holds for any way the nodes join.
     */
    public void reach(float a, float b, float c, float d, float[] out) {
        float left = 0f, top = 0f, right = 0f, bottom = 0f;
        for (Node n : nodes) {
            float[] v = n.values;
            switch (n.kind) {
                case BLUR, DROP_SHADOW -> {
                    int at = n.kind == Kind.BLUR ? 0 : 2;
                    float x = 3f * (float) Math.hypot(a * v[at], c * v[at + 1]), y = 3f * (float) Math.hypot(b * v[at], d * v[at + 1]);
                    float dx = n.kind == Kind.DROP_SHADOW ? a * v[0] + c * v[1] : 0f, dy = n.kind == Kind.DROP_SHADOW ? b * v[0] + d * v[1] : 0f;
                    left += x + Math.max(0f, -dx);
                    top += y + Math.max(0f, -dy);
                    right += x + Math.max(0f, dx);
                    bottom += y + Math.max(0f, dy);
                }
                case OFFSET -> {
                    float dx = a * v[0] + c * v[1], dy = b * v[0] + d * v[1];
                    left += Math.max(0f, -dx);
                    top += Math.max(0f, -dy);
                    right += Math.max(0f, dx);
                    bottom += Math.max(0f, dy);
                }
                case DISPLACE -> {
                    float x = Math.abs(v[0]) * 0.5f * (float) Math.hypot(a, c), y = Math.abs(v[0]) * 0.5f * (float) Math.hypot(b, d);
                    left += x;
                    top += y;
                    right += x;
                    bottom += y;
                }
                case MORPHOLOGY -> {
                    float x = Math.max(0f, v[0]) * (float) Math.hypot(a, c), y = Math.max(0f, v[1]) * (float) Math.hypot(b, d);
                    left += x;
                    top += y;
                    right += x;
                    bottom += y;
                }
                default -> {
                }
            }
        }
        out[0] = left;
        out[1] = top;
        out[2] = right;
        out[3] = bottom;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CgFilterGraph g && nodes.equals(g.nodes);
    }

    @Override
    public int hashCode() {
        return nodes.hashCode();
    }

    /** Adds nodes; each call answers the number a later node reads it by. */
    public static final class Builder {
        private final List<Node> nodes = new ArrayList<>();

        private int add(Node node) {
            nodes.add(node);
            return nodes.size() - 1;
        }

        private void check(int... inputs) {
            for (int i : inputs) {
                if (i < SOURCE_ALPHA || i >= nodes.size()) throw new IllegalArgumentException("no input " + i + " yet");
            }
        }

        /** A Gaussian blur, sigmas across and down. */
        public int blur(int in, float sigmaX, float sigmaY) {
            check(in);
            if (!(sigmaX >= 0f) || !(sigmaY >= 0f)) throw new IllegalArgumentException("a blur's sigmas are not negative");
            return add(new Node(Kind.BLUR, new int[] {in}, new float[] {sigmaX, sigmaY}, 0, null, 0));
        }

        /** The input moved by {@code (dx, dy)}. */
        public int offset(int in, float dx, float dy) {
            check(in);
            return add(new Node(Kind.OFFSET, new int[] {in}, new float[] {dx, dy}, 0, null, 0));
        }

        /** The whole picture filled with {@code argb} (straight). */
        public int flood(int argb) {
            return add(new Node(Kind.FLOOD, new int[0], new float[0], argb, null, 0));
        }

        /** The inputs drawn over one another, the first at the bottom. */
        public int merge(int... inputs) {
            check(inputs);
            return add(new Node(Kind.MERGE, inputs.clone(), new float[0], 0, null, 0));
        }

        /** {@code top} blended onto {@code bottom} by {@code mode}: {@code PREMULTIPLIED} is normal. */
        public int blend(int top, int bottom, CgBlendMode mode) {
            check(top, bottom);
            return add(new Node(Kind.BLEND, new int[] {top, bottom}, new float[0], 0, Objects.requireNonNull(mode, "mode"), 0));
        }

        /** Porter-Duff of {@code a} with {@code b}: {@code a} over, in, out or atop {@code b}, xor, or both added. */
        public int composite(int a, int b, Operator operator) {
            check(a, b);
            return add(new Node(Kind.COMPOSITE, new int[] {a, b}, new float[0], 0, null, operator.ordinal()));
        }

        /** The alpha grown by an ellipse of radii (texels in the layer's units), or eroded where negative. */
        public int morphology(int in, float radiusX, float radiusY) {
            check(in);
            return add(new Node(Kind.MORPHOLOGY, new int[] {in}, new float[] {radiusX, radiusY}, 0, null, 0));
        }

        /** A 4x5 colour matrix, row-major, as {@link CgFilter#matrix}. */
        public int matrix(int in, float[] matrix4x5) {
            check(in);
            if (matrix4x5.length != 20) throw new IllegalArgumentException("a colour matrix is 20 values");
            return add(new Node(Kind.MATRIX, new int[] {in}, matrix4x5.clone(), 0, null, 0));
        }

        /** The input with a shadow under it, as {@link CgFilter#dropShadow(float, float, float, float, float, int)}. */
        public int dropShadow(int in, float dx, float dy, float sigmaX, float sigmaY, float spread, int argb) {
            check(in);
            return add(new Node(Kind.DROP_SHADOW, new int[] {in}, new float[] {dx, dy, sigmaX, sigmaY, 0f, spread}, argb, null, 0));
        }

        private static float[] shaderValues() {
            return new float[SHADER_VALUES];
        }

        /** {@code feTurbulence}: noise by base frequency (per unit) and octaves; no input. */
        public int turbulence(float frequencyX, float frequencyY, int octaves, float seed, boolean fractalNoise) {
            float[] v = shaderValues();
            v[0] = frequencyX;
            v[1] = frequencyY;
            v[2] = Math.max(0, Math.min(8, octaves));
            v[3] = fractalNoise ? 1f : 0f;
            v[4] = seed;
            return add(new Node(Kind.TURBULENCE, new int[0], v, 0, null, 0));
        }

        /**
         * {@code feConvolveMatrix}: a kernel of {@code orderX * orderY} (at most 5 by 5, row-major) over the input's
         * texels. {@code edgeMode}: 0 duplicate, 1 wrap, 2 none.
         */
        public int convolve(int in, int orderX, int orderY, float[] kernel, float divisor, float bias, int targetX,
                            int targetY, int edgeMode, boolean preserveAlpha) {
            check(in);
            if (orderX < 1 || orderY < 1 || orderX > 5 || orderY > 5 || kernel.length != orderX * orderY) {
                throw new IllegalArgumentException("a convolution kernel is 1x1 to 5x5, one value to a cell");
            }
            float[] v = shaderValues();
            v[0] = orderX;
            v[1] = orderY;
            v[2] = divisor == 0f ? 1f : divisor;
            v[3] = bias;
            v[4] = targetX;
            v[5] = targetY;
            v[6] = edgeMode;
            v[7] = preserveAlpha ? 1f : 0f;
            System.arraycopy(kernel, 0, v, 20, kernel.length);
            return add(new Node(Kind.CONVOLVE, new int[] {in}, v, 0, null, 0));
        }

        /** {@code feDisplacementMap}: {@code in} moved by {@code scale} units by two channels (0 r, 1 g, 2 b, 3 a) of {@code map}. */
        public int displace(int in, int map, float scale, int xChannel, int yChannel) {
            check(in, map);
            float[] v = shaderValues();
            v[0] = scale;
            v[1] = xChannel;
            v[2] = yChannel;
            return add(new Node(Kind.DISPLACE, new int[] {in, map}, v, 0, null, 0));
        }

        /** {@code feComponentTransfer}: a function for each of red, green, blue and alpha. */
        public int transfer(int in, Transfer red, Transfer green, Transfer blue, Transfer alpha) {
            check(in);
            float[] v = shaderValues();
            Transfer[] all = {red, green, blue, alpha};
            for (int ch = 0; ch < 4; ch++) {
                Transfer t = all[ch];
                v[ch] = t.type().ordinal();
                float[] table = t.table();
                int n = Math.min(8, table.length);
                v[4 + ch] = n;
                for (int k = 0; k < n; k++) {
                    // A longer table is sampled down to eight values
                    v[20 + ch * 8 + k] = table.length <= 8 ? table[k] : table[Math.round(k * (table.length - 1) / (float) (n - 1))];
                }
                v[8 + ch * 3] = t.a();
                v[8 + ch * 3 + 1] = t.b();
                v[8 + ch * 3 + 2] = t.c();
            }
            return add(new Node(Kind.TRANSFER, new int[] {in}, v, 0, null, 0));
        }

        /** {@code feComposite} arithmetic: {@code k1*a*b + k2*a + k3*b + k4}, premultiplied and clamped. */
        public int arithmetic(int a, int b, float k1, float k2, float k3, float k4) {
            check(a, b);
            float[] v = shaderValues();
            v[0] = k1;
            v[1] = k2;
            v[2] = k3;
            v[3] = k4;
            return add(new Node(Kind.ARITHMETIC, new int[] {a, b}, v, 0, null, 0));
        }

        /**
         * {@code feDiffuseLighting} or {@code feSpecularLighting} of the input's alpha as a height. {@code light} is, for
         * a distant light, azimuth and elevation in degrees; a point light, x y z; a spot light, x y z then
         * pointsAtX pointsAtY pointsAtZ, its exponent and its cone's angle in degrees (negative: none).
         */
        public int light(int in, boolean specular, float constant, float specularExponent, float surfaceScale, int rgb,
                         LightType type, float... light) {
            check(in);
            int need = type == LightType.DISTANT ? 2 : type == LightType.POINT ? 3 : 8;
            if (light.length != need) throw new IllegalArgumentException(type + " takes " + need + " numbers");
            float[] v = shaderValues();
            v[0] = specular ? 1f : 0f;
            v[1] = constant;
            v[2] = specularExponent;
            v[3] = surfaceScale;
            v[4] = type.ordinal();
            v[8] = (rgb >> 16 & 0xFF) / 255f;
            v[9] = (rgb >> 8 & 0xFF) / 255f;
            v[10] = (rgb & 0xFF) / 255f;
            if (type == LightType.DISTANT) {
                v[12] = (float) Math.toRadians(light[0]);
                v[13] = (float) Math.toRadians(light[1]);
            } else {
                System.arraycopy(light, 0, v, 12, 3);
                if (type == LightType.SPOT) {
                    System.arraycopy(light, 3, v, 16, 3);
                    v[20] = light[6];
                    v[21] = light[7] < 0f ? -1f : (float) Math.cos(Math.toRadians(light[7]));
                }
            }
            return add(new Node(Kind.LIGHT, new int[] {in}, v, 0, null, 0));
        }

        public CgFilterGraph build() {
            if (nodes.isEmpty()) throw new IllegalStateException("a filter graph needs a node");
            return new CgFilterGraph(new ArrayList<>(nodes));
        }
    }
}
