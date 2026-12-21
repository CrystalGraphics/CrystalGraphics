package com.crystalgraphics.job;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Timers on a loop stepped by hand, on a clock the test turns. */
public class CgJobTimerTest {

    private final long[] now = {1_000};
    private final CgJobLoop loop = CgJobLoop.create("test", Runnable::run, () -> now[0]);
    private final List<Long> ran = new ArrayList<>();

    private void at(long millis) {
        now[0] = millis;
        loop.drain();
    }

    @Test
    public void afterRunsOnceAtTheFirstDrainOnceDue() {
        CgJob.Timer timer = CgJob.on(loop).after(300, () -> ran.add(now[0]));
        at(1_299);
        assertTrue("not before it is due", ran.isEmpty());
        at(1_450);
        assertEquals(List.of(1_450L), ran);
        assertTrue(timer.isDone());
        assertEquals(0, loop.pendingCount());
        at(2_000);
        assertEquals("once", 1, ran.size());
    }

    @Test
    public void afterZeroWaitsForTheNextDrain() {
        CgJob.on(loop).after(0, () -> ran.add(now[0]));
        assertTrue("never at once", ran.isEmpty());
        loop.drain();
        assertEquals(1, ran.size());
    }

    @Test
    public void everyKeepsItsPhaseAndNeverCatchesUp() {
        CgJob.on(loop).every(100, () -> ran.add(now[0]));
        at(1_100);
        at(1_150);
        at(1_200);
        at(1_530);                       // three periods late: runs once
        at(1_600);                       // the grid from 1_100, not 1_530 + 100
        at(1_620);
        assertEquals(List.of(1_100L, 1_200L, 1_530L, 1_600L), ran);
    }

    @Test
    public void aDrainJustBeforeTheNextTickSkipsIt() {
        // Blink: the next fire is at least a twentieth of a period on
        CgJob.on(loop).every(100, () -> ran.add(now[0]));
        at(1_198);
        at(1_200);
        at(1_300);
        assertEquals(List.of(1_198L, 1_300L), ran);
    }

    @Test
    public void cancelAllEndsAnOwnersTimersAndJobsAlike() {
        Object caret = new Object(), other = new Object();
        CgJob.Timer blink = CgJob.on(loop).owner(caret).every(100, () -> ran.add(1L));
        CgJob.Timer hint = CgJob.on(loop).owner(caret).after(100, () -> ran.add(2L));
        CgJob.Timer kept = CgJob.on(loop).owner(other).after(100, () -> ran.add(3L));
        assertFalse("an owner never replaces its other timers", blink.isDone() || hint.isDone());
        loop.cancelAll(caret);
        at(1_100);
        assertEquals(List.of(3L), ran);
        assertTrue(blink.isDone());
        assertTrue(hint.isDone());
        assertTrue(kept.isDone());
    }

    @Test
    public void aNewerTimerOfTheSameKeyReplacesTheOlder() {
        Object field = new Object();
        CgJob.Timer first = CgJob.on(loop).keyed(field, "blink").every(100, () -> ran.add(1L));
        CgJob.on(loop).keyed(field, "blink").every(100, () -> ran.add(2L));
        at(1_100);
        assertEquals(List.of(2L), ran);
        assertTrue(first.isDone());
    }

    @Test
    public void aThrowingTaskEndsItsTimerAndSparesTheRest() {
        CgJob.Timer bad = CgJob.on(loop).every(100, () -> {
            throw new IllegalStateException("expected by the test");
        }).named("bad");
        CgJob.on(loop).every(100, () -> ran.add(now[0]));
        at(1_100);
        at(1_200);
        assertTrue(bad.isDone());
        assertEquals(List.of(1_100L, 1_200L), ran);
    }

    @Test
    public void closingTheLoopEndsItsTimers() {
        CgJob.Timer timer = CgJob.on(loop).every(100, () -> ran.add(now[0]));
        loop.close();
        at(1_100);
        assertTrue(timer.isDone());
        assertTrue(ran.isEmpty());
    }

    @Test
    public void aLoopOnTheCallersClockPausesItsTimers() {
        double[] documentSeconds = {0};
        CgJobLoop document = CgJobLoop.create("document", () -> (long) (documentSeconds[0] * 1000));
        CgJob.on(document).after(500, () -> ran.add(1L));
        documentSeconds[0] = 0.4;
        document.drain();
        assertTrue(ran.isEmpty());
        document.drain();                // paused: its time holds
        assertTrue(ran.isEmpty());
        documentSeconds[0] = 0.5;
        document.drain();
        assertEquals(List.of(1L), ran);
        document.close();
    }

    @Test(expected = IllegalArgumentException.class)
    public void everyRefusesAPeriodOfZero() {
        CgJob.on(loop).every(0, () -> { });
    }

    @Test
    public void snappingMatchesChromiumsSnappedToNextTick() {
        assertEquals(1_500, CgJob.Timer.snappedToNextTick(1_025, 1_000, 500));   // phase past: the next tick
        assertEquals(1_500, CgJob.Timer.snappedToNextTick(1_500, 1_000, 500));   // on a tick: kept
        assertEquals(1_300, CgJob.Timer.snappedToNextTick(1_100, 2_200, 300));   // phase ahead: back to the first at or after
    }
}
