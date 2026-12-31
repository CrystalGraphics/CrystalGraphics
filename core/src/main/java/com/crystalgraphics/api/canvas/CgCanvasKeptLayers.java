package com.crystalgraphics.api.canvas;

import com.crystalgraphics.media.clock.CgMediaTimeline;
import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import org.joml.Matrix3fc;

import com.crystalgraphics.compute.ops.CgGpuOps;
import com.crystalgraphics.gpu.resource.CgFrameRing;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.render.graph.CgComputePass;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRasterPass;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.render.ui.element.CgUiElements;

/**
 * A canvas's kept layers: each walk drawn into the layer's held picture when its revision or size changed, else
 * nothing recorded for it; the picture composited where the walk is, its damage cut into the passes that drew it.
 * Also a picture's previews ({@code picture}, {@code thumbnail}) and the sweep that frees the idle ones.
 */
final class CgCanvasKeptLayers {

    /** Past this many device pixels a side a kept layer is refused. */
    private static final int MAX_SIDE = 4096;
    /** Frames a kept layer may go unasked for before its canvas frees it. */
    private static final long IDLE_FRAMES = 300L;
    /** How often a thumbnail is filtered again while its picture changes: a preview needs no more. */
    private static final long THUMBNAIL_REFRESH_NANOS = 100L * 1_000_000L;

    private final CgCanvas canvas;
    /** The kept layers this canvas walked, which it frees when idle. */
    private final List<CgKeptLayer> walked = new ArrayList<>();
    private final float[] scratch = new float[4];
    private final int[] damage = new int[4];

    CgCanvasKeptLayers(CgCanvas canvas) {
        this.canvas = canvas;
    }

    /**
     * {@link CgCanvas#kept(CgKeptLayer, float, float, float, float, Matrix3fc, long)}: what can show of a plane walked
     * flat, composited through its perspective. Null where none of it can show.
     */
    @Nullable
    CgKeptLayer.Walk walk(CgKeptLayer kept, float x, float y, float w, float h, Matrix3fc placement, long revision) {
        CgCanvas cv = canvas;
        CgCanvasLayers layers = cv.layers;
        // Short of the largest side: its edges are rounded out to whole texels
        layers.enterPlane(x, y, w, h, placement, MAX_SIDE - 2);
        if (!(layers.planeW > 0f && layers.planeH > 0f)) {
            cv.restore();
            return null;
        }
        CgKeptLayer.Walk walk = walk(kept, layers.planeX, layers.planeY, layers.planeW, layers.planeH, revision,
                layers.planeDensity);
        walk.toDevice.set(layers.toDevice);
        // The plane's space is the walk's alone, which composites outside it
        if (walk.draws) layers.top().flat = true;
        else cv.restore();
        return walk;
    }

    CgKeptLayer.Walk walk(CgKeptLayer kept, float x, float y, float w, float h, long revision) {
        return walk(kept, x, y, w, h, revision, 0f);
    }

    private CgKeptLayer.Walk walk(CgKeptLayer kept, float x, float y, float w, float h, long revision, float density) {
        CgCanvas cv = canvas;
        if (cv.recording == null) throw new IllegalStateException("a kept layer on a canvas that records nowhere: begin() first");
        if (!(w > 0f && h > 0f)) throw new IllegalArgumentException("a kept layer of " + w + " x " + h);
        CgKeptLayer.Walk walk = kept.walk;
        if (walk.live) throw new IllegalStateException("a kept layer walked inside its own walk");
        float[] bounds = cv.affineBounds(x, y, x + w, y + h, cv.a, cv.b, cv.c, cv.d, cv.tx, cv.ty);
        // Whole device pixels covering the rect, a hair inside it (a transform taken out and put back is not exact): a
        // move by translation composites the same picture, and a half-covered edge pixel stays in it
        int x0 = (int) Math.floor(bounds[0] + 1e-3f), y0 = (int) Math.floor(bounds[1] + 1e-3f);
        int pw = Math.max(1, (int) Math.ceil(bounds[2] - 1e-3f) - x0);
        int ph = Math.max(1, (int) Math.ceil(bounds[3] - 1e-3f) - y0);
        if (pw > MAX_SIDE || ph > MAX_SIDE) {
            throw new IllegalArgumentException("a kept layer " + pw + " x " + ph + " device pixels: at most "
                    + MAX_SIDE + " a side");
        }
        long now = CgFrameRing.frame();
        kept.lastFrame = now;
        if (kept.sweeper != cv) {
            if (kept.sweeper != null) kept.sweeper.keptLayers.walked.remove(kept);
            walked.add(kept);
            kept.sweeper = cv;
        }
        walk.canvas = cv;
        walk.live = true;
        walk.x0 = x0;
        walk.y0 = y0;
        walk.opacity = 1f;
        walk.revision = revision;
        walk.density = density;
        // Another part of the plane, or another resolution: another picture, even at the same size
        if (kept.walkedDensity != density || density != 0f && (kept.walkedX != x0 || kept.walkedY != y0)) {
            kept.invalidate();
        }
        kept.walkedDensity = density;
        kept.walkedX = x0;
        kept.walkedY = y0;
        if (kept.playbackEpoch >= 0 && kept.playbackEpoch != CgMediaTimeline.epoch()) kept.invalidate();
        // Held, unless a picture it drew moved since: then it walks again, damaged only where that picture lies
        boolean held = kept.holds(revision, pw, ph);
        boolean moved = held && kept.picturesMoved();
        walk.draws = !held || moved;
        if (!walk.draws) {
            // Held inside another walk: that one's picture holds this one's animations too
            if (kept.playbackEpoch >= 0) cv.playbackDraws++;
            return walk;
        }

        CgRecording recording = cv.recording;
        CgKeptLayer.Shown shown = kept.shown;
        boolean full = kept.revision == CgKeptLayer.NONE || shown == null || shown.width() != pw || shown.height() != ph;
        // The walk draws into the pending texture, remade when outgrown or holding more than twice what it needs; the
        // shown one stays until the walk completes
        if (kept.pending != null && !fits(kept, kept.pending, pw, ph)) {
            recording.release(kept.pending);
            kept.pending = null;
        }
        if (kept.pending == null) {
            kept.pending = CgGraphTexture.requested("canvas_kept", CgTextureDesc.of(
                    Math.max(bucket(pw), reserved(kept.reserveWidth)), Math.max(bucket(ph), reserved(kept.reserveHeight)),
                    CgFormat.RGBA16_FLOAT));
        }
        if (!full && kept.texture != null) {
            // Damage redraws only part of it: the rest is the shown picture's, copied in first
            CgGraphTexture from = kept.texture, to = kept.pending;
            cv.recorder.end();
            recording.copy(from, 0, from.getHeight() - ph, pw, ph, to, 0, to.getHeight() - ph, pw, ph, false);
        } else {
            full = true;
        }
        kept.invalidate();
        kept.beginWalk(now, full);
        walk.degradedAtOpen = cv.degradedDraws();
        walk.incompleteAtOpen = cv.incompleteDraws();
        walk.liveAtOpen = cv.liveDraws();
        walk.playbackAtOpen = cv.playbackDraws();
        walk.epochAtOpen = CgMediaTimeline.epoch();
        if (moved && !full) kept.damageMoved();
        CgCanvasLayer l = cv.layers.open(Float.NaN, 0f, 0f, 0f);
        l.kept = walk;
        l.x0 = x0;
        l.y0 = y0;
        l.w = pw;
        l.h = ph;
        l.texture = kept.pending;
        l.lens.screenLens(kept.pending.getWidth(), kept.pending.getHeight()).time(canvas.camera.time());
        l.load = CgLoad.CLEAR;
        l.opened = true;
        l.passMark = recording.passCount();
        // The clip outside applies where the picture composites: the picture is drawn whole, or what scrolls out of
        // that clip and back stays missing from it
        cv.cullX0 = cv.clipX0 = x0;
        cv.cullY0 = cv.clipY0 = y0;
        cv.cullX1 = cv.clipX1 = x0 + pw;
        cv.cullY1 = cv.clipY1 = y0 + ph;
        // Its clear lands even when nothing is drawn: what vacated is cleared
        cv.pass();
        cv.recorder.openPass();
        return walk;
    }

    /**
     * Records {@code picture}, drawn over a rect in the units now at its version, in the innermost walk drawing on this
     * canvas, if any: that layer follows it from then on, asking for it at {@code scale} pixels a unit.
     */
    void pictured(CgPicture picture, float x, float y, float w, float h, int deviceWidth, int deviceHeight, float scale) {
        CgCanvasLayers layers = canvas.layers;
        for (int i = layers.count - 1; i >= 0; i--) {
            CgKeptLayer.Walk walk = layers.at(i).kept;
            if (walk == null || !walk.live) continue;
            float[] r = rect(walk, x, y, w, h);
            walk.layer().pictured(picture, picture.version(), r[0], r[1], r[2], r[3], deviceWidth, deviceHeight,
                    scale);
            return;
        }
    }

    /** A rect in the units now as {@code walk}'s texels, top-down, into a scratch array. */
    float[] rect(CgKeptLayer.Walk walk, float x, float y, float w, float h) {
        CgCanvas cv = canvas;
        float[] bounds = cv.affineBounds(x, y, x + w, y + h, cv.a, cv.b, cv.c, cv.d, cv.tx, cv.ty);
        // Drawn under a node inside the walk (a scroll), that node's offset from the walk's: translations, as recorded
        float ox = 0f, oy = 0f;
        for (int i = cv.layers.count - 1; i >= 0; i--) {
            CgCanvasLayer l = cv.layers.at(i);
            if (l.kept != walk) continue;
            if (cv.base != l.node) {
                float[] o = cv.recordedOrigin(cv.base);
                ox = o[0];
                oy = o[1];
                o = cv.recordedOrigin(l.node);
                ox -= o[0];
                oy -= o[1];
            }
            break;
        }
        scratch[0] = bounds[0] + ox - walk.x0;
        scratch[1] = bounds[1] + oy - walk.y0;
        scratch[2] = bounds[2] + ox - walk.x0;
        scratch[3] = bounds[3] + oy - walk.y0;
        return scratch;
    }

    /** Ends {@code walk}: a drawn one's damage cut into its passes; then its picture composited. */
    void close(CgKeptLayer.Walk walk) {
        CgCanvasLayers layers = canvas.layers;
        if (walk.draws) {
            if (layers.count == 0 || layers.top().kept != walk) {
                throw new IllegalStateException("layers close in the reverse of their opening");
            }
            layers.close(layers.top());
        } else {
            walk.live = false;
            composite(walk);
        }
    }

    /**
     * A drawn walk's end, its layer closed: tenants vacate, the damage is cut into its passes, and the pending picture is
     * shown if the walk is complete (or past {@link CgPictureHold#DEADLINE} incomplete ones); else the shown one
     * stands and the layer walks again next frame.
     */
    void finish(CgCanvasLayer l) {
        CgKeptLayer.Walk walk = l.kept;
        CgKeptLayer kept = walk.layer();
        walk.live = false;
        kept.endWalk();
        // Nothing damaged on a drawn walk is the whole picture: the safe answer for a caller that damages nothing
        if (!kept.full && kept.damaged()) {
            CgGraphTexture t = kept.pending;
            int th = t.getHeight();
            CgRecording recording = canvas.recording;
            // A pixel either side for edge coverage, what glass reads, then the bottom-left rect a pass takes
            damage[0] = Math.max(0, (int) Math.floor(kept.damageX0) - 1);
            damage[1] = Math.max(0, (int) Math.floor(kept.damageY0) - 1);
            damage[2] = Math.min(l.w, (int) Math.ceil(kept.damageX1) + 1);
            damage[3] = Math.min(l.h, (int) Math.ceil(kept.damageY1) + 1);
            kept.damageGlass(damage, recording);
            int dx = 0, dy = 0, dw = 0, dh = 0;
            if (damage[2] > damage[0] && damage[3] > damage[1]) {
                dx = damage[0];
                dy = th - damage[3];
                dw = damage[2] - damage[0];
                dh = damage[3] - damage[1];
            }
            for (int i = l.passMark, n = recording.passCount(); i < n; i++) {
                if (recording.pass(i) instanceof CgRasterPass raster && raster.target() == t) raster.damage(dx, dy, dw, dh);
            }
        }
        boolean whole = canvas.incompleteDraws() == walk.incompleteAtOpen;
        if (kept.hold.shows(whole, kept.shown != null)) {
            // Shown: the pending texture swaps with the shown one, which the next walk draws into
            CgGraphTexture was = kept.texture;
            kept.texture = kept.pending;
            kept.pending = was;
            kept.shown = CgKeptLayer.Shown.of(kept.texture, l.w, l.h);
            kept.shownX = walk.x0;
            kept.shownY = walk.y0;
            kept.shownDensity = walk.density;
            kept.drawCount++;
        }
        // A degraded picture, or one drawn with a material, shown or not, walks again next frame
        kept.playbackEpoch = canvas.playbackDraws() != walk.playbackAtOpen ? walk.epochAtOpen : -1;
        kept.revision = canvas.degradedDraws() == walk.degradedAtOpen && canvas.liveDraws() == walk.liveAtOpen
                ? walk.revision : CgKeptLayer.NONE;
        composite(walk);
    }

    /** {@code walk}'s picture as one element at its place, under the clip and opacity outside it. */
    private void composite(CgKeptLayer.Walk walk) {
        CgCanvas cv = canvas;
        CgKeptLayer kept = walk.layer();
        CgKeptLayer.Shown shown = kept.shown;
        if (shown == null) return;
        // A picture of the other kind, held while the first of this kind is incomplete
        if (walk.density > 0f != kept.shownDensity > 0f) return;
        int x0 = walk.x0, y0 = walk.y0, w = shown.width(), h = shown.height();
        float d = kept.shownDensity;
        if (d > 0f) {
            CgCanvasLayers.planeBounds(walk.toDevice, kept.shownX / d, kept.shownY / d, w / d, h / d, scratch);
        } else {
            scratch[0] = x0;
            scratch[1] = y0;
            scratch[2] = x0 + w;
            scratch[3] = y0 + h;
        }
        // Composited into a kept layer being walked: it damages where it lands there, and where it was
        for (int i = cv.layers.count - 1; i >= 0; i--) {
            CgCanvasLayer outer = cv.layers.at(i);
            if (outer.kept == null) continue;
            kept.placement.place(outer.kept.layer(), scratch[0] - outer.x0, scratch[1] - outer.y0,
                    scratch[2] - outer.x0, scratch[3] - outer.y0, outer.kept.layer().walkFrame);
            break;
        }
        if (walk.opacity <= 0f || cv.opacity <= 0f || cv.clippedOut(scratch[0], scratch[1], scratch[2], scratch[3])) return;
        float tw = shown.texture().getWidth(), th = shown.texture().getHeight();
        if (d > 0f) {
            cv.layers.project(walk.toDevice, shown.texture(), kept.shownX / d, kept.shownY / d, w / d, h / d, w / tw,
                    h / th, walk.opacity);
            return;
        }
        cv.pass();
        float[] record = cv.clear();
        CgUiElements.fill(record, 0, CgUiElements.FILL_TEXTURE, (Math.round(255f * walk.opacity) << 24) | 0x00FFFFFF, 0f);
        CgUiElements.flag(record, 0, CgUiElements.FLAG_PREMULTIPLIED, true);
        // A render target's row 0 is its bottom; the picture is the texture's top-left
        CgUiElements.uv(record, 0, 0f, 1f, w / tw, 1f - h / th);
        CgUiElements.rect(record, 0, x0, y0, x0 + w, y0 + h);
        cv.finish(cv.base, 1f);
        cv.element(CgUiMaterials.element(), shown.texture(), null, cv.base, x0, y0, x0 + w, y0 + h);
    }

    /** Part of {@code kept}'s picture over a rect in the units now, as last drawn; nothing when it holds none. */
    void picture(CgKeptLayer kept, float sx, float sy, float sw, float sh, float x, float y, float w, float h) {
        CgKeptLayer.Shown shown = kept.shown;
        if (shown == null || !(sw > 0f && sh > 0f)) return;
        float tw = shown.texture().getWidth(), th = shown.texture().getHeight();
        canvas.box(x, y, w, h).fill(shown.texture()).premultiplied()
                .region(sx / tw, 1f - sy / th, (sx + sw) / tw, 1f - (sy + sh) / th).draw();
    }

    /** As {@link #picture}, filtered down to the rect's device size first and refreshed at most every 100 ms. */
    void thumbnail(CgKeptLayer kept, float sx, float sy, float sw, float sh, float x, float y, float w, float h) {
        CgKeptLayer.Shown shown = kept.shown;
        if (shown == null || !(sw > 0f && sh > 0f)) return;
        CgCanvas cv = canvas;
        int dw = Math.round(w * (float) Math.hypot(cv.a, cv.b)), dh = Math.round(h * (float) Math.hypot(cv.c, cv.d));
        if (dw < 1 || dh < 1 || sw < dw || sh < dh || sw < dw * 1.5f && sh < dh * 1.5f) {
            picture(kept, sx, sy, sw, sh, x, y, w, h);
            return;
        }
        CgRecording recording = cv.recording;
        if (kept.thumbnail == null || kept.thumbnailWidth != dw || kept.thumbnailHeight != dh) {
            if (kept.thumbnail != null) recording.release(kept.thumbnail);
            kept.thumbnail = CgGraphTexture.requested("canvas_kept_thumbnail", CgTextureDesc.of(dw, dh, CgFormat.RGBA16_FLOAT));
            kept.thumbnailWidth = dw;
            kept.thumbnailHeight = dh;
            kept.thumbnailDrawn = -1L;
        }
        kept.thumbnailStale = kept.thumbnailDrawn != kept.drawCount || kept.thumbnailX != sx || kept.thumbnailY != sy
                || kept.thumbnailW != sw || kept.thumbnailH != sh;
        long now = System.nanoTime();
        if (kept.thumbnailStale && (kept.thumbnailDrawn == -1L || now - kept.thumbnailAt >= THUMBNAIL_REFRESH_NANOS)) {
            cv.recorder.end();
            CgComputePass pass = recording.compute("canvas.kept.thumbnail");
            // A caller's edge a rounding error outside the texture is the texture's edge
            float left = Math.max(0f, sx), bottom = Math.max(0f, shown.texture().getHeight() - sy - sh);
            CgGpuOps.shrink(pass, shown.texture(), left, bottom,
                    Math.max(dw, Math.min(sx + sw, shown.texture().getWidth()) - left),
                    Math.max(dh, Math.min(shown.texture().getHeight() - sy, shown.texture().getHeight()) - bottom),
                    kept.thumbnail, 0, 0, dw, dh);
            pass.end();
            kept.thumbnailDrawn = kept.drawCount;
            kept.thumbnailX = sx;
            kept.thumbnailY = sy;
            kept.thumbnailW = sw;
            kept.thumbnailH = sh;
            kept.thumbnailAt = now;
            kept.thumbnailStale = false;
        }
        cv.box(x, y, w, h).fill(kept.thumbnail).premultiplied().region(0f, 1f, 1f, 0f).draw();
    }

    /** Frees the kept layers nobody asked for in {@link #IDLE_FRAMES} frames; every 16th frame. */
    void sweep() {
        long now = CgFrameRing.frame();
        if (walked.isEmpty() || (now & 15L) != 0L) return;
        CgRecording recording = canvas.recording;
        for (int i = walked.size() - 1; i >= 0; i--) {
            CgKeptLayer kept = walked.get(i);
            if (now - kept.lastFrame < IDLE_FRAMES || kept.keep) continue;
            if (kept.texture != null) recording.release(kept.texture);
            if (kept.pending != null) recording.release(kept.pending);
            if (kept.thumbnail != null) recording.release(kept.thumbnail);
            kept.texture = kept.pending = kept.thumbnail = null;
            kept.hold.reset();
            kept.shown = null;
            kept.thumbnailDrawn = -1L;
            kept.invalidate();
            kept.sweeper = null;
            walked.remove(i);
        }
    }

    /** A held walk left open has nothing to land. */
    void dropWalks() {
        for (int i = 0; i < walked.size(); i++) walked.get(i).walk.live = false;
    }

    /** Whether {@code t} holds a {@code pw} x {@code ph} picture without being more than twice what it needs. */
    private static boolean fits(CgKeptLayer kept, CgGraphTexture t, int pw, int ph) {
        int tw = t.getWidth(), th = t.getHeight();
        int rw = reserved(kept.reserveWidth), rh = reserved(kept.reserveHeight);
        return tw >= pw && th >= ph && tw >= rw && th >= rh && tw <= Math.max(Math.max(64, pw * 2), rw)
                && th <= Math.max(Math.max(64, ph * 2), rh);
    }

    /** What the owner promised, rounded as a texture is; 0 for no promise. */
    private static int reserved(int size) {
        return size <= 0 ? 0 : bucket(Math.min(MAX_SIDE, size));
    }

    /** Rounded up to 64, so a picture resizing by a pixel a frame does not remake its texture every frame. */
    private static int bucket(int size) {
        return Math.max(64, (Math.max(1, size) + 63) & ~63);
    }
}
