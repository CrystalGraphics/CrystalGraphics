package com.crystalgraphics.media;

import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.render.scene.CgScene;
import com.crystalgraphics.render.scene.component.CgQuadComponent;
import com.crystalgraphics.render.stage.CgRenderStage;
import com.crystalgraphics.render.stage.CgStageFrame;
import com.crystalgraphics.world.placement.CgPlacement;
import com.crystalgraphics.world.placement.session.CgPlaced;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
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
 *   <li>Render thread.</li>
 * </ul>
 */
public final class CgWorldScreen implements CgPlaced {

    private static final List<CgWorldScreen> ALL = new ArrayList<>();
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

    public CgPlacement placement() {
        return at;
    }

    /** Hidden while it is being carried somewhere else. */
    public void visible(boolean shown) {
        quad.visible(shown);
    }

    @Override
    public void move(CgPlacement to) {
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
        quad.remove();
        removed.run();
    }

    private static void tick(CgStageFrame stage) {
        for (CgWorldScreen screen : ALL) screen.follow();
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
