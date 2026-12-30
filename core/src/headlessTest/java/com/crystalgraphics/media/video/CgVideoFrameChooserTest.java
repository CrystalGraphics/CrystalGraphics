package com.crystalgraphics.media.video;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

/** Frames at one rate shown on redraws at another: how many redraws each gets. */
public class CgVideoFrameChooserTest {

    private final ArrayDeque<CgVideoFrame> free = new ArrayDeque<>();
    private final CgVideoFrameChooser chooser = new CgVideoFrameChooser(5, free::add);

    /** The number of each frame shown at each of {@code redraws}. */
    private List<Integer> show(double fps, double hz, int redraws) {
        for (int i = 0; i < 5; i++) free.add(new CgVideoFrame());
        long frameTime = Math.round(1e6 / fps), interval = Math.round(1e6 / hz);
        int next = 0;
        List<Integer> shown = new ArrayList<>();
        for (int i = 0; i < redraws; i++) {
            while (!free.isEmpty()) {
                CgVideoFrame frame = free.poll();
                frame.describe(next++ * frameTime, frameTime, 2, 2, 8);
                chooser.add(frame);
            }
            long now = 1_000_000 + i * interval;
            CgVideoFrame frame = chooser.choose(now, now + interval, i * interval, 1, true);
            shown.add((int) (frame.time() / frameTime));
        }
        return shown;
    }

    /** How long each frame stayed, past the frames it took to find the cadence. */
    private static List<Integer> runs(List<Integer> shown) {
        List<Integer> runs = new ArrayList<>();
        int from = shown.size() / 3;
        while (shown.get(from).equals(shown.get(from - 1))) from++;
        for (int i = from, run = 0; i < shown.size(); i++) {
            run++;
            if (i + 1 < shown.size() && !shown.get(i + 1).equals(shown.get(i))) {
                runs.add(run);
                run = 0;
            }
        }
        return runs;
    }

    @Test
    public void thirtyInSixtyShowsEachTwice() {
        for (int run : runs(show(30, 60, 240))) assertEquals(2, run);
        assertEquals(0, chooser.dropped());
    }

    @Test
    public void twentyFourInSixtyAlternatesThreeAndTwo() {
        List<Integer> runs = runs(show(24, 60, 300));
        for (int i = 1; i < runs.size(); i++) assertEquals(runs.toString(), 5, runs.get(i) + runs.get(i - 1));
    }

    @Test
    public void sixtyInThirtyShowsEveryOtherFrame() {
        List<Integer> shown = show(60, 30, 120);
        for (int i = 40; i < shown.size(); i++) assertEquals(2, shown.get(i) - shown.get(i - 1));
    }

    @Test
    public void standingStillItGivesBackTheFramesTheClockHasPassed() {
        for (int i = 0; i < 5; i++) {
            CgVideoFrame frame = new CgVideoFrame();
            frame.describe(i * 40_000, 40_000, 2, 2, 8);
            chooser.add(frame);
        }
        // Held at a time past them all, as when the sound starves and the decode is behind it
        CgVideoFrame shown = chooser.choose(1_000_000, 1_016_666, 500_000, 1, false);
        assertEquals(160_000, shown.time());
        assertEquals(1, chooser.size());
        assertEquals(4, free.size());
    }

    @Test
    public void runningDryWhilePlayingCountsOnce() {
        for (int i = 0; i < 3; i++) {
            CgVideoFrame frame = new CgVideoFrame();
            frame.describe(i * 40_000, 40_000, 2, 2, 8);
            chooser.add(frame);
        }
        // Nothing more is decoded while the clock goes on
        for (int i = 0; i < 20; i++) {
            long now = 1_000_000 + i * 16_666;
            chooser.choose(now, now + 16_666, i * 16_666, 1, true);
        }
        assertEquals(1, chooser.underflows());
    }

    @Test
    public void pausedItHoldsTheFirstFrame() {
        for (int i = 0; i < 3; i++) {
            CgVideoFrame frame = new CgVideoFrame();
            frame.describe(i * 40_000, 40_000, 2, 2, 8);
            chooser.add(frame);
        }
        for (int i = 0; i < 5; i++) {
            assertEquals(0, chooser.choose(i * 16_000, i * 16_000 + 16_000, 0, 1, false).time());
        }
    }
}
