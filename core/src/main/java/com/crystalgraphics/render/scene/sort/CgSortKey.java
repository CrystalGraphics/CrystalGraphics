package com.crystalgraphics.render.scene.sort;

import com.crystalgraphics.api.material.CgRenderQueue;

/**
 * The 64-bit key a mesh batch sorts by in its view ({@code CgViewVisibility} keys each once a frame): Filament's
 * {@code RenderPass} layout, with the depth bucket a log-quantised
 * distance so no far plane is needed. Its {@link CgSortLayer} outranks everything but the slot; a transparent draw then
 * sorts in Niagara's levels: its group (an effect) back to front, then within it by its own order and distance.
 *
 * <pre>
 * opaque       63    60 59    53 52     45 44          29 28          13 12        0
 *              | slot  | layer  | order   | material id  | depth bucket | mesh id   |
 * transparent  63    60 59    53 52          37 36 35     28 27       16 15          0
 *              | slot  | layer  | group bucket | s | order   | batch key | depth bucket |
 * </pre>
 *
 * <ul>
 *   <li>Slot: opaque 0, alpha test 1, transparent 2, from {@link CgRenderQueue}'s thresholds. Layer: a
 *       {@link CgSortLayer}'s rank. Order: 0 to 255, higher later, within the layer or the group. Batch key: 0 to
 *       4,095.</li>
 *   <li>s: 0 for a transparent draw writing depth, which draws before the rest of its group whatever its order: what
 *       blends over it then sees its depth, and what is behind it is hidden by it.</li>
 *   <li>Opaque groups by material, then front to back, then by mesh, so neighbours that can instance are adjacent.
 *       Transparent is back to front alone: blending needs the order more than the batching. A group draws whole,
 *       back to front among the other groups and draws of its layer, so a haze nearer than an effect bends all of it,
 *       and a group's own orders decide what of it its haze bends.</li>
 *   <li>Ids are 16-bit hashes. A collision costs a batch, never a wrong picture: batches merge on the real
 *       pipeline, snapshot and mesh.</li>
 * </ul>
 */
public final class CgSortKey {

    /** Bucket units per natural log of a block distance: 0 to 65,535 covers 0 to about 60,000 blocks. */
    private static final double BUCKETS_PER_LOG = 5950.0;

    private CgSortKey() {
    }

    public static long opaque(int queue, int layer, int order, int materialId, int meshId, float distance) {
        return head(queue, layer)
                | ((long) (order & 0xFF)) << 45
                | ((long) (materialId & 0xFFFF)) << 29
                | ((long) bucket(distance)) << 13
                | (meshId & 0x1FFF);
    }

    /**
     * A draw in a group at {@code groupDistance}, at {@code order} within it, then by {@code batchKey} (0 for most).
     * A draw in no group is its own: its distance in both places. One that writes depth goes first in its group.
     */
    public static long transparent(int queue, int layer, float groupDistance, boolean writesDepth, int order, int batchKey,
                            float distance) {
        return head(queue, layer)
                | ((long) (0xFFFF - bucket(groupDistance))) << 37
                | (writesDepth ? 0L : 1L << 36)
                | ((long) (order & 0xFF)) << 28
                | ((long) (batchKey & 0xFFF)) << 16
                | (0xFFFF - bucket(distance));
    }

    private static long head(int queue, int layer) {
        return ((long) (slot(queue) & 0xF)) << 60 | ((long) (layer & 0x7F)) << 53;
    }

    /** At most 3: a slot of 8 or more would set the sign bit, and the keys compare as signed longs. */
    public static int slot(int queue) {
        if (queue >= CgRenderQueue.OVERLAY_THRESHOLD) return 3;
        if (queue >= CgRenderQueue.TRANSPARENT_THRESHOLD) return 2;
        if (queue >= CgRenderQueue.ALPHA_TEST_THRESHOLD) return 1;
        return 0;
    }

    /** Nearer is smaller, and a block's difference near the eye outweighs one far away. */
    public static int bucket(float distance) {
        // log(1 + d), not log1p: log is the intrinsic one, and this runs for every sorted row
        return (int) Math.min(0xFFFF, Math.log(1.0 + Math.max(0f, distance)) * BUCKETS_PER_LOG);
    }
}
