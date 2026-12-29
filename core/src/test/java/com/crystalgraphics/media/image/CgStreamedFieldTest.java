package com.crystalgraphics.media.image;

import com.crystalgraphics.api.canvas.CgPictureField;
import com.crystalgraphics.api.canvas.CgPictureFields;
import com.crystalgraphics.media.image.codec.webp.CgWebpMux;
import com.crystalgraphics.platform.rhi.CgRHI;
import com.crystalgraphics.platform.rhi.nulldrv.CgNullRHI;
import com.crystalgraphics.variable.CgVar;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

/** A streamed animation's field: one, built again whenever the frame showing moves. */
public class CgStreamedFieldTest {

    private CgNullRHI device;
    private CgImage image;

    @Before
    public void load() throws Exception {
        if (!CgRHI.installed()) {
            device = new CgNullRHI(64, 64).withoutLog();
            CgRHI.install(device);
        }
        CgPictureFields.releaseAll();
        CgImages.RESIDENT_BYTES.set(CgVar.Source.CODE, 0);
        CgWebpMux mux = new CgWebpMux(8, 8);
        for (int f = 0; f < 3; f++) {
            byte[] canvas = new byte[8 * 8 * 4];
            for (int p = f; p < 40; p++) canvas[p * 4 + 3] = -1;
            mux.add(canvas, 100);
        }
        image = CgImages.of("streamed-fields.webp", mux.finish(0));
        until(() -> image.ready());
        assertNull("streamed", image.frames());
    }

    @After
    public void forget() {
        image.release();
        CgImages.RESIDENT_BYTES.clear(CgVar.Source.CODE);
        CgPictureFields.releaseAll();
        if (device != null) {
            device.close();
            CgRHI.install(null);
        }
    }

    @Test
    public void oneFieldBuiltAgainAsItsFrameMoves() throws Exception {
        assertNull(field());
        CgPictureFields.buildQueued();
        CgPictureField first = field();
        assertNotNull(first);
        assertFalse(building());

        image.playback().pause();
        image.playback().seek(150);   // the frame clock stands still here
        until(() -> image.currentFrame() == 1);
        assertSame("the same cell, drawn meanwhile", first.placement(), field().placement());
        assertTrue("behind the frame showing", building());
        CgPictureFields.buildQueued();
        assertFalse("caught up", building());
    }

    private CgPictureField field() {
        return CgPictureFields.of(image, 0, 0, 0, 0, true, 8, 4);
    }

    private boolean building() {
        return CgPictureFields.building(image, 0, 0, 0, 0, true, 8);
    }

    private static void until(BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!done.getAsBoolean()) {
            assertTrue("did not settle", System.nanoTime() < deadline);
            Thread.sleep(1);
        }
    }
}
