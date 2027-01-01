package com.crystalgraphics.api.canvas;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** A draw that says how long it stands is told apart from one that may change on any frame. */
public class CgCanvasNextChangeTest {

    @Test
    public void theSoonestNamedTimeAndOnlyUntimedDrawsAreCounted() {
        CgCanvasRecorder recorder = new CgCanvasRecorder();
        CgCanvas canvas = recorder.begin(64, 64);
        long untimed = canvas.untimedLiveDraws(), live = canvas.liveDraws();
        canvas.live(7.0).live(3.0);
        assertEquals(3.0, canvas.nextChange(), 0.0);
        assertEquals("both counted as live", live + 2, canvas.liveDraws());
        assertEquals(untimed, canvas.untimedLiveDraws());
        canvas.live();
        assertEquals(untimed + 1, canvas.untimedLiveDraws());
        recorder.abort();
        assertEquals("a new frame names nothing", Double.POSITIVE_INFINITY, recorder.begin(64, 64).nextChange(), 0.0);
    }
}
