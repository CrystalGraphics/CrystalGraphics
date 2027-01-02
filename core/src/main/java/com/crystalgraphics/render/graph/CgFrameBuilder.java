package com.crystalgraphics.render.graph;

import com.crystalgraphics.render.scene.gpu.CgGpuScene;
import com.crystalgraphics.api.mesh.CgMesh;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.compute.emit.CgPropertyBlock;
import com.crystalgraphics.api.state.CgColorMask;
import com.crystalgraphics.api.state.CgDepthState;
import com.crystalgraphics.api.state.CgRenderState;
import com.crystalgraphics.gpu.resource.CgFallbackTextures;
import com.crystalgraphics.render.draw.CgBatcher;
import com.crystalgraphics.render.draw.CgDrawCommands;
import com.crystalgraphics.render.draw.CgPrimitiveTable;
import com.crystalgraphics.render.draw.CgBufferHandle;
import com.crystalgraphics.render.draw.CgFrameBindings;
import com.crystalgraphics.render.draw.CgDrawChunk;
import com.crystalgraphics.render.draw.CgInstanceKind;
import com.crystalgraphics.render.CgDepthConvention;
import com.crystalgraphics.render.draw.CgPassConstants;
import com.crystalgraphics.render.draw.CgPipeline;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.CgBoxedInts;
import com.crystalgraphics.util.trace.CgChannels;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import com.crystalgraphics.render.scene.CgScene;
import com.crystalgraphics.render.shader.CgBindingModel;

/**
 * Turns a {@link CgFrameGraph} into a {@link CgFrame}: orders the passes by what they read and write, culls those
 * nobody reads, plans when each transient texture and buffer lives, lists what each pass accesses for the barriers
 * the executor derives, batches every raster pass, and packs every instance of a kind into one array and every
 * binding into one index. No GL, so it runs wherever the frame is built — a
 * builder thread, or inline on the render thread.
 *
 * <pre>{@code
 * CgFrameBuilder builder = new CgFrameBuilder();     // one per building thread; it keeps its scratch
 * CgFrame frame = builder.build(graph);
 * renderThread.post(() -> { CgExecutor.execute(frame); builder.recycle(frame); });
 * }</pre>
 *
 * <ul>
 *   <li>A steady frame allocates nothing: the scratch is kept, and a recycled frame's storage is reused.</li>
 *   <li>Not thread-safe: one thread builds with one builder. {@link #recycle} may be called from another.</li>
 *   <li>A cycle among the passes — two passes each reading what the other writes — is a recording error and
 *       throws, naming them.</li>
 *   <li>An {@code async()} compute pass runs as early as what it reads allows, and whatever reads its results as late
 *       as the graph allows, so the passes recorded around it overlap it. Otherwise creation order breaks ties.</li>
 * </ul>
 */
public final class CgFrameBuilder {

    private static final int KINDS = CgInstanceKind.values().length;
    private static final int PASSES = CgTrace.name("graph.passes");
    private static final int BATCHES = CgTrace.name("graph.batches");
    private static final int DRAWS = CgTrace.name("graph.draws");
    private static final int SNAPSHOTS = CgTrace.name("graph.snapshots");
    private static final int INSTANCES = CgTrace.name("graph.instances");
    /** A heap key is a pass's class shifted above its index. */
    private static final int CLASS_SHIFT = 28, INDEX = (1 << CLASS_SHIFT) - 1;

    private final CgBatcher batcher = new CgBatcher(pipeline -> CgPipeline.byId(pipeline).blendsBehind());
    /** Frames given back, any thread; a stack under its own lock, since a queue's node is an allocation a frame. */
    private CgFrame[] recycled = new CgFrame[4];
    private int recycledCount;

    // Scratch, kept between builds.
    private CgPass[] passes = new CgPass[16];
    private int[] base = new int[4];
    private final IdentityHashMap<CgGraphResource, Integer> slots = new IdentityHashMap<>();
    private final List<CgGraphResource> resources = new ArrayList<>();
    private IntList[] out = new IntList[0], in = new IntList[0], uses = new IntList[0];
    /** Per pass, its events: the recording's index and the event's, in parallel. */
    private IntList[] eventRecording = new IntList[0], eventIndex = new IntList[0];
    /** Per pass, whether it writes a resource that outlives the frame: what no cull may remove. */
    private boolean[] writesOutliving = new boolean[16];
    private final List<IntList> readers = new ArrayList<>();
    private final IntList lastWriter = new IntList();
    private boolean[] needed = new boolean[16];
    private final IntList stack = new IntList();
    private int[] indegree = new int[16];
    private int[] order = new int[16];
    /** {@link #gather}'s marks: a pass is in the run being moved while its mark is the stamp. */
    private int[] gatherMark = new int[16];
    private int gatherStamp;
    /** How far past a run {@link #gather} looks for the next pass into its target. */
    private static final int GATHER_REACH = 256;
    private static final int GATHERED = CgTrace.name("graph.gathered"), GATHER_REFUSED = CgTrace.name("graph.gather-refused");
    /** Off, passes keep the topological order alone: for an A/B. */
    private static final boolean GATHERS = !"false".equals(System.getProperty("crystalgraphics.graph.gather"));
    /** Per pass, its heap key ({@link #rank}); and whether it feeds an async pass, or follows one. */
    private int[] rank = new int[16];
    private boolean[] feeds = new boolean[16], follows = new boolean[16];
    private IntHeap ready = new IntHeap(16);
    private int[] firstUse = new int[16], lastUse = new int[16];
    private CgDrawChunk[] refChunk = new CgDrawChunk[256];
    private int[] refDraw = new int[256];
    /** The values each recording of the graph being built is drawn with. */
    /** A recording with no draw data: every draw in domain 0, its bounds as drawn. */
    private static final CgDrawData NO_DATA = new CgDrawData() {
        @Override
        public Frozen freeze(@Nullable CgPropertyValues values) {
            throw new UnsupportedOperationException("no draw data to freeze");
        }

        @Override
        public void reset() {
        }
    };
    private final IdentityHashMap<CgRecording, CgPropertyValues> valuesOf = new IdentityHashMap<>();
    /** A pass's constants converted to a host's standard depth ({@link CgPassConstants#blocks}). */
    private final float[] constantsScratch = new float[CgPassConstants.FLOATS];
    private final float[] domainBounds = new float[4];
    private final float[] batchBounds = new float[4];
    /** Scratch rects for placing copies, in GL pixels: x0, y0, x1, y1. */
    private final int[] rect = new int[4], lastCopy = new int[4], dirty = new int[4];

    private static final int BUILD_EDGES = CgTrace.name("graph.build.edges"), BUILD_ORDER = CgTrace.name("graph.build.order"),
            BUILD_LIFETIMES = CgTrace.name("graph.build.lifetimes"), BUILD_ACCESSES = CgTrace.name("graph.build.accesses"),
            BUILD_PACK = CgTrace.name("graph.build.pack");

    /** Builds the frame. The graph's recordings are only read. */
    public CgFrame build(CgFrameGraph graph) {
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.GL, "graph.build")) {
            List<CgRecording> recordings = graph.recordings();
            valuesOf.clear();
            for (int r = 0; r < recordings.size(); r++) valuesOf.put(recordings.get(r), graph.values(r));
            CgTrace.Zone phase = CgTrace.zone(CgChannels.GL_DETAIL, BUILD_EDGES);
            int total = flatten(recordings);
            edges(recordings, total);
            phase.close();
            phase = CgTrace.zone(CgChannels.GL_DETAIL, BUILD_ORDER);
            cull(total);
            int steps = topological(total);
            if (GATHERS) gather(steps, total);

            CgFrame frame = takeRecycled();
            if (frame == null) frame = new CgFrame();
            frame.steps(steps);
            for (int s = 0; s < steps; s++) {
                CgPass pass = passes[order[s]];
                frame.steps[s] = pass;
                pass.hold();
                frame.outlives[s] = writesOutliving[order[s]];
                frame.kernels |= pass instanceof CgComputePass || pass instanceof CgPass.BufferFill
                        || pass instanceof CgPass.BufferUpdate || pass instanceof CgPass.BufferCopy;
            }
            phase.close();
            phase = CgTrace.zone(CgChannels.GL_DETAIL, BUILD_LIFETIMES);
            lifetimes(frame, steps);
            phase.close();
            phase = CgTrace.zone(CgChannels.GL_DETAIL, BUILD_ACCESSES);
            accesses(frame, recordings, steps);
            carried(frame, recordings, steps);
            phase.close();
            phase = CgTrace.zone(CgChannels.GL_DETAIL, BUILD_PACK);

            for (int s = 0; s < steps; s++) {
                if (frame.steps[s] instanceof CgRasterPass raster) {
                    CgFrame.Raster packed = frame.raster(s);
                    pack(raster, frame, packed);
                    frame.batches += packed.count;
                    frame.draws += packed.draws;
                } else if (frame.steps[s] instanceof CgComputePass compute) {
                    pack(compute, frame, frame.compute(s));
                }
            }
            phase.close();
            Arrays.fill(passes, 0, total, null);
            slots.clear();
            resources.clear();

            CgTrace.add(CgChannels.GL, PASSES, steps);
            CgTrace.add(CgChannels.GL, BATCHES, frame.batches);
            CgTrace.add(CgChannels.GL, DRAWS, frame.draws);
            CgTrace.add(CgChannels.GL, SNAPSHOTS, frame.bindings.size());
            long instances = 0;
            for (int k = 0; k < KINDS; k++) instances += frame.instanceFloats[k] / CgInstanceKind.of(k).floats();
            CgTrace.add(CgChannels.GL, INSTANCES, instances);
            return frame;
        }
    }

    /**
     * What the recordings carry beside their passes: each release freed after the last step touching it, or before the
     * first where none does; each compile, run before the first step.
     */
    private static void carried(CgFrame frame, List<CgRecording> recordings, int steps) {
        for (int r = 0; r < recordings.size(); r++) {
            CgRecording rec = recordings.get(r);
            for (int i = 0; i < rec.releaseCount(); i++) {
                CgGraphResource released = rec.releaseAt(i);
                int last = -1;
                for (int s = 0; s < steps; s++) {
                    for (int a = frame.accessFrom[s]; a < frame.accessFrom[s + 1]; a++) {
                        if (CgGraphResource.resourceOf(frame.accessView[a]) == released) last = s;
                    }
                }
                frame.release(released, last);
            }
            for (int i = 0; i < rec.compileCount(); i++) {
                frame.compiles.add(rec.compileAt(i));
                frame.compileRequests.add(rec.compileRequest(i));
            }
        }
    }

    /** Takes back a frame once it has executed; it must not be used again. Any thread. */
    public void recycle(CgFrame frame) {
        for (int s = 0; s < frame.stepCount; s++) frame.steps[s].release();
        frame.clear();
        synchronized (this) {
            if (recycledCount == recycled.length) recycled = Arrays.copyOf(recycled, recycledCount * 2);
            recycled[recycledCount++] = frame;
        }
    }

    @Nullable
    private synchronized CgFrame takeRecycled() {
        if (recycledCount == 0) return null;
        CgFrame frame = recycled[--recycledCount];
        recycled[recycledCount] = null;
        return frame;
    }

    private int flatten(List<CgRecording> recordings) {
        int total = 0;
        for (int r = 0; r < recordings.size(); r++) total += recordings.get(r).passCount();
        if (passes.length < total) passes = new CgPass[Math.max(total, passes.length * 2)];
        if (base.length < recordings.size()) base = new int[Math.max(recordings.size(), base.length * 2)];
        for (int r = 0, at = 0; r < recordings.size(); r++) {
            base[r] = at;
            CgRecording rec = recordings.get(r);
            for (int p = 0; p < rec.passCount(); p++) passes[at++] = rec.pass(p);
        }
        if (out.length < total) {
            out = grow(out, total);
            in = grow(in, total);
            uses = grow(uses, total);
            eventRecording = grow(eventRecording, total);
            eventIndex = grow(eventIndex, total);
        }
        if (writesOutliving.length < total) writesOutliving = new boolean[Math.max(total, writesOutliving.length * 2)];
        for (int p = 0; p < total; p++) {
            out[p].clear();
            in[p].clear();
            uses[p].clear();
            eventRecording[p].clear();
            eventIndex[p].clear();
            writesOutliving[p] = false;
        }
        return total;
    }

    /** A read after the write it sees; a write after the reads and the write before it. */
    private void edges(List<CgRecording> recordings, int total) {
        lastWriter.clear();
        for (int r = 0; r < recordings.size(); r++) {
            CgRecording rec = recordings.get(r);
            for (int e = 0; e < rec.eventCount(); e++) {
                int p = base[r] + rec.eventPass(e);
                CgGraphResource resource = rec.eventResource(e);
                eventRecording[p].add(r);
                eventIndex[p].add(e);
                Integer slot = slots.get(resource);
                if (slot == null) {
                    slot = CgBoxedInts.of(resources.size());
                    slots.put(resource, slot);
                    resources.add(resource);
                    if (readers.size() <= slot) readers.add(new IntList());
                    readers.get(slot).clear();
                    lastWriter.add(-1);
                }
                int t = slot;
                uses[p].add(t);
                int writer = lastWriter.get(t);
                if (writer >= 0 && writer != p) edge(writer, p);
                if (rec.eventType(e) == CgRecording.READ) {
                    readers.get(t).add(p);
                } else {
                    if (resource.outlivesFrame()) writesOutliving[p] = true;
                    IntList since = readers.get(t);
                    for (int i = 0; i < since.size; i++) if (since.get(i) != p) edge(since.get(i), p);
                    since.clear();
                    lastWriter.set(t, p);
                }
            }
        }
    }

    /** Keeps what has an effect beyond the frame, and everything it depends on. */
    private void cull(int total) {
        if (needed.length < total) needed = new boolean[Math.max(total, needed.length * 2)];
        Arrays.fill(needed, 0, total, false);
        stack.clear();
        for (int p = 0; p < total; p++) {
            if (passes[p].sideEffect() || writesOutliving[p]) {
                needed[p] = true;
                stack.add(p);
            }
        }
        while (stack.size > 0) {
            int p = stack.pop();
            for (int i = 0; i < in[p].size; i++) {
                int q = in[p].get(i);
                if (!needed[q]) {
                    needed[q] = true;
                    stack.add(q);
                }
            }
        }
    }

    /**
     * Kahn's algorithm over the passes still needed. Among the passes ready together, an async pass and what it
     * depends on go first and what depends on it last, so the work between overlaps it; then creation order.
     */
    private int topological(int total) {
        if (indegree.length < total) {
            indegree = new int[Math.max(total, indegree.length * 2)];
            order = new int[indegree.length];
            rank = new int[indegree.length];
            ready = new IntHeap(indegree.length);
        }
        Arrays.fill(indegree, 0, total, 0);
        int count = 0;
        for (int p = 0; p < total; p++) {
            if (!needed[p]) continue;
            count++;
            for (int i = 0; i < out[p].size; i++) if (needed[out[p].get(i)]) indegree[out[p].get(i)]++;
        }
        rank(total);
        ready.size = 0;
        for (int p = 0; p < total; p++) if (needed[p] && indegree[p] == 0) ready.push(rank[p]);
        int at = 0;
        while (ready.size > 0) {
            int p = ready.pop() & INDEX;
            order[at++] = p;
            for (int i = 0; i < out[p].size; i++) {
                int q = out[p].get(i);
                if (needed[q] && --indegree[q] == 0) ready.push(rank[q]);
            }
        }
        if (at < count) {
            StringBuilder stuck = new StringBuilder();
            for (int p = 0; p < total; p++) if (needed[p] && indegree[p] > 0) stuck.append(' ').append(passes[p]);
            throw new IllegalStateException("passes read what each other write:" + stuck);
        }
        return count;
    }

    /**
     * Brings raster passes into one target together, so the frame compiler can run them as one render pass (Unreal RDG's
     * {@code MergeRenderPasses}, which only merges passes already adjacent). A run of passes into a target sinks past
     * the passes after it that depend on none of it, to the next pass that can continue it. A kept layer's walk
     * recorded in the middle of its parent's drawing then runs first, and the parent's two halves meet.
     */
    private void gather(int steps, int total) {
        if (gatherMark.length < total) gatherMark = new int[Math.max(total, gatherMark.length * 2)];
        for (int i = 0; i < steps; i++) {
            if (!(passes[order[i]] instanceof CgRasterPass last) || last.target == null) continue;
            // The run ending here, every pass of it into this target
            int start = i;
            while (start > 0 && passes[order[start - 1]] instanceof CgRasterPass before && sameTarget(before, last)) {
                start--;
            }
            int stamp = ++gatherStamp;
            for (int r = start; r <= i; r++) gatherMark[order[r]] = stamp;
            int limit = Math.min(steps, i + 1 + GATHER_REACH);
            for (int j = i + 1; j < limit; j++) {
                CgPass next = passes[order[j]];
                if (next instanceof CgRasterPass raster && raster.target == last.target) {
                    if (j > i + 1 && continues(last, raster)) {
                        // The passes between go first, the run after them, just before the pass continuing it
                        int run = i - start + 1, between = j - i - 1;
                        System.arraycopy(order, start, moved(run), 0, run);
                        System.arraycopy(order, i + 1, order, start, between);
                        System.arraycopy(gatherScratch, 0, order, start + between, run);
                        i = start + between + run - 1;
                        CgTrace.add(CgChannels.GL, GATHERED, 1);
                    } else if (j > i + 1) {
                        CgTrace.add(CgChannels.GL, GATHER_REFUSED, 1);
                    }
                    break;
                }
                if (dependsOnMarked(order[j], stamp)) break;
            }
        }
    }

    private int[] gatherScratch = new int[16];

    private int[] moved(int run) {
        if (gatherScratch.length < run) gatherScratch = new int[Math.max(run, gatherScratch.length * 2)];
        return gatherScratch;
    }

    private boolean dependsOnMarked(int pass, int stamp) {
        IntList from = in[pass];
        for (int k = 0; k < from.size; k++) if (gatherMark[from.get(k)] == stamp) return true;
        return false;
    }

    private static boolean sameTarget(CgRasterPass a, CgRasterPass b) {
        return a.target == b.target && a.level == b.level && a.layer == b.layer;
    }

    /** Whether {@code next} loads what {@code last} left and adds to it, as a render pass continued would. */
    private static boolean continues(CgRasterPass last, CgRasterPass next) {
        return sameTarget(last, next) && !next.load.clears() && !next.replacesTarget() && next.colorFrom() == null
                && next.depthFrom() == null;
    }

    /**
     * Each needed pass's heap key: its class above its creation index. 0 for an async pass and every pass it depends
     * on, 2 for every pass depending on one and on none, 1 for the rest; all 1 when no pass is async.
     */
    private void rank(int total) {
        if (feeds.length < total) {
            feeds = new boolean[Math.max(total, feeds.length * 2)];
            follows = new boolean[feeds.length];
        }
        Arrays.fill(feeds, 0, total, false);
        Arrays.fill(follows, 0, total, false);
        boolean any = false;
        for (int p = 0; p < total; p++) {
            if (needed[p] && passes[p] instanceof CgComputePass compute && (compute.isAsync() || CgExecutor.ASYNC_ALL)) {
                feeds[p] = true;
                any = true;
            }
        }
        if (any) {
            walk(feeds, follows, out, total);   // from the async passes alone, before the next walk widens feeds
            walk(feeds, feeds, in, total);
        }
        for (int p = 0; p < total; p++) rank[p] = (feeds[p] ? 0 : follows[p] ? 2 : 1) << CLASS_SHIFT | p;
    }

    /** Marks in {@code set} every needed pass reachable along {@code edges} from a pass in {@code from}. */
    private void walk(boolean[] from, boolean[] set, IntList[] edges, int total) {
        stack.clear();
        for (int p = 0; p < total; p++) if (from[p]) stack.add(p);
        while (stack.size > 0) {
            int p = stack.pop();
            for (int i = 0; i < edges[p].size; i++) {
                int q = edges[p].get(i);
                if (needed[q] && !set[q]) {
                    set[q] = true;
                    stack.add(q);
                }
            }
        }
    }

    /** When each transient lives, in the executed order. */
    private void lifetimes(CgFrame frame, int steps) {
        int n = resources.size();
        if (firstUse.length < n) {
            firstUse = new int[Math.max(n, firstUse.length * 2)];
            lastUse = new int[firstUse.length];
        }
        Arrays.fill(firstUse, 0, n, -1);
        for (int s = 0; s < steps; s++) {
            IntList used = uses[order[s]];
            for (int i = 0; i < used.size; i++) {
                int t = used.get(i);
                if (!resources.get(t).isTransient()) continue;
                if (firstUse[t] < 0) firstUse[t] = s;
                lastUse[t] = s;
            }
        }
        int count = 0;
        for (int t = 0; t < n; t++) if (firstUse[t] >= 0) count++;
        frame.lifetimes(count);
        for (int t = 0, i = 0; t < n; t++) {
            if (firstUse[t] < 0) continue;
            frame.transients.add(resources.get(t));
            frame.acquireAt[i] = firstUse[t];
            frame.releaseAfter[i] = lastUse[t];
            i++;
        }
    }

    /**
     * What each step accesses, every resource once with its access bits joined: what the executor derives barriers
     * from. A view — a history's previous version — is kept as named, since it is other storage.
     */
    private void accesses(CgFrame frame, List<CgRecording> recordings, int steps) {
        frame.accessFrom(steps);
        for (int s = 0; s < steps; s++) {
            int p = order[s];
            frame.accessFrom[s] = frame.accessCount;
            for (int i = 0; i < eventIndex[p].size; i++) {
                CgRecording rec = recordings.get(eventRecording[p].get(i));
                int e = eventIndex[p].get(i);
                frame.access(frame.accessFrom[s], rec.eventView(e), rec.eventAccess(e));
            }
        }
        frame.accessFrom[steps] = frame.accessCount;
        frame.nextAccesses(steps);
    }

    private void pack(CgComputePass pass, CgFrame frame, CgFrame.Compute packed) {
        List<CgDispatch> dispatches = pass.dispatches();
        packed.size(dispatches.size());
        CgFrameBindings constants = CgPassConstants.blocks(frame.bindings.begin(), pass.constants, 0,
                CgDepthConvention.reversed(), constantsScratch);
        CgGraphTexture depthFrom = pass.depthFrom();
        if (depthFrom != null) {
            frame.readsCurrentDepth |= usesCurrent(depthFrom);
        }
        packed.constants = constants.end();
        for (int d = 0; d < dispatches.size(); d++) {
            CgDispatch dispatch = dispatches.get(d);
            CgFrameBindings values = frame.bindings.begin();
            if (dispatch.values != null) values.block(CgBindingModel.MATERIAL_BLOCK, dispatch.values, 0, dispatch.values.length);
            CgPropertyBlock block = dispatch.kernel.compute().properties();
            for (int unit = 0; unit < dispatch.samplers.length; unit++) {
                CgTexture texture = dispatch.samplers[unit] != null ? dispatch.samplers[unit] : block.defaultTexture(unit);                if (texture != null) values.texture(unit, texture);
            }
            // Each dispatch's values are its own: interning would hash every float to find no equal.
            packed.bindings[d] = values.endUnique();
        }
    }

    private void pack(CgRasterPass pass, CgFrame frame, CgFrame.Raster packed) {
        commandsPacked = !pass.commandLists().isEmpty();
        if (commandsPacked) {
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.GL_DETAIL, PACK_COMMANDS)) {
                packCommands(pass, frame, packed);
            }
        } else {
            packChunks(pass, frame, packed);
        }
        CgTrace.Zone part = CgTrace.zone(CgChannels.GL_DETAIL, PACK_COPIES);
        boolean writesDepth = pass.load.clearsDepth();
        for (int b = 0; b < packed.count && !writesDepth; b++) {
            writesDepth = (writesOf(CgPipeline.byId(packed.pipeline[b]), pass.state) & CgSceneCopies.DEPTH) != 0;
        }
        packed.writesDepth = writesDepth;
        placeCopies(pass, packed);
        frame.kernels |= packed.indirects > 0;   // an indirect draw's command is a kernel's
        part.close();
        packTail(pass, frame, packed);
    }

    /** Whether the pass packing now drew commands, which have no screen bounds: their copies are whole. */
    private boolean commandsPacked;

    /**
     * A pass's mesh draw commands, straight into batches in their order: a command a batch, but where the next merges
     * with it ({@link CgDrawCommands#merges}), adding its ids to the batch's instances. Unreal's dynamic instancing.
     */
    private void packCommands(CgRasterPass pass, CgFrame frame, CgFrame.Raster packed) {
        List<CgDrawCommands> lists = pass.commandLists();
        int most = 0;
        for (int l = 0; l < lists.size(); l++) most += lists.get(l).size();
        packed.size(most);
        packed.draws = 0;
        boolean groups = CgTrace.isEnabled(CgChannels.GPU_GROUPS);
        int b = -1;
        for (int l = 0; l < lists.size(); l++) {
            CgDrawCommands list = lists.get(l);
            CgPrimitiveTable table = list.table();
            int base = table != null && table.count() > 0 ? frame.primitivesOf(table) : 0;
            int last = -1;
            for (int i = 0; i < list.size(); i++) {
                int c = list.at(i);
                CgDrawChunk chunk = list.paintedChunk(c);
                if (chunk != null) {
                    // Painted draws in a row under one pipeline and bindings are one instanced draw: order holds
                    int d = list.paintedDraw(c);
                    if (b < 0 || !packPainted(frame, packed, b, chunk, d, true)) {
                        packPainted(frame, packed, ++b, chunk, d, false);
                    }
                    last = -1;
                    continue;
                }
                if (last >= 0 && list.merges(last, c)) {
                    packIds(frame, packed, b, list, c, base);
                    continue;
                }
                b++;
                last = c;
                packed.pipeline[b] = list.pipeline(c);
                packed.binding[b] = frame.bindings.add(list.binding(c));
                packed.kind[b] = OBJECT;
                packed.reads |= CgPipeline.byId(packed.pipeline[b]).engineBuffers();
                packed.mesh[b] = list.mesh(c);
                packed.submesh[b] = list.rangeSubmesh(c);
                packed.rangeFirst[b] = list.rangeFirst(c);
                packed.rangeCount[b] = list.rangeCount(c);
                packed.scissor[b] = CgRasterPass.INHERIT;
                packed.group[b] = groups ? list.group(c) : -1;
                int slot = 0;
                for (int s = 0; s < CgDrawChunk.BUFFERS; s++) {
                    if (list.buffer(c, s) == null) continue;
                    packed.buffers[b * CgDrawChunk.BUFFERS + slot] = list.buffer(c, s);
                    packed.bufferAt[b * CgDrawChunk.BUFFERS + slot++] = list.bufferAt(c, s);
                }
                switch (list.objectKind(c)) {
                    case CgDrawCommands.SCENE, CgDrawCommands.FRAME -> {
                        packed.first[b] = frame.instanceFloats[OBJECT] / 2;
                        packIds(frame, packed, b, list, c, base);
                    }
                    case CgDrawCommands.GPU_IDS -> {
                        if (slot == CgDrawChunk.BUFFERS) throw new IllegalStateException(pass + ": a command of ids binds no more buffers");
                        packed.buffers[b * CgDrawChunk.BUFFERS + slot] = list.objectBuffer(c);
                        packed.bufferAt[b * CgDrawChunk.BUFFERS + slot] = CgBindingModel.OBJECT_IDS;
                        packed.ownIds[b] = true;
                        packed.first[b] = list.objectFirst(c);
                        packed.instances[b] = list.objectCount(c);
                    }
                    case CgDrawCommands.RECORDS -> {
                        packed.objects[b] = list.objectBuffer(c);
                        packed.first[b] = list.objectFirst(c);
                        packed.instances[b] = list.objectCount(c);
                        frame.identityIds = Math.max(frame.identityIds, list.objectFirst(c) + list.objectCount(c));
                    }
                    default -> throw new IllegalStateException(pass + ": a command names no object to draw");
                }
                if (list.indirectCount(c) != null) {
                    packed.counts[b] = list.indirectCount(c);
                    packed.countOffsets[b] = list.indirectOffset(c);
                    packed.countModes[b] = list.indirectMode(c).ordinal() | list.indirectFactor(c) << 2;
                    packed.indirects++;
                }
            }
            packed.draws += list.size();
        }
        packed.count = b + 1;
    }

    /**
     * Draw {@code d} of a painting's chunk as batch {@code b}: begun there, or ({@code join}) appended to it where the
     * batch draws the same way and ends where these records begin. Answers whether it did.
     */
    private static boolean packPainted(CgFrame frame, CgFrame.Raster packed, int b, CgDrawChunk chunk, int d, boolean join) {
        CgInstanceKind k = chunk.kind(d);
        int ki = k.ordinal(), floats = k.floats();
        int binding = frame.bindings.add(chunk.binding(d));
        if (join) {
            if (packed.pipeline[b] != chunk.pipeline(d) || packed.binding[b] != binding || packed.kind[b] != ki
                    || packed.mesh[b] != chunk.mesh(d) || packed.submesh[b] != chunk.rangeSubmesh(d)
                    || packed.rangeFirst[b] != chunk.rangeFirst(d) || packed.rangeCount[b] != chunk.rangeCount(d)
                    || (packed.first[b] + packed.instances[b]) * floats != frame.instanceFloats[ki]) {
                return false;
            }
        } else {
            packed.pipeline[b] = chunk.pipeline(d);
            packed.binding[b] = binding;
            packed.kind[b] = ki;
            packed.reads |= CgPipeline.byId(chunk.pipeline(d)).engineBuffers();
            packed.mesh[b] = chunk.mesh(d);
            packed.submesh[b] = chunk.rangeSubmesh(d);
            packed.rangeFirst[b] = chunk.rangeFirst(d);
            packed.rangeCount[b] = chunk.rangeCount(d);
            packed.scissor[b] = CgRasterPass.INHERIT;
            packed.group[b] = -1;
            packed.first[b] = frame.instanceFloats[ki] / floats;
        }
        int length = chunk.instances(d) * floats;
        frame.reserve(ki, length);
        System.arraycopy(chunk.data(k), chunk.first(d) * floats, frame.instances[ki], frame.instanceFloats[ki], length);
        frame.instanceFloats[ki] += length;
        packed.kinds |= 1 << ki;
        packed.instances[b] += chunk.instances(d);
        return true;
    }

    /** Command {@code c}'s ids into the frame's id stream as batch {@code b}'s next instances, each with its material's slot. */
    private static void packIds(CgFrame frame, CgFrame.Raster packed, int b, CgDrawCommands list, int c, int base) {
        int n = list.objectCount(c), from = list.objectFirst(c);
        int add = list.objectKind(c) == CgDrawCommands.FRAME ? base : 0;
        float material = Float.intBitsToFloat(frame.bindings.slotOf(packed.binding[b]));
        frame.reserve(OBJECT, n * 2);
        float[] to = frame.instances[OBJECT];
        int[] ids = list.ids();
        for (int k = 0, at = frame.instanceFloats[OBJECT]; k < n; k++, at += 2) {
            to[at] = Float.intBitsToFloat(ids[from + k] + add);
            to[at + 1] = material;
        }
        frame.instanceFloats[OBJECT] += n * 2;
        packed.instances[b] += n;
        packed.kinds |= 1 << OBJECT;
    }

    /** A pass's chunks: batched by the batcher, their instances and records copied into the frame's. */
    private void packChunks(CgRasterPass pass, CgFrame frame, CgFrame.Raster packed) {
        CgTrace.Zone part = CgTrace.zone(CgChannels.GL_DETAIL, PACK_BATCH);
        batcher.reset(pass.order);
        boolean groups = CgTrace.isEnabled(CgChannels.GPU_GROUPS);   // only then may a group split a batch
        int refs = 0;
        List<CgDrawChunk> chunks = pass.chunkList();
        CgDrawData places = pass.recording.drawData() != null ? pass.recording.drawData() : NO_DATA;
        for (int c = 0; c < chunks.size(); c++) {
            CgDrawChunk chunk = chunks.get(c);
            int scissor = pass.chunkScissor(c);
            // Draws reorder only among those whose relative position cannot change: the nearest movable node's.
            int domain = places.domain(chunk.spatial());
            for (int d = 0; d < chunk.draws(); d++) {
                int binding = frame.bindings.add(chunk.binding(d));
                if (refs == refChunk.length) {
                    refChunk = Arrays.copyOf(refChunk, refs * 2);
                    refDraw = Arrays.copyOf(refDraw, refs * 2);
                }
                refChunk[refs] = chunk;
                refDraw[refs] = d;
                places.boundsInDomain(chunk.spatial(), chunk.x0(d), chunk.y0(d), chunk.x1(d), chunk.y1(d), domainBounds);
                batcher.add(chunk.pipeline(d), binding, chunk.kind(d), chunk.mesh(d), chunk.rangeSubmesh(d),
                        chunk.rangeFirst(d), chunk.rangeCount(d),
                        chunk.indirectCount(d) != null || chunk.objects(d) != null || chunk.buffer(d, 0) != null,
                        groups ? chunk.gpuGroup(d) : -1,
                        domain, scissor,
                        domainBounds[0], domainBounds[1], domainBounds[2], domainBounds[3], chunk.sortKey(d), refs);
                refs++;
            }
        }
        batcher.finish();
        part.close();
        part = CgTrace.zone(CgChannels.GL_DETAIL, PACK_INSTANCES);

        int n = batcher.batches();
        packed.size(n);
        packed.draws = refs;
        for (int b = 0; b < n; b++) {
            CgInstanceKind k = batcher.batchKind(b);
            int floats = k.floats();
            int ki = k.ordinal();
            packed.pipeline[b] = batcher.batchPipeline(b);
            packed.binding[b] = batcher.batchBinding(b);
            packed.kind[b] = ki;
            packed.reads |= CgPipeline.byId(packed.pipeline[b]).engineBuffers();
            packed.mesh[b] = (CgMesh) batcher.batchMesh(b);
            packed.submesh[b] = batcher.batchSubmesh(b);
            packed.rangeFirst[b] = batcher.batchRangeFirst(b);
            packed.rangeCount[b] = batcher.batchRangeCount(b);
            packed.scissor[b] = batcher.batchScissor(b);
            packed.group[b] = batcher.batchGroup(b);
            packed.first[b] = frame.instanceFloats[ki] / floats;
            for (int i = batcher.batchStart(b); i < batcher.batchEnd(b); i++) {
                CgDrawChunk chunk = refChunk[batcher.ref(i)];
                int d = refDraw[batcher.ref(i)];
                if (chunk.objects(d) != null) {
                    // Its own records, bound where the table is and read through identity ids
                    packed.objects[b] = chunk.objects(d);
                    packed.first[b] = chunk.first(d);
                    frame.identityIds = Math.max(frame.identityIds, chunk.first(d) + chunk.instances(d));
                } else if (ki == OBJECT) {
                    // Each id the frame's table's, and beside it its material's arena slot, given now: a replay of an
                    // old recording names a slot that holds its values this frame
                    int base = frame.primitivesOf(chunk.primitives()), ids = chunk.instances(d);
                    float material = Float.intBitsToFloat(frame.bindings.slotOf(packed.binding[b]));
                    frame.reserve(ki, ids * 2);
                    float[] from = chunk.data(k), to = frame.instances[ki];
                    for (int r = chunk.first(d), at = frame.instanceFloats[ki], end = r + ids; r < end; r++, at += 2) {
                        to[at] = Float.intBitsToFloat(Float.floatToRawIntBits(from[r * 2]) + base);
                        to[at + 1] = material;
                    }
                    frame.instanceFloats[ki] += ids * 2;
                    packed.kinds |= 1 << ki;
                } else {
                    int length = chunk.instances(d) * floats;
                    frame.reserve(ki, length);
                    System.arraycopy(chunk.data(k), chunk.first(d) * floats, frame.instances[ki], frame.instanceFloats[ki], length);
                    frame.instanceFloats[ki] += length;
                    packed.kinds |= 1 << ki;
                }
                packed.instances[b] += chunk.instances(d);
                for (int slot = 0; slot < CgDrawChunk.BUFFERS; slot++) {
                    if (chunk.buffer(d, slot) == null) continue;
                    packed.buffers[b * CgDrawChunk.BUFFERS + slot] = chunk.buffer(d, slot);
                    packed.bufferAt[b * CgDrawChunk.BUFFERS + slot] = chunk.bufferAt(d, slot);
                }
                if (chunk.indirectCount(d) != null) {
                    packed.counts[b] = chunk.indirectCount(d);
                    packed.countOffsets[b] = chunk.indirectOffset(d);
                    packed.countModes[b] = chunk.indirectMode(d).ordinal() | chunk.indirectFactor(d) << 2;
                    if (chunk.indirectEach(d)) {
                        int records = chunk.instances(d);
                        if (packed.eachCount + records > packed.eachOffsets.length) {
                            packed.eachOffsets = Arrays.copyOf(packed.eachOffsets,
                                    Math.max(packed.eachOffsets.length * 2, packed.eachCount + records));
                        }
                        packed.eachFrom[b] = packed.eachCount;
                        for (int r = 0; r < records; r++) packed.eachOffsets[packed.eachCount++] = chunk.recordCount(d, r);
                        packed.indirects += records;
                    } else {
                        packed.indirects++;
                    }
                }
            }
        }
        Arrays.fill(refChunk, 0, refs, null);
        part.close();
    }

    /** What every pass packs after its batches: its recording's tables and its constants' snapshot. */
    private void packTail(CgRasterPass pass, CgFrame frame, CgFrame.Raster packed) {
        CgTrace.Zone part = CgTrace.zone(CgChannels.GL_DETAIL, PACK_TABLES);
        packed.data = frame.frozenOf(pass.recording, valuesOf.get(pass.recording));
        part.close();
        part = CgTrace.zone(CgChannels.GL_DETAIL, PACK_CONSTANTS);
        CgFrameBindings constants = CgPassConstants.blocks(frame.bindings.begin(), pass.constants, 0,
                CgDepthConvention.reversed(), constantsScratch);
        boolean lightmap = false, media = false, localLights = false, occlusion = false;
        for (int i = 0; i < pass.textureCount(); i++) {
            constants.texture(pass.textureSlot(i), pass.texture(i));
            lightmap |= pass.textureSlot(i) == CgBindingModel.LIGHTMAP;
            media |= pass.textureSlot(i) == CgBindingModel.MEDIA;
            localLights |= pass.textureSlot(i) == CgBindingModel.LOCAL_LIGHTS;
            occlusion |= pass.textureSlot(i) == CgBindingModel.AMBIENT_OCCLUSION;
        }
        // A pass with no world lights nothing, and nothing in the air dims it: cg_Lightmap and cg_Media read white.
        if (!lightmap && CgFallbackTextures.WHITE_1x1 != null) {
            constants.texture(CgBindingModel.LIGHTMAP, CgFallbackTextures.WHITE_1x1);
        }
        if (!media && CgFallbackTextures.WHITE_VOLUME != null) {
            constants.texture(CgBindingModel.MEDIA, CgFallbackTextures.WHITE_VOLUME);
        }
        if (!localLights && CgFallbackTextures.BLACK_VOLUME != null) {
            constants.texture(CgBindingModel.LOCAL_LIGHTS, CgFallbackTextures.BLACK_VOLUME);
        }
        // Nothing occludes a pass the scene's ambient occlusion did not run for
        if (!occlusion && CgFallbackTextures.WHITE_1x1 != null) {
            constants.texture(CgBindingModel.AMBIENT_OCCLUSION, CgFallbackTextures.WHITE_1x1);
        }
        // The records of the scene the pass's view draws (the client's for any other pass), or the device's empty buffer
        CgGpuScene drawn = pass.scene;
        CgBufferHandle sceneRecords = (drawn != null ? drawn : CgScene.client().gpu()).records();
        if (sceneRecords != null) constants.storage(CgBindingModel.SCENE_OBJECTS, sceneRecords);
        if (pass.depthFrom() != null) frame.readsCurrentDepth |= usesCurrent(pass.depthFrom());
        if (pass.colorFrom() != null) {
            frame.readsCurrentDepth |= pass.colorFrom().isCurrent();
        }
        // Drawn with the current target's depth: the execution needs that target opened, noted before any pass binds.
        if (pass.depthBeside() != null && pass.depthBeside().isCurrent()) {
            frame.readsCurrentDepth = true;
        }
        if (pass.target == null || pass.target.isCurrent()) frame.rastersCurrent = true;
        else frame.rastersOther = true;
        packed.constants = constants.end();
        part.close();
    }

    private static final int PACK_COMMANDS = CgTrace.name("graph.pack.commands");
    private static final int PACK_BATCH = CgTrace.name("graph.pack.batch"), PACK_INSTANCES = CgTrace.name("graph.pack.instances"),
            PACK_COPIES = CgTrace.name("graph.pack.copies"), PACK_TABLES = CgTrace.name("graph.pack.tables"),
            PACK_CONSTANTS = CgTrace.name("graph.pack.constants");

    /**
     * Where the pass copies its target for draws sampling it, and how much. Depth is copied whole, before a reader of
     * what a draw since the last copy wrote. Colour is copied before a reader whose rect, its bounds grown by its
     * shader's {@code SceneColorMargin}, the last copy does not hold or a draw since wrote into; the readers after it,
     * up to the next draw that writes colour without reading it, share the copy, which covers all their rects. A
     * reader's own colour writes leave what it reads clean, so readers in a row never see each other's colour (Unreal's
     * distortion), except a blend mode's ({@code CgPipeline.blendsBehind}), which sees every write in its rect, and a
     * backdrop reader's ({@code CG_SCENE_COLOR_BLURRED}): it sees everything drawn before it, as
     * CSS's backdrop-filter, so glass over glass shows the first pane, and a copy before it is built with its mip
     * chain. Any depth write, a reader's too, is seen by the next depth reader. A depth copy no draw of the pass wrote before is
     * {@link CgSceneCopies#CLEAN}: the target's depth as the pass found it, which the executor may share between passes.
     */
    private void placeCopies(CgRasterPass pass, CgFrame.Raster packed) {
        int sampled = (pass.readsOwnColor() ? CgSceneCopies.COLOR : 0) | (pass.readsOwnDepth() ? CgSceneCopies.DEPTH : 0);
        packed.copyValues = null;
        if (sampled == 0) return;
        float width = CgPassConstants.width(pass.constants), height = CgPassConstants.height(pass.constants);
        // A pass into part of a layer is not in its target's pixels: its copies are whole.
        boolean regions = width > 0f && height > 0f && pass.viewOwner() == 0 && pass.viewX() == 0f && pass.viewY() == 0f;
        int depthUnseen = sampled & CgSceneCopies.DEPTH;
        boolean depthWritten = pass.load.clearsDepth();
        int run = -1;   // the batch holding the copy the current readers share
        boolean copied = false, lastPyramid = false;
        clear(dirty);
        for (int b = 0; b < packed.count; b++) {
            CgPipeline pipeline = CgPipeline.byId(packed.pipeline[b]);
            int reads = sampled & readsOf(pipeline);
            int writes = sampled & writesOf(pipeline, pass.state);
            if ((reads & depthUnseen) != 0) {
                packed.copyBefore[b] |= depthWritten ? CgSceneCopies.DEPTH : CgSceneCopies.DEPTH | CgSceneCopies.CLEAN;
                depthUnseen = 0;
            }
            if ((reads & CgSceneCopies.COLOR) != 0) {
                // NaN before its shader parses: the whole target. One texel more for the linear filter.
                float share = pipeline.shader().sceneColorMargin();
                boolean blur = pipeline.readsSceneColorBlur();
                // A backdrop and a blend mode see everything drawn before them, other readers included
                boolean exact = blur || pipeline.blendsBehind();
                screenRect(pass, packed, b, regions && !Float.isNaN(share), width, height, share * height + 1f, rect);
                // What such a reader sees, its rect: a write since the copy there is one it must see
                boolean sees = exact && intersects(dirty, rect);
                // Its blur reads the chain, whose levels gather the whole target: the copy is whole
                if (blur) wholeRect(rect);
                if (!isEmpty(rect)) {
                    if (run >= 0 && !sees) {
                        union(packed.copyRect, run * 4, rect);
                        if (blur) packed.copyBefore[run] |= CgSceneCopies.PYRAMID;
                    } else if (run >= 0 || !copied || !contains(lastCopy, rect) || (exact ? sees : intersects(dirty, rect))
                            || blur && !lastPyramid) {
                        run = b;
                        copied = true;
                        packed.copyBefore[b] |= CgSceneCopies.COLOR | (blur ? CgSceneCopies.PYRAMID : 0);
                        System.arraycopy(rect, 0, packed.copyRect, b * 4, 4);
                        clear(dirty);
                    }
                }
            }
            if ((writes & CgSceneCopies.COLOR) != 0) {
                screenRect(pass, packed, b, regions, width, height, 0f, rect);
                union(dirty, 0, rect);
                if ((reads & CgSceneCopies.COLOR) == 0 && run >= 0) {
                    System.arraycopy(packed.copyRect, run * 4, lastCopy, 0, 4);
                    lastPyramid = (packed.copyBefore[run] & CgSceneCopies.PYRAMID) != 0;
                    run = -1;
                }
            }
            // A reader's depth write is seen by the next reader, unlike its colour: the distortion apply writes where it
            // read from, and the sky seal after it must test that, not the unbent depth.
            if ((writes & CgSceneCopies.DEPTH) != 0) {
                depthUnseen = sampled & CgSceneCopies.DEPTH;
                depthWritten = true;
            }
        }
    }

    /** {@code out} as the whole target, {@link #isWhole}'s form. */
    private static void wholeRect(int[] out) {
        out[0] = out[1] = 0;
        out[2] = out[3] = -1;
    }

    /**
     * Batch {@code b}'s bounds grown by {@code margin}, into {@code out} in GL pixels from the bottom left, cut to the
     * target; the whole target ({@link #isWhole}) where they are infinite or not in the target's pixels.
     */
    private void screenRect(CgRasterPass pass, CgFrame.Raster packed, int b, boolean regions, float width, float height, float margin, int[] out) {
        if (commandsPacked) {
            out[0] = out[1] = 0;
            out[2] = out[3] = -1;
            return;
        }
        int domain = batcher.batchBounds(b, batchBounds);
        if (regions && domain > 0) {
            // Under a node a compositor moves: where it stands as built, remembered in case it has moved by then
            CgDrawData places = pass.recording.drawData();
            CgPropertyValues values = valuesOf.get(pass.recording);
            places.boundsInRoot(domain, batchBounds, values);
            if (values != null) {
                packed.copyValues = values;
                packed.copyRevision = values.revision();
            }
        }
        float x0 = batchBounds[0], y0 = batchBounds[1], x1 = batchBounds[2], y1 = batchBounds[3];
        if (!regions || domain < 0 || x0 == Float.NEGATIVE_INFINITY || y0 == Float.NEGATIVE_INFINITY
                || x1 == Float.POSITIVE_INFINITY || y1 == Float.POSITIVE_INFINITY) {
            out[0] = out[1] = 0;
            out[2] = out[3] = -1;
            return;
        }
        // Bounds run down from the top; GL's rows run up from the bottom.
        int w = (int) Math.ceil(width), h = (int) Math.ceil(height);
        out[0] = Math.max(0, (int) Math.floor(x0 - margin));
        out[1] = Math.max(0, (int) Math.floor(height - (y1 + margin)));
        out[2] = Math.min(w, (int) Math.ceil(x1 + margin));
        out[3] = Math.min(h, (int) Math.ceil(height - (y0 - margin)));
    }

    /** A rect whose x1 is below 0 is the whole target, whatever its size. */
    static boolean isWhole(int[] r, int at) {
        return r[at + 2] < 0;
    }

    private static boolean isEmpty(int[] r) {
        return !isWhole(r, 0) && (r[2] <= r[0] || r[3] <= r[1]);
    }

    private static void clear(int[] r) {
        r[0] = r[1] = r[2] = r[3] = 0;
    }

    /** Unions {@code r} into the rect at {@code at} of {@code into}; an empty one there takes {@code r}. */
    private static void union(int[] into, int at, int[] r) {
        if (isWhole(into, at) || isEmpty(r)) return;
        if (isWhole(r, 0) || into[at + 2] <= into[at] || into[at + 3] <= into[at + 1]) {
            System.arraycopy(r, 0, into, at, 4);
            return;
        }
        into[at] = Math.min(into[at], r[0]);
        into[at + 1] = Math.min(into[at + 1], r[1]);
        into[at + 2] = Math.max(into[at + 2], r[2]);
        into[at + 3] = Math.max(into[at + 3], r[3]);
    }

    private static boolean contains(int[] outer, int[] r) {
        if (isWhole(outer, 0)) return true;
        if (isWhole(r, 0)) return false;
        return outer[0] <= r[0] && outer[1] <= r[1] && outer[2] >= r[2] && outer[3] >= r[3];
    }

    private static boolean intersects(int[] a, int[] r) {
        if (isEmpty(a) || isEmpty(r)) return false;
        if (isWhole(a, 0) || isWhole(r, 0)) return true;
        return a[0] < r[2] && r[0] < a[2] && a[1] < r[3] && r[1] < a[3];
    }

    private static int readsOf(CgPipeline pipeline) {
        return (pipeline.readsSceneColor() ? CgSceneCopies.COLOR : 0)
                | (pipeline.readsSceneDepth() ? CgSceneCopies.DEPTH : 0);
    }

    /** What a pipeline's draws write into the target: its own state, else the pass's; undeclared is a write. */
    private static int writesOf(CgPipeline pipeline, CgRenderState passState) {
        CgRenderState own = pipeline.state();
        List<CgColorMask> masks = own != null && !own.getColorMasks().isEmpty() ? own.getColorMasks()
                : passState != null ? passState.getColorMasks() : Collections.<CgColorMask>emptyList();
        boolean color = masks.isEmpty();
        for (int i = 0; i < masks.size(); i++) {
            CgColorMask mask = masks.get(i);
            color |= mask.r() || mask.g() || mask.b() || mask.a();
        }
        CgDepthState depth = own != null && own.getDepth() != null ? own.getDepth()
                : passState != null ? passState.getDepth() : null;
        return (color ? CgSceneCopies.COLOR : 0) | (depth == null || depth.write() ? CgSceneCopies.DEPTH : 0);
    }

    private void edge(int from, int to) {
        out[from].add(to);
        in[to].add(from);
    }

    private static IntList[] grow(IntList[] lists, int need) {
        IntList[] grown = Arrays.copyOf(lists, Math.max(need, lists.length * 2));
        for (int i = lists.length; i < grown.length; i++) grown[i] = new IntList();
        return grown;
    }

    private static final class IntList {
        int[] values = new int[8];
        int size;

        void add(int v) {
            if (size == values.length) values = Arrays.copyOf(values, size * 2);
            values[size++] = v;
        }

        int get(int i) {
            return values[i];
        }

        void set(int i, int v) {
            values[i] = v;
        }

        int pop() {
            return values[--size];
        }

        void clear() {
            size = 0;
        }
    }

    /** A binary min-heap of pass indices. */
    private static final class IntHeap {
        final int[] heap;
        int size;

        IntHeap(int capacity) {
            heap = new int[Math.max(1, capacity)];
        }

        void push(int v) {
            int i = size++;
            heap[i] = v;
            while (i > 0 && heap[(i - 1) / 2] > heap[i]) {
                int parent = (i - 1) / 2;
                int swap = heap[parent];
                heap[parent] = heap[i];
                heap[i] = swap;
                i = parent;
            }
        }

        int pop() {
            int top = heap[0];
            heap[0] = heap[--size];
            int i = 0;
            while (true) {
                int l = 2 * i + 1, r = l + 1, least = i;
                if (l < size && heap[l] < heap[least]) least = l;
                if (r < size && heap[r] < heap[least]) least = r;
                if (least == i) return top;
                int swap = heap[least];
                heap[least] = heap[i];
                heap[i] = swap;
                i = least;
            }
        }
    }

    private static final int OBJECT = CgInstanceKind.OBJECT.ordinal();

    /** Whether {@code texture} is the current target. */
    private static boolean usesCurrent(CgGraphTexture texture) {
        return texture.isCurrent();
    }
}
