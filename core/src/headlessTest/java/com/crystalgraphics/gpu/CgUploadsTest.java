package com.crystalgraphics.gpu;

import com.crystalgraphics.gpu.resource.CgFrameRing;
import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class CgUploadsTest {

    private static final int FRAME_BYTES = 3 << 20;
    private static final long CAP = 128L << 20;

    @After
    public void free() {
        CgUploads.releaseAll();
    }

    private static List<CgUploadLease> lease(int count) {
        List<CgUploadLease> held = new ArrayList<>();
        for (int i = 0; i < count; i++) held.add(CgUploads.lease(FRAME_BYTES));
        return held;
    }

    private static void frames(int count) {
        for (int i = 0; i < count; i++) {
            CgFrameRing.endFrame();
            CgUploads.tick();
        }
    }

    @Test
    public void aSteadyDemandPastTheCapAllocatesNoMoreAndAnIdlePoolShrinks() {
        frames(4);
        List<CgUploadLease> held = lease(100);
        long first = CgUploads.directBytes();
        assertTrue(first + " bytes", first > CAP);
        // The open block is partly used when a round ends, so the pool holds one more from the second round on
        long warm = 0;
        for (int round = 0; round < 6; round++) {
            held.forEach(CgUploadLease::release);
            frames(5);
            held = lease(100);
            if (round == 1) warm = CgUploads.directBytes();
            if (round > 1) assertEquals(warm, CgUploads.directBytes());
        }
        held.forEach(CgUploadLease::release);
        frames(CgUploads.IDLE_FRAMES + 8);
        assertTrue(CgUploads.directBytes() + " bytes", CgUploads.directBytes() <= CAP);
    }
}
