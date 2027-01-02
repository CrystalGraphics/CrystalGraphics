package com.crystalgraphics.world.placement.client;

import com.crystalgraphics.world.placement.CgPlacement;
import java.util.function.Consumer;
import com.crystalgraphics.render.scene.component.CgCanvasPainter;
import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.font.CgGenericFamily;
import com.crystalgraphics.api.font.CgSystemFontFace;
import com.crystalgraphics.api.font.CgSystemFonts;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.collision.CgCollisionWorld;
import com.crystalgraphics.platform.world.CgLevels;
import com.crystalgraphics.render.CgFrameClock;
import com.crystalgraphics.render.scene.CgScene;
import com.crystalgraphics.render.view.CgView;
import com.crystalgraphics.render.stage.CgRenderStage;
import com.crystalgraphics.render.stage.CgStageFrame;
import com.crystalgraphics.world.CgEntityQueries;
import com.crystalgraphics.world.CgWorldQueries;
import com.crystalgraphics.world.placement.session.CgPlacementSession;

import java.util.Objects;
import java.util.function.Supplier;

import javax.annotation.Nullable;

/**
 * The client's hold: one call picks a thing up, and it is then aimed by whatever camera the world is drawn with, drawn
 * as a ghost and driven by {@link CgPlacementControls}, until it is placed or put away.
 *
 * <pre>{@code
 * CgPlacing.hold(CgPlacementSession.pick(CgPlacementRules.of(16f / 9)).width(6).target(target),
 *         (canvas, w, h) -> drawScreen(canvas, w, h));
 * }</pre>
 *
 * <ul>
 *   <li>One at a time: a second hold puts the first away.</li>
 *   <li>Render thread.</li>
 * </ul>
 */
public final class CgPlacing {

    private static Supplier<CgCollisionWorld> world =
            () -> CgCollisionWorld.of(CgWorldQueries.client(), CgEntityQueries.client());
    @Nullable
    private static CgPlacing current;
    @Nullable
    private static CgFont font;
    private static boolean ticking;

    private final CgPlacementSession session;
    private final CgPlacementControls controls;
    @Nullable
    private CgPlacementGhost ghost;
    private double last = Double.NaN;
    private boolean live;
    @Nullable
    private Consumer<CgPlacement> shows;
    @Nullable
    private final Object level = CgLevels.clientLevel();

    private CgPlacing(CgPlacementSession session, CgCanvasPainter preview) {
        this.session = session;
        controls = CgPlacementControls.attach(session);
        ghost = new CgPlacementGhost(CgScene.client(), preview, font());
    }

    public static CgPlacing hold(CgPlacementSession.Builder what, CgCanvasPainter preview) {
        Objects.requireNonNull(preview, "preview");
        if (current != null) current.session.cancel();
        finish();
        if (!ticking) {
            ticking = true;
            CgRenderStage.PREPARE.register(CgPlacing::tick);
        }
        current = new CgPlacing(what.start(), preview);
        return current;
    }

    /** What is in hand, or null. */
    @Nullable
    public static CgPlacing current() {
        return current;
    }

    /** The world aims are traced through: the client's level, unless a tool or a harness gives its own. */
    public static void world(Supplier<CgCollisionWorld> traced) {
        world = Objects.requireNonNull(traced, "traced");
    }

    /** The held thing's corner radius as a share of its width: {@link CgPlacementGhost#corners}. */
    public CgPlacing corners(float ofWidth) {
        if (ghost != null) ghost.corners(ofWidth);
        return this;
    }

    /** Repaints the ghost every frame: a preview that moves, such as a video. */
    public CgPlacing live() {
        live = true;
        return this;
    }

    /** The world aims are traced through now. */
    /**
     * Hands {@code each} where the held thing is shown, every frame: for showing the thing itself there, not a picture
     * of it. Render thread.
     *
     * <pre>{@code
     * CgPlacing.hold(what, (canvas, w, h) -> {}).shows(panel::at);
     * }</pre>
     */
    public CgPlacing shows(Consumer<CgPlacement> each) {
        shows = Objects.requireNonNull(each, "each");
        return this;
    }

    public static CgCollisionWorld world() {
        return world.get();
    }

    public CgPlacementSession session() {
        return session;
    }

    private static void tick(CgStageFrame frame) {
        if (current != null && current.level != CgLevels.clientLevel()) current.session.cancel();
        else if (current != null && frame.view() == CgView.main()) current.aim(frame.camera());
        finish();
    }

    /* Out of the camera's own matrix, so no host's yaw convention is involved */
    private void aim(CgCamera camera) {
        double now = CgFrameClock.seconds();
        float dt = Double.isNaN(last) ? 0 : (float) (now - last);
        last = now;
        if (ghost == null) return;
        CgEye eye = CgEye.of(camera);
        session.update(dt, world.get(), eye.x(), eye.y(), eye.z(), eye.yaw(), eye.pitch());
        if (ghost == null) return;
        CgPlacement at = session.shown();
        if (shows != null && at != null) shows.accept(at);
        if (live) ghost.repaint();
        ghost.show(session, eye.x(), eye.y(), eye.z());
    }

    /* Takes the ghost down once the session is over, and lets go of the input once no button is held */
    private static void finish() {
        CgPlacing held = current;
        if (held == null) return;
        CgPlacementSession.State state = held.session.state();
        if (state != CgPlacementSession.State.PLACED && state != CgPlacementSession.State.CANCELLED) return;
        if (held.ghost != null) held.ghost.remove();
        held.ghost = null;
        held.controls.update();
        if (held.controls.closed()) current = null;
    }

    @Nullable
    private static CgFont font() {
        if (font == null) {
            CgSystemFonts fonts = CgSystemFonts.get();
            CgSystemFontFace face = fonts.generic(CgGenericFamily.SANS_SERIF, CgFontStyle.REGULAR);
            if (face != null) font = fonts.load(face, CgFontStyle.REGULAR, 48);
        }
        return font;
    }
}
