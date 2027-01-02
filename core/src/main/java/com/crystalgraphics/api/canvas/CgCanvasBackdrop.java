package com.crystalgraphics.api.canvas;

import com.crystalgraphics.api.paint.effect.CgFilter;
import com.crystalgraphics.api.material.CgMaterialInterface;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.annotation.Nullable;

import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.api.paint.effect.CgBackdropFilter;
import com.crystalgraphics.api.vector.CgCornerRadii;
import com.crystalgraphics.compute.ops.CgGpuOps;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.render.ui.CgCanvasTables;
import com.crystalgraphics.render.ui.backdrop.CgBackdrop;
import com.crystalgraphics.render.ui.element.CgUiElements;
import com.crystalgraphics.render.ui.property.CgSpatialTree;

/**
 * A canvas's glass panes: what is drawn under a pane captured (the target, then each open layer over it), blurred,
 * and drawn through the glass material as one element, its corners the box's. One capture serves every pane after it
 * while nothing is painted over what a pane samples and no layer opened, so a settled UI captures once a turn. A pane
 * {@link CgBackdropFilter#through} reads instead what the last pane containing it read. A canvas that has drawn one
 * takes each new capture into textures of its own, so an earlier pane's outlasts it.
 *
 * <p>A pane whose filter holds materials is filtered to a picture first. One material with nothing after it then draws
 * the pane from that picture; any other chain runs picture to picture, each material over the whole captured region,
 * and the glass draws what came out.</p>
 *
 * <p>In a kept layer, or one with a filter, a pane filters that layer's picture instead, CSS's backdrop root, captured
 * for it alone: only what it reads, so a kept layer's walk that changed nothing it reads skips its capture and blur
 * ({@link CgKeptLayer}).</p>
 */
final class CgCanvasBackdrop {

    private final CgCanvas canvas;
    /** The canvas's panes this turn, reused turn to turn: one each, since each holds its backdrop's values. */
    private final List<CgCanvasGlass> panes = new ArrayList<>();
    private int panesUsed;
    @Nullable private CgBackdrop backdrop;
    /** The captures, the first alone until a pane reads through; how often each was taken, and which is current. */
    private final List<CgBackdrop> captures = new ArrayList<>();
    private int[] taken = new int[1];
    private int current;
    private boolean throughSeen;
    /** This turn's panes that are not through, in order: each one's rect, the capture it read and that one's count. */
    private float[] rects = new float[32];
    private int[] read = new int[16];
    private int under;
    /** The same for panes in a kept or filtered layer, each with the copy it took of that layer's picture. */
    private final List<Copy> copies = new ArrayList<>();
    private int copied;

    private static final class Copy {
        float x0, y0, x1, y1;
        CgGraphTexture of, sharp;
        int px, py, cx, cy, w, h;
    }
    /**
     * What the target is composited over when it is shown, for glass to capture under it: the host's frame under a
     * recorder's picture. Null where the target is what is behind, as a stage's own target is.
     */
    @Nullable private CgGraphTexture behind;
    /**
     * The retake rule: whether a capture serves; what was painted since it, in the root's device pixels, top-down; the
     * layers opened when it was taken; the panes' union this turn and last, which seeds the next capture.
     */
    boolean captured;
    private float paintedX0, paintedY0, paintedX1, paintedY1;
    private int capturedOpens;
    private int wantX0, wantY0, wantX1, wantY1, lastX0, lastY0, lastX1, lastY1;

    CgCanvasBackdrop(CgCanvas canvas) {
        this.canvas = canvas;
    }

    /** A new turn: nothing captured, nothing behind; last turn's panes seed the first capture. */
    void beginTurn() {
        behind = null;
        captured = false;
        lastX0 = wantX0;
        lastY0 = wantY0;
        lastX1 = wantX1;
        lastY1 = wantY1;
        wantX0 = wantY0 = Integer.MAX_VALUE;
        wantX1 = wantY1 = Integer.MIN_VALUE;
        panesUsed = 0;
        current = 0;
        under = 0;
        copied = 0;
        backdrop = captures.isEmpty() ? null : captures.get(0);
    }

    /** Sets what is behind the target for this turn: a recorder's picture over the host's frame. */
    void behind(@Nullable CgGraphTexture host) {
        behind = host;
    }

    /** {@code box}'s pane, its look the box's backdrop filter. */
    void pane(CgCanvasBox box) {
        CgCanvas cv = canvas;
        CgBackdropFilter f = box.backdrop;
        List<CgBackdropFilter.Stage> stages = f.stages();
        CgBackdropFilter first = stages.isEmpty() ? f : stages.get(0).look();
        // One material with nothing after it draws straight onto the target; any other chain goes by pictures
        boolean chained = !stages.isEmpty();
        CgMaterialInterface material = null;
        // A material's picture may move with time
        if (chained) cv.live();
        if (stages.size() == 1 && stages.get(0).material().kind() == CgFilter.Kind.MATERIAL && isBare(f.pane())) {
            chained = false;
            material = cv.layers.drawing(stages.get(0).material());
            // Left out, a filter of nothing else shows what is there already
            if (material == null && first.filter().isNone()) return;
        }
        CgCanvasGlass glass = glass(box, first);
        // The quad in the root's device pixels, bottom-left as the capture counts them
        float a = cv.a, b = cv.b, c = cv.c, d = cv.d;
        float ox = a * box.x + c * box.y + cv.tx, oy = b * box.x + d * box.y + cv.ty;
        float rx = a * box.w, ry = b * box.w, ux = c * box.h, uy = d * box.h;
        // A layer's node is its outer base's, untransformed: the base's recorded place is the root's offset either way
        float shiftX = 0f, shiftY = 0f;
        if (cv.base != 0) {
            float[] o = cv.recordedOrigin(cv.base);
            shiftX = o[0];
            shiftY = o[1];
        }
        float px0 = ox + Math.min(0f, rx) + Math.min(0f, ux) + shiftX, px1 = ox + Math.max(0f, rx) + Math.max(0f, ux) + shiftX;
        float py0 = oy + Math.min(0f, ry) + Math.min(0f, uy) + shiftY, py1 = oy + Math.max(0f, ry) + Math.max(0f, uy) + shiftY;
        float local = Math.max(1e-6f, Math.max(box.w, box.h));
        float pixels = Math.max(px1 - px0, py1 - py0);
        // Three sigma of each blur reach in, and the lens's and the materials' reach out, theirs in the box's units
        float blurs = f.pane().blur(), reads = f.pane().lensReach();
        for (int i = 0; i < stages.size(); i++) {
            blurs += stages.get(i).look().blur();
            reads += stages.get(i).material().reach();
        }
        float pad = 3f * blurs + reads * pixels / local + 4f;
        int root = cv.layers.backdropRoot();
        if (root >= 0) {
            rootedPane(box, glass, material, chained, root, shiftX, shiftY, px0, py0, px1, py1, pad);
            return;
        }
        int w = Math.max(1, Math.round(cv.camera.width())), h = Math.max(1, Math.round(cv.camera.height()));
        // On a plane the pane is where it shows on screen, which is where the glass samples
        if (cv.onPlane()) {
            if (chained || material != null || cv.layers.count > 0) throw new CgNotOnPlane("this backdrop filter");
            w = cv.target.getWidth();
            h = cv.target.getHeight();
            float[] at = new float[2];
            float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
            for (int i = 0; i < 4; i++) {
                float sx = ox + ((i & 1) == 0 ? 0f : rx) + ((i & 2) == 0 ? 0f : ux);
                float sy = oy + ((i & 1) == 0 ? 0f : ry) + ((i & 2) == 0 ? 0f : uy);
                if (!cv.onScreen(sx, sy, w, h, at)) {
                    x0 = y0 = 0f;
                    x1 = w;
                    y1 = h;
                    break;
                }
                x0 = Math.min(x0, at[0]);
                y0 = Math.min(y0, at[1]);
                x1 = Math.max(x1, at[0]);
                y1 = Math.max(y1, at[1]);
            }
            px0 = x0;
            py0 = y0;
            px1 = x1;
            py1 = y1;
            shiftX = shiftY = 0f;
            pad = 3f * blurs + reads * Math.max(px1 - px0, py1 - py0) / local + 4f;
        }
        int cx0 = Math.max(0, (int) Math.floor(px0 - pad)), cx1 = Math.min(w, (int) Math.ceil(px1 + pad));
        int cy0 = Math.max(0, (int) Math.floor(h - py1 - pad)), cy1 = Math.min(h, (int) Math.ceil(h - py0 + pad));
        if (cx1 <= cx0 || cy1 <= cy0) return;
        cv.recorder.end();
        // Top-down, as what was painted is counted
        int ty0 = h - cy1, ty1 = h - cy0;
        CgCanvasLayers layers = cv.layers;
        CgBackdrop source = null;
        if (f.through()) {
            throughSeen = true;
            source = readUnder(px0, py0, px1, py1);
        }
        if (source == null) {
            boolean holds = captured && capturedOpens == layers.opens && cx0 >= backdrop.x0() && cy0 >= backdrop.y0()
                    && cx1 <= backdrop.x1() && cy1 <= backdrop.y1()
                    && !(paintedX1 > cx0 && paintedX0 < cx1 && paintedY1 > ty0 && paintedY0 < ty1);
            if (!holds) {
                // Taken over last turn's panes as well, so the panes after this one find it whole
                int kx0 = cx0, ky0 = ty0, kx1 = cx1, ky1 = ty1;
                if (!captured && lastX1 > lastX0) {
                    kx0 = Math.max(0, Math.min(kx0, lastX0));
                    ky0 = Math.max(0, Math.min(ky0, lastY0));
                    kx1 = Math.min(w, Math.max(kx1, lastX1));
                    ky1 = Math.min(h, Math.max(ky1, lastY1));
                }
                next();
                CgGraphTexture capture = backdrop.capture(cv.recording, behind != null ? behind : cv.target, w, h,
                        CgBackdrop.formatOf(cv.target), kx0, h - ky1, kx1, h - ky0);
                if (behind != null || layers.count > 0) layers.drawOver(capture, behind != null, w, h);
                captured = true;
                capturedOpens = layers.opens;
                paintedX0 = paintedY0 = Float.MAX_VALUE;
                paintedX1 = paintedY1 = -Float.MAX_VALUE;
            }
            source = backdrop;
            if (!f.through()) remember(px0, py0, px1, py1);
        }
        wantX0 = Math.min(wantX0, cx0);
        wantY0 = Math.min(wantY0, ty0);
        wantX1 = Math.max(wantX1, cx1);
        wantY1 = Math.max(wantY1, ty1);
        source.blur(cv.recording, f.blur());
        // Into the innermost layer: where its picture's (0, 0) is in the capture's bottom-left texels
        float offsetX = 0f, offsetY = 0f;
        if (layers.count > 0) {
            CgCanvasLayer top = layers.top();
            if (!top.opened) layers.place(top);
            offsetX = top.ownerX + top.x0;
            offsetY = h - (top.ownerY + top.y0 + top.h);
        }
        if (material == null && !chained) {
            glass.backdrop(source.blurred(), source.sharp(), source.gridWidth(), source.gridHeight(), offsetX, offsetY, source.x0(), source.y0(),
                    source.x1(), source.y1()).apply();
            cv.pass();
            draw(box, glass.instance(), false);
            return;
        }
        // A chain's blurs work in blocks of 4 from the picture's corner
        int pw = chained ? cx1 - cx0 + 3 & ~3 : cx1 - cx0, ph = chained ? cy1 - cy0 + 3 & ~3 : cy1 - cy0;
        CgGraphTexture picture = filtered(box, first, cx0, cy0, pw, ph, source.blurred(), source.sharp(), source.gridWidth(),
                source.gridHeight(), source.x0(), source.y0(), source.x1(), source.y1(), null);
        if (!chained) {
            cv.pass();
            through(box, material, picture, offsetX - cx0, offsetY - cy0);
            return;
        }
        picture = chain(box, stages, picture, cv.tx + shiftX - cx0, cv.ty + shiftY - (h - cy0 - ph));
        CgBackdropFilter last = f.pane();
        CgCanvasGlass over = isBare(last) ? null : over(box, last, picture, offsetX - cx0, offsetY - cy0);
        cv.pass();
        if (over == null) through(box, CgUiMaterials.element(), picture, offsetX - cx0, offsetY - cy0);
        else draw(box, over.apply().instance(), false);
    }

    /** Makes {@link #backdrop} the capture to take into: a new one where a pane may still read the last. */
    private void next() {
        if (captured && throughSeen) current++;
        while (captures.size() <= current) captures.add(new CgBackdrop("canvas.backdrop." + captures.size()));
        if (taken.length <= current) taken = Arrays.copyOf(taken, current + 4);
        backdrop = captures.get(current);
        taken[current]++;
    }

    private void remember(float x0, float y0, float x1, float y1) {
        if (under == read.length / 2) {
            rects = Arrays.copyOf(rects, rects.length * 2);
            read = Arrays.copyOf(read, read.length * 2);
        }
        rects[under * 4] = x0;
        rects[under * 4 + 1] = y0;
        rects[under * 4 + 2] = x1;
        rects[under * 4 + 3] = y1;
        read[under * 2] = current;
        read[under * 2 + 1] = taken[current];
        under++;
    }

    /** What the last pane containing the rect read, or null where none does. */
    @Nullable
    private CgBackdrop readUnder(float x0, float y0, float x1, float y1) {
        for (int i = under - 1; i >= 0; i--) {
            int r = i * 4;
            if (x0 < rects[r] - 0.5f || y0 < rects[r + 1] - 0.5f || x1 > rects[r + 2] + 0.5f
                    || y1 > rects[r + 3] + 0.5f) continue;
            if (taken[read[i * 2]] == read[i * 2 + 1]) return captures.get(read[i * 2]);
            // Taken over before this canvas knew to keep it: the next turn does
            canvas.live();
            return null;
        }
        return null;
    }

    private void keepCopy(CgGraphTexture of, CgGraphTexture sharp, float x0, float y0, float x1, float y1, int px,
                          int py, int cx, int cy, int w, int h) {
        if (copied == copies.size()) copies.add(new Copy());
        Copy c = copies.get(copied++);
        c.of = of;
        c.sharp = sharp;
        c.x0 = x0;
        c.y0 = y0;
        c.x1 = x1;
        c.y1 = y1;
        c.px = px;
        c.py = py;
        c.cx = cx;
        c.cy = cy;
        c.w = w;
        c.h = h;
    }

    /** The copy the last pane of picture {@code of} containing the rect took, or null where none does. */
    @Nullable
    private Copy copyUnder(CgGraphTexture of, float x0, float y0, float x1, float y1) {
        for (int i = copied - 1; i >= 0; i--) {
            Copy c = copies.get(i);
            if (c.of == of && x0 >= c.x0 - 0.5f && y0 >= c.y0 - 0.5f && x1 <= c.x1 + 0.5f && y1 <= c.y1 + 0.5f) {
                return c;
            }
        }
        return null;
    }

    /** Whether a pane after a chain's materials would change nothing. */
    private static boolean isBare(CgBackdropFilter pane) {
        return pane.filter().isNone() && pane.lens().equals(CgBackdropFilter.Lens.NONE);
    }

    /** A pane's glass for this turn, its look {@code look} over {@code box}'s shape. */
    private CgCanvasGlass glass(CgCanvasBox box, CgBackdropFilter look) {
        CgCanvasGlass glass = glass();
        glass.look(look).size(box.w, box.h);
        CgCornerRadii fit = box.radii == null ? null : box.radii.fitted(box.w, box.h);
        if (fit == null) return glass.radii(0f);
        if (fit.cuts() != 0) throw new IllegalStateException("glass has no cut corners: clip a square pane to them");
        return glass.radii(fit.topLeftX(), fit.topLeftY(), fit.topRightX(), fit.topRightY(), fit.bottomRightX(),
                fit.bottomRightY(), fit.bottomLeftX(), fit.bottomLeftY());
    }

    /**
     * {@code picture}, the filtered backdrop around the pane, through each stage's material and the steps between;
     * {@code (tx, ty)} is the canvas's origin in the picture's pixels, y down.
     */
    private CgGraphTexture chain(CgCanvasBox box, List<CgBackdropFilter.Stage> stages, CgGraphTexture picture, float tx,
                                 float ty) {
        CgCanvas cv = canvas;
        float a = cv.a, b = cv.b, c = cv.c, d = cv.d, det = a * d - b * c;
        if (Math.abs(det) < 1e-9f) return picture;
        int node = CgCanvasTables.of(cv.recording).spatial().add(0, a, b, c, d, tx, ty, false);
        // The picture's corners in the box's units: the quad that covers it
        float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
        for (int corner = 0; corner < 4; corner++) {
            float px = ((corner & 1) == 0 ? 0f : picture.getWidth()) - tx;
            float py = ((corner & 2) == 0 ? 0f : picture.getHeight()) - ty;
            float u = (d * px - c * py) / det, v = (a * py - b * px) / det;
            x0 = Math.min(x0, u);
            y0 = Math.min(y0, v);
            x1 = Math.max(x1, u);
            y1 = Math.max(y1, v);
        }
        float[] quad = {x0, y0, x1, y1};
        for (int i = 0; i < stages.size(); i++) {
            picture = material(box, stages.get(i).material(), picture, node, quad);
            if (i + 1 == stages.size()) break;
            CgBackdropFilter between = stages.get(i + 1).look();
            if (between.filter().isNone()) continue;
            int w = picture.getWidth(), h = picture.getHeight();
            CgGraphTexture blurred = CgBackdrop.blurred(cv.recording, picture, 0, 0, w, h, between.blur());
            picture = filtered(box, between, 0, 0, w, h, blurred, picture, w, h, 0, 0, w, h, null);
        }
        return picture;
    }

    /** {@code picture} through a stage's material, or a mix of two sides' materials. */
    private CgGraphTexture material(CgCanvasBox box, CgFilter.Op op, CgGraphTexture picture, int node, float[] quad) {
        if (op.kind() == CgFilter.Kind.MIX) {
            CgGraphTexture from = picture, to = picture;
            for (CgFilter.Op step : op.from().ops()) from = material(box, step, from, node, quad);
            for (CgFilter.Op step : op.to().ops()) to = material(box, step, to, node, quad);
            return canvas.layers.faded(from, to, op.values()[0]);
        }
        CgMaterialInterface material = canvas.layers.drawing(op);
        if (material == null) return picture;
        return canvas.layers.drawnOver(material, picture, node, quad, new float[]{box.x, box.y, box.w, box.h},
                box.radii);
    }

    /** The glass of the pane after a chain, reading {@code picture} at the target's pixel plus {@code (dx, dy)}. */
    private CgCanvasGlass over(CgCanvasBox box, CgBackdropFilter last, CgGraphTexture picture, float dx, float dy) {
        int w = picture.getWidth(), h = picture.getHeight();
        CgGraphTexture blurred = CgBackdrop.blurred(canvas.recording, picture, 0, 0, w, h, last.blur());
        return glass(box, last).backdrop(blurred, picture, w, h, dx, dy, 0, 0, w, h);
    }

    /**
     * {@code box}'s pane over open layer {@code root}'s picture and the layers over it: where they hold nothing, a kept
     * layer not see-through shows the look's fallback, and any other only what the look adds. It reads
     * {@code (x0, y0)-(x1, y1)}, the root's device pixels, top-down.
     */
    private void rootedPane(CgCanvasBox box, CgCanvasGlass glass, @Nullable CgMaterialInterface material,
                            boolean chained, int root, float shiftX, float shiftY, float paneX0, float paneY0,
                            float paneX1, float paneY1, float pad) {
        CgCanvas cv = canvas;
        CgCanvasLayers layers = cv.layers;
        CgCanvasLayer l = layers.at(root);
        CgKeptLayer layer = l.kept == null ? null : l.kept.layer();
        cv.recorder.end();
        layers.readable(l);
        // What it reads, in the picture's texels, top-down; the picture is its texture's top-left
        float left = l.ownerX + l.x0, top = l.ownerY + l.y0;
        float x0 = paneX0 - pad, y0 = paneY0 - pad, x1 = paneX1 + pad, y1 = paneY1 + pad;
        int tx0 = Math.max(0, (int) Math.floor(x0 - left)), tx1 = Math.min(l.w, (int) Math.ceil(x1 - left));
        int ty0 = Math.max(0, (int) Math.floor(y0 - top)), ty1 = Math.min(l.h, (int) Math.ceil(y1 - top));
        if (tx1 <= tx0 || ty1 <= ty0) return;
        CgRecording rec = cv.recording;
        int from = rec.passCount();
        // Through the pane it lies on: that one's copy, taken before it was drawn. A material's pane takes its own
        Copy through = box.backdrop.through() && !chained && material == null
                ? copyUnder(l.texture, paneX0, paneY0, paneX1, paneY1) : null;
        int w = through != null ? through.w : tx1 - tx0, h = through != null ? through.h : ty1 - ty0;
        // Bottom-left; a corner in the capture that keeps the blur's blocks where the picture's are
        int px = through != null ? through.px : tx0, py = through != null ? through.py : l.texture.getHeight() - ty1;
        int cx = through != null ? through.cx : px & 3, cy = through != null ? through.cy : py & 3;
        CgGraphTexture sharp = through != null ? through.sharp : rec.scratch("canvas.backdrop.region",
                CgGpuOps.scratchSize(cx + w), CgGpuOps.scratchSize(cy + h), CgFormat.RGBA16_FLOAT);
        if (through == null) {
            rec.copy(l.texture, px, py, w, h, sharp, cx, cy, w, h, false);
            if (!box.backdrop.through()) keepCopy(l.texture, sharp, paneX0, paneY0, paneX1, paneY1, px, py, cx, cy, w, h);
        }
        CgCanvasLayer into = layers.top();
        // The target's bottom-left pixel in the capture's: the picture's own, or the innermost layer's place in it
        float offsetX = cx - px, offsetY = cy - py;
        if (into != l) {
            // Before it is placed: one just placed holds whatever its storage last held until its first pass clears it
            // The copy's own top, in the picture's texels: the pane's, or where the pane it reads through lies
            int copyLeft = px, copyTop = l.texture.getHeight() - py - h;
            if (through == null) {
                layers.drawOver(sharp, root + 1, cx - copyLeft - left, sharp.getHeight() - cy - h - copyTop - top);
            }
            if (!into.opened) layers.place(into);
            offsetX += into.ownerX + into.x0 - left;
            offsetY += l.texture.getHeight() - (into.ownerY + into.y0 + into.h - top);
        }
        CgGraphTexture blurred = CgBackdrop.blurred(rec, sharp, cx, cy, w, h, box.backdrop.blur());
        // In a layer over the picture its element is drawn whatever the damage, so what it samples is always made
        if (layer != null) layer.glass(tx0, ty0, tx1, ty1, from, into == l ? rec.passCount() : from);
        glass.backdrop(blurred, sharp, sharp.getWidth(), sharp.getHeight(), offsetX, offsetY, cx, cy, cx + w, cy + h);
        boolean seeThrough = layer == null || layer.seeThrough;
        boolean opaque = !seeThrough && (box.backdrop.fallback() >>> 24) == 0xFF;
        CgBackdropFilter first = box.backdrop.stages().isEmpty() ? box.backdrop : box.backdrop.stages().get(0).look();
        int pw = chained ? w + 3 & ~3 : w, ph = chained ? h + 3 & ~3 : h;
        CgGraphTexture picture = material == null && !chained ? null : filtered(box, first, cx, cy, pw, ph, blurred,
                sharp, sharp.getWidth(), sharp.getHeight(), cx, cy, cx + w, cy + h, seeThrough);
        CgCanvasGlass over = null;
        if (chained) {
            picture = chain(box, box.backdrop.stages(), picture, cv.tx + shiftX - left - tx0,
                    cv.ty + shiftY - (top + ty1 - ph));
            CgBackdropFilter last = box.backdrop.pane();
            if (!isBare(last)) glass = over = over(box, last, picture, offsetX - cx, offsetY - cy);
        }
        cv.pass();
        if (!opaque) draw(box, glass.erase(seeThrough, cv.opacity), true);
        if (picture == null || over != null) draw(box, glass.overPicture(seeThrough), false);
        else through(box, chained ? CgUiMaterials.element() : material, picture, offsetX - cx, offsetY - cy);
    }

    /**
     * The pane with no corners and no material, {@code (x, y, w, h)} of the backdrop's texels, bottom-left, drawn into
     * a picture of its own: what a material pane reads. {@code seeThrough} is null for a pane over the target.
     */
    private CgGraphTexture filtered(CgCanvasBox box, CgBackdropFilter look, int x, int y, int w, int h,
                                    CgGraphTexture blurred, CgGraphTexture sharp, int gridWidth, int gridHeight,
                                    int x0, int y0, int x1, int y1, @Nullable Boolean seeThrough) {
        CgCanvasGlass flat = glass();
        flat.look(look).size(w + 4f, h + 4f).radii(0f)
                .backdrop(blurred, sharp, gridWidth, gridHeight, x, y, x0, y0, x1, y1);
        CgMaterialInstance drawnBy = seeThrough == null ? flat.apply().instance() : flat.overPicture(seeThrough);
        return canvas.layers.drawnAlone(drawnBy, w, h);
    }

    /** The box drawn by the filter's material, reading {@code picture} at the target's pixel plus {@code (dx, dy)}. */
    private void through(CgCanvasBox box, CgMaterialInterface material, CgGraphTexture picture, float dx, float dy) {
        CgCanvas cv = canvas;
        float[] record = cv.clear();
        CgUiElements.fill(record, 0, CgUiElements.FILL_TEXTURE, 0xFFFFFFFF, 0f);
        CgUiElements.flag(record, 0, CgUiElements.FLAG_PREMULTIPLIED, true);
        CgUiElements.flag(record, 0, CgUiElements.FLAG_SCREEN_UV, true);
        CgUiElements.uv(record, 0, dx, dy, 1f / picture.getWidth(), 1f / picture.getHeight());
        int at = cv.spatial();
        float[] r = cv.rect(at, box.x, box.y, box.w, box.h, false, 0f);
        if (r == null) return;
        if (box.radii != null && !box.radii.isNone()) {
            float kx = cv.kx(at), ky = cv.ky(at);
            CgCornerRadii fit = box.radii.fitted(box.w, box.h);
            CgUiElements.radii(record, 0, fit, kx, ky);
        }
        cv.finish(at, 1f);
        cv.element(material, picture, null, at, r[0], r[1], r[2], r[3]);
    }

    /** The pane's element, drawn by {@code glass}; {@code whole} leaves the canvas's opacity to it. */
    private void draw(CgCanvasBox box, CgMaterialInstance glass, boolean whole) {
        CgCanvas cv = canvas;
        float[] record = cv.clear();
        CgUiElements.fill(record, 0, CgUiElements.FILL_COLOR, 0xFFFFFFFF, 0f);
        int at = cv.spatial();
        float[] r = cv.rect(at, box.x, box.y, box.w, box.h, false, 0f);
        if (r == null) return;
        cv.finish(at, 1f);
        if (whole) CgUiElements.opacity(record, 0, 1f, 1f);
        cv.element(glass, null, null, at, r[0], r[1], r[2], r[3]);
    }

    /** A pane's glass for this turn. */
    private CgCanvasGlass glass() {
        if (panesUsed == panes.size()) panes.add(new CgCanvasGlass());
        return panes.get(panesUsed++);
    }

    /** Counts a draw in node {@code at}'s space as painted over the capture: carried to the root, or everything. */
    void painted(int at, float x0, float y0, float x1, float y1) {
        CgSpatialTree tree = CgCanvasTables.of(canvas.recording).spatial();
        float ox = 0f, oy = 0f;
        for (int n = at; n != 0; n = tree.parent(n)) {
            if (tree.local(n, 0) != 1f || tree.local(n, 1) != 0f || tree.local(n, 2) != 0f || tree.local(n, 3) != 1f) {
                paintedX0 = paintedY0 = -Float.MAX_VALUE;
                paintedX1 = paintedY1 = Float.MAX_VALUE;
                return;
            }
            ox += tree.local(n, 4);
            oy += tree.local(n, 5);
        }
        paintedX0 = Math.min(paintedX0, x0 + ox);
        paintedY0 = Math.min(paintedY0, y0 + oy);
        paintedX1 = Math.max(paintedX1, x1 + ox);
        paintedY1 = Math.max(paintedY1, y1 + oy);
    }
}
