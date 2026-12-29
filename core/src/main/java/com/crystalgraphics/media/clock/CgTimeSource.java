package com.crystalgraphics.media.clock;

import com.crystalgraphics.render.CgFrameClock;

/**
 * What a {@link CgMediaTimeline} runs on: seconds that only go forward.
 *
 * <pre>{@code
 * new CgMediaTimeline(CgTimeSource.FRAME);      // a picture, or anything with no sound
 * new CgMediaTimeline(() -> heardSeconds());    // a player: the audio that has been played
 * }</pre>
 */
@FunctionalInterface
public interface CgTimeSource {

    /** The frame clock: {@link CgFrameClock#seconds()}. */
    CgTimeSource FRAME = CgFrameClock::seconds;

    double seconds();
}
