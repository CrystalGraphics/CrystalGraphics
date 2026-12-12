package com.crystalgraphics.api.canvas;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** {@link CgFrameHold}: the first frame always, or the one showing at the first draw and then never another. */
public class CgFrameHoldTest {

    @Test
    public void firstHoldsFrameZeroWhateverIsShowing() {
        CgFrameHold hold = CgFrameHold.first();
        assertEquals(0, hold.layerFor(5, 9));
        assertEquals(0, hold.layerFor(8, 9));
    }

    @Test
    public void currentTakesTheFrameShowingAtItsFirstDrawAndKeepsIt() {
        CgFrameHold hold = CgFrameHold.current();
        assertEquals(-1, hold.frame());
        assertEquals(3, hold.layerFor(3, 9));
        assertEquals(3, hold.layerFor(7, 9));
        assertEquals(3, hold.frame());
    }

    @Test
    public void aHeldFrameIsClampedToAShorterPicturesLastLayer() {
        CgFrameHold hold = CgFrameHold.current();
        hold.layerFor(6, 9);
        assertEquals(2, hold.layerFor(0, 2));
    }
}
