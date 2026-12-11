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
    public enum Kind { BLUR, OFFSET, FLOOD, MERGE, BLEND, COMPOSITE, MORPHOLOGY, MATRIX, DROP_SHADOW }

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

        public CgFilterGraph build() {
            if (nodes.isEmpty()) throw new IllegalStateException("a filter graph needs a node");
            return new CgFilterGraph(new ArrayList<>(nodes));
        }
    }
}
