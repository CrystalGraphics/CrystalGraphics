package com.crystalgraphics.media;

import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.platform.world.CgLevels;
import com.crystalgraphics.render.CgFrameClock;
import com.crystalgraphics.render.scene.CgScene;
import com.crystalgraphics.render.scene.component.CgLineBatchComponent;
import com.crystalgraphics.render.scene.component.CgQuadComponent;
import com.crystalgraphics.render.stage.CgRenderStage;
import com.crystalgraphics.render.stage.CgStageFrame;
import com.crystalgraphics.render.view.CgView;
import com.crystalgraphics.world.placement.CgPlacement;
import com.crystalgraphics.world.placement.client.CgEye;
import com.crystalgraphics.world.placement.client.CgPlacing;
import com.crystalgraphics.world.placement.follow.CgFollow;
import com.crystalgraphics.world.placement.session.CgPlaced;
import org.joml.Quaternionf;
import org.joml.Vector3d;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import javax.annotation.Nullable;

/**
 * A screen of this client's own standing in its world: no server, nothing seen by anyone else. It shows whatever player
 * its owner has at the time, so playing something else plays it here too, and it sounds from where it stands.
 *
 * <pre>{@code
 * CgWorldScreen screen = CgWorldScreen.put(() -> myPlayback.player(), placement, myPlayback::release);
 * screen.move(elsewhere);
 * screen.remove();            // takes it down and tells the owner
 * }</pre>
 *
 * <ul>
 *   <li>The player is the owner's to release: a screen never releases one.</li>
 *   <li>It comes down by itself when the client leaves the level it stands in.</li>
 *   <li>Render thread; {@link #all} may be read from any.</li>
 * </ul>
 */
public final class CgWorldScreen implements CgPlaced {

    private static final List<CgWorldScreen> ALL = new CopyOnWriteArrayList<>();
    private static final double SHOWN_FOR = 3;
    private static boolean ticking;

    private final Supplier<CgMediaPlayer> playing;
    private final Runnable removed;
    private final CgQuadComponent quad;
    @Nullable
    private CgMediaPlayer player;
    @Nullable
    private CgMediaScreen film;
    private CgPlacement at;
    private boolean gone;
    @Nullable
    private CgLineBatchComponent found;
    private double foundUntil;
    private boolean following;
    @Nullable
    private CgFollow follower;
    private double lastFrame;
    @Nullable
    private final Object level = CgLevels.clientLevel();

    private CgWorldScreen(Supplier<CgMediaPlayer> playing, CgPlacement at, Runnable removed) {
        this.playing = playing;
        this.removed = removed;
        this.at = at;
        quad = CgScene.client().quad(at.width(), at.height(), null).solid()
                .paint((canvas, w, h) -> canvas.box(0, 0, w, h).fill(0xFF000000).draw()).spawn();
        move(at);
    }

    /**
     * Stands a screen at {@code at}. {@code playing} is asked once a frame and may answer null, which shows black;
     * {@code removed} is told when the screen is taken down.
     */
    public static CgWorldScreen put(Supplier<CgMediaPlayer> playing, CgPlacement at, Runnable removed) {
        Objects.requireNonNull(playing, "playing");
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(removed, "removed");
        if (!ticking) {
            ticking = true;
            CgRenderStage.PREPARE.register(CgWorldScreen::tick);
        }
        CgWorldScreen screen = new CgWorldScreen(playing, at, removed);
        ALL.add(screen);
        return screen;
    }

    /** The screens up, oldest first. */
    public static List<CgWorldScreen> all() {
        return Collections.unmodifiableList(ALL);
    }

    /** Floats beside the viewer from now on, keeping where it is relative to them; or stays where it is. */
    public void following(boolean follows) {
        following = follows;
        follower = null;
    }

    public boolean following() {
        return following;
    }

    public CgPlacement placement() {
        return at;
    }

    /** Hidden while it is being carried somewhere else. */
    public void visible(boolean shown) {
        quad.visible(shown);
    }

    /** Outlines it through walls for a few seconds, for finding it. */
    public void highlight() {
        if (gone) return;
        if (found == null) {
            found = CgLineBatchComponent.of(CgScene.client()).thickness(3).foreground(true).spawn();
        }
        found.clear();
        Vector3d a = new Vector3d(), b = new Vector3d();
        for (int side = 0; side < 4; side++) {
            at.point(side == 1 || side == 2 ? 0.5 : -0.5, side < 2 ? -0.5 : 0.5, a);
            at.point(side == 0 || side == 1 ? 0.5 : -0.5, side == 1 || side == 2 ? 0.5 : -0.5, b);
            found.line(a.x, a.y, a.z, b.x, b.y, b.z, 0xFF4DA3FF);
        }
        foundUntil = CgFrameClock.seconds() + SHOWN_FOR;
    }

    @Override
    public void move(CgPlacement to) {
        // Kept anew from where it is put
        follower = null;
        place(to);
    }

    private void place(CgPlacement to) {
        at = to;
        quad.size(to.width(), to.height());
        quad.at(to.x(), to.y(), to.z()).rotation(to.rotation(new Quaternionf()));
        if (film != null) film.clearSpeakers().speaker(to.x(), to.y(), to.z());
    }

    @Override
    public void remove() {
        if (gone) return;
        gone = true;
        ALL.remove(this);
        if (film != null) film.close();
        film = null;
        unmark();
        quad.remove();
        removed.run();
    }

    private static void tick(CgStageFrame stage) {
        Object now = CgLevels.clientLevel();
        for (CgWorldScreen screen : ALL) {
            if (screen.level != now) {
                screen.remove();
                continue;
            }
            screen.follow();
            if (screen.following && stage.view() == CgView.main()) screen.trail(CgEye.of(stage.camera()));
            if (screen.found != null && CgFrameClock.seconds() > screen.foundUntil) screen.unmark();
        }
    }

    private void trail(CgEye eye) {
        double now = CgFrameClock.seconds();
        if (follower == null) {
            follower = CgFollow.keep(at, eye.x(), eye.y(), eye.z(), eye.yaw());
            lastFrame = now;
        }
        place(follower.update((float) (now - lastFrame), CgPlacing.world(), eye.x(), eye.y(), eye.z(), eye.yaw()));
        lastFrame = now;
    }

    private void unmark() {
        if (found != null) found.remove();
        found = null;
    }

    private void follow() {
        CgMediaPlayer now = playing.get();
        if (now == player) return;
        if (film != null) film.close();
        film = null;
        player = now;
        if (now == null) {
            quad.paint((canvas, w, h) -> canvas.box(0, 0, w, h).fill(0xFF000000).draw());
            return;
        }
        film = CgMediaScreen.of(now);
        CgMediaScreen.Picture drawn = CgPlatform.get(CgScreenPictures.SERVICE).open(now);
        if (drawn != null) film.picture(drawn);
        film.show(quad).speaker(at.x(), at.y(), at.z());
    }
}
