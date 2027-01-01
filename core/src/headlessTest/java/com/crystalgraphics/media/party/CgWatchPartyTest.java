package com.crystalgraphics.media.party;

import com.crystalgraphics.net.object.CgNetObject;
import com.crystalgraphics.net.object.CgNetTestRig;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Two clients watching one party over a slow connection, their clocks nothing like the server's. */
public class CgWatchPartyTest {

    private static final int TICK = 50;
    private long millis;
    private final List<Stand> players = new ArrayList<>();
    private CgNetTestRig rig;
    private CgWatchParty party;

    /* A player that keeps its own time, takes a few ticks to seek, and can run dry */
    private static final class Stand implements CgWatchedPlayer {
        double time, speed = 1;
        boolean paused = true, released;
        int busy, seeks;
        final String url;

        Stand(String url) {
            this.url = url;
        }

        void tick() {
            if (busy > 0) busy--;
            else if (!paused) time = Math.min(duration(), time + TICK / 1000.0 * speed);
        }

        @Override
        public double currentTime() {
            return time;
        }

        @Override
        public double duration() {
            return url.endsWith("short") ? 2 : 600;
        }

        @Override
        public boolean paused() {
            return paused;
        }

        @Override
        public boolean ended() {
            return time >= duration();
        }

        @Override
        public boolean steady() {
            return busy == 0;
        }

        @Override
        public void play() {
            paused = false;
        }

        @Override
        public void pause() {
            paused = true;
        }

        @Override
        public void seek(double seconds) {
            time = seconds;
            busy = 3;
            seeks++;
        }

        @Override
        public void speed(double times) {
            speed = times;
        }

        @Override
        public void release() {
            released = true;
        }
    }

    @Before
    public void start() {
        CgWatchParty.install();
        CgWatchParty.clocks(() -> millis, () -> millis + 987_654);
        CgWatchParty.playersFrom(url -> {
            Stand made = new Stand(url);
            players.add(made);
            return made;
        });
        rig = CgNetTestRig.of(2).latencyTicks(4);
        party = CgWatchParty.spawn(rig.at(0, 0, 0), rig.client(0).id());
    }

    @After
    public void end() {
        rig.close();
    }

    private void run(double seconds) {
        for (int i = 0; i < seconds * 1000 / TICK; i++) {
            millis += TICK;
            rig.tick(1);
            for (Stand player : players) player.tick();
        }
    }

    private List<Stand> live() {
        return players.stream().filter(p -> !p.released).toList();
    }

    /* Each player within 100 ms of the film the server keeps */
    private void inStep(String when) {
        assertEquals(when, 2, live().size());
        for (Stand player : live()) {
            assertEquals(when, party.position(), player.time, 0.1);
            assertEquals(when, !party.playing(), player.paused);
        }
    }

    @Test
    public void clientsKeepTheServersTimeThroughEverything() {
        party.load("a");
        run(5);
        inStep("playing");
        party.pause();
        run(3);
        inStep("paused");
        party.play();
        run(5);
        inStep("playing again");
        party.seek(100);
        run(5);
        inStep("sought");
        party.speed(1.5f);
        run(6);
        inStep("faster");
        live().get(0).busy = 60;   // three seconds of nothing to play
        run(10);
        inStep("after a stall");
    }

    @Test
    public void aLateArrivalJoinsWhereTheFilmIs() {
        rig.client(1).moveTo(1000, 0, 0);
        party.load("a");
        run(20);
        assertEquals(1, live().size());
        rig.client(1).moveTo(0, 0, 0);
        run(3);
        inStep("joined late");
        assertTrue(live().get(1).time > 20);
    }

    @Test
    public void aSmallDriftIsTakenUpWithoutASeek() {
        party.load("a");
        run(5);
        Stand player = live().get(0);
        int seeks = player.seeks;
        player.time -= 0.2;
        run(8);
        inStep("drifted");
        assertEquals(seeks, player.seeks);
    }

    @Test
    public void onlyThoseAllowedDriveIt() {
        party.load("a");
        run(1);
        CgNetObject owners = rig.client(0).visible(CgWatchParty.TYPE).get(0);
        CgNetObject others = rig.client(1).visible(CgWatchParty.TYPE).get(0);

        CgWatchParty.askPlaying(others, false);
        run(1);
        assertTrue("a stranger", party.playing());
        CgWatchParty.askPlaying(owners, false);
        run(1);
        assertFalse("the owner", party.playing());

        party.anyone(true);
        run(1);
        CgWatchParty.askSeek(others, 42);
        run(1);
        assertEquals(42, party.position(), 0.01);
    }

    @Test
    public void theNextInTheQueueFollowsOnce() {
        party.load("short");
        party.queue("b");
        party.queue("c");
        run(6);
        assertEquals("b", party.url());
        assertEquals(List.of("c"), party.queued());
        assertEquals(2, live().stream().filter(p -> p.url.equals("b")).count());
    }
}
