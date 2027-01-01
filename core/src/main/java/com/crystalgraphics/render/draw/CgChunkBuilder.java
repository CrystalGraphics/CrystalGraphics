package com.crystalgraphics.render.draw;

import com.crystalgraphics.api.mesh.CgMesh;
import com.crystalgraphics.trace.CgGpuTrace;

import javax.annotation.Nullable;
import java.util.Arrays;
import java.util.Objects;
import com.crystalgraphics.render.shader.CgBindingModel;
import com.crystalgraphics.vfx.particle.gpu.CgParticleBuffer;

/**
 * Writes {@link CgDrawChunk}s: open a chunk under a property state, open draws in it, write each draw's instance
 * records, end the chunk. Reusable: {@link #end()} copies what the chunk holds and starts again. CPU only.
 *
 * <pre>{@code
 * CgChunkBuilder c = recording.chunks();
 * c.begin(spatial, clip, effect);
 * c.draw(proxy.pipeline(CgInstanceKind.QUAD), proxy.bindings());
 * for (Glyph g : run) {
 *     int at = c.instance();               // one zeroed record of the draw's kind
 *     float[] r = c.data();
 *     r[at] = g.x; r[at + 1] = g.y;         // ...the rest of the record
 *     c.bounds(g.x0, g.y0, g.x1, g.y1);     // unions into the draw's bounds
 * }
 * CgDrawChunk chunk = c.end();
 * }</pre>
 *
 * <ul>
 *   <li>{@link #data()} is the open draw's kind's array, and is replaced when it grows: read it after
 *       {@link #instance()}, never across a call.</li>
 *   <li>A draw with no instances is dropped. A draw whose bounds are never set covers everything.</li>
 *   <li>An {@link CgInstanceKind#OBJECT} draw names the mesh its instances expand; the other kinds expand the unit
 *       quad and take none. Its records go into {@link #primitives()}, the recording's table, and the chunk keeps
 *       their ids: {@link #instance()} answers a place in the table's array, which {@link #data()} then is, and
 *       {@link #primitive} names a record an earlier pass wrote.</li>
 *   <li>One thread at a time, like the recording it writes for.</li>
 * </ul>
 */
public final class CgChunkBuilder {

    private static final int OBJECT_KIND = CgInstanceKind.OBJECT.ordinal();
    /** What a chunk with no OBJECT draw names: never written. */
    static final CgPrimitiveTable NO_PRIMITIVES = new CgPrimitiveTable();

    /** Where OBJECT records go: a recording's table, or {@link #own} where none is lent. */
    @Nullable
    private CgPrimitiveTable primitives;
    /** A builder's own table, where no recording lends one: each chunk ended keeps a copy, and it starts again. */
    @Nullable
    private CgPrimitiveTable own;

    private boolean open;
    private int spatial;
    private int clip;
    private int effect;

    private int count;
    private int[] pipelines = new int[16];
    private CgMaterialBindings[] bindings = new CgMaterialBindings[16];
    private int[] kinds = new int[16];
    private int[] firsts = new int[16];
    private int[] instanceCounts = new int[16];
    @Nullable
    private CgMesh[] meshes;
    /** Per mesh draw: submesh (-1 for every one, whole), first, count (-1 to the end). Null until one is drawn. */
    @Nullable
    private int[] ranges;
    /** Per draw: the buffer an indirect draw's count is in, null for a direct one. Null until one is drawn. */
    @Nullable
    private CgBufferHandle[] counts;
    /** Per indirect draw: the count's byte offset; its mode's ordinal with the factor above it. */
    @Nullable
    private long[] countOffsets;
    @Nullable
    private int[] countModes;
    /** Per draw: whether each of its records is its own command ({@link #indirectEach}). Null until one is drawn. */
    @Nullable
    private boolean[] each;
    /** Per OBJECT record of a draw of {@link #indirectEach}: its count's byte offset. Null until one is drawn. */
    @Nullable
    private long[] recordCounts;
    /** Per draw: the buffer its object records are in, null for records written here. Null until one is drawn. */
    @Nullable
    private CgBufferHandle[] objects;
    /** Per draw: a buffer it reads in place of an engine buffer, and where; null for none. Null until one is drawn. */
    @Nullable
    private CgBufferHandle[] buffers;
    @Nullable
    private CgBindingModel.Slot[] bufferAt;
    private float[] bounds = new float[64];
    private long[] sortKeys = new long[16];
    /** Per draw: its GPU group's label, -1 for its material's. Null until one is named. */
    @Nullable
    private int[] groups;
    private boolean boundsSet;
    /** The last chunk was ended in place and still reads these arrays: its references are dropped at the next begin. */
    private boolean lent;

    /** Per kind ordinal: records written so far, and their floats. */
    private final float[][] instances = new float[CgInstanceKind.values().length][];
    private final int[] records = new int[CgInstanceKind.values().length];

    /** The open draw, or -1. */
    private int drawing = -1;
    private int drawingKind;
    private int drawingFloats;

    /** The chunks {@link #end()} filled since the last {@link #recycle()}, for a recording's own builder; else null. */
    @Nullable
    private CgDrawChunk[] shells;
    private int shellsUsed;

    public CgChunkBuilder() {
    }

    /**
     * A recording's own builder: {@link #end()} refills chunks it keeps rather than making new ones, so a steady frame
     * allocates none. Its chunks live until {@link #recycle()}, which the recording's reset calls.
     *
     * <pre>{@code
     * CgChunkBuilder chunks = CgChunkBuilder.pooling(primitives);   // what CgRecording holds
     * pass.add(chunks.begin().draw(pipeline, proxy.bindings()).end());
     * chunks.recycle();                                           // once nothing holds the chunks: the recording reset
     * }</pre>
     */
    public static CgChunkBuilder pooling(CgPrimitiveTable primitives) {
        CgChunkBuilder b = new CgChunkBuilder();
        b.primitives = primitives;
        b.shells = new CgDrawChunk[16];
        return b;
    }

    /** Makes every chunk {@link #end()} filled reusable. Only once nothing holds them; a builder that pools nothing ignores it. */
    public void recycle() {
        if (shells == null) return;
        for (int i = 0; i < shellsUsed; i++) shells[i].clearReferences();
        shellsUsed = 0;
    }

    /** Writes later chunks' OBJECT records into {@code table}: a recording's, for a builder that records into several. */
    public CgChunkBuilder primitives(CgPrimitiveTable table) {
        if (open) throw new IllegalStateException("a chunk is open over another table");
        this.primitives = table;
        return this;
    }

    /** The table OBJECT records are written into: the recording's, or the builder's own. */
    public CgPrimitiveTable primitives() {
        if (primitives != null) return primitives;
        if (own == null) own = new CgPrimitiveTable();
        return own;
    }

    /** Starts a chunk under the root nodes. */
    public CgChunkBuilder begin() {
        return begin(0, 0, 0);
    }

    /** Starts a chunk whose draws are positioned in {@code spatial}, clipped by {@code clip}, grouped in {@code effect}. */
    public CgChunkBuilder begin(int spatial, int clip, int effect) {
        if (open) throw new IllegalStateException("begin() inside a chunk: end() the last one first");
        if (lent) {
            dropReferences();
            if (primitives == null && own != null) own.reset();   // the lent chunk's records, as its arrays
        }
        open = true;
        this.spatial = spatial;
        this.clip = clip;
        this.effect = effect;
        return this;
    }

    /**
     * Opens a draw binding {@code bindings}, its material's version ({@code proxy.bindings()}); the instances written
     * until the next draw or {@link #end()} are its.
     */
    public CgChunkBuilder draw(CgPipeline pipeline, CgMaterialBindings bindings) {
        return draw(pipeline, bindings, null);
    }

    /** As {@link #draw(CgPipeline, CgMaterialBindings)}, for an {@link CgInstanceKind#OBJECT} draw of {@code mesh}. */
    public CgChunkBuilder draw(CgPipeline pipeline, CgMaterialBindings bindings, @Nullable CgMesh mesh) {
        if (!open) throw new IllegalStateException("draw() outside a chunk: begin() first");
        if ((pipeline.kind() == CgInstanceKind.OBJECT) != (mesh != null)) {
            throw new IllegalArgumentException(pipeline.kind() == CgInstanceKind.OBJECT
                    ? "an OBJECT draw names the mesh it expands" : "only an OBJECT draw takes a mesh");
        }
        // The mesh picks the vertex factory, as Unreal's does: a skinned mesh draws every pass skinned.
        if (mesh != null && mesh.format().isSkinned()) pipeline = pipeline.as(CgPipelineForm.SKINNED);
        closeDraw();
        if (count == pipelines.length) grow();
        int d = count;
        pipelines[d] = pipeline.id();
        this.bindings[d] = bindings;
        drawingKind = pipeline.kind().ordinal();
        kinds[d] = drawingKind;
        firsts[d] = records[drawingKind];
        instanceCounts[d] = 0;
        if (mesh != null && meshes == null) {
            meshes = new CgMesh[pipelines.length];
            ranges = new int[pipelines.length * 3];
        }
        if (meshes != null) {
            meshes[d] = mesh;   // also clears what a dropped draw left in this slot
            ranges[d * 3] = -1;
            ranges[d * 3 + 1] = 0;
            ranges[d * 3 + 2] = -1;
        }
        if (counts != null) counts[d] = null;
        if (each != null) each[d] = false;
        if (objects != null) objects[d] = null;
        if (buffers != null) {
            for (int k = 0; k < CgDrawChunk.BUFFERS; k++) {
                buffers[d * CgDrawChunk.BUFFERS + k] = null;
                bufferAt[d * CgDrawChunk.BUFFERS + k] = null;
            }
        }
        if (groups != null) groups[d] = -1;
        sortKeys[d] = 0;
        boundsSet = false;
        drawingFloats = pipeline.kind().floats();
        drawing = d;
        return this;
    }

    /**
     * Reserves one zeroed record for the open draw and answers its first float in {@link #data()}: for an OBJECT draw,
     * a record of {@link #primitives()}, whose slot is {@code CgPrimitiveTable.slot(at)}.
     */
    public int instance() {
        if (drawing < 0) throw new IllegalStateException("instance() with no draw open: draw() first");
        if (objects != null && objects[drawing] != null) throw new IllegalStateException("instance() on a draw of objects()");
        if (drawingKind == OBJECT_KIND) {
            int at = primitives().add();
            id(CgPrimitiveTable.slot(at));
            return at;
        }
        float[] data = instances[drawingKind];
        int at = records[drawingKind] * drawingFloats;
        if (data == null || at + drawingFloats > data.length) {
            data = data == null ? new float[drawingFloats * 64] : Arrays.copyOf(data, Math.max(data.length * 2, at + drawingFloats));
            instances[drawingKind] = data;
        } else {
            Arrays.fill(data, at, at + drawingFloats, 0f);
        }
        if (each != null && each[drawing]) {
            // Indexed by every record of the kind, other draws' too, so it may be far behind.
            if (recordCounts.length <= records[drawingKind]) {
                recordCounts = Arrays.copyOf(recordCounts, Math.max(recordCounts.length * 2, records[drawingKind] + 1));
            }
            recordCounts[records[drawingKind]] = -1;
        }
        records[drawingKind]++;
        instanceCounts[drawing]++;
        return at;
    }

    /**
     * Names record {@code slot} of {@link #primitives()} as the open OBJECT draw's next instance: one an earlier pass of
     * the firing wrote, drawn again without writing it. In a draw of {@link #indirectEach}, {@link #countAt} follows.
     */
    public CgChunkBuilder primitive(int slot) {
        if (drawing < 0 || drawingKind != OBJECT_KIND) throw new IllegalStateException("primitive() with no OBJECT draw open");
        if (objects != null && objects[drawing] != null) throw new IllegalStateException("primitive() on a draw of objects()");
        if (slot < 0 || slot >= primitives().count()) {
            throw new IllegalArgumentException("slot " + slot + " of a table of " + primitives().count());
        }
        id(slot);
        return this;
    }

    /** Appends {@code slot}'s id to the open OBJECT draw; the material slot beside it is the frame builder's. */
    private void id(int slot) {
        float[] ids = instances[OBJECT_KIND];
        int at = records[OBJECT_KIND];
        if (ids == null || at * 2 == ids.length) {
            ids = ids == null ? new float[128] : Arrays.copyOf(ids, ids.length * 2);
            instances[OBJECT_KIND] = ids;
        }
        ids[at * 2] = Float.intBitsToFloat(slot);
        ids[at * 2 + 1] = 0f;
        if (each != null && each[drawing]) {
            if (recordCounts.length <= at) recordCounts = Arrays.copyOf(recordCounts, Math.max(recordCounts.length * 2, at + 1));
            recordCounts[at] = -1;
        }
        records[OBJECT_KIND]++;
        instanceCounts[drawing]++;
    }

    /** Appends {@code count} whole records of the open draw's kind, read from {@code records} at float {@code from}. */
    public CgChunkBuilder instances(float[] records, int from, int count) {
        if (drawing < 0) throw new IllegalStateException("instances() with no draw open: draw() first");
        if (each != null && each[drawing]) throw new IllegalStateException("instances() on a draw of indirectEach(): instance() and countAt()");
        if (objects != null && objects[drawing] != null) throw new IllegalStateException("instances() on a draw of objects()");
        if (drawingKind == OBJECT_KIND) {
            int first = primitives().add(records, from, count);
            for (int i = 0; i < count; i++) id(first + i);
            return this;
        }
        int floats = count * drawingFloats;
        float[] data = instances[drawingKind];
        int at = this.records[drawingKind] * drawingFloats;
        if (data == null || at + floats > data.length) {
            data = data == null ? new float[Math.max(drawingFloats * 64, floats)]
                    : Arrays.copyOf(data, Math.max(data.length * 2, at + floats));
            instances[drawingKind] = data;
        }
        System.arraycopy(records, from, data, at, floats);
        this.records[drawingKind] += count;
        instanceCounts[drawing] += count;
        return this;
    }

    /**
     * The open draw's kind's records, the table's for an OBJECT draw. Read it after {@link #instance()}; it is replaced
     * when it grows.
     */
    public float[] data() {
        return drawingKind == OBJECT_KIND ? primitives().data() : instances[drawingKind];
    }

    /** Unions a rectangle into the open draw's bounds, in the chunk's spatial node. */
    public CgChunkBuilder bounds(float x0, float y0, float x1, float y1) {
        int b = drawing * 4;
        if (!boundsSet) {
            bounds[b] = x0;
            bounds[b + 1] = y0;
            bounds[b + 2] = x1;
            bounds[b + 3] = y1;
            boundsSet = true;
        } else {
            bounds[b] = Math.min(bounds[b], x0);
            bounds[b + 1] = Math.min(bounds[b + 1], y0);
            bounds[b + 2] = Math.max(bounds[b + 2], x1);
            bounds[b + 3] = Math.max(bounds[b + 3], y1);
        }
        return this;
    }

    /**
     * Draws part of the open draw's mesh: {@code submesh}'s indices from {@code first}, {@code count} of them (-1 to
     * its end); a submesh drawn without indices takes the range of its vertices. {@code CG_VERTEX_ID} is never moved
     * by a range: the quads of a second chunk of {@code CgMesh.quads(n)} continue where the first's stopped.
     *
     * <pre>{@code
     * chunks.draw(pipeline, bindings, CgMesh.quads(1024)).range(0, 0, live * 6);
     * }</pre>
     */
    public CgChunkBuilder range(int submesh, int first, int count) {
        if (drawing < 0 || meshes == null || meshes[drawing] == null) {
            throw new IllegalStateException("range() on a draw with no mesh");
        }
        if (submesh < 0 || first < 0) throw new IllegalArgumentException("range " + submesh + ", " + first);
        ranges[drawing * 3] = submesh;
        ranges[drawing * 3 + 1] = first;
        ranges[drawing * 3 + 2] = count;
        return this;
    }

    /**
     * Makes the open draw indirect: how much of its mesh it draws is the {@code uint} at byte {@code offset} in
     * {@code count}, written on the GPU, times {@code factor}, read as {@code mode} says and never past the draw's
     * range. A graph buffer's count is read after the pass that writes it in the frame.
     *
     * <pre>{@code
     * chunks.draw(pipeline, bindings, CgMesh.quads(1024)).indirect(live, 0, CgIndirect.INDICES, 6);   // a quad per element
     * chunks.instance();                                                                                // its one record
     * }</pre>
     *
     * <ul>
     *   <li>An {@link CgIndirect#INSTANCES} draw holds exactly one record, which every instance reads.</li>
     *   <li>A mesh of several submeshes names one with {@link #range}.</li>
     *   <li>An indirect draw never batches with another draw.</li>
     * </ul>
     */
    public CgChunkBuilder indirect(CgBufferHandle count, long offset, CgIndirect mode, int factor) {
        if (drawing < 0 || meshes == null || meshes[drawing] == null) {
            throw new IllegalStateException("indirect() on a draw with no mesh");
        }
        if (offset < 0 || (offset & 3) != 0) throw new IllegalArgumentException("a count's offset is a whole uint's: " + offset);
        if (factor < 1) throw new IllegalArgumentException("factor " + factor);
        boolean indexed = meshes[drawing].isIndexed();
        if (mode == CgIndirect.INDICES && !indexed || mode == CgIndirect.VERTICES && indexed) {
            throw new IllegalArgumentException(mode + " on a mesh " + (indexed ? "with" : "without") + " indices");
        }
        if (counts == null) {
            counts = new CgBufferHandle[pipelines.length];
            countOffsets = new long[pipelines.length];
            countModes = new int[pipelines.length];
        }
        counts[drawing] = count;
        countOffsets[drawing] = offset;
        countModes[drawing] = mode.ordinal() | factor << 2;
        return this;
    }

    /**
     * Makes the open draw one indirect command per record it writes: record k draws the {@code uint} at its own
     * {@link #countAt} offset in {@code count}, times {@code factor}, of the mesh's range, reading record k alone. One
     * draw of many counts, one batch and, where draws join, one multi-draw call: particle slots of one material.
     *
     * <pre>{@code
     * chunks.draw(pipeline, bindings, quads).buffer(CgParticleBuffer.SLOT, drawn).indirectEach(visible, CgIndirect.INDICES, 6);
     * for (int slot : slots) {
     *     int at = chunks.instance();          // the slot's record
     *     // ...write it...
     *     chunks.countAt(slot * 4L);           // and where its count is
     * }
     * }</pre>
     *
     * <ul>
     *   <li>Every record states its count with {@link #countAt}, right after {@link #instance()}.</li>
     *   <li>{@code INDICES} or {@code VERTICES} only, on an OBJECT draw writing its own records.</li>
     * </ul>
     */
    public CgChunkBuilder indirectEach(CgBufferHandle count, CgIndirect mode, int factor) {
        if (mode == CgIndirect.INSTANCES) throw new IllegalArgumentException("indirectEach() counts indices or vertices");
        if (instanceCounts[drawing] > 0) throw new IllegalStateException("indirectEach() after records were written");
        indirect(count, 0, mode, factor);
        if (each == null) {
            each = new boolean[pipelines.length];
            recordCounts = new long[64];
        }
        each[drawing] = true;
        return this;
    }

    /** The byte offset of the count of the record {@link #instance()} just reserved, in a draw of {@link #indirectEach}. */
    public CgChunkBuilder countAt(long offset) {
        if (drawing < 0 || each == null || !each[drawing] || instanceCounts[drawing] == 0) {
            throw new IllegalStateException("countAt() after instance() in a draw of indirectEach()");
        }
        if (offset < 0 || (offset & 3) != 0) throw new IllegalArgumentException("a count's offset is a whole uint's: " + offset);
        recordCounts[records[drawingKind] - 1] = offset;
        return this;
    }

    /**
     * Draws the open draw's mesh once per object record in {@code records}, {@code count} of them from {@code first},
     * in place of records written here: {@link CgPrimitiveTable#FORMAT}, written on the GPU by a kernel or a
     * cull. Every material reads them as it reads any draw's, through {@code CG_OBJECT_DATA}.
     *
     * <pre>{@code
     * chunks.draw(pipeline, bindings, rock).objects(rocks, 0, 500);                       // records 0 to 499
     * chunks.draw(pipeline, bindings, rockLod1).objects(visible, capacity, capacity)
     *       .indirect(counts, 4, CgIndirect.INSTANCES, 1);                                // as many as the GPU counted
     * }</pre>
     *
     * <ul>
     *   <li>With an {@link CgIndirect#INSTANCES} count, instance i reads record {@code first + i} and the count draws
     *       no more than {@code count}.</li>
     *   <li>{@link #instance()} has nothing to write for such a draw, and refuses.</li>
     *   <li>A graph buffer is read after the pass writing it; it needs {@code STORAGE}.</li>
     *   <li>It never batches with another draw.</li>
     * </ul>
     */
    public CgChunkBuilder objects(CgBufferHandle records, int first, int count) {
        if (drawing < 0 || meshes == null || meshes[drawing] == null) {
            throw new IllegalStateException("objects() on a draw with no mesh");
        }
        if (instanceCounts[drawing] > 0) throw new IllegalStateException("objects() on a draw that wrote its own records");
        if (count < 1 || first < 0) throw new IllegalArgumentException("first " + first + ", count " + count);
        if (objects == null) objects = new CgBufferHandle[pipelines.length];
        objects[drawing] = records;
        firsts[drawing] = first;
        instanceCounts[drawing] = count;
        return this;
    }

    /**
     * Has the open draw read {@code buffer} where its shader reads the engine buffer at {@code at}: records in that
     * buffer's layout, which a kernel wrote, read through the same macros. The engine buffer is bound again for the
     * draws after it.
     *
     * <pre>{@code
     * chunks.draw(pipeline, bindings, quads).buffer(CgParticleBuffer.SLOT, range.drawn())
     *       .indirect(range.visible(), range.visibleWord(slot) * 4L, CgIndirect.INDICES, 6);
     * }</pre>
     *
     * <ul>
     *   <li>Two a draw at most, at different bindings: a particle draw reads its pool's records and its order.
     *       Object records take {@link #objects}, never {@code OBJECT_DATA} here.</li>
     *   <li>A graph buffer is read after the pass writing it; it needs {@code STORAGE}.</li>
     *   <li>The draw batches alone.</li>
     * </ul>
     */
    public CgChunkBuilder buffer(CgBindingModel.Slot at, CgBufferHandle buffer) {
        if (drawing < 0) throw new IllegalStateException("buffer() with no draw open: draw() first");
        if (at.equals(CgBindingModel.OBJECTS)) throw new IllegalArgumentException("object records take objects()");
        if (buffers == null) {
            buffers = new CgBufferHandle[pipelines.length * CgDrawChunk.BUFFERS];
            bufferAt = new CgBindingModel.Slot[pipelines.length * CgDrawChunk.BUFFERS];
        }
        int slot = drawing * CgDrawChunk.BUFFERS, end = slot + CgDrawChunk.BUFFERS;
        while (slot < end && bufferAt[slot] != null) {
            if (bufferAt[slot].equals(at)) throw new IllegalArgumentException("a second buffer() at " + at);
            slot++;
        }
        if (slot == end) throw new IllegalStateException("a draw reads at most " + CgDrawChunk.BUFFERS + " buffers");
        buffers[slot] = Objects.requireNonNull(buffer, "buffer");
        bufferAt[slot] = at;
        return this;
    }

    /**
     * Charges the open draw's GPU time to {@code label} under {@code crystalgraphics.gpu.groups}, in place of its
     * material's path. Draws of different groups never batch while that channel is on, and always may while it is off.
     *
     * <pre>{@code
     * chunks.draw(pipeline, bindings, beam).gpuGroup("vfx.beam.core");
     * }</pre>
     */
    public CgChunkBuilder gpuGroup(String label) {
        if (drawing < 0) throw new IllegalStateException("gpuGroup() with no draw open: draw() first");
        if (groups == null) {
            groups = new int[pipelines.length];
            Arrays.fill(groups, -1);
        }
        groups[drawing] = CgGpuTrace.label(label);
        return this;
    }

    /** What a sorted pass orders the open draw by, ascending. */
    public CgChunkBuilder sortKey(long key) {
        sortKeys[drawing] = key;
        return this;
    }

    /**
     * Ends the chunk and answers it; the builder is ready for the next. A {@link #pooling} builder's chunk is one it
     * refills after {@link #recycle()}.
     */
    public CgDrawChunk end() {
        if (!open) throw new IllegalStateException("end() outside a chunk");
        closeDraw();
        if (shells != null) return endPooled();
        float[][] kept = new float[instances.length][];
        for (int k = 0; k < instances.length; k++) {
            kept[k] = instances[k] == null ? new float[0]
                    : Arrays.copyOf(instances[k], records[k] * CgInstanceKind.of(k).floats());
        }
        CgDrawChunk chunk = new CgDrawChunk(spatial, clip, effect, count,
                Arrays.copyOf(pipelines, count), Arrays.copyOf(bindings, count), Arrays.copyOf(kinds, count),
                Arrays.copyOf(firsts, count), Arrays.copyOf(instanceCounts, count),
                meshes == null ? null : Arrays.copyOf(meshes, count), ranges == null ? null : Arrays.copyOf(ranges, count * 3),
                counts == null ? null : Arrays.copyOf(counts, count), counts == null ? null : Arrays.copyOf(countOffsets, count),
                counts == null ? null : Arrays.copyOf(countModes, count),
                objects == null ? null : Arrays.copyOf(objects, count),
                buffers == null ? null : Arrays.copyOf(buffers, count * CgDrawChunk.BUFFERS),
                buffers == null ? null : Arrays.copyOf(bufferAt, count * CgDrawChunk.BUFFERS), Arrays.copyOf(bounds, count * 4),
                Arrays.copyOf(sortKeys, count), groups == null ? null : Arrays.copyOf(groups, count), kept,
                each == null ? null : Arrays.copyOf(each, count),
                each == null ? null : Arrays.copyOf(recordCounts, records[OBJECT_KIND]), endedPrimitives());
        held = Math.min(count + 1, pipelines.length);   // a dropped last draw may have left its slot set
        open = false;
        count = 0;
        Arrays.fill(records, 0);
        dropReferences();
        return chunk;
    }

    /**
     * A pooled chunk holding what {@code source} holds, positioned in {@code spatial}: a kept chunk added to a later
     * recording once the ids its records name have been rewritten. Its {@link CgDrawChunk#data} arrays are the copy's
     * own until it is added to a pass, and may be written until then.
     *
     * <pre>{@code
     * CgDrawChunk moved = builder.copy(kept, node);
     * float[] records = moved.data(CgInstanceKind.ELEMENT);   // ...renumber them...
     * pass.add(moved);
     * }</pre>
     */
    public CgDrawChunk copy(CgDrawChunk source, int spatial) {
        if (shells == null) throw new IllegalStateException("copy() on a builder that pools nothing");
        CgDrawChunk chunk = shell();
        chunk.fill(source, spatial);
        return chunk;
    }

    private CgDrawChunk shell() {
        if (shellsUsed == shells.length) shells = Arrays.copyOf(shells, shellsUsed * 2);
        CgDrawChunk chunk = shells[shellsUsed];
        if (chunk == null) shells[shellsUsed] = chunk = new CgDrawChunk();
        shellsUsed++;
        return chunk;
    }

    private CgDrawChunk endPooled() {
        CgDrawChunk chunk = shell();
        chunk.fill(spatial, clip, effect, count, pipelines, bindings, kinds, firsts, instanceCounts, meshes,
                ranges, counts, countOffsets, countModes, objects, buffers, bufferAt, bounds, sortKeys, groups, instances,
                records, each, recordCounts, primitives());
        held = Math.min(count + 1, pipelines.length);   // a dropped last draw may have left its slot set
        open = false;
        count = 0;
        Arrays.fill(records, 0);
        dropReferences();
        return chunk;
    }

    /**
     * Ends the chunk without copying it: the chunk reads this builder's own arrays, so it holds only until the
     * builder's next {@link #begin}. For a chunk built into a frame before then, as {@code CgRenderer.drawNow} does.
     *
     * <pre>{@code
     * CgRenderer.drawNow(chunks.endInPlace(), camera, CgOrder.SORTED);   // built and executed before it returns
     * }</pre>
     *
     * <ul>
     *   <li>Never hand it to a recording that executes later, nor keep it: the next chunk overwrites it.</li>
     *   <li>Its {@link CgDrawChunk#data} arrays run past the records it wrote, and a kind it wrote none of is null.</li>
     * </ul>
     */
    public CgDrawChunk endInPlace() {
        if (!open) throw new IllegalStateException("endInPlace() outside a chunk");
        closeDraw();
        CgDrawChunk chunk = new CgDrawChunk(spatial, clip, effect, count, pipelines, bindings, kinds,
                firsts, instanceCounts, meshes, ranges, counts, countOffsets, countModes, objects, buffers, bufferAt, bounds,
                sortKeys, groups, instances, each, recordCounts, primitives());
        held = Math.min(count + 1, pipelines.length);   // a dropped last draw may have left its slot set
        open = false;
        count = 0;
        Arrays.fill(records, 0);
        lent = true;
        return chunk;
    }

    /** Whether a chunk is begun and not yet ended. */
    public boolean isOpen() {
        return open;
    }

    /** Discards an open chunk, if any: for an owner reusing the builder after a failure. */
    public void reset() {
        open = false;
        drawing = -1;
        held = Math.max(held, Math.min(count + 1, pipelines.length));
        count = 0;
        Arrays.fill(records, 0);
        dropReferences();
    }

    /** The table an ended chunk's ids name: the one lent, else a copy of the builder's own, which starts again. */
    private CgPrimitiveTable endedPrimitives() {
        if (primitives != null) return primitives;
        if (records[OBJECT_KIND] == 0 || own == null) return NO_PRIMITIVES;
        CgPrimitiveTable kept = own.copy();
        own.reset();
        return kept;
    }

    /** Clears the references the last chunk's draws left, not the arrays' whole capacity: a chunk of one draw clears one. */
    private void dropReferences() {
        lent = false;
        int n = held;
        held = 0;
        if (n == 0) return;
        Arrays.fill(bindings, 0, n, null);
        if (meshes != null) Arrays.fill(meshes, 0, n, null);
        if (counts != null) Arrays.fill(counts, 0, n, null);
        if (objects != null) Arrays.fill(objects, 0, n, null);
        if (buffers != null) {
            Arrays.fill(buffers, 0, n * CgDrawChunk.BUFFERS, null);
            Arrays.fill(bufferAt, 0, n * CgDrawChunk.BUFFERS, null);
        }
    }

    /** How many draws' references the arrays hold since they were last cleared. */
    private int held;

    /** Keeps the open draw if it has instances; a draw without bounds covers everything. */
    private void closeDraw() {
        if (drawing < 0) return;
        if (instanceCounts[drawing] > 0) {
            if (counts != null && counts[drawing] != null) checkIndirect(drawing);
            if (each != null && each[drawing]) {
                for (int r = firsts[drawing], end = r + instanceCounts[drawing]; r < end; r++) {
                    if (recordCounts[r] < 0) throw new IllegalStateException("a record of an indirectEach() draw has no countAt()");
                }
            }
            if (!boundsSet) {
                int b = drawing * 4;
                bounds[b] = Float.NEGATIVE_INFINITY;
                bounds[b + 1] = Float.NEGATIVE_INFINITY;
                bounds[b + 2] = Float.POSITIVE_INFINITY;
                bounds[b + 3] = Float.POSITIVE_INFINITY;
            }
            count++;
        }
        drawing = -1;
    }

    private void checkIndirect(int d) {
        boolean ofObjects = objects != null && objects[d] != null;
        if ((countModes[d] & 3) == CgIndirect.INSTANCES.ordinal() && !ofObjects && instanceCounts[d] != 1) {
            throw new IllegalStateException("an INSTANCES indirect draw holds one record, which every instance reads; "
                    + "this one holds " + instanceCounts[d]);
        }
        if (ranges[d * 3] < 0 && meshes[d].submeshCount() > 1) {
            throw new IllegalStateException("an indirect draw of a mesh of " + meshes[d].submeshCount()
                    + " submeshes names one with range()");
        }
    }

    private void grow() {
        int n = pipelines.length * 2;
        pipelines = Arrays.copyOf(pipelines, n);
        bindings = Arrays.copyOf(bindings, n);
        kinds = Arrays.copyOf(kinds, n);
        firsts = Arrays.copyOf(firsts, n);
        instanceCounts = Arrays.copyOf(instanceCounts, n);
        if (meshes != null) {
            meshes = Arrays.copyOf(meshes, n);
            ranges = Arrays.copyOf(ranges, n * 3);
        }
        if (counts != null) {
            counts = Arrays.copyOf(counts, n);
            countOffsets = Arrays.copyOf(countOffsets, n);
            countModes = Arrays.copyOf(countModes, n);
        }
        if (each != null) each = Arrays.copyOf(each, n);
        if (objects != null) objects = Arrays.copyOf(objects, n);
        if (buffers != null) {
            buffers = Arrays.copyOf(buffers, n * CgDrawChunk.BUFFERS);
            bufferAt = Arrays.copyOf(bufferAt, n * CgDrawChunk.BUFFERS);
        }
        if (groups != null) groups = Arrays.copyOf(groups, n);
        bounds = Arrays.copyOf(bounds, n * 4);
        sortKeys = Arrays.copyOf(sortKeys, n);
    }
}
