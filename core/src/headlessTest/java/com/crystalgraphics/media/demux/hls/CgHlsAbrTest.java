package com.crystalgraphics.media.demux.hls;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CgHlsAbrTest {

    private static final long SECOND = 1_000_000_000L;

    private static CgHlsPlaylist.Variant variant(int bandwidth, int height, String codecs) {
        return new CgHlsPlaylist.Variant(bandwidth + ".m3u8", bandwidth, height * 16 / 9, height, codecs, "");
    }

    private static CgHlsAbr abr() {
        return new CgHlsAbr(List.of(variant(450_000, 180, "avc1"), variant(1_100_000, 360, "avc1"),
                variant(2_700_000, 720, "avc1")), true);
    }

    /** {@code seconds} of fetching at {@code bits} a second, a sample each second. */
    private static int fetched(CgHlsAbr abr, double bits, int seconds) {
        for (int i = 0; i < seconds; i++) abr.sample((long) (bits / 8), SECOND);
        return abr.choose();
    }

    @Test
    public void startsLowClimbsStepsDownAndClimbsAgain() {
        CgHlsAbr abr = abr();
        assertEquals(0, abr.level());
        assertEquals(2, fetched(abr, 10e6, 4));
        assertEquals(0, fetched(abr, 0.6e6, 30));
        assertEquals(2, fetched(abr, 10e6, 60));
    }

    @Test
    public void aStepUpNeedsMoreToSpareThanStayingDoes() {
        CgHlsAbr climbing = abr();
        assertEquals(0, fetched(climbing, 1.2e6, 30));

        CgHlsAbr there = abr();
        assertEquals(1, fetched(there, 2e6, 30));
        assertEquals(1, fetched(there, 1.2e6, 30));
    }

    @Test
    public void aSegmentThatWillNotArriveInTimeIsGivenUp() {
        CgHlsAbr abr = abr();
        fetched(abr, 10e6, 4);
        // 64 KB of 640 KB in 1.2 s, one second buffered
        assertTrue(abr.abandon(64 << 10, 640 << 10, SECOND + SECOND / 5, 2, 1));
        assertEquals(0, abr.level());
        assertEquals("the fast samples from before are forgotten", 0, abr.choose());
    }

    @Test
    public void aSegmentWithTimeToSpareIsNot() {
        CgHlsAbr abr = abr();
        fetched(abr, 10e6, 4);
        assertFalse("too soon to tell", abr.abandon(64 << 10, 640 << 10, SECOND / 2, 2, 1));
        assertFalse("buffered", abr.abandon(64 << 10, 640 << 10, SECOND, 2, 30));
        assertFalse("nearly there", abr.abandon(630 << 10, 640 << 10, SECOND * 3, 2, 0));
        assertEquals(2, abr.level());
    }

    @Test
    public void aFixedQualityStaysPut() {
        CgHlsAbr abr = abr();
        abr.fix(2);
        assertEquals(2, fetched(abr, 0.1e6, 30));
        assertFalse(abr.abandon(64 << 10, 640 << 10, SECOND * 5, 2, 0));
        abr.fix(-1);
        assertEquals(0, abr.choose());
    }

    @Test
    public void offTheWebTheBestIsKept() {
        CgHlsAbr abr = new CgHlsAbr(abr().ladder(), false);
        assertEquals(2, fetched(abr, 0.1e6, 30));
        abr.fix(0);
        abr.fix(-1);
        assertEquals(2, abr.choose());
    }

    @Test
    public void theLadderIsOneCodecWithinTheHeightLowestFirst() {
        List<CgHlsPlaylist.Variant> all = new ArrayList<>();
        all.add(variant(5_000_000, 1080, "avc1.640028,mp4a.40.2"));
        all.add(variant(800_000, 360, "avc1.4d401e,mp4a.40.2"));
        all.add(variant(900_000, 480, "vp09.00.30.08"));
        all.add(variant(9_000_000, 2160, "avc1.640033"));
        all.add(variant(800_000, 360, "avc1.4d401e,mp4a.40.2"));
        List<CgHlsPlaylist.Variant> ladder = CgHlsDemuxer.ladder(all);
        assertEquals(2, ladder.size());
        assertEquals(800_000, ladder.get(0).bandwidth());
        assertEquals(5_000_000, ladder.get(1).bandwidth());
    }

    @Test
    public void anAskedForHeightKeepsTheTallestWithinItElseTheShortest() {
        List<CgHlsPlaylist.Variant> ladder = abr().ladder();   // 180, 360 and 720 lines
        assertEquals(2, CgHlsDemuxer.fitting(ladder, 720));
        assertEquals(2, CgHlsDemuxer.fitting(ladder, 900));
        assertEquals(0, CgHlsDemuxer.fitting(ladder, 100));
        assertEquals(-1, CgHlsDemuxer.fitting(ladder.subList(1, 2), 720));
    }
}
