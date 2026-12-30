package com.crystalgraphics.media.clock;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class CgMediaTimelineTest {

    private double seconds = 10;

    @Test
    public void itFollowsItsOwnSource() {
        CgMediaTimeline timeline = new CgMediaTimeline(() -> seconds);
        assertEquals(0, timeline.elapsedMs(seconds));
        seconds += 2;
        assertEquals(2000, timeline.positionMs());
        timeline.speed(0.5);
        seconds += 2;
        assertEquals(3000, timeline.positionMs());
        timeline.pause();
        seconds += 5;
        assertEquals(3000, timeline.positionMs());
        timeline.seek(500);
        timeline.play();
        seconds += 2;
        assertEquals(1500, timeline.positionMs());
    }
}
