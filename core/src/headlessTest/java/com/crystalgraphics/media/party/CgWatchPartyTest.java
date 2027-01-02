package com.crystalgraphics.media.party;

import com.crystalgraphics.media.CgMediaRef;
import com.crystalgraphics.media.CgMediaResolvers;
import com.crystalgraphics.media.CgMediaTrust;
import com.crystalgraphics.net.object.CgNetObject;
import com.crystalgraphics.net.object.CgNetTestRig;
import com.crystalgraphics.storage.config.CgInMemoryConfigStorage;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Two clients watching one party over a slow connection, their clocks nothing like the server's. */
public class CgWatchPartyTest {

    private static final int TICK = 50;
    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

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
        CgMediaTrust.storage(new CgInMemoryConfigStorage());
        CgMediaConfig.use(CgMediaConfig.DEFAULTS);
        CgWatchParties.clocks(() -> millis, () -> millis + 987_654);
        CgWatchParties.playersFrom((ref, url) -> {
            Stand made = new Stand(url);
            players.add(made);
            return made;
        });
        rig = CgNetTestRig.of(2).latencyTicks(4);
        party = CgWatchParty.create(rig.at(0, 0, 0)).owner(rig.client(0).id()).spawn();
    }

    @After
    public void end() {
        rig.close();
        CgWatchParties.reset();
        CgMediaConfig.use(null);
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

    /* Each player within 100 ms of the video the server keeps */
    private void inStep(String when) {
        assertEquals(when, 2, live().size());
        for (Stand player : live()) {
            assertEquals(when, party.position(), player.time, 0.1);
            assertEquals(when, !party.playing(), player.paused);
        }
    }

    @Test
    public void clientsKeepTheServersTimeThroughEverything() {
        party.play(film("a"));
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
    public void aLateArrivalJoinsWhereTheVideoIs() {
        rig.client(1).moveTo(1000, 0, 0);
        party.play(film("a"));
        run(20);
        assertEquals(1, live().size());
        rig.client(1).moveTo(0, 0, 0);
        run(3);
        inStep("joined late");
        assertTrue(live().get(1).time > 20);
    }

    @Test
    public void aSmallDriftIsTakenUpWithoutASeek() {
        party.play(film("a"));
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
        party.play(film("a"));
        run(1);
        view(1).pause();
        run(1);
        assertTrue("a stranger", party.playing());
        view(0).pause();
        run(1);
        assertFalse("the owner", party.playing());

        party.control(CgPartyControl.EVERYONE);
        view(1).seek(42);
        run(1);
        assertEquals(42, party.position(), 0.01);
    }

    @Test
    public void whatWasSaidAboutAnotherVideoIsDropped() {
        party.play(film("a"));
        run(2);
        view(0).pause();             // in flight while the video changes
        party.play(film("b"));
        run(2);
        assertTrue(party.playing());
        assertEquals(film("b"), party.current());
    }

    @Test
    public void aRefusedLinkIsHeardAbout() {
        List<String> refused = new ArrayList<>();
        party.accepts((player, ref) -> ref.kind() == CgMediaRef.Kind.YOUTUBE).onRefused((player, why) -> refused.add(why));
        party.play(film("a"));
        run(1);
        view(0).play("https://example.com/film.mp4");
        view(0).play("relayed:https://example.com/film.mp4");
        run(1);
        assertEquals(film("a"), party.current());
        assertEquals(2, refused.size());
        assertTrue(refused.get(1), refused.get(1).contains("relay"));
    }

    @Test
    public void theQueueIsRearrangedAndJumpedTo() {
        party.play(film("a"));
        party.queue(film("b"));
        party.queue(film("c"));
        party.queue(film("d"));
        run(1);
        view(0).move(2, 0);
        run(1);
        assertEquals(List.of(film("d"), film("b"), film("c")), party.queued());
        view(0).queue(1, film("e"));
        run(1);
        assertEquals(List.of(film("d"), film("e"), film("b"), film("c")), party.queued());
        view(1).jump(2);             // a stranger
        run(1);
        assertEquals(film("a"), party.current());
        view(0).jump(2);
        run(1);
        assertEquals(film("b"), party.current());
        assertEquals(List.of(film("c")), party.queued());
    }

    @Test
    public void anEntryIsRemoved() {
        party.play(film("a"));
        party.queue(film("b"));
        party.queue(film("c"));
        run(1);
        view(1).remove(0);           // a stranger
        run(1);
        assertEquals(List.of(film("b"), film("c")), party.queued());
        view(0).remove(0);
        run(1);
        assertEquals(List.of(film("c")), party.queued());
        assertEquals(film("a"), party.current());
    }

    @Test
    public void aMoveFollowsItsEntryWhenTheQueueMovedOn() {
        party.play(film("a"));
        party.queue(film("b"));
        party.queue(film("c"));
        party.queue(film("d"));
        run(1);
        view(0).move(2, 0);          // d, in flight while the queue moves on
        party.skip();
        run(1);
        assertEquals(List.of(film("d"), film("c")), party.queued());
    }

    @Test
    public void theNextInTheQueueFollowsOnce() {
        List<CgMediaRef> finished = new ArrayList<>();
        party.onFinished(finished::add);
        party.play(film("short"));
        party.queue(film("b"));
        party.queue(film("c"));
        run(6);
        assertEquals(film("b"), party.current());
        assertEquals(List.of(film("c")), party.queued());
        assertEquals(List.of(film("short")), finished);
        assertEquals(2, live().stream().filter(p -> p.url.endsWith(":b")).count());
    }

    @Test
    public void withNoDriverWatchingTheMajoritySaysItEnded() {
        rig.client(0).moveTo(1000, 0, 0);
        party.play(film("short"));
        party.queue(film("b"));
        run(8);
        assertEquals(film("b"), party.current());
    }

    @Test
    public void aVideoThatRanOutWithNobodyWatchingMovesOnForTheNextViewer() {
        rig.client(0).moveTo(1000, 0, 0);
        rig.client(1).moveTo(1000, 0, 0);
        party.play(film("short"));
        party.queue(film("b"));
        run(30);
        assertEquals(film("short"), party.current());
        rig.client(1).moveTo(0, 0, 0);
        run(3);
        assertEquals(film("b"), party.current());
    }

    @Test
    public void nothingIsLoadedFromASiteUntilThePlayerAgrees() {
        party.play(CgMediaRef.web("https://videos.example.com/a.mp4"));
        run(1);
        assertEquals(CgPartyView.Status.ASKING, view(0).status());
        assertEquals("videos.example.com", view(0).host());
        assertEquals(0, players.size());

        view(0).answer(true, CgMediaTrust.Scope.ONCE);
        view(1).answer(false, CgMediaTrust.Scope.ONCE);
        run(1);
        assertEquals(1, players.size());
        assertEquals(CgPartyView.Status.REFUSED, view(1).status());

        view(1).answer(true, CgMediaTrust.Scope.ALWAYS);
        run(3);
        assertEquals(2, players.size());
        // Agreed for good: the next from there is not asked about
        party.play(CgMediaRef.web("https://videos.example.com/b.mp4"));
        run(1);
        assertEquals(CgPartyView.Status.OPEN, view(0).status());
    }

    @Test
    public void aLookUpWaitsForAgreement() {
        List<String> looked = new ArrayList<>();
        CgMediaResolvers.registerAsync("rigtube", "rigtube.example", ref -> {
            looked.add(ref.value());
            return CompletableFuture.completedFuture(CgMediaResolvers.Found.at("https://cdn.example/" + ref.value()));
        });
        party.play(CgMediaRef.custom("rigtube", "cats"));
        run(1);
        assertTrue(looked.isEmpty());
        view(0).answer(true, CgMediaTrust.Scope.SERVER);
        run(1);
        assertEquals(2, looked.size());
        assertEquals("https://cdn.example/cats", live().get(0).url);
    }

    @Test
    public void aStartTogetherWaitsForEveryoneOrTheTimeAllowed() {
        party.despawn();
        run(1);
        party = CgWatchParty.create(rig.at(0, 0, 0)).startTogether(Duration.ofSeconds(20)).spawn();
        run(1);
        party.play(film("a"));
        run(0.3);
        assertEquals("not started", 0, party.position(), 0);
        run(3);
        assertTrue("everyone was ready", party.position() > 1);
        inStep("together");
    }

    @Test
    public void aSavedPartyComesBackPausedWhereItWas() throws IOException {
        rig.close();
        rig = CgNetTestRig.of(2).saveTo(temp.newFolder().toPath());
        party = CgWatchParty.create(rig.at(0, 0, 0)).owner(rig.client(0).id()).control(CgPartyControl.EVERYONE)
                .range(500).persisted().spawn();
        party.play(film("a"));
        party.queue(film("b"));
        run(30);
        rig.restart();
        // Past its type's range: seen only because its own came back with it
        rig.client(1).moveTo(300, 0, 0);
        run(2);
        party = CgWatchParty.all().get(0);
        assertEquals(film("a"), party.current());
        assertEquals(List.of(film("b")), party.queued());
        assertFalse(party.playing());
        assertEquals(30, party.position(), 2);
        view(1).play();
        run(1);
        assertTrue("its control came back with it", party.playing());
    }

    private static CgMediaRef film(String name) {
        return CgMediaRef.asset("rig:" + name);
    }

    private CgPartyView view(int client) {
        CgNetObject object = rig.client(client).visible(party.object().type()).get(0);
        return CgWatchParties.view(object);
    }
}
