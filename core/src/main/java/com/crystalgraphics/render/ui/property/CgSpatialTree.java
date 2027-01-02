package com.crystalgraphics.render.ui.property;

import javax.annotation.Nullable;
import com.crystalgraphics.render.ui.CgCanvasTables;
import com.crystalgraphics.render.graph.CgPropertyValues;

import org.joml.Matrix4fc;

import java.util.Arrays;

/**
 * A recording's spatial nodes: each a 2D affine from its own space into its parent's, so a draw recorded in a node's
 * space moves with it when the node's value changes at execution — a scroll, a window move — with nothing recorded
 * again. Node 0 is the recording's root: the space its raster passes are expressed in.
 *
 * <pre>{@code
 * CgSpatialTree tree = CgCanvasTables.of(recording).spatial();
 * int window = tree.add(0, placement, true);                  // movable: the compositor may move it
 * int scroller = tree.add(window, 0f, 32f, true);             // a translation under it
 * int rotated = tree.add(scroller, rotation, false);          // a static transform: batches with its domain
 * chunks.begin(rotated, clip, effect);                        // draws in rotated's own space
 * }</pre>
 *
 * <p>A node may stand on a <b>plane</b> in the world ({@link #addPlane}): its space is the plane's own 2D units, and
 * every node under it is on the same plane.</p>
 *
 * <ul>
 *   <li>A node is <b>movable</b> when its value may change after recording. Draws are reordered only among
 *       draws whose relative position cannot change, so a movable node starts a batching domain
 *       ({@link #domain}); a static one shares its parent's.</li>
 *   <li>An affine is {@code a b c d tx ty}: {@code x' = a x + c y + tx}, {@code y' = b x + d y + ty}.</li>
 *   <li>At most {@link #MAX_NODES}; one thread at a time, like the recording.</li>
 * </ul>
 */
public final class CgSpatialTree {

    /** Nodes a recording may have: a record packs one into 16 bits beside its effect node. */
    public static final int MAX_NODES = CgPropertyValues.MAX_NODES;

    private int count = 1;
    private int[] parents = new int[16];
    private float[] locals = new float[6 * 16];
    private boolean[] movable = new boolean[16];
    /** The plane each node is on, 1-based into {@link #planes}; 0 for the target's own. */
    private int[] planeOf = new int[16];
    private float[] planes = new float[9 * 4];
    private int planeCount;

    public CgSpatialTree() {
        locals[0] = 1f;
        locals[3] = 1f;
    }

    /** A node under {@code parent} with the 2D affine part of {@code local}. */
    public int add(int parent, Matrix4fc local, boolean movable) {
        return add(parent, local.m00(), local.m01(), local.m10(), local.m11(), local.m30(), local.m31(), movable);
    }

    /** A node under {@code parent}, translated by {@code (tx, ty)}. */
    public int add(int parent, float tx, float ty, boolean movable) {
        return add(parent, 1f, 0f, 0f, 1f, tx, ty, movable);
    }

    /** A node under {@code parent} with the affine {@code a b c d tx ty}. */
    public int add(int parent, float a, float b, float c, float d, float tx, float ty, boolean movable) {
        if (parent < 0 || parent >= count) throw new IllegalArgumentException("no spatial node " + parent);
        if (count == MAX_NODES) throw new IllegalStateException("a recording has at most " + MAX_NODES + " spatial nodes");
        if (count == parents.length) grow();
        int n = count++;
        parents[n] = parent;
        this.movable[n] = movable;
        planeOf[n] = planeOf[parent];
        int o = n * 6;
        locals[o] = a;
        locals[o + 1] = b;
        locals[o + 2] = c;
        locals[o + 3] = d;
        locals[o + 4] = tx;
        locals[o + 5] = ty;
        return n;
    }

    /**
     * A node on a plane of its own: a point {@code (x, y)} of it stands at {@code origin + x u + y v} in the space the
     * pass's camera sees. Movable, so nothing batches across planes.
     *
     * <pre>{@code
     * // 100 plane units a block, upright, facing +z
     * int sign = tree.addPlane(new Matrix4f().translation(x, y, z).scale(0.01f, -0.01f, 0.01f));
     * }</pre>
     */
    public int addPlane(Matrix4fc toWorld) {
        int n = add(0, 1f, 0f, 0f, 1f, 0f, 0f, true);
        if (planeCount * 9 == planes.length) planes = Arrays.copyOf(planes, planes.length * 2);
        int o = planeCount * 9;
        planes[o] = toWorld.m00();
        planes[o + 1] = toWorld.m01();
        planes[o + 2] = toWorld.m02();
        planes[o + 3] = toWorld.m10();
        planes[o + 4] = toWorld.m11();
        planes[o + 5] = toWorld.m12();
        planes[o + 6] = toWorld.m30();
        planes[o + 7] = toWorld.m31();
        planes[o + 8] = toWorld.m32();
        planeOf[n] = ++planeCount;
        return n;
    }

    /** The plane {@code node} is on, 1-based; 0 for the target's own. */
    public int plane(int node) {
        return planeOf[node];
    }

    public int planeCount() {
        return planeCount;
    }

    /** Component {@code i} of plane {@code plane}'s {@code u}, {@code v} and origin, nine floats; planes are 1-based. */
    public float planeValue(int plane, int i) {
        return planes[(plane - 1) * 9 + i];
    }

    /** Sets {@code node}'s affine in its parent's space: a movable node's value this frame. */
    public void set(int node, float a, float b, float c, float d, float tx, float ty) {
        if (node <= 0 || node >= count) throw new IllegalArgumentException("no spatial node " + node);
        int o = node * 6;
        locals[o] = a;
        locals[o + 1] = b;
        locals[o + 2] = c;
        locals[o + 3] = d;
        locals[o + 4] = tx;
        locals[o + 5] = ty;
    }

    public int count() {
        return count;
    }

    /** The node {@code node} is in; 0's is 0. */
    public int parent(int node) {
        return parents[node];
    }

    public boolean movable(int node) {
        return movable[node];
    }

    /** Component {@code i} of the node's local affine, {@code a b c d tx ty}. */
    public float local(int node, int i) {
        return locals[node * 6 + i];
    }

    /** The nearest movable node at or above {@code node}, 0 for none: the draws that may batch together. */
    public int domain(int node) {
        while (node != 0 && !movable[node]) node = parents[node];
        return node;
    }

    /**
     * {@code x0 y0 x1 y1}, in {@code node}'s space, as the box around them in its {@link #domain}'s space through the
     * recorded affines between: what batching compares draws of one domain by. Written to {@code out[0..3]}.
     */
    public void boundsInDomain(int node, float x0, float y0, float x1, float y1, float[] out) {
        out[0] = x0;
        out[1] = y0;
        out[2] = x1;
        out[3] = y1;
        for (; node != 0 && !movable[node]; node = parents[node]) map(locals, node * 6, out);
    }

    /**
     * {@code bounds} ({@code x0 y0 x1 y1}) in {@code node}'s space, replaced by the box around them in the root's,
     * through each node's affine as {@code values} change it (null: as recorded).
     */
    public void boundsInRoot(int node, float[] bounds, @Nullable CgPropertyValues values) {
        float[] affine = new float[6];
        for (; node != 0; node = parents[node]) {
            if (values != null) values.apply(node, locals, node * 6, affine, 0);
            else System.arraycopy(locals, node * 6, affine, 0, 6);
            map(affine, 0, bounds);
        }
    }

    private static void map(float[] affines, int o, float[] box) {
        float a = affines[o], b = affines[o + 1], c = affines[o + 2], d = affines[o + 3];
        float tx = affines[o + 4], ty = affines[o + 5];
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        for (int corner = 0; corner < 4; corner++) {
            float x = (corner & 1) == 0 ? box[0] : box[2];
            float y = (corner & 2) == 0 ? box[1] : box[3];
            float px = a * x + c * y + tx, py = b * x + d * y + ty;
            minX = Math.min(minX, px);
            minY = Math.min(minY, py);
            maxX = Math.max(maxX, px);
            maxY = Math.max(maxY, py);
        }
        box[0] = minX;
        box[1] = minY;
        box[2] = maxX;
        box[3] = maxY;
    }

    /** Makes this a copy of {@code other}: what a built frame keeps, so its recording can be reset at once. */
    public void copyFrom(CgSpatialTree other) {
        if (parents.length < other.count) {
            parents = new int[other.parents.length];
            locals = new float[other.locals.length];
            movable = new boolean[other.movable.length];
            planeOf = new int[other.planeOf.length];
        }
        if (planes.length < other.planeCount * 9) planes = new float[other.planes.length];
        System.arraycopy(other.planes, 0, planes, 0, other.planeCount * 9);
        planeCount = other.planeCount;
        System.arraycopy(other.planeOf, 0, planeOf, 0, other.count);
        System.arraycopy(other.parents, 0, parents, 0, other.count);
        System.arraycopy(other.locals, 0, locals, 0, other.count * 6);
        System.arraycopy(other.movable, 0, movable, 0, other.count);
        count = other.count;
    }

    /** Node 0 alone. */
    public void reset() {
        count = 1;
        planeCount = 0;
    }

    private void grow() {
        int n = parents.length * 2;
        parents = Arrays.copyOf(parents, n);
        locals = Arrays.copyOf(locals, n * 6);
        movable = Arrays.copyOf(movable, n);
        planeOf = Arrays.copyOf(planeOf, n);
    }
}
