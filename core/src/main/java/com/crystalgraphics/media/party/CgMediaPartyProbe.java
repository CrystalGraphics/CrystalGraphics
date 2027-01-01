package com.crystalgraphics.media.party;

import com.crystalgraphics.gauntlet.CgGauntlet;
import com.crystalgraphics.gauntlet.CgGauntletCapture;
import com.crystalgraphics.gauntlet.CgGauntletController;
import com.crystalgraphics.gauntlet.CgGauntletState;
import com.crystalgraphics.lifecycle.CgEngineLifecycle;
import com.crystalgraphics.media.CgMediaPlayer;
import com.crystalgraphics.media.CgMediaRef;
import com.crystalgraphics.media.CgMediaTrust;
import com.crystalgraphics.net.CgNetwork;
import com.crystalgraphics.net.object.CgAnchor;
import com.crystalgraphics.platform.world.CgPlayers;
import com.crystalgraphics.variable.CgVar;
import com.crystalgraphics.world.CgEntityQueries;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Two real clients watching one video, checked: nothing loads before the player agrees, then each keeps the server's
 * time. The server places a screen in front of the first player once enough have joined.
 *
 * <pre>{@code
 * // the dedicated server
 * -Dcrystalgraphics.media.probe=https://youtu.be/aqz-KE-bpKQ -Dcrystalgraphics.media.probe.players=2
 * // each client that joins it
 * -Dcrystalgraphics.gauntlet=crystalgraphics:media-party
 * }</pre>
 */
public final class CgMediaPartyProbe {

    private static final String LINK = CgVar.text("crystalgraphics.media.probe", "", CgVar.DEV | CgVar.RESTART,
            "The video the server of the media party probe plays").get();
    private static final int PLAYERS = CgVar.integer("crystalgraphics.media.probe.players", 2, 1, 16, CgVar.DEV | CgVar.RESTART,
            "Players the media party probe waits for").get();

    private static final Logger LOG = LogManager.getLogger("CgMediaPartyProbe");
    /* Ticks after the last join, for each client to be in the world */
    private static final int SETTLE = 200;

    private static boolean installed;

    private CgMediaPartyProbe() {
    }

    /** The gauntlet's {@code crystalgraphics:media-party}. */
    public static CgGauntletController test() {
        return new Test();
    }

    /** The server's half, where the flag names a video. From {@code CgNetwork.install}. */
    public static synchronized void install() {
        if (installed || LINK.isEmpty()) return;
        installed = true;
        int[] ticks = {0};
        CgWatchParty[] party = {null};
        CgEngineLifecycle.onServerTick(() -> {
            List<UUID> joined = new ArrayList<>();
            CgNetwork.forEachPlayer(joined::add);
            if (party[0] != null) {
                if (++ticks[0] % 100 == 0) LOG.info("media probe: the server is at {}", party[0].position());
                return;
            }
            if (joined.size() < PLAYERS) {
                ticks[0] = 0;
                return;
            }
            if (++ticks[0] < SETTLE) return;
            Object first = CgPlayers.player(joined.get(0));
            double[] at = new double[3];
            if (first == null || !CgEntityQueries.position(first, at)) return;
            // A player arrives looking south: the screen stands ahead, facing back at them
            party[0] = CgWatchParty.create(CgAnchor.at(first, at[0], at[1], at[2] + 7))
                    .screen(CgScreenSpec.wall(CgScreenSpec.Facing.NORTH, 8, 4.5f).at(0, 3, 0))
                    .spawn();
            party[0].play(CgMediaRef.parse(LINK));
            LOG.info("media probe: playing {} for {} players", party[0].current(), joined.size());
        });
    }

    private static final class Test extends CgGauntletController {

        private static final int SAMPLES = 400;

        private final double[] drifts = new double[SAMPLES];
        private int taken;
        private boolean asked, answered;
        private CgGauntletCapture.Shot shot;

        @Override
        protected void onStateChange(CgGauntletState from, CgGauntletState to) {
            if (to.equals(CgGauntletState.TITLE)) enterWorld();
        }

        @Override
        protected void onTick(float seconds) {
            if (!state().equals(CgGauntletState.IN_WORLD)) return;
            List<CgPartyView> views = CgWatchParties.views();
            if (views.isEmpty()) return;
            CgPartyView view = views.get(0);
            if (view.volume() > 0.05f) view.volume(0.05f);
            if (view.status() == CgPartyView.Status.FAILED) {
                check("media.playing", false, view.message());
                endTest();
                return;
            }
            if (!answered) {
                if (view.status() == CgPartyView.Status.ASKING) {
                    asked = true;
                    check("media.askedFirst", view.media() == null, "no player before the answer to " + view.host());
                    view.answer(true, CgMediaTrust.Scope.SERVER);
                    answered = true;
                } else if (view.status() == CgPartyView.Status.OPEN) {
                    answered = true;
                }
                return;
            }
            CgMediaPlayer media = view.media();
            double drift = view.drift();
            // The first seconds are the opening and the first correction
            if (media == null || media.currentTime() < 5 || Double.isNaN(drift)) return;
            if (taken < SAMPLES) {
                drifts[taken++] = drift;
                if (taken % 100 == 0) info("media.drift", drift + " s at " + media.currentTime());
                return;
            }
            if (shot == null) shot = capture("screen");
            if (!shot.done()) return;
            double[] off = new double[SAMPLES];
            for (int i = 0; i < SAMPLES; i++) off[i] = Math.abs(drifts[i]);
            Arrays.sort(off);
            check("media.consent", asked, "the player was asked about the site");
            check("media.inStep", off[SAMPLES / 2] < 0.1, "median " + off[SAMPLES / 2] + " s, 95th "
                    + off[SAMPLES * 95 / 100] + " s, worst " + off[SAMPLES - 1] + " s off the server");
            check("media.capture", shot.written(), shot.failure());
            endTest();
        }
    }
}
