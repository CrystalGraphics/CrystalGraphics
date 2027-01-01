package com.crystalgraphics.media;

import com.crystalgraphics.api.canvas.CgCanvas;
import com.crystalgraphics.api.canvas.CgCanvasBox;
import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.frame.CgWorld;
import com.crystalgraphics.media.audio.CgAudioEngine;
import com.crystalgraphics.media.audio.active.CgAudioListener;
import com.crystalgraphics.media.audio.sound.CgSoundAttenuation;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.render.scene.component.CgQuadComponent;
import com.crystalgraphics.render.stage.CgRenderStage;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.annotation.Nullable;

/**
 * A film in the world: one player's picture on quads and materials, and its sound from where its speakers stand.
 *
 * <pre>{@code
 * CgQuadComponent wall = scene.quad(8f, 4.5f, null).radii(0.15f).at(124, 68, 40).spawn();
 * CgMediaScreen screen = CgMediaScreen.of(player)
 *         .show(wall)                            // painted by the canvas: anti-aliased edges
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
 *   <li>A quad is black until the first picture, and is painted again only when the picture changes.</li>
 *   <li>The picture is decoded and converted once a frame however many meshes draw it, and holds a mip chain.</li>
 *   <li>A material shows nothing of the film before its first picture: give it a texture of its own until then.</li>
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

    private record Shown(CgMaterialInstance material, String sampler) {
    }

    private final CgMediaPlayer player;
    private final List<Shown> materials = new ArrayList<>();
    private final List<CgQuadComponent> quads = new ArrayList<>();
    private final List<double[]> speakers = new ArrayList<>();
    private CgSoundAttenuation attenuation = new CgSoundAttenuation().inner(4).falloff(32);
    @Nullable
    private CgTexture bound;
    private long painted;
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
                drawing = CgRenderStage.PREPARE.register(ORDER, stage -> frame(stage.recording())).allScenes();
            }
        }
        return screen;
    }

    /**
     * Paints the picture on {@code quad} through the canvas, in place of whatever painted it, and makes it
     * {@link CgQuadComponent#solid solid}; its corners are the quad's {@code radii}. A quad shows one film at
     * a time, and keeps its last picture after {@link #close} until it is painted again or removed.
     */
    public CgMediaScreen show(CgQuadComponent quad) {
        quads.add(quad);
        quad.solid().paint(this::paint);
        return this;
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

    /** Somewhere its sound comes from, in the world's blocks. */
    public CgMediaScreen speaker(double x, double y, double z) {
        speakers.add(new double[] {x, y, z});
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
        quads.clear();
        clearSpeakers();
    }

    private static void frame(CgRecording into) {
        CgAudioEngine audio = CgAudioEngine.active(CgWorld.client());
        for (CgMediaScreen screen : OPEN) {
            screen.picture(into);
            if (audio != null) screen.hear(audio.listener());
        }
    }

    private void picture(CgRecording into) {
        CgTexture now = player.frame(into);
        if (now == null) return;
        long version = player.pictureVersion();
        if (now != bound) {
            bound = now;
            for (Shown shown : materials) shown.material.sampler(shown.sampler, 0, now);
        } else if (version == painted) {
            return;
        }
        painted = version;
        for (CgQuadComponent quad : quads) quad.repaint();
    }

    private void paint(CgCanvas canvas, int width, int height) {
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
