package com.crystalgraphics.api.canvas;

import com.crystalgraphics.media.image.CgImage;
import com.crystalgraphics.media.image.CgImages;
import com.crystalgraphics.media.image.codec.webp.CgWebpMux;
import com.crystalgraphics.platform.rhi.nulldrv.CgNullRHI;
import com.crystalgraphics.platform.rhi.CgRHI;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

/** An animated picture's fields: one a frame, built once, the last drawn until the one showing is built. */
public class CgPictureFieldsImageTest {

    private CgNullRHI device;
    private CgImage image;

    @Before
    public void load() throws Exception {
        if (!CgRHI.installed()) {
            device = new CgNullRHI(64, 64).withoutLog();
            CgRHI.install(device);
        }
        CgPictureFields.releaseAll();
        load(3);
    }

    private void load(int frames) throws Exception {
        image = CgImages.of("fields-" + frames + ".webp", animation(frames));
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!image.ready()) {
            assertNull(image.error());
            assertTrue("did not decode", System.nanoTime() < deadline);
            Thread.sleep(1);
        }
        image.playback().pause();
    }

    @After
    public void forget() {
        image.release();
        CgPictureFields.releaseAll();
        if (device != null) {
            device.close();
            CgRHI.install(null);
        }
    }

    @Test
    public void everyFrameIsBuiltAtTheFirstAskAndOnce() {
        assertNull(field());
        assertTrue(building());
        build();

        CgPictureField first = field();
        assertNotNull(first);
        assertFalse(building());
        show(1);
        CgPictureField second = field();
        assertNotNull("asked for with the first", second);
        assertFalse(building());
        assertNotSame(first.placement(), second.placement());
        show(0);
        assertSame("kept, not built again", first, field());
    }

    @Test
    public void askedLargerTheLastDrawsUntilItsFrameIsBuilt() {
        field();
        build();
        CgPictureField small = field();

        assertSame("the larger one builds behind it", small, CgPictureFields.of(image, 0, 0, 0, 0, true, 200, 4));
    }

    @Test
    public void aFrameNotBuiltYetDrawsTheLastAnswered() throws Exception {
        image.release();
        load(CgPictureFields.BUILDS_PER_FRAME + 8);
        field();
        build();
        CgPictureField first = field();
        show(CgPictureFields.BUILDS_PER_FRAME + 4);

        assertSame(first, field());
        assertTrue(building());
        build();
        assertNotSame(first.placement(), field().placement());
    }

    @Test
    public void aRegionHasFieldsOfItsOwn() {
        field();
        build();

        assertNull(CgPictureFields.of(image, 0, 0, 4, 4, true, 8, 4));
        build();
        assertNotSame(field().placement(), CgPictureFields.of(image, 0, 0, 4, 4, true, 8, 4).placement());
    }

    private CgPictureField field() {
        return CgPictureFields.of(image, 0, 0, 0, 0, true, 8, 4);
    }

    private boolean building() {
        return CgPictureFields.building(image, 0, 0, 0, 0, true, 8);
    }

    private void show(int frame) {
        image.playback().seek(frame * 100L);
        assertEquals(frame, image.currentFrame());
    }

    private static void build() {
        CgPictureFields.buildQueued();
    }

    /** {@code count} 8x8 frames, each a square a column further along, 100 ms each. */
    private static byte[] animation(int count) {
        CgWebpMux mux = new CgWebpMux(8, 8);
        for (int f = 0; f < count; f++) {
            byte[] canvas = new byte[8 * 8 * 4];
            for (int y = 2; y < 6; y++) {
                for (int x = f % 4; x < f % 4 + 4; x++) canvas[(y * 8 + x) * 4 + 3] = -1;
            }
            mux.add(canvas, 100);
        }
        return mux.finish(0);
    }
}
