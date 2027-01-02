package com.crystalgraphics.media;

import com.crystalgraphics.render.scene.component.CgCanvasPainter;
import com.crystalgraphics.api.canvas.CgCanvas;
import com.crystalgraphics.api.canvas.CgCanvasBox;
import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.frame.CgWorld;
import com.crystalgraphics.media.audio.CgAudioEngine;
import com.crystalgraphics.media.audio.active.CgAudioListener;
import com.crystalgraphics.media.audio.sound.CgSoundAttenuation;
import com.crystalgraphics.render.scene.component.CgCanvasComponent;
import com.crystalgraphics.render.stage.CgRenderStage;
import com.crystalgraphics.render.stage.CgStageFrame;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.annotation.Nullable;

/**
 * A film in the world: one player's picture on paintings and materials, and its sound from where its speakers stand.
 *
 * <pre>{@code
 * CgMediaScreen screen = CgMediaScreen.of(player);
 * CgCanvasComponent wall = scene.canvas(screen.painter()).size(8f, 4.5f).solid().at(124, 68, 40).spawn();
 * screen.show(wall)                              // painted by the canvas: sharp, anti-aliased edges
 *         .speaker(120, 66, 40)                  // in blocks
 *         .speaker(128, 66, 40);
 * player.play();
 * // ...
 * screen.close();                                // the player is still yours to release
 * }</pre>
 *
 * <p>On a surface of your own (a model, a screen the world's light falls on), give the material the picture instead,
 * with the hard edges of any mesh:</p>
 *
 * <pre>{@code
 * screen.show(tvGlass, "_MainTex");
 * }</pre>
 *
 * <ul>
 *   <li>A painting is black until the first picture, and is painted again only when the picture changes.</li>
 *   <li>The picture is decoded and converted once a frame however many meshes draw it, and holds a mip chain.</li>
 *   <li>A material shows nothing of the film before its first picture: give it a texture of its own until then.</li>
 *   <li>A {@link Picture} replaces the film's own picture, and leaves its sound.</li>
 *   <li>With no speaker the sound is heard everywhere, as any player's. With several, each side takes the loudest.</li>
 *   <li>Frame thread only.</li>
 * </ul>
 */
public final class CgMediaScreen implements AutoCloseable {

    /** After the world's own preparing, before anything is drawn. */
    private static final int ORDER = 1000;

    private static final List<CgMediaScreen> OPEN = new CopyOnWriteArrayList<>();
    @Nullable
    private static CgRenderStage.Registration drawing;

    /**
     * A picture shown in place of the film's own: the film with whatever is drawn over it, as subtitles.
     *
     * <pre>{@code
     * screen.picture(myPicture);   // the screen closes it
     * }</pre>
     */
    public interface Picture extends AutoCloseable {
        /**
         * This frame's, drawn in {@code stage}: its row 0 at the bottom, as a canvas's picture. Null before there is
         * one, and the film shows meanwhile. Render thread.
         */
        @Nullable
        CgTexture draw(CgStageFrame stage);

        /** Changes when the picture does. */
        long version();

        @Override
        void close();
    }

    private record Shown(CgMaterialInstance material, String sampler) {
    }

    private final CgMediaPlayer player;
    private final List<Shown> materials = new ArrayList<>();
    private final List<CgCanvasComponent> canvases = new ArrayList<>();
    /* Moved by whoever places the screen, read as the frame hears it */
    private final List<double[]> speakers = new CopyOnWriteArrayList<>();
    private boolean soundOnly;
    private CgSoundAttenuation attenuation = new CgSoundAttenuation().inner(4).falloff(32);
    @Nullable
    private CgTexture bound;
    private long painted;
    @Nullable
    private Picture picture;
    @Nullable
    private CgScreenCopy copy;
    /* Whether what is bound is the picture's copy rather than the film's own */
    private boolean composed;
    private final float[] pan = new float[2];

    private CgMediaScreen(CgMediaPlayer player) {
        this.player = player;
        player.mipmapped();
    }

    public static CgMediaScreen of(CgMediaPlayer player) {
        CgMediaScreen screen = new CgMediaScreen(player);
        synchronized (OPEN) {
            OPEN.add(screen);
            if (drawing == null) {
                drawing = CgRenderStage.PREPARE.register(ORDER, CgMediaScreen::frame).allScenes();
            }
        }
        return screen;
    }

    /**
     * Repaints {@code canvas} with each new picture. It has to be made with this screen's {@link #painter}, or one that
     * calls it: that is what draws the picture.
     */
    public CgMediaScreen show(CgCanvasComponent canvas) {
        canvases.add(canvas);
        canvas.repaint();
        return this;
    }

    /**
     * The picture, stretched over what it is given and black before the first. A painting not given to {@link #show},
     * such as a placement's ghost, is repainted by its owner as often as it should move.
     */
    public CgCanvasPainter painter() {
        return this::paint;
    }

    /** Shows the picture on {@code material}'s sampler {@code name}, unit 0. */
    public CgMediaScreen show(CgMaterialInstance material, String name) {
        materials.add(new Shown(material, name));
        if (bound != null) material.sampler(name, 0, bound);
        return this;
    }

    /** Takes it off {@code material}, which keeps its last picture until bound to something else. */
    public CgMediaScreen hide(CgMaterialInstance material) {
        materials.removeIf(shown -> shown.material == material);
        return this;
    }

    /** Shows {@code shown} in place of the film's picture; the screen closes it with itself. */
    public CgMediaScreen picture(Picture shown) {
        if (picture != null) picture.close();
        picture = shown;
        return this;
    }

    /**
     * Places the sound and draws nothing: for a picture something else draws, such as a video widget on a panel.
     *
     * <pre>{@code
     * CgMediaScreen voice = CgMediaScreen.of(player).soundOnly().speaker(x, y, z);
     * }</pre>
     */
    public CgMediaScreen soundOnly() {
        soundOnly = true;
        return this;
    }

    /** Somewhere its sound comes from, in the world's blocks. */
    public CgMediaScreen speaker(double x, double y, double z) {
        speakers.add(new double[] {x, y, z});
        return this;
    }

    /** One speaker, here, without the sound ever being unplaced: for a screen moved every frame. */
    public CgMediaScreen speakerAt(double x, double y, double z) {
        if (speakers.size() != 1) {
            speakers.clear();
            return speaker(x, y, z);
        }
        double[] at = speakers.get(0);
        at[0] = x;
        at[1] = y;
        at[2] = z;
        return this;
    }

    /** Moves the speakers: call before adding them again. Its sound is heard everywhere until then. */
    public CgMediaScreen clearSpeakers() {
        speakers.clear();
        player.unplace();
        return this;
    }

    /** How distance takes the sound down: full within 4 blocks and gone by 36 unless set. */
    public CgMediaScreen attenuation(CgSoundAttenuation distance) {
        attenuation = distance;
        return this;
    }

    @Override
    public void close() {
        synchronized (OPEN) {
            if (!OPEN.remove(this)) return;
            if (OPEN.isEmpty() && drawing != null) {
                drawing.close();
                drawing = null;
            }
        }
        materials.clear();
        canvases.clear();
        clearSpeakers();
        if (picture != null) picture.close();
        if (copy != null) copy.release();
        picture = null;
        copy = null;
    }

    private static void frame(CgStageFrame stage) {
        CgAudioEngine audio = CgAudioEngine.active(CgWorld.client());
        for (CgMediaScreen screen : OPEN) {
            if (!screen.soundOnly) screen.show(stage);
            if (audio != null) screen.hear(audio.listener());
        }
    }

    private void show(CgStageFrame stage) {
        CgTexture now = null;
        long version = 0;
        if (picture != null) {
            CgTexture drawn = picture.draw(stage);
            if (drawn != null) {
                version = picture.version();
                if (copy == null) copy = new CgScreenCopy();
                if (composed && version == painted) return;
                now = copy.of(drawn, stage.recording());
                composed = true;
            }
        }
        if (now == null) {
            composed = false;
            now = player.frame(stage.recording());
            if (now == null) return;
            version = player.pictureVersion();
        }
        if (now != bound) {
            bound = now;
            for (Shown shown : materials) shown.material.sampler(shown.sampler, 0, now);
        } else if (version == painted) {
            return;
        }
        painted = version;
        for (CgCanvasComponent canvas : canvases) canvas.repaint();
    }

    private void paint(CgCanvas canvas, float width, float height) {
        CgCanvasBox box = canvas.box(0, 0, width, height);
        if (bound == null || player.isReleased()) box.fill(0xFF000000).draw();
        else box.fill(bound).draw();
    }

    /* What each side hears of the speakers, from where the listener is */
    void hear(CgAudioListener ears) {
        if (speakers.isEmpty()) return;
        float left = 0, right = 0;
        double nearest = Double.MAX_VALUE;
        for (double[] at : speakers) {
            double dx = at[0] - ears.x(), dy = at[1] - ears.y(), dz = at[2] - ears.z();
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            nearest = Math.min(nearest, distance);
            float volume = attenuation.gain(distance);
            if (attenuation.spatialize()) ears.pan(at[0], at[1], at[2], pan);
            else pan[0] = pan[1] = 1;
            left = Math.max(left, volume * pan[0]);
            right = Math.max(right, volume * pan[1]);
        }
        player.place(left, right, attenuation.lowPassHz(nearest), attenuation.reverbSend(nearest));
    }
}
