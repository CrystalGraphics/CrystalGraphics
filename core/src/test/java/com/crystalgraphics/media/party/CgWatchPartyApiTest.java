package com.crystalgraphics.media.party;

import com.crystalgraphics.media.CgMediaRef;
import com.crystalgraphics.media.CgMediaResolvers;
import com.crystalgraphics.media.CgMediaTrust;
import com.crystalgraphics.net.object.CgNetTestRig;
import com.crystalgraphics.platform.command.CgCommandSource;
import com.crystalgraphics.platform.command.CgCommands;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The guide's examples and {@code /cgmedia}, run. */
public class CgWatchPartyApiTest {

    private CgNetTestRig rig;
    private final List<String> said = new ArrayList<>();

    @Before
    public void start() {
        CgWatchParty.install();
        CgCommands.server(CgMediaCommands.server());
        CgMediaConfig.use(CgMediaConfig.DEFAULTS);
        rig = CgNetTestRig.of(1);
    }

    @After
    public void end() {
        rig.close();
        CgMediaConfig.use(null);
        CgMediaTrust.prompt(null);
    }

    @Test
    public void theGuidesServerExamples() {
        CgWatchParty party = CgWatchParty.create(rig.at(0, 0, 0))
                .owner(rig.client(0).id())
                .screen(CgScreenSpec.wall(CgScreenSpec.Facing.NORTH, 8, 4.5f))
                .spawn();
        party.play(CgMediaRef.parse("https://youtu.be/dQw4w9WgXcQ"));
        party.queue(CgMediaRef.web("https://example.com/next.mp4"));
        party.pause();
        party.play();
        party.seek(90);
        party.skip();
        assertEquals(CgMediaRef.web("https://example.com/next.mp4"), party.current());

        CgWatchParty other = CgWatchParty.create(rig.at(4, 0, 0))
                .control(CgPartyControl.EVERYONE)
                .accepts((player, ref) -> ref.kind() == CgMediaRef.Kind.YOUTUBE)
                .startTogether(Duration.ofSeconds(8))
                .persisted()
                .spawn();
        other.onFinished(ref -> said.add(ref.toString()));
        other.onRefused((player, why) -> said.add(why));
        CgWatchParty.onRestored(back -> back.accepts((player, ref) -> true));
        CgMediaResolvers.register("twitch", "twitch.tv", ref -> "https://example.com/" + ref.value());
        CgMediaTrust.prompt(question -> question.answer(true, CgMediaTrust.Scope.SERVER));
        CgWatchParties.onJoin(view -> view.volume(1));
        assertEquals(CgMediaRef.custom("twitch", "name"), CgMediaRef.parse("twitch:name"));
    }

    @Test
    public void everyKindReadsBackFromItsText() {
        for (String text : new String[] {"https://example.com/a.mp4", "youtube:dQw4w9WgXcQ", "hosted:movies/a.mp4",
                "relayed:https://example.com/a.mp4", "mymod:videos/intro.mp4"}) {
            assertEquals(text, CgMediaRef.parse(text).toString());
        }
        for (String bad : new String[] {"hosted:../a", "hosted:/a", "relayed:ftp://x", "C:\\film.mp4", "/etc/passwd"}) {
            try {
                CgMediaRef.parse(bad);
                throw new AssertionError(bad + " was taken");
            } catch (IllegalArgumentException refused) {
                // what is wanted
            }
        }
    }

    @Test
    public void aScreenWithoutAMod() {
        UUID player = rig.client(0).id();
        assertEquals(1, command(player, 2, "cgmedia create 8 4 north"));
        rig.tick(2);
        CgWatchParty party = CgWatchParty.all().get(0);
        assertEquals(1, command(player, 0, "cgmedia play hosted:movies/a.mp4"));
        assertEquals(CgMediaRef.hosted("movies/a.mp4"), party.current());
        command(player, 0, "cgmedia pause");
        assertFalse(party.playing());
        command(player, 0, "cgmedia resume");
        assertTrue(party.playing());
        command(player, 0, "cgmedia seek 90");
        assertEquals(90, party.position(), 1);

        assertEquals("a stranger", 0, command(UUID.randomUUID(), 0, "cgmedia pause"));
        assertTrue(party.playing());
        assertEquals(1, command(player, 2, "cgmedia remove"));
    }

    private int command(UUID player, int level, String line) {
        CgCommandSource source = new CgCommandSource() {
            @Override
            public Kind kind() {
                return Kind.PLAYER;
            }

            @Override
            public String name() {
                return "tester";
            }

            @Override
            public UUID id() {
                return player;
            }

            @Override
            public int level() {
                return level;
            }

            @Override
            public void reply(String text) {
                said.add(text);
            }

            @Override
            public void fail(String text) {
                said.add("failed: " + text);
            }

            @Override
            public <V> V host() {
                return null;
            }
        };
        return CgCommands.run(CgCommands.Side.SERVER, source, line);
    }
}
