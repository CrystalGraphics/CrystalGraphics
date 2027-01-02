package com.crystalgraphics.world.placement.client;

import com.crystalgraphics.platform.input.CgInput;
import com.crystalgraphics.platform.input.CgInputListener;
import com.crystalgraphics.platform.input.CgInputStage;
import com.crystalgraphics.platform.input.CgKeyCodes;
import com.crystalgraphics.platform.input.CgSystemInput;
import com.crystalgraphics.world.placement.session.CgPlacementSession;

import java.util.Objects;

/**
 * The mouse and keys of a hold: click places, right-click or Escape cancels, scroll sizes it, Alt and scroll pushes it
 * out or pulls it in, Alt alone stops snapping, R turns it. The player's movement keys are never taken.
 *
 * <pre>{@code
 * CgPlacementControls controls = CgPlacementControls.attach(session);
 * // each frame
 * controls.update();          // lets go of the input once the session is over and no button is held
 * }</pre>
 */
public final class CgPlacementControls implements CgInputListener, AutoCloseable {

    private static final int PLACE = 0, CANCEL = 1;
    private static final float TURN = 15;
    private static final double PUSH = 0.5;

    private final CgPlacementSession session;
    private CgInputStage.Registration listening;
    private boolean alt;
    /* Buttons pressed and not yet released, as bits: their release is ours too, or the game acts on it */
    private int held;

    private CgPlacementControls(CgPlacementSession session) {
        this.session = session;
    }

    public static CgPlacementControls attach(CgPlacementSession session) {
        CgPlacementControls controls = new CgPlacementControls(Objects.requireNonNull(session, "session"));
        controls.listening = CgInputStage.WORLD.register(0, controls);
        return controls;
    }

    private boolean over() {
        return session.state() == CgPlacementSession.State.PLACED
                || session.state() == CgPlacementSession.State.CANCELLED;
    }

    public void update() {
        if (!over()) return;
        // A screen opened on the press takes the release, so ask whether the button is still down
        for (int button = PLACE; button <= CANCEL; button++) {
            if ((held & 1 << button) != 0 && !CgInput.isMouseDown(button)) held &= ~(1 << button);
        }
        if (held == 0) close();
    }

    /** True once it listens to nothing. */
    public boolean closed() {
        return listening == null;
    }

    @Override
    public void close() {
        if (listening != null) listening.close();
        listening = null;
    }

    @Override
    public boolean mouseButton(CgSystemInput.Mouse.Event event) {
        int button = event.button();
        if (button != PLACE && button != CANCEL) return !over();
        if (!event.state()) {
            boolean ours = (held & 1 << button) != 0;
            held &= ~(1 << button);
            update();
            return ours;
        }
        if (over()) return false;
        held |= 1 << button;
        if (button == PLACE) session.confirm();
        else session.cancel();
        return true;
    }

    @Override
    public boolean scrolled(CgSystemInput.Mouse.Event event) {
        if (over()) return false;
        int steps = (int) Math.signum(event.wheelDelta());
        if (alt) session.push(steps * PUSH);
        else session.scroll(steps);
        return true;
    }

    @Override
    public boolean key(CgSystemInput.Keyboard.Event event) {
        if (over()) return false;
        int key = event.key();
        if (key == CgKeyCodes.KEY_LMENU || key == CgKeyCodes.KEY_RMENU) {
            alt = event.pressed();
            session.free(alt);
            // Kept from the game: Alt is the desktop's key
            return true;
        }
        if (key == CgKeyCodes.KEY_ESCAPE) {
            if (event.pressed()) session.cancel();
            return true;
        }
        if (key == CgKeyCodes.KEY_G) {
            if (event.pressed()) session.toggleFollow();
            return true;
        }
        if (key == CgKeyCodes.KEY_R) {
            if (event.pressed()) session.turn(TURN);
            return true;
        }
        return false;
    }
}
