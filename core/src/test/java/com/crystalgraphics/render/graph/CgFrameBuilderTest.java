package com.crystalgraphics.render.graph;

import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.material.CgMaterialState;
import com.crystalgraphics.material.CgMaterialProxy;
import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.material.CgMaterialTestSupport;
import com.crystalgraphics.render.draw.CgChunkBuilder;
import com.crystalgraphics.render.draw.CgDrawChunk;
import com.crystalgraphics.render.draw.CgInstanceKind;
import com.crystalgraphics.render.draw.CgOrder;
import com.crystalgraphics.render.draw.CgPassConstants;
import com.crystalgraphics.render.draw.CgPipeline;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.Assert.*;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.render.draw.CgMaterialBindings;

/**
 * render-graph G1: what the frame builder decides with no GL — order from reads and writes, culling, transient
 * lifetimes, batching and packing — including on a thread that is not the render thread.
 */
public class CgFrameBuilderTest {

    private static final String SOURCE = """
            #domain global
            Material { Queue Geometry }
            Properties {
                _Alpha ("Alpha", float) = 1
            }
            void vertex(out v2f o) { }
            void fragment(in v2f i, out vec4 fragColor) { fragColor = vec4(_Alpha); }
            """;

    private static final CgTextureDesc DESC = CgTextureDesc.of(64, 64, CgFormat.RGBA8_UNORM);
    private final CgPassConstants constants = new CgPassConstants().resolution(64, 64);
    private final CgFrameBuilder builder = new CgFrameBuilder();
    private CgMaterial material;
    private CgPipeline quads;

    @Before
    public void setUp() {
        CgMaterialTestSupport.resetShaderRegistry();
        material = CgMaterial.fromSource(SOURCE);
        quads = CgMaterialProxy.of(material).pipeline(CgInstanceKind.QUAD);
    }

    /** A chunk of quads, each one record whose first float is {@code tag}, laid left to right. */
    private CgDrawChunk quads(CgRecording rec, float tag, int count, float x) {
        CgChunkBuilder c = rec.chunks().begin();
        c.draw(quads, CgMaterialProxy.of(material).bindings());
        for (int i = 0; i < count; i++) {
            int at = c.instance();
            c.data()[at] = tag;
            c.bounds(x + i * 10, 0, x + i * 10 + 10, 10);
        }
        return c.end();
    }

    /** A chunk that samples {@code texture}: what compositing a layer records. */
    private CgDrawChunk sampling(CgRecording rec, CgTexture texture) {
        CgMaterialBindings bindings = CgMaterialBindings.builder().texture(0, texture).build();
        CgChunkBuilder c = rec.chunks().begin();
        c.draw(quads, bindings);
        c.instance();
        c.bounds(0, 0, 64, 64);
        return c.end();
    }

    private CgRasterPass raster(CgRecording rec, CgGraphTexture target) {
        return rec.raster("raster " + target.name()).color(target, CgLoad.load()).constants(constants).order(CgOrder.LOOKBACK);
    }

    private static final String READER = """
            #domain global
            Material { Queue Transparent  SceneColorMargin 0.05 }
            void vertex(out v2f o) { }
            void fragment(in v2f i, out vec4 fragColor) { fragColor = texture(cg_SceneColor, vec2(0.5)); }
            """;

    /** One draw of {@code pipeline} at sort key {@code key}. */
    private CgDrawChunk keyed(CgRecording rec, CgMaterial of, CgPipeline pipeline, long key) {
        return keyed(rec, of, pipeline, key, 0, 0, 10, 10);
    }

    /** As {@link #keyed(CgRecording, CgMaterial, CgPipeline, long)}, over a rect of the target, from its top left. */
    private CgDrawChunk keyed(CgRecording rec, CgMaterial of, CgPipeline pipeline, long key,
                              float x0, float y0, float x1, float y1) {
        CgChunkBuilder c = rec.chunks().begin();
        c.draw(pipeline, CgMaterialProxy.of(of).bindings()).sortKey(key);
        c.instance();
        c.bounds(x0, y0, x1, y1);
        return c.end();
    }

    /**
     * A blend mode composites with what is there, so a copy comes before each of its draws that overlaps anything drawn
     * since the last one, its own kind included; those that overlap nothing new share it.
     */
    @Test
    public void aBlendModesDrawSeesTheOnesBeforeIt() {
        CgMaterial multiply = CgMaterial.fromSource("""
                #domain ui
                Material { Primitive Element }
                void surface(in CgUiInput i, inout CgUiSurface s) {
                }
                """, CgMaterialState.builder().blend(CgBlendMode.MULTIPLY).twoSided().disableDepthTest().build());
        CgPipeline blends = CgMaterialProxy.of(multiply).pipeline(CgInstanceKind.ELEMENT);
        CgRecording rec = new CgRecording();
        CgGraphTexture t = CgGraphTexture.requested("t", DESC);
        CgRasterPass pass = rec.raster("raster t").color(t, CgLoad.load()).constants(constants).readsColor(t);
        pass.add(keyed(rec, multiply, blends, 1, 0, 0, 10, 10));
        pass.add(keyed(rec, multiply, blends, 2, 30, 0, 40, 10));   // over nothing new: the first copy serves it
        pass.add(keyed(rec, multiply, blends, 3, 5, 0, 15, 10));    // over the first: a copy of its own
        pass.end();
        CgFrame frame = builder.build(new CgFrameGraph().add(rec.seal()));
        CgFrame.Raster packed = frame.rasters[0];

        int copies = 0;
        for (int b = 0; b < packed.count; b++) if ((packed.copyBefore[b] & CgSceneCopies.COLOR) != 0) copies++;
        assertEquals(2, copies);
        builder.recycle(frame);
    }

    /**
     * A colour copy covers its readers' rects grown by their margin, in GL pixels, and a reader after a draw takes a
     * copy of its own rect: the readers before it drew too, so the last copy no longer holds what it sees.
     */
    @Test
    public void aCopyIsCutToWhatItsReadersSample() {
        CgMaterial haze = CgMaterial.fromSource(READER);
        CgPipeline reads = CgMaterialProxy.of(haze).pipeline(CgInstanceKind.QUAD);
        CgRecording rec = new CgRecording();
        CgGraphTexture t = CgGraphTexture.requested("t", DESC);
        CgRasterPass pass = rec.raster("raster t").color(t, CgLoad.load()).constants(constants).readsColor(t);
        // Margin: 0.05 of 64 plus a texel, 4.2 pixels.
        pass.add(keyed(rec, material, quads, 1, 0, 0, 10, 10));
        pass.add(keyed(rec, haze, reads, 2, 20, 20, 30, 30));    // a copy...
        pass.add(keyed(rec, haze, reads, 3, 40, 0, 50, 10));     // ...grown to hold this reader too
        pass.add(keyed(rec, material, quads, 4, 0, 50, 10, 60)); // ends the run, over neither
        pass.add(keyed(rec, haze, reads, 5, 22, 22, 28, 28));    // inside the copy, but the first reader drew there
        pass.add(keyed(rec, material, quads, 6, 20, 20, 30, 30));
        pass.add(keyed(rec, haze, reads, 7, 20, 20, 30, 30));    // wider than the last copy
        pass.end();
        CgFrame frame = builder.build(new CgFrameGraph().add(rec.seal()));
        CgFrame.Raster packed = frame.rasters[0];

        List<int[]> rects = new ArrayList<>();
        for (int b = 0; b < packed.count; b++) {
            if (packed.copyBefore[b] == 0) continue;
            assertEquals(reads.id(), packed.pipeline[b]);
            assertEquals(CgSceneCopies.COLOR, packed.copyBefore[b]);
            rects.add(Arrays.copyOfRange(packed.copyRect, b * 4, b * 4 + 4));
        }
        assertEquals(3, rects.size());
        assertArrayEquals(new int[]{15, 29, 55, 64}, rects.get(0));
        assertArrayEquals(new int[]{17, 31, 33, 47}, rects.get(1));
        assertArrayEquals(new int[]{15, 29, 35, 49}, rects.get(2));
        builder.recycle(frame);
    }

    /**
     * A reader of the target is copied for before it whenever a draw since the last copy wrote what it reads; readers
     * in a row share one copy, in sorted order whatever order they were added in.
     */
    @Test
    public void aReaderGetsACopyOfWhatDrewBeforeIt() {
        CgMaterial haze = CgMaterial.fromSource(READER);
        CgPipeline reads = CgMaterialProxy.of(haze).pipeline(CgInstanceKind.QUAD);
        assertTrue(reads.shader().readsSceneColor());
        assertFalse(quads.shader().readsSceneColor());

        CgRecording rec = new CgRecording();
        CgGraphTexture t = CgGraphTexture.requested("t", DESC);
        CgRasterPass pass = rec.raster("raster t").color(t, CgLoad.load()).constants(constants).readsColor(t);
        pass.add(keyed(rec, haze, reads, 5));      // after the second plain draw: a copy of its own
        pass.add(keyed(rec, material, quads, 1));
        pass.add(keyed(rec, haze, reads, 2));      // first reader: a copy
        pass.add(keyed(rec, haze, reads, 3));      // shares it
        pass.add(keyed(rec, material, quads, 4));
        pass.end();
        CgFrame frame = builder.build(new CgFrameGraph().add(rec.seal()));
        CgFrame.Raster packed = frame.rasters[0];

        int copies = 0, readersSeen = 0;
        for (int b = 0; b < packed.count; b++) {
            boolean reader = packed.pipeline[b] == reads.id();
            if (packed.copyBefore[b] != 0) {
                assertTrue("a copy only before a reader", reader);
                assertEquals(CgSceneCopies.COLOR, packed.copyBefore[b]);
                copies++;
            }
            if (reader) readersSeen++;
        }
        assertTrue(readersSeen >= 2);
        assertEquals(2, copies);
        builder.recycle(frame);
    }

    private static final String DEPTH_WRITING_READER = """
            #domain global
            Material { Queue Transparent }
            RenderState { DepthTest ALWAYS DepthWrite ON }
            void vertex(out v2f o) { }
            void fragment(in v2f i, out vec4 fragColor) {
                fragColor = vec4(texture(cg_DepthBuffer, vec2(0.5)).r);
                gl_FragDepth = 0.5;
            }
            """;

    private static final String DEPTH_READER = """
            #domain global
            Material { Queue Transparent }
            RenderState { DepthTest ALWAYS DepthWrite OFF }
            void vertex(out v2f o) { }
            void fragment(in v2f i, out vec4 fragColor) { fragColor = vec4(texture(cg_DepthBuffer, vec2(0.5)).r); }
            """;

    /**
     * A reader's depth write is seen by the next depth reader, unlike its colour writes: the distortion apply writes the
     * depth it read from, and the sky seal after it tests that.
     */
    @Test
    public void aReadersDepthWriteIsCopiedForTheNextReader() {
        CgMaterial apply = CgMaterial.fromSource(DEPTH_WRITING_READER), seal = CgMaterial.fromSource(DEPTH_READER);
        CgPipeline writes = CgMaterialProxy.of(apply).pipeline(CgInstanceKind.QUAD), reads = CgMaterialProxy.of(seal).pipeline(CgInstanceKind.QUAD);
        CgRecording rec = new CgRecording();
        CgGraphTexture t = CgGraphTexture.requested("t", DESC);
        CgRasterPass pass = rec.raster("raster t").color(t, CgLoad.load()).constants(constants).readsDepth(t);
        pass.add(keyed(rec, apply, writes, 1));
        pass.add(keyed(rec, seal, reads, 2));
        pass.end();
        CgFrame frame = builder.build(new CgFrameGraph().add(rec.seal()));
        CgFrame.Raster packed = frame.rasters[0];

        int depthCopies = 0;
        for (int b = 0; b < packed.count; b++) {
            if ((packed.copyBefore[b] & CgSceneCopies.DEPTH) != 0) depthCopies++;
        }
        assertEquals(2, depthCopies);
        builder.recycle(frame);
    }

    /** A nested scissor is issued once per pass, from the entry that changed, each inside the one before it. */
    @Test
    public void aScissorChainIsIssuedFromWhereItChanged() {
        CgRecording rec = new CgRecording();
        CgRasterPass pass = rec.raster("surface").color(CgGraphTexture.requested("surface", DESC), CgLoad.load())
                .constants(constants);
        int screen = pass.scissor(-1, 0, 0, 64, 64);
        pass.useScissor(pass.scissor(screen, 3, 0f, 0f, 20f, 20f)).add(quads(rec, 1, 1, 0));
        pass.useScissor(pass.scissor(screen, 3, 0f, 0f, 20f, 20f)).add(quads(rec, 2, 1, 0));
        pass.useScissor(pass.scissor(screen, 4, 0f, 0f, 10f, 10f)).add(quads(rec, 3, 1, 0));
        pass.end();

        assertEquals("the same chain again is the same scissor", pass.chunkScissor(0), pass.chunkScissor(1));
        int outer = pass.scissorParent(pass.chunkScissor(0));
        assertEquals(-1, pass.scissorNode(outer));
        assertEquals("a changed inner entry is cut by the same outer one", outer, pass.scissorParent(pass.chunkScissor(2)));
        assertEquals(4, pass.scissorNode(pass.chunkScissor(2)));
    }

    @Test
    public void aLayerRunsBeforeThePassThatCompositesItWhicheverWasMadeFirst() {
        CgRecording rec = new CgRecording();
        CgGraphTexture surface = CgGraphTexture.requested("surface", DESC);
        CgGraphTexture layer = CgGraphTexture.transientTexture("layer", DESC);

        CgRasterPass parent = raster(rec, surface);
        parent.add(quads(rec, 1, 1, 0));
        CgRasterPass inner = raster(rec, layer);
        inner.add(quads(rec, 2, 1, 0));
        inner.end();
        parent.reads(layer).add(sampling(rec, layer));   // declared after the layer's pass: read as it drew
        parent.end();

        CgFrame frame = builder.build(new CgFrameGraph().add(rec.seal()));
        assertEquals(2, frame.passes());
        assertEquals("raster layer", frame.passName(0));
        assertEquals("raster surface", frame.passName(1));
        assertEquals(1, frame.transients.size());
        assertEquals("acquired for the layer's pass", 0, frame.acquireAt[0]);
        assertEquals("returned after the composite reads it", 1, frame.releaseAfter[0]);
    }

    @Test
    public void aChainDrawnLevelByLevelRunsBeforeItsReader_eachLevelAfterTheOneItSamples() {
        CgRecording rec = new CgRecording();
        CgGraphTexture chain = CgGraphTexture.transientTexture("chain", DESC.withMips());
        CgRasterPass shown = raster(rec, CgGraphTexture.requested("surface", DESC));
        CgRasterPass top = raster(rec, chain);
        top.add(quads(rec, 1, 1, 0));
        top.end();
        for (int k = 1; k <= 2; k++) {
            CgRasterPass down = rec.raster(k == 0 ? "raster chain" : "raster chain level " + k).color(chain, k, 0, CgLoad.load()).constants(constants).order(CgOrder.LOOKBACK);
            down.reads(chain.level(k - 1)).add(sampling(rec, chain.level(k - 1)));
            down.end();
        }
        shown.reads(chain.level(2)).add(sampling(rec, chain.level(2)));
        shown.end();

        CgFrame frame = builder.build(new CgFrameGraph().add(rec.seal()));
        assertEquals(4, frame.passes());
        assertEquals("raster chain", frame.passName(0));
        assertEquals("raster chain level 1", frame.passName(1));
        assertEquals("raster chain level 2", frame.passName(2));
        assertEquals("raster surface", frame.passName(3));
        assertSame("a level's view is made once", chain.level(1), chain.level(1));
        assertEquals(16, chain.level(2).getWidth());
        assertThrows(IllegalArgumentException.class, () -> chain.level(chain.getLevels()));
        assertThrows(IllegalArgumentException.class, () -> new CgRecording().raster("frameBuilderTest.DESC").color(CgGraphTexture.requested("flat", DESC), 1, 0, CgLoad.load()).constants(constants).order(CgOrder.LOOKBACK));
    }

    @Test
    public void aBackdropSplitRunsInRecordedOrder() {
        CgRecording rec = new CgRecording();
        CgGraphTexture surface = CgGraphTexture.requested("surface", DESC);
        CgGraphTexture backdrop = CgGraphTexture.transientTexture("backdrop", DESC);

        CgRasterPass before = raster(rec, surface);
        before.add(quads(rec, 1, 1, 0));
        before.end();
        rec.copy(surface, 0, 0, 64, 64, backdrop, 0, 0, 64, 64, false);
        CgRasterPass after = raster(rec, surface);
        after.reads(backdrop).add(sampling(rec, backdrop));
        after.end();

        CgFrame frame = builder.build(new CgFrameGraph().add(rec.seal()));
        assertEquals(3, frame.passes());
        assertSame(before, frame.steps[0]);
        assertTrue(frame.steps[1] instanceof CgPass.TextureCopy);
        assertSame(after, frame.steps[2]);
    }

    /** A stage's firing including a UI's built frame: one build, its step between what it reads and what reads it. */
    @Test
    public void anIncludedFrameIsAStepOrderedByWhatItTouches() {
        CgGraphTexture picture = CgGraphTexture.requested("picture", DESC);
        CgRecording ui = new CgRecording();
        CgRasterPass painted = raster(ui, picture);
        painted.add(quads(ui, 1, 1, 0));
        painted.end();
        CgFrame built = new CgFrameBuilder().build(new CgFrameGraph().add(ui.seal()));

        CgGraphTexture target = CgGraphTexture.requested("target", DESC);
        CgRecording firing = new CgRecording();
        CgRasterPass under = raster(firing, target);
        under.add(quads(firing, 2, 1, 0));
        under.end();
        CgPass.Include include = firing.include(built).timed(7);
        CgRasterPass composite = raster(firing, target);
        composite.reads(picture).add(sampling(firing, picture));
        composite.end();

        CgFrame frame = builder.build(new CgFrameGraph().add(firing.seal()));
        assertEquals(3, frame.passes());
        // Touching nothing of the target's, the include goes first, so the target's two passes meet
        assertSame(include, frame.steps[0]);
        assertSame(under, frame.steps[1]);
        assertSame(composite, frame.steps[2]);
        assertSame(built, include.frame);
        assertEquals(7, include.gpuZone);
    }

    /**
     * A layer drawn in the middle of a target's drawing runs first, so the target's halves meet as one render pass: a
     * kept layer walked inside its parent. Three layers, each composited by the half after it.
     */
    @Test
    public void passesIntoOneTargetGatherPastWhatDoesNotDependOnThem() {
        CgGraphTexture target = CgGraphTexture.requested("target", DESC);
        CgRecording rec = new CgRecording();
        List<CgRasterPass> halves = new ArrayList<>();
        List<CgRasterPass> layers = new ArrayList<>();
        CgRasterPass first = raster(rec, target);
        first.add(quads(rec, 1, 1, 0));
        first.end();
        halves.add(first);
        for (int i = 0; i < 3; i++) {
            CgGraphTexture layer = CgGraphTexture.requested("layer" + i, DESC);
            CgRasterPass walk = raster(rec, layer);
            walk.add(quads(rec, 1, 1, 0));
            walk.end();
            layers.add(walk);
            CgRasterPass half = rec.raster("half" + i).color(target, CgLoad.load()).constants(constants).order(CgOrder.LOOKBACK);
            half.reads(layer).add(sampling(rec, layer));
            half.end();
            halves.add(half);
        }

        CgFrame frame = builder.build(new CgFrameGraph().add(rec.seal()));
        assertEquals(7, frame.passes());
        for (int i = 0; i < 3; i++) assertSame("the layers first", layers.get(i), frame.steps[i]);
        for (int i = 0; i < 4; i++) assertSame("then the target's passes, together", halves.get(i), frame.steps[3 + i]);
    }

    /** A pass that reads what the target's first pass drew keeps it before itself: nothing gathers past a dependency. */
    @Test
    public void aPassReadingTheTargetStopsTheGather() {
        CgGraphTexture target = CgGraphTexture.requested("target", DESC);
        CgGraphTexture copy = CgGraphTexture.requested("copy", DESC);
        CgRecording rec = new CgRecording();
        CgRasterPass first = raster(rec, target);
        first.add(quads(rec, 1, 1, 0));
        first.end();
        CgRasterPass reader = raster(rec, copy);
        reader.reads(target).add(sampling(rec, target));
        reader.end();
        CgRasterPass second = rec.raster("second").color(target, CgLoad.load()).constants(constants).order(CgOrder.LOOKBACK);
        second.reads(copy).add(sampling(rec, copy));
        second.end();

        CgFrame frame = builder.build(new CgFrameGraph().add(rec.seal()));
        assertSame(first, frame.steps[0]);
        assertSame(reader, frame.steps[1]);
        assertSame(second, frame.steps[2]);
    }

    @Test
    public void workNobodyReadsIsCulled() {
        CgRecording rec = new CgRecording();
        CgRasterPass unread = raster(rec, CgGraphTexture.transientTexture("unread", DESC));
        unread.add(quads(rec, 1, 1, 0));
        unread.end();
        CgRasterPass shown = raster(rec, CgGraphTexture.requested("surface", DESC));
        shown.add(quads(rec, 2, 1, 0));
        shown.end();

        CgFrame frame = builder.build(new CgFrameGraph().add(rec.seal()));
        assertEquals(1, frame.passes());
        assertSame(shown, frame.steps[0]);
        assertTrue(frame.transients.isEmpty());
    }

    @Test
    public void recordingsBatchAndPackTogether() {
        CgGraphTexture surface = CgGraphTexture.requested("surface", DESC);
        CgRecording first = new CgRecording(), second = new CgRecording();
        CgRasterPass a = raster(first, surface);
        a.add(quads(first, 1, 2, 0));
        a.end();
        CgRasterPass b = raster(second, surface);
        b.add(quads(second, 2, 3, 0));
        b.end();

        CgFrame frame = builder.build(new CgFrameGraph().add(first.seal()).add(second.seal()));
        assertEquals("the second recording draws over the first", 2, frame.passes());
        assertSame(a, frame.steps[0]);
        assertEquals("one material snapshot from two tables, one constants snapshot from two passes", 2,
                frame.bindings.size());
        assertEquals(5, frame.instances(CgInstanceKind.QUAD));
        assertEquals(2, frame.batches());

        float[] packed = frame.instances[CgInstanceKind.QUAD.ordinal()];
        int floats = CgInstanceKind.QUAD.floats();
        float[] tags = new float[5];
        for (int i = 0; i < 5; i++) tags[i] = packed[i * floats];
        assertArrayEquals(new float[]{1, 1, 2, 2, 2}, tags, 0f);
        CgFrame.Raster secondPass = frame.rasters[1];
        assertEquals("the second pass's batch starts after the first's instances", 2, secondPass.first[0]);
        assertEquals(3, secondPass.instances[0]);
    }

    /** What {@code CgRenderer.drawNow} relies on: the frame owns the records, so the builder may overwrite them after. */
    @Test
    public void aChunkEndedInPlaceBuildsAsACopy() {
        CgRecording rec = new CgRecording();
        CgRasterPass pass = raster(rec, CgGraphTexture.requested("surface", DESC));
        CgChunkBuilder c = rec.chunks().begin();
        c.draw(quads, CgMaterialProxy.of(material).bindings());
        for (int i = 0; i < 3; i++) {
            int at = c.instance();
            c.data()[at] = 7;
            c.bounds(i * 10, 0, i * 10 + 10, 10);
        }
        pass.add(c.endInPlace());
        pass.end();
        CgFrame frame = builder.build(new CgFrameGraph().add(rec.seal()));

        c.begin().draw(quads, CgMaterialBindings.NONE);
        int at = c.instance();
        c.data()[at] = 9;
        c.end();

        assertEquals(1, frame.draws());
        assertEquals(3, frame.instances(CgInstanceKind.QUAD));
        float[] packed = frame.instances[CgInstanceKind.QUAD.ordinal()];
        int floats = CgInstanceKind.QUAD.floats();
        assertArrayEquals(new float[]{7, 7, 7}, new float[]{packed[0], packed[floats], packed[2 * floats]}, 0f);
    }

    @Test
    public void builtOnAnotherThread() throws Exception {
        CgRecording rec = new CgRecording();
        CgRasterPass pass = raster(rec, CgGraphTexture.requested("surface", DESC));
        pass.add(quads(rec, 1, 4, 0));
        pass.add(quads(rec, 1, 4, 100));
        pass.end();
        CgFrameGraph graph = new CgFrameGraph().add(rec.seal());

        ExecutorService other = Executors.newSingleThreadExecutor();
        try {
            CgFrame frame = other.submit(() -> builder.build(graph)).get();
            assertEquals(1, frame.batches());
            assertEquals(2, frame.draws());
            assertEquals(8, frame.instances(CgInstanceKind.QUAD));
        } finally {
            other.shutdownNow();
        }
    }

    @Test
    public void aRecordingIsFrozenOnceSealed() {
        CgRecording rec = new CgRecording();
        CgRasterPass pass = raster(rec, CgGraphTexture.requested("surface", DESC));
        assertThrows(IllegalStateException.class, rec::seal);
        pass.end();
        rec.seal();
        assertThrows(IllegalStateException.class, () -> raster(rec, CgGraphTexture.current()));
    }

    @Test
    public void aPassMarkedOnce_isLeftOutWhenTheFrameExecutesAgain() {
        CgGraphTexture atlas = CgGraphTexture.requested("atlas", DESC), picture = CgGraphTexture.requested("picture", DESC);
        CgRecording rec = new CgRecording();
        CgRasterPass cell = raster(rec, atlas).once();
        cell.add(quads(rec, 1, 1, 0));
        cell.end();
        CgRasterPass draws = raster(rec, picture);
        draws.add(sampling(rec, atlas));
        draws.end();
        CgFrameGraph graph = new CgFrameGraph();
        graph.add(rec.seal());
        CgFrame frame = builder.build(graph);
        CgFrameCompiler.steps(frame, false, false);
        assertFalse(frame.skipped[0]);
        CgFrameCompiler.steps(frame, false, true);
        assertTrue("a second run would add to the cell again", frame.skipped[0]);
        assertFalse(frame.skipped[1]);
    }
}
