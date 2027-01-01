package com.crystalgraphics.api.canvas;

import static org.junit.Assert.assertTrue;

import com.crystalgraphics.platform.rhi.CgRHI;
import com.crystalgraphics.platform.rhi.nulldrv.CgNullRHI;
import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** A steady canvas frame, drawn or replayed, refills what the frames before it made. */
public class CgCanvasAllocationTest {

    private static final int BOXES = 100;

    private final CgCanvasRecorder recorder = new CgCanvasRecorder();
    private final CgPaintChunk[] kept = new CgPaintChunk[BOXES];
    private int frame;
    private CgNullRHI device;

    @Before
    public void install() {
        if (!CgRHI.installed()) {
            device = new CgNullRHI(64, 64).withoutLog();
            CgRHI.install(device);
        }
    }

    @After
    public void remove() {
        if (device == null) return;
        device.close();
        CgRHI.install(null);
    }

    /** What a frame does with {@value #BOXES} boxes. */
    private enum Work {
        /** Draws them all, nothing kept. */
        DRAW,
        /** Adds each from what it kept, where its ids have not moved. */
        REPLAY,
        /** As REPLAY, with a clipped box drawn first on odd frames, so every kept id moves. */
        RENUMBER
    }

    private void frame(Work work) {
        CgCanvas canvas = recorder.begin(400, 400);
        if (work == Work.RENUMBER && (frame++ & 1) != 0) box(canvas, 300);
        for (int i = 0; i < BOXES; i++) {
            if (work == Work.DRAW) {
                box(canvas, i);
                continue;
            }
            if (canvas.replay(kept[i])) continue;
            canvas.beginChunk();
            box(canvas, i);
            canvas.endChunk(kept[i]);
        }
        recorder.seal().recycle();
    }

    private static void box(CgCanvas canvas, int i) {
        canvas.save().clip(i, 0, 20, 20);
        canvas.box(i, i, 20, 20).fill(0xFF336699).draw();
        canvas.restore();
    }

    private long bytesAFrame(Work work) {
        ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        for (int i = 0; i < 300; i++) frame(work);
        long before = threads.getThreadAllocatedBytes(Thread.currentThread().getId());
        for (int i = 0; i < 200; i++) frame(work);
        return (threads.getThreadAllocatedBytes(Thread.currentThread().getId()) - before) / 200;
    }

    @Test
    public void aSteadyFrameAllocatesLittle() {
        for (int i = 0; i < BOXES; i++) kept[i] = new CgPaintChunk();
        long drawn = bytesAFrame(Work.DRAW), replayed = bytesAFrame(Work.REPLAY), renumbered = bytesAFrame(Work.RENUMBER);
        String bytes = "bytes a frame of " + BOXES + " boxes: drawn " + drawn + ", replayed " + replayed + ", renumbered " + renumbered;
        assertTrue(bytes, drawn < 4_500 && renumbered < 4_500);
    }
}
