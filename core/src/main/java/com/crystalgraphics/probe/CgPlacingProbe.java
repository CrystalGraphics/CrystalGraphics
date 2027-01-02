package com.crystalgraphics.probe;

import com.crystalgraphics.gauntlet.CgGauntletCapture;
import com.crystalgraphics.gauntlet.CgGauntletController;
import com.crystalgraphics.gauntlet.CgGauntletState;
import com.crystalgraphics.job.reply.CgReply;
import com.crystalgraphics.media.CgWorldScreen;
import com.crystalgraphics.world.placement.CgPlacement;
import com.crystalgraphics.world.placement.CgPlacementRules;
import com.crystalgraphics.world.placement.client.CgPlacing;
import com.crystalgraphics.world.placement.session.CgPlacementSession;

import javax.annotation.Nullable;

/*
 * crystalgraphics:placing: picks up a screen in a world and waits for a real click, scroll and key to reach it through
 * the host's world input. Someone, or a script, must send them: scroll, G, then click.
 */
public final class CgPlacingProbe extends CgGauntletController {

    @Nullable
    private CgPlacementSession session;
    @Nullable
    private CgGauntletCapture.Shot shot;
    private float held, width;
    private boolean scrolled, keyed;

    @Override
    protected void onStateChange(CgGauntletState from, CgGauntletState to) {
        if (to.equals(CgGauntletState.TITLE)) enterWorld();
    }

    @Override
    protected void onTick(float seconds) {
        if (!state().equals(CgGauntletState.IN_WORLD) || timeInState() < 5) return;
        if (session == null) {
            CgPlacing.hold(CgPlacementSession.pick(CgPlacementRules.of(16f / 9).width(1, 24).reach(48)).width(4)
                    .target(at -> CgReply.of(CgWorldScreen.put(() -> null, at, () -> { }))),
                    (canvas, w, h) -> canvas.box(0, 0, w, h).fill(0xFF2A4B7F).draw());
            session = CgPlacing.current().session();
            info("placing.ready", "holding");
            return;
        }
        held += seconds;
        CgPlacementSession.State state = session.state();
        if (state == CgPlacementSession.State.HELD) {
            if (session.solution() == null) return;
            CgPlacement at = session.solution().placement();
            if (width == 0) width = at.width();
            if (!scrolled && at.width() != width) info("placing.scroll", "sized to " + at.width());
            scrolled |= at.width() != width;
            if (!keyed && session.following()) info("placing.key", "G heard");
            keyed |= session.following();
            if (shot == null && held > 2) shot = capture("held");
            return;
        }
        if (shot == null || !shot.done()) return;
        check("placing.click", state == CgPlacementSession.State.PLACED, state.name());
        check("placing.scroll", scrolled, "the wheel reached the hold");
        check("placing.key", keyed, "G reached the hold");
        endTest();
    }
}
