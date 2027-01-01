package com.crystalgraphics.render.ui.property;

import com.crystalgraphics.render.ui.CgCanvasTables;
import com.crystalgraphics.api.buffer.CgBufferLayout;
import com.crystalgraphics.gpu.resource.CgBufferLifetime;
import com.crystalgraphics.gpu.resource.CgFrameRing;
import com.crystalgraphics.gpu.resource.CgShaderBuffer;
import com.crystalgraphics.gpu.resource.CgShaderBufferRegistry;
import com.crystalgraphics.gpu.staging.CgBufferWriter;
import org.joml.Matrix4f;

import java.util.Arrays;
import com.crystalgraphics.render.shader.CgBindingModel;

/**
 * The frame's rounded clips, as a table a fragment shader reads: a quad, curve or glyph names an entry and is drawn
 * only inside it, antialiased, with no offscreen layer. What a rounded {@code overflow: hidden} costs is one table
 * row, where a mask layer costs two targets, a clear each, a multiply and a composite.
 *
 * <p>An entry is a rounded box in its own space -- a rect with per-corner elliptical radii (top-left, top-right,
 * bottom-right, bottom-left), less an optional border band -- together with the pose that put that space on screen,
 * so a rotated, skewed or scaled box clips exactly. An entry may name a parent; a draw is clipped by the whole
 * chain, up to {@link #MAX_DEPTH} entries deep.</p>
 *
 * <pre>{@code
 * CgClipTree clips = CgCanvasTables.of(recording).clips();   // one per recording: its chunks name its entries
 *
 * // A 200x120 box under `pose`, 8px corners, a 1px border cut away.
 * int panel = clips.add(0, pose, targetHeight, 0, 0, 200, 120, EIGHTS, EIGHTS, ONES);
 * canvas.quad(material).at(x, y).size(w, h).clip(panel).color(argb).submit();
 *
 * // A card inside it, clipped by both.
 * int card = clips.add(panel, cardPose, targetHeight, 0, 0, 80, 40, FOURS, FOURS, null);
 *
 * // A viewport under spatial node `scroll`, its pose in the node's space: it moves with the node.
 * int view = clips.add(0, scroll, poseInNode, 0f, 0, 0, 300, 200, FOURS, FOURS, null);
 *
 * // A square clip at whole pixels, as a scissor cuts: no batch break, and nested rects become one entry.
 * int list = clips.addPixelRect(panel, 0, 10, 40, 210, 340, targetHeight);
 * }</pre>
 *
 * <p>A ui material is clipped by its primitive, which binds the table ({@code EngineBuffers { quad clip }}); a primitive
 * of one's own reads it:</p>
 *
 * <pre>{@code
 * float clip = CG_CLIP_QUAD_COVERAGE;       // 0 outside the item's clip, 1 inside
 * }</pre>
 *
 * <p>Easy to get wrong:</p>
 * <ul>
 *   <li>An entry belongs to its table, and a table to its recording: an index means nothing in another recording,
 *       and nothing once the recording is reset.</li>
 *   <li>{@code pose} maps the box's space to the bound target's pixels, top-down, and {@code targetHeight} is that
 *       target's height. A draw into another target (an offscreen layer) names no entry; the clip applies when
 *       that target is composited back. An entry under a spatial node maps into the node's space instead, and the
 *       palette places it.</li>
 *   <li>{@link #add} answers -1 when the chain would pass {@link #MAX_DEPTH} or the pose collapses the box: clip
 *       that one with a layer.</li>
 *   <li>A material that does not multiply by the coverage draws past the corners, silently.</li>
 *   <li>Filled on the recording's thread with no GL; uploaded and bound by the executor per raster pass. Entry 0 is
 *       "no clip" and is never read.</li>
 * </ul>
 */
public final class CgClipTree {

    /** The macro a shader's GLSL reads an entry through; the {@code clip} engine buffer declares it. */
    public static final String MACRO_NAME = "CLIP_DATA";
    /** Where its shaders read it, and where a draw names one of its own. */
    public static final CgBindingModel.Slot SLOT = CgBindingModel.token("clip");

    /** How many entries one draw can be clipped by. {@code clip.glsl}'s {@code CG_CLIP_MAX_DEPTH} must agree. */
    public static final int MAX_DEPTH = 4;

    private static final CgBufferLayout FORMAT = CgBufferLayout.builder("ClipEntry", CgBufferLayout.MemoryLayout.STD430)
            .vec4("toLocal0").vec4("toLocal1")
            .vec4("outer").vec4("outerRx").vec4("outerRy")
            .vec4("inner").vec4("innerRx").vec4("innerRy")
            .vec4("space")
            .build();

    private static final int FLOATS = 36;
    /** The floats one entry takes in {@link #read}, and where in them its parent and node are. */
    public static final int ENTRY_FLOATS = FLOATS, PARENT_FLOAT = 3, NODE_FLOAT = 32;

    /** A UI shape's reconstruction width for an edge off the pixel grid (the canvas box's); 1 on it. */
    /** The target height an entry was made for: in `space`, beside its node. */
    private static final int HEIGHT_FLOAT = 33;
    private static final float ROTATED_RAMP = 1.5f;

    /** Lazy, like the quad renderer's: its storage is made only once a context has initialised. */
    private static CgShaderBuffer buffer;
    /** The table the buffer holds now, as of which version and frame: what lets a pass skip the upload. */
    private static CgClipTree uploaded;
    private static int uploadedVersion = -1;
    private static long uploadedFrame = -1;

    private float[] entries = new float[FLOATS * 16];
    private int[] parents = new int[16];
    private int[] depths = new int[16];
    private int count = 1;
    private int version;

    private final float[] innerRx = new float[4], innerRy = new float[4];

    /** The table's buffer: the {@code clip} engine buffer. */
    public static CgShaderBuffer buffer() {
        if (buffer == null) {
            buffer = CgShaderBufferRegistry.get()
                    .getOrCreateInternal("CgClipTree", FORMAT, SLOT, CgBufferLifetime.FRAME);
        }
        return buffer;
    }

    /**
     * Adds an entry for this frame. The quad and vector renderers upload the table when they next flush, so every
     * draw submitted after this call can name it.
     *
     * @param parent       the entry this one is inside, 0 for none
     * @param pose         the box's space to the bound target's pixels, top-down; only its 2D affine part is read
     * @param targetHeight the bound target's height in pixels
     * @param rx           horizontal corner radii in the box's space: top-left, top-right, bottom-right, bottom-left
     * @param ry           vertical corner radii, same order
     * @param border       the band cut from the edge, left, top, right, bottom, as a mask with a transparent border
     *                     reveals; null for none
     * @return the entry, or -1 when the chain would pass {@link #MAX_DEPTH} or the pose collapses the box
     */
    public int add(int parent, Matrix4f pose, float targetHeight, float x0, float y0, float x1, float y1,
                   float[] rx, float[] ry, float[] border) {
        return add(parent, 0, pose, targetHeight, x0, y0, x1, y1, rx, ry, border);
    }

    /**
     * As {@link #add(int, Matrix4f, float, float, float, float, float, float[], float[], float[])}, for a box under
     * spatial node {@code node}: {@code pose} maps the box's space into the node's, and the entry moves with the node.
     * Node 0 is the target's own space, top-down, {@code targetHeight} tall; any other ignores the height.
     */
    public int add(int parent, int node, Matrix4f pose, float targetHeight, float x0, float y0, float x1, float y1,
                   float[] rx, float[] ry, float[] border) {
        int depth = (parent > 0 ? depths[parent] : 0) + 1;
        float a = pose.m00(), b = pose.m10(), c = pose.m01(), d = pose.m11();
        float det = a * d - b * c;
        if (depth > MAX_DEPTH || Math.abs(det) < 1e-12f) return -1;
        if (count == parents.length) {
            entries = Arrays.copyOf(entries, entries.length * 2);
            parents = Arrays.copyOf(parents, parents.length * 2);
            depths = Arrays.copyOf(depths, depths.length * 2);
        }
        int o = count * FLOATS;
        float tx = pose.m30(), ty = pose.m31();
        if (node == 0) {
            // gl_FragCoord to the box's space: y flipped to the target's top-down rows, then the pose inverted.
            float e = targetHeight - ty;
            entries[o] = d / det;
            entries[o + 1] = b / det;
            entries[o + 2] = (-d * tx - b * e) / det;
            entries[o + 4] = -c / det;
            entries[o + 5] = -a / det;
            entries[o + 6] = (c * tx + a * e) / det;
        } else {
            // The node's space to the box's: the pose inverted. The palette maps gl_FragCoord into the node.
            entries[o] = d / det;
            entries[o + 1] = -b / det;
            entries[o + 2] = (b * ty - d * tx) / det;
            entries[o + 4] = -c / det;
            entries[o + 5] = a / det;
            entries[o + 6] = (c * tx - a * ty) / det;
        }
        entries[o + 3] = parent;
        entries[o + 7] = b == 0f && c == 0f ? 1f : ROTATED_RAMP;
        entries[o + 32] = node;
        entries[o + HEIGHT_FLOAT] = targetHeight;
        put(o + 8, x0, y0, x1, y1, rx, ry);
        if (border != null && (border[0] > 0f || border[1] > 0f || border[2] > 0f || border[3] > 0f)) {
            // A bordered shape's own inner edge: the rect inset by each side, its radii shrunk by the sides they meet.
            float bl = border[0], bt = border[1], br = border[2], bb = border[3];
            float halfW = Math.max((x1 - x0 - bl - br) * 0.5f, 0f), halfH = Math.max((y1 - y0 - bt - bb) * 0.5f, 0f);
            float cx = (x0 + x1 + bl - br) * 0.5f, cy = (y0 + y1 + bt - bb) * 0.5f;
            innerRx[0] = Math.max(rx[0] - bl, 0f);
            innerRx[1] = Math.max(rx[1] - br, 0f);
            innerRx[2] = Math.max(rx[2] - br, 0f);
            innerRx[3] = Math.max(rx[3] - bl, 0f);
            innerRy[0] = Math.max(ry[0] - bt, 0f);
            innerRy[1] = Math.max(ry[1] - bt, 0f);
            innerRy[2] = Math.max(ry[2] - bb, 0f);
            innerRy[3] = Math.max(ry[3] - bb, 0f);
            put(o + 20, cx - halfW, cy - halfH, cx + halfW, cy + halfH, innerRx, innerRy);
        } else {
            // x1 < x0: no inner edge.
            Arrays.fill(innerRx, 0f);
            put(o + 20, 0f, 0f, -1f, -1f, innerRx, innerRx);
        }
        parents[count] = parent;
        depths[count] = depth;
        version++;
        return count++;
    }

    /**
     * As {@link #add}, for a box in {@code node}'s own space, joined with the clips it is inside: while the two make one
     * rounded rectangle, that is the entry, inside what the outer one was in. A page's clips nest far past
     * {@link #MAX_DEPTH}, and nearly all of them are a box well within the one around it.
     *
     * <pre>{@code
     * int card = clips.addJoined(0, 1, node, height, 0, 0, 200, 120, EIGHTS, EIGHTS);
     * int photo = clips.addJoined(card, 1, node, height, 20, 20, 60, 60, FOURS, FOURS);   // its parent is 0
     * }</pre>
     *
     * @param from the first entry it may be joined with: an earlier one may be another by the time this is drawn again
     */
    public int addJoined(int parent, int from, int node, float targetHeight, float x0, float y0, float x1, float y1,
                         float[] rx, float[] ry) {
        float[] now = joined, next = joining;
        now[0] = x0;
        now[1] = y0;
        now[2] = x1;
        now[3] = y1;
        System.arraycopy(rx, 0, now, 4, 4);
        System.arraycopy(ry, 0, now, 8, 4);
        while (parent > 0 && parent >= from && inNodeSpace(parent, node, targetHeight)
                && CgRoundedRects.intersect(now, 0, entries, parent * FLOATS + 8, next)) {
            float[] was = now;
            now = next;
            next = was;
            parent = parents[parent];
        }
        System.arraycopy(now, 4, joinedRx, 0, 4);
        System.arraycopy(now, 8, joinedRy, 0, 4);
        return add(parent, node, IDENTITY, targetHeight, now[0], now[1], now[2], now[3], joinedRx, joinedRy, null);
    }

    private static final Matrix4f IDENTITY = new Matrix4f();
    private final float[] joined = new float[CgRoundedRects.FLOATS], joining = new float[CgRoundedRects.FLOATS];
    private final float[] joinedRx = new float[4], joinedRy = new float[4];

    /** Whether {@code entry} is a whole rounded rectangle written in {@code node}'s own space. */
    private boolean inNodeSpace(int entry, int node, float targetHeight) {
        int o = entry * FLOATS;
        return entries[o + 32] == node && entries[o + 7] == 1f && entries[o + 22] < entries[o + 20]
                && entries[o] == 1f && entries[o + 1] == 0f && entries[o + 2] == 0f && entries[o + 4] == 0f
                && entries[o + 5] == (node == 0 ? -1f : 1f) && entries[o + 6] == (node == 0 ? targetHeight : 0f);
    }

    /**
     * Adds a square clip at whole pixels: a fragment is inside when its centre is, exactly as a scissor cuts, but as an
     * instance field, so it breaks no batch. {@code (x0, y0)-(x1, y1)} is in {@code node}'s space, top-down -- the bound
     * target's pixels at node 0, {@code targetHeight} tall -- and must be whole pixels of the target there. Inside
     * another pixel rect of the same node it is cut into that one's entry rather than chained, so nested square clips
     * cost one entry. Answers -1 when the chain would pass {@link #MAX_DEPTH}.
     */
    public int addPixelRect(int parent, int node, int x0, int y0, int x1, int y1, float targetHeight) {
        if (parent > 0 && isPixelRect(parent) && entries[parent * FLOATS + 32] == node) {
            int p = parent * FLOATS + 8;
            x0 = Math.max(x0, (int) entries[p]);
            y0 = Math.max(y0, (int) entries[p + 1]);
            x1 = Math.min(x1, (int) entries[p + 2]);
            y1 = Math.min(y1, (int) entries[p + 3]);
            parent = parents[parent];
        }
        int depth = (parent > 0 ? depths[parent] : 0) + 1;
        if (depth > MAX_DEPTH) return -1;
        if (count == parents.length) {
            entries = Arrays.copyOf(entries, entries.length * 2);
            parents = Arrays.copyOf(parents, parents.length * 2);
            depths = Arrays.copyOf(depths, depths.length * 2);
        }
        int o = count * FLOATS;
        Arrays.fill(entries, o, o + FLOATS, 0f);
        // gl_FragCoord to the target's top-down rows at node 0; a node's space is the palette's to reach.
        entries[o] = 1f;
        entries[o + 5] = node == 0 ? -1f : 1f;
        entries[o + 6] = node == 0 ? targetHeight : 0f;
        entries[o + 3] = parent;
        entries[o + 7] = 0f;   // a ramp of 0: the pixel-centre test
        Arrays.fill(innerRx, 0f);
        put(o + 8, x0, y0, Math.max(x0, x1), Math.max(y0, y1), innerRx, innerRx);
        put(o + 20, 0f, 0f, -1f, -1f, innerRx, innerRx);
        entries[o + 32] = node;
        entries[o + HEIGHT_FLOAT] = targetHeight;
        parents[count] = parent;
        depths[count] = depth;
        version++;
        return count++;
    }

    private boolean isPixelRect(int entry) {
        return entries[entry * FLOATS + 7] == 0f;
    }

    /** How many entries the table holds, entry 0 included: the index the next one gets. */
    public int count() {
        return count;
    }

    /** The spatial node entry {@code entry} is in, 0 for the target's own space. */
    public int node(int entry) {
        return (int) entries[entry * FLOATS + 32];
    }

    /** Copies entry {@code entry}'s {@link #ENTRY_FLOATS} into {@code out} at {@code at}. @see #addCopy */
    public void read(int entry, float[] out, int at) {
        System.arraycopy(entries, entry * FLOATS, out, at, FLOATS);
    }

    /**
     * Adds a copy of an entry {@link #read} out of this or another table, inside {@code parent} and in spatial node
     * {@code node}: how a replayed stretch of recording brings back the clips it made. Answers -1 past
     * {@link #MAX_DEPTH}.
     */
    public int addCopy(float[] src, int at, int parent, int node) {
        int depth = (parent > 0 ? depths[parent] : 0) + 1;
        if (depth > MAX_DEPTH) return -1;
        if (count == parents.length) {
            entries = Arrays.copyOf(entries, entries.length * 2);
            parents = Arrays.copyOf(parents, parents.length * 2);
            depths = Arrays.copyOf(depths, depths.length * 2);
        }
        int o = count * FLOATS;
        System.arraycopy(src, at, entries, o, FLOATS);
        // The target's own space counts fragments up from its bottom, a node's down from the top: a copy that
        // crosses from one to the other flips the map, or its clip cuts everything away
        if (((int) entries[o + NODE_FLOAT] == 0) != (node == 0)) {
            float height = entries[o + HEIGHT_FLOAT];
            for (int row = o; row <= o + 4; row += 4) {
                entries[row + 2] += entries[row + 1] * height;
                entries[row + 1] = -entries[row + 1];
            }
        }
        entries[o + PARENT_FLOAT] = parent;
        entries[o + NODE_FLOAT] = node;
        parents[count] = parent;
        depths[count] = depth;
        version++;
        return count++;
    }

    /** The entry {@code entry} was added inside, 0 for none. */
    public int parent(int entry) {
        return entry > 0 && entry < count ? parents[entry] : 0;
    }

    /** Makes this a copy of {@code other}: what a built frame keeps, so its recording can be reset at once. */
    public void copyFrom(CgClipTree other) {
        if (entries.length < other.entries.length) {
            entries = new float[other.entries.length];
            parents = new int[other.parents.length];
            depths = new int[other.depths.length];
        }
        System.arraycopy(other.entries, 0, entries, 0, other.count * FLOATS);
        System.arraycopy(other.parents, 0, parents, 0, other.count);
        System.arraycopy(other.depths, 0, depths, 0, other.count);
        count = other.count;
        version++;
    }

    /** Empties it for a new recording: entry 0 alone. */
    public void reset() {
        count = 1;
        version++;
    }

    /**
     * Uploads this table unless the buffer already holds it as it is, this frame, answering the buffer a pass states: what an executor
     * does before a pass's draws. Render thread. A device binds every block a program declares whether or not a draw reads
     * it, and a frame-ring binding from another frame is not this frame's storage, so each frame uploads afresh.
     */
    public CgShaderBuffer prepare() {
        CgShaderBuffer target = buffer();
        long frame = CgFrameRing.frame();
        if (uploaded != this || uploadedVersion != version || uploadedFrame != frame) {
            upload(target);
            uploaded = this;
            uploadedVersion = version;
            uploadedFrame = frame;
        }
        target.flush();
        return target;
    }

    private void put(int o, float x0, float y0, float x1, float y1, float[] rx, float[] ry) {
        entries[o] = x0;
        entries[o + 1] = y0;
        entries[o + 2] = x1;
        entries[o + 3] = y1;
        System.arraycopy(rx, 0, entries, o + 4, 4);
        System.arraycopy(ry, 0, entries, o + 8, 4);
    }

    /** The whole table: the binding a draw reads holds every entry of its recording. */
    private void upload(CgShaderBuffer target) {
        CgBufferWriter w = target.beginWrite(count);
        for (int i = 0; i < count; i++) {
            int o = i * FLOATS;
            w.beginRecord()
                    .vec4("toLocal0", entries[o], entries[o + 1], entries[o + 2], entries[o + 3])
                    .vec4("toLocal1", entries[o + 4], entries[o + 5], entries[o + 6], entries[o + 7])
                    .vec4("outer", entries[o + 8], entries[o + 9], entries[o + 10], entries[o + 11])
                    .vec4("outerRx", entries[o + 12], entries[o + 13], entries[o + 14], entries[o + 15])
                    .vec4("outerRy", entries[o + 16], entries[o + 17], entries[o + 18], entries[o + 19])
                    .vec4("inner", entries[o + 20], entries[o + 21], entries[o + 22], entries[o + 23])
                    .vec4("innerRx", entries[o + 24], entries[o + 25], entries[o + 26], entries[o + 27])
                    .vec4("innerRy", entries[o + 28], entries[o + 29], entries[o + 30], entries[o + 31])
                    .vec4("space", entries[o + 32], 0f, 0f, 0f);
            target.endRecord();
        }
        target.endWrite();
    }
}
