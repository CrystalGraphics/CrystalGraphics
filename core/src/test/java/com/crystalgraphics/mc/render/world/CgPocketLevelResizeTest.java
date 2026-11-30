package com.crystalgraphics.mc.render.world;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.IdentityHashMap;
import java.util.Map;

import org.joml.Matrix4fc;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.crystalgraphics.gpu.resource.CgFrameRing;
import com.crystalgraphics.mc.block.CgBlockState;
import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.render.host.CgHostLevel.Drawn;

/** A level shown at a size that keeps changing: a window's edge being dragged. */
public class CgPocketLevelResizeTest {

    private final Targets host = new Targets();
    private CgPocketLevel level;
    private CgLevelPicture picture;

    @Before
    public void setUp() {
        CgPlatform.provide(CgPocketLevel.HOST, host);
        level = CgPocketLevel.create();
        picture = CgLevelPicture.of(level);
    }

    @After
    public void tearDown() {
        level.close();
        CgPlatform.provide(CgPocketLevel.HOST, null);
    }

    // As a frame runs: the draw point, then whoever shows the picture asks for it
    private Drawn frame(int width, int height) {
        CgFrameRing.endFrame();
        CgPocketLevel.drawPoint(0f);
        return level.drawnFor(picture, width, height);
    }

    @Test
    public void everyStepOfADragShowsTheLevelAndMakesNoTarget() {
        assertNull("not drawn yet", frame(400, 200));
        Drawn first = frame(400, 200);
        assertNotNull(first);

        for (int step = 1; step <= 60; step++) {
            assertSame("step " + step, first, frame(400 + step, 200));
        }
        assertEquals("one target, at the size before the drag", 1, host.made);
    }

    @Test
    public void aNewCameraDrawsAtOnceWhileTheSizeIsStillChanging() {
        frame(400, 200);
        frame(400, 200);
        int draws = host.draws;
        for (int step = 1; step <= 5; step++) {
            picture.camera(picture.camera());
            frame(400 + step, 200);
        }
        assertEquals("a draw for each", draws + 5, host.draws);
        assertEquals("at the size before the drag", 400, host.lastWidth);
        assertEquals(1, host.made);
    }

    @Test
    public void theSizeItStopsAtIsDrawnAndTheLastTargetOutlivesItsReplacement() {
        frame(400, 200);
        Drawn first = frame(400, 200);
        Object firstTarget = host.lastKey;

        Drawn shown = first;
        int frames = 0;
        while (shown == first && frames++ < 100) shown = frame(500, 300);
        assertEquals("once it has held", CgPocketLevel.SETTLED_FRAMES + 1, frames);
        assertEquals(500, host.lastWidth);
        assertEquals(300, host.lastHeight);
        assertEquals("a target of its own", 2, host.made);
        assertTrue("a recording may still sample the last", host.targets.containsKey(firstTarget));

        for (int i = 0; i < CgPocketLevel.REPLACED_FRAMES; i++) assertSame(shown, frame(500, 300));
        assertTrue(host.targets.containsKey(firstTarget));
        frame(500, 300);
        assertFalse("then it is freed", host.targets.containsKey(firstTarget));
        assertEquals(1, host.targets.size());
    }

    @Test
    public void closingFreesAReplacedTargetToo() {
        frame(400, 200);
        frame(400, 200);
        for (int i = 0; i <= CgPocketLevel.SETTLED_FRAMES; i++) frame(500, 300);
        assertEquals(2, host.targets.size());
        level.close();
        assertTrue(host.targets.isEmpty());
    }

    /** Targets by key, as every era keeps them, and nothing drawn into them. */
    private static final class Targets implements CgPocketLevel.Host {
        final Map<Object, Drawn> targets = new IdentityHashMap<>();
        int made, draws, lastWidth, lastHeight;
        Object lastKey;

        @Override public String absent() { return null; }
        @Override public Object create() { return new Object(); }
        @Override public void setBlock(Object level, int x, int y, int z, CgBlockState state) { }

        @Override
        public Drawn draw(Object level, Object key, int width, int height, Matrix4fc view, double ox, double oy, double oz,
                          Matrix4fc projection, float partialTick, Runnable components) {
            draws++;
            lastKey = key;
            lastWidth = width;
            lastHeight = height;
            return targets.computeIfAbsent(key, k -> {
                made++;
                return new Drawn(null, null);
            });
        }

        @Override
        public CgPocketLevel.Hit pick(Object level, double ox, double oy, double oz, double dx, double dy, double dz,
                                      double reach) {
            return null;
        }

        @Override public void visibleRange(Object level, int minY, int maxY) { }
        @Override public void tick(Object level) { }
        @Override public void forget(Object level, Object key) { targets.remove(key); }
        @Override public void close(Object level) { }
    }
}
