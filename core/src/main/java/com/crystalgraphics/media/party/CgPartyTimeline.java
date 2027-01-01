package com.crystalgraphics.media.party;

import com.crystalgraphics.media.CgMediaRef;
import com.crystalgraphics.serialization.CgCodec;
import com.crystalgraphics.serialization.CgCodecs;

/*
 * The whole of what a party is playing, sent together so no client sees half a change.
 *
 * position is where it was at the server's millisecond `at`; an `at` still ahead is a start to wait for. revision rises
 * with every change of video, and whatever was said about an earlier one is dropped.
 */
record CgPartyTimeline(CgMediaRef ref, boolean playing, double position, long at, float rate, int revision) {

    static final CgPartyTimeline IDLE = new CgPartyTimeline(CgMediaRef.NONE, false, 0, 0, 1, 0);

    static final CgCodec<CgPartyTimeline> CODEC = CgCodecs.record(
            CgCodecs.field("r", CgMediaRef.CODEC, CgPartyTimeline::ref),
            CgCodecs.field("p", CgCodecs.BOOL, CgPartyTimeline::playing),
            CgCodecs.field("s", CgCodecs.DOUBLE, CgPartyTimeline::position),
            CgCodecs.field("t", CgCodecs.LONG, CgPartyTimeline::at),
            CgCodecs.field("x", CgCodecs.FLOAT, CgPartyTimeline::rate),
            CgCodecs.field("v", CgCodecs.INT, CgPartyTimeline::revision),
            CgPartyTimeline::new);

    double positionAt(long now) {
        return playing ? position + Math.max(0, now - at) / 1000.0 * rate : position;
    }

    /* The next video, from its start: playing from `start`, or nothing */
    CgPartyTimeline next(CgMediaRef ref, long start) {
        return new CgPartyTimeline(ref, !ref.isNone(), 0, start, rate, revision + 1);
    }

    CgPartyTimeline playing(boolean on, long now) {
        return new CgPartyTimeline(ref, on, positionAt(now), now, rate, revision);
    }

    CgPartyTimeline seek(double seconds, long now) {
        return new CgPartyTimeline(ref, playing, seconds, now, rate, revision);
    }

    CgPartyTimeline rate(float times, long now) {
        return new CgPartyTimeline(ref, playing, positionAt(now), now, times, revision);
    }
}
