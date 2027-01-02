package com.crystalgraphics.world.placement.client;

import com.crystalgraphics.render.scene.component.CgCanvasPainter;
import com.crystalgraphics.render.scene.component.CgCanvasComponent;
import com.crystalgraphics.api.canvas.CgCanvas;
import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.vector.CgStrokeCap;
import com.crystalgraphics.net.CgRequest;
import com.crystalgraphics.render.scene.CgScene;
import com.crystalgraphics.render.scene.component.CgLineBatchComponent;
import com.crystalgraphics.render.scene.component.CgTextComponent;
import com.crystalgraphics.render.view.CgView;
import com.crystalgraphics.world.placement.CgPlacement;
import com.crystalgraphics.world.placement.CgVerdict;
import com.crystalgraphics.world.placement.server.CgPlacedRequests;
import com.crystalgraphics.world.placement.session.CgPlacementSession;
import com.crystalgraphics.world.placement.solve.CgSolution;
import org.joml.Quaternionf;
import org.joml.Vector3d;

import java.util.Objects;

import javax.annotation.Nullable;

/**
 * What a hold looks like in the world: the preview where it would go, a frame round it in the colour of whether it may,
 * guide lines along what it snapped to, and its size or the reason in words above it. A refusal is also crossed
 * through, for eyes that do not tell the colours apart.
 *
 * <pre>{@code
 * CgPlacementGhost ghost = new CgPlacementGhost(CgScene.client(), (canvas, w, h) -> drawMyScreen(canvas, w, h), font);
 * // each frame, after session.update
 * ghost.show(session, eyeX, eyeY, eyeZ);
 * ghost.corners(10f / 1000f);        // frame a window's rounded corners: the radius as a share of its width
 * // when the session ends
 * ghost.remove();
 * }</pre>
 */
public final class CgPlacementGhost {

    private static final int MAY = 0xFF4DA3FF, MAY_NOT = 0xFFFF5A5A, GUIDE = 0x90FFFFFF;
    /* How solid the preview is, and how solid once it is big enough in the view to be in the way */
    private static final float SOLID = 0.85f, THIN = 0.35f;
    /* Width over distance past which it is in the way: about three quarters of a 70 degree view */
    private static final double IN_THE_WAY = 1.05;
    /* How far in front of the preview the lines run, or they share its depth and vanish */
    private static final double PROUD = 0.015;
    /* The frame's width in screen pixels, and of the faint ring each side: a pixel's blend alone steps on a shallow slope */
    private static final float BORDER = 3, HALO = 1.5f, REACH = BORDER + HALO;

    private final CgCanvasComponent picture, frame;
    private final CgLineBatchComponent guides;
    private float corners;
    /* What the frame is painted with */
    private int colour = MAY;
    private float frameWidth, frameHeight, framePixels;
    @Nullable
    private final CgTextComponent label;
    private final Quaternionf turn = new Quaternionf();
    private final Vector3d a = new Vector3d(), b = new Vector3d();
    private final Vector3d out = new Vector3d();
    private String said = "";
    private float solid = SOLID;

    public CgPlacementGhost(CgScene scene, CgCanvasPainter preview, @Nullable CgFont font) {
        Objects.requireNonNull(preview, "preview");
        picture = scene.canvas((canvas, width, height) -> {
            canvas.save();
            canvas.opacity(solid);
            preview.paint(canvas, width, height);
            canvas.restore();
        }).size(1, 1).spawn();
        // Over everything: what is held shows its whole extent, behind a pillar or another screen too
        frame = scene.canvas(this::paintFrame).foreground(true).afterPost(true).size(1, 1).spawn();
        guides = CgLineBatchComponent.of(scene).thickness(1.5f).spawn();
        label = font == null ? null : scene.text("").font(font).turned(true).spawn();
    }

    /** The held thing's corner radius as a share of its width, 0 for square: its frame follows it. */
    public CgPlacementGhost corners(float ofWidth) {
        corners = Math.max(0, ofWidth);
        frame.repaint();
        return this;
    }

    /** Shows the hold as seen from the eye at {@code (x, y, z)}: nearly solid, thinner once it would fill the view. */
    public void show(CgPlacementSession session, double x, double y, double z) {
        CgPlacement at = session.shown();
        CgSolution solution = session.solution();
        if (at == null || solution == null) return;
        picture.size(at.width(), at.height());
        picture.at(at.x(), at.y(), at.z()).rotation(at.rotation(turn));
        double away = Math.sqrt((at.x() - x) * (at.x() - x) + (at.y() - y) * (at.y() - y) + (at.z() - z) * (at.z() - z));
        float wanted = Math.max(at.width(), at.height() * 16 / 9) > away * IN_THE_WAY ? THIN : SOLID;
        if (wanted != solid) {
            solid = wanted;
            picture.repaint();
        }
        at.normal(out).mul(PROUD);

        String refusal = session.refusal();
        frame(at, away, solution.ok() && refusal == null ? MAY : MAY_NOT);

        guides.clear();
        if (!Double.isNaN(solution.snapU())) {
            edge(guides, at, -0.5, -1, -0.5, 1, GUIDE);
            edge(guides, at, 0.5, -1, 0.5, 1, GUIDE);
        }
        if (!Double.isNaN(solution.snapV())) {
            edge(guides, at, -0.8, -0.5, 0.8, -0.5, GUIDE);
            edge(guides, at, -0.8, 0.5, 0.8, 0.5, GUIDE);
        }

        if (label == null) return;
        String words = refusal != null ? refused(refusal)
                : solution.ok() ? String.format("%.1f x %.1f%s", at.width(), at.height(),
                        session.following() ? ", follows you" : "")
                : reason(solution.verdict());
        if (!words.equals(said)) label.text(said = words);
        float tall = Math.max(0.16f, Math.min(0.5f, at.height() / 12));
        at.point(0, 0.5, a);
        label.height(tall);
        label.at(a.x, a.y + tall, a.z).rotation(turn);
    }

    /* A painting pixel about a screen pixel, in steps so that walking does not repaint it every frame */
    private void frame(CgPlacement at, double away, int now) {
        CgView view = CgView.main();
        double screen = Math.abs(view.camera().projection().m11()) * Math.max(1, view.outputHeight()) * 0.5;
        float pixels = (float) Math.pow(2, Math.round(Math.log(screen / Math.max(0.5, away)) / Math.log(2) * 4) / 4.0);
        float width = at.width() + 2 * REACH / pixels, height = at.height() + 2 * REACH / pixels;
        if (width != frameWidth || height != frameHeight || pixels != framePixels) {
            frame.pixelsPerBlock(framePixels = pixels).size(frameWidth = width, frameHeight = height);
        }
        if (now != colour) {
            colour = now;
            frame.repaint();
        }
        frame.at(at.x(), at.y(), at.z()).rotation(turn);
    }

    private void paintFrame(CgCanvas canvas, float width, float height) {
        float inner = width - 2 * REACH;
        float radius = corners > 0 ? corners * inner + BORDER : 0;
        canvas.box(0, 0, width, height).fill(0).radius(radius > 0 ? radius + HALO : 0)
                .border(BORDER + 2 * HALO, colour & 0x00FFFFFF | 0x50000000).draw();
        canvas.box(HALO, HALO, width - 2 * HALO, height - 2 * HALO).fill(0).radius(radius)
                .border(BORDER, colour).draw();
        if (colour != MAY_NOT) return;
        canvas.spline().line(REACH, REACH, width - REACH, height - REACH)
                .width(BORDER).color(colour).cap(CgStrokeCap.ROUND).draw();
        canvas.spline().line(REACH, height - REACH, width - REACH, REACH)
                .width(BORDER).color(colour).cap(CgStrokeCap.ROUND).draw();
    }

    private void edge(CgLineBatchComponent into, CgPlacement at, double u0, double v0, double u1, double v1, int argb) {
        at.point(u0, v0, a).add(out);
        at.point(u1, v1, b).add(out);
        into.line(a.x, a.y, a.z, b.x, b.y, b.z, argb);
    }

    private static String reason(CgVerdict verdict) {
        return switch (verdict) {
            case OK -> "";
            case BLOCKED -> "Blocked";
            case TOO_FAR -> "Too far";
            case BAD_SIZE -> "Wrong size";
            case UNSUPPORTED -> "Not here";
            case FORBIDDEN -> "Not allowed";
        };
    }

    /** Paints the preview again: for one that moves. */
    public void repaint() {
        picture.repaint();
    }

    private static String refused(String code) {
        return switch (code) {
            case CgPlacedRequests.PERMISSION -> "You may not place screens here";
            case CgPlacedRequests.LIMIT -> "You have too many already";
            case CgPlacedRequests.BUSY -> "Too fast: try again";
            case CgPlacedRequests.REFUSED -> "The server will not have it there";
            case CgRequest.UNSUPPORTED -> "This server cannot do that";
            default -> "Refused: " + code;
        };
    }

    public void remove() {
        picture.remove();
        frame.remove();
        guides.remove();
        if (label != null) label.remove();
    }
}
