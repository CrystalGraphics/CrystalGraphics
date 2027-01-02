package com.crystalgraphics.media.party;

import com.crystalgraphics.api.canvas.CgCanvas;
import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.font.CgGenericFamily;
import com.crystalgraphics.api.font.CgSystemFontFace;
import com.crystalgraphics.api.font.CgSystemFonts;
import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.api.vector.CgCornerRadii;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.media.CgMediaPlayer;
import com.crystalgraphics.media.CgMediaResolvers;
import com.crystalgraphics.media.CgMediaScreen;
import com.crystalgraphics.media.CgScreenPictures;
import com.crystalgraphics.media.CgMediaTrust;
import com.crystalgraphics.media.image.CgImage;
import com.crystalgraphics.media.image.CgImages;
import com.crystalgraphics.net.object.CgNetObject;
import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.render.scene.CgScene;
import com.crystalgraphics.render.scene.component.CgCanvasComponent;
import com.crystalgraphics.render.scene.component.CgQuadComponent;
import com.crystalgraphics.render.scene.component.CgTextComponent;
import com.crystalgraphics.render.view.CgView;
import com.crystalgraphics.settings.CgGraphicsSettings;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;

/*
 * Draws the screens parties describe, on the client: the nearest few hold a player, the rest hold nothing. A screen
 * with no video to show says why on its face.
 */
final class CgPartyScreens {

    static final String LIT = "assets/crystalgraphics/shaders/media/screen_lit.shader";

    private static final class Shown {
        final List<CgScreenSpec> specs;
        /* Those that give their own light, painted by the canvas; the rest are lit, and take the film as a texture */
        final List<CgCanvasComponent> glowing = new ArrayList<>();
        final List<CgQuadComponent> lit = new ArrayList<>();
        final List<CgTextComponent> labels = new ArrayList<>();
        final List<CgMaterialInstance> materials = new ArrayList<>();
        @Nullable
        CgMediaPlayer player;
        @Nullable
        CgMediaScreen film;
        String said = "";
        /* What an unstarted video shows in the film's place, and how much of it had arrived when last painted */
        @Nullable
        CgImage poster;
        /* What the poster was asked for as, and whether the smaller picture stands in for it */
        String art = "";
        boolean smaller;
        int posterVersion;
        boolean rolling;

        Shown(CgPartyView view, List<CgScreenSpec> specs) {
            this.specs = specs;
            CgNetObject at = view.object();
            CgScene scene = CgScene.client();
            for (CgScreenSpec spec : specs) {
                double x = at.x() + spec.x(), y = at.y() + spec.y(), z = at.z() + spec.z();
                float turn = (float) Math.toRadians(spec.yaw());
                float tip = (float) Math.toRadians(spec.pitch());
                Quaternionf facing = new Quaternionf().rotationY(turn).rotateX(-tip);
                if (spec.worldLit()) {
                    CgMaterialInstance material = CgMaterial.load(LIT).instance();
                    materials.add(material);
                    lit.add(scene.quad(spec.width(), spec.height(), material).at(x, y, z).rotation(facing).spawn());
                } else {
                    // In painting pixels, 100 a block
                    float corner = spec.height() * 0.03f * 100f;
                    glowing.add(scene.canvas((canvas, width, height) -> paint(canvas, width, height, corner))
                            .size(spec.width(), spec.height()).solid(corner).at(x, y, z).rotation(facing).spawn());
                }
                CgFont face = font();
                if (face == null) continue;
                // Just in front, or the two fight for the same depth
                labels.add(scene.text("").font(face).height(spec.height() / 14).turned(true)
                        .at(x + Math.sin(turn) * Math.cos(tip) * 0.02, y + Math.sin(tip) * 0.02,
                                z + Math.cos(turn) * Math.cos(tip) * 0.02)
                        .rotation(facing).spawn());
            }
        }

        /* The screen's picture and sound follow whatever player the view holds now */
        void follow(CgPartyView view) {
            CgMediaPlayer now = view.media();
            if (now == player) {
                if (!rolling) face(view);
                return;
            }
            rolling = false;
            if (film != null) film.close();
            film = null;
            player = now;
            if (now == null) {
                still();
                repaint();
                return;
            }
            film = CgMediaScreen.of(now);
            CgMediaScreen.Picture drawn = CgPlatform.get(CgScreenPictures.SERVICE).open(now);
            if (drawn != null) film.picture(drawn);
            for (CgMaterialInstance material : materials) film.show(material, "_MainTex");
            CgNetObject at = view.object();
            for (CgScreenSpec spec : specs) {
                double x = at.x() + spec.x(), y = at.y() + spec.y(), z = at.z() + spec.z();
                if (spec.speakers().isEmpty()) film.speaker(x, y, z);
                for (CgScreenSpec.Speaker speaker : spec.speakers()) {
                    film.speaker(x + speaker.x(), y + speaker.y(), z + speaker.z());
                }
            }
            face(view);
        }

        /* The poster until it is started, then the film for good. Lit screens show the film's first picture */
        private void face(CgPartyView view) {
            String wanted = !view.waiting() ? ""
                    : player != null ? player.poster()
                    // Nothing to wait for: a video's picture is known from its link while it is looked up
                    : view.status() == CgPartyView.Status.LOOKING ? CgMediaResolvers.poster(view.ref()) : "";
            if (wanted.isEmpty()) {
                if (player == null) return;
                rolling = true;
                still();
                for (CgCanvasComponent screen : glowing) film.show(screen);
                return;
            }
            if (!wanted.equals(art)) {
                still();
                art = wanted;
                poster = CgImages.of(wanted);
                posterVersion = -1;
            } else if (poster.error() != null && !smaller && wanted.endsWith("/maxresdefault.jpg")) {
                poster.release();
                poster = CgImages.of(wanted.replace("/maxresdefault.jpg", "/hqdefault.jpg"));
                smaller = true;
                posterVersion = -1;
            }
            if (posterVersion == poster.version()) return;
            posterVersion = poster.version();
            repaint();
        }

        private void repaint() {
            for (CgCanvasComponent screen : glowing) screen.repaint();
        }

        /* The film once it rolls, its poster before, black with neither */
        private void paint(CgCanvas canvas, float width, float height, float corner) {
            canvas.save();
            canvas.clip(0, 0, width, height, CgCornerRadii.of(corner));
            if (rolling && film != null) film.painter().paint(canvas, width, height);
            else if (poster != null) cover(canvas, poster, width, height);
            else blank(canvas, width, height);
            canvas.restore();
        }

        private void still() {
            if (poster != null) poster.release();
            poster = null;
            art = "";
            smaller = false;
        }

        void say(String words) {
            if (words.equals(said)) return;
            said = words;
            for (CgTextComponent label : labels) label.text(words);
        }

        void remove() {
            still();
            if (film != null) film.close();
            for (CgCanvasComponent screen : glowing) screen.remove();
            for (CgQuadComponent quad : lit) quad.remove();
            for (CgTextComponent label : labels) label.remove();
            for (CgMaterialInstance material : materials) material.delete();
        }
    }

    /* Over black, filling the screen and cut where its shape differs */
    private static void cover(CgCanvas canvas, CgImage picture, float width, float height) {
        blank(canvas, width, height);
        if (!picture.ready() || picture.width() <= 0 || picture.height() <= 0) return;
        float scale = Math.max(width / picture.width(), height / picture.height());
        float w = picture.width() * scale, h = picture.height() * scale;
        canvas.image(picture, (width - w) / 2, (height - h) / 2, w, h);
    }

    /* A screen with no film: black */
    private static void blank(CgCanvas canvas, float width, float height) {
        canvas.box(0, 0, width, height).fill(0xFF000000).draw();
    }

    private static final Map<CgPartyView, Shown> SHOWN = new HashMap<>();
    @Nullable
    private static CgFont font;

    /* The installed sans-serif, or null on a machine with none: the screens then say nothing */
    @Nullable
    private static CgFont font() {
        if (font == null) {
            CgSystemFonts fonts = CgSystemFonts.get();
            CgSystemFontFace face = fonts.generic(CgGenericFamily.SANS_SERIF, CgFontStyle.REGULAR);
            if (face != null) font = fonts.load(face, CgFontStyle.REGULAR, 48);
        }
        return font;
    }

    private CgPartyScreens() {
    }

    /* Client thread, each tick */
    static void tick() {
        List<CgPartyView> views = CgWatchParties.views();
        if (!SHOWN.isEmpty()) {
            SHOWN.entrySet().removeIf(entry -> {
                if (views.contains(entry.getKey())) return false;
                entry.getValue().remove();
                return true;
            });
        }
        if (views.isEmpty()) return;
        CgCamera camera = CgView.main().camera();
        views.removeIf(view -> view.screens().isEmpty());
        views.sort(Comparator.comparingDouble(view -> distance(view, camera)));
        int most = (int) CgGraphicsSettings.MEDIA_SCREENS.get(), open = 0;
        for (CgPartyView view : views) {
            boolean shows = !view.hidden() && open < most;
            if (shows) open++;
            view.dormant(!shows);
            Shown shown = SHOWN.get(view);
            if (shown != null && (!shows || !shown.specs.equals(view.screens()))) {
                shown.remove();
                SHOWN.remove(view);
                shown = null;
            }
            if (!shows) continue;
            if (shown == null) SHOWN.put(view, shown = new Shown(view, view.screens()));
            shown.follow(view);
            shown.say(words(view));
        }
    }

    /* The nearest screen still waiting to be agreed to, answered */
    static boolean answer(boolean allow, CgMediaTrust.Scope scope) {
        CgPartyView nearest = nearest(CgPartyView.Status.ASKING);
        if (nearest == null) return false;
        nearest.answer(allow, scope);
        return true;
    }

    @Nullable
    static CgPartyView nearest(@Nullable CgPartyView.Status status) {
        CgCamera camera = CgView.main().camera();
        CgPartyView best = null;
        double near = Double.MAX_VALUE;
        for (CgPartyView view : CgWatchParties.views()) {
            if (status != null && view.status() != status) continue;
            double away = distance(view, camera);
            if (best == null || away < near) {
                best = view;
                near = away;
            }
        }
        return best;
    }

    private static double distance(CgPartyView view, CgCamera from) {
        CgNetObject at = view.object();
        double best = Double.MAX_VALUE;
        for (CgScreenSpec spec : view.screens()) {
            double dx = at.x() + spec.x() - from.x(), dy = at.y() + spec.y() - from.y(), dz = at.z() + spec.z() - from.z();
            best = Math.min(best, dx * dx + dy * dy + dz * dz);
        }
        if (view.screens().isEmpty()) {
            double dx = at.x() - from.x(), dy = at.y() - from.y(), dz = at.z() - from.z();
            best = dx * dx + dy * dy + dz * dz;
        }
        return best;
    }

    private static String words(CgPartyView view) {
        return switch (view.status()) {
            case IDLE -> "";
            case ASKING -> "Load video from " + view.host() + "?\nPress the Allow Video key, or type /cgmediac allow";
            case REFUSED -> "Not loading from " + view.host() + "\nType /cgmediac allow to change your mind";
            case LOOKING -> view.waiting() && !CgMediaResolvers.poster(view.ref()).isEmpty() ? "" : "Finding the video...";
            case FAILED -> view.message();
            case OPEN -> {
                CgMediaPlayer media = view.media();
                // Its picture is up, and nothing is loading it that a viewer waits for
                if (media != null && view.waiting() && !media.poster().isEmpty()) yield "";
                yield media != null && media.readyState().ordinal() < CgMediaPlayer.ReadyState.HAVE_CURRENT_DATA.ordinal()
                        ? "Loading..." : "";
            }
        };
    }
}
