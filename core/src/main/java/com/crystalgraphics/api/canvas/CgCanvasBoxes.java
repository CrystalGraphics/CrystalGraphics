package com.crystalgraphics.api.canvas;

import java.util.function.Consumer;

import javax.annotation.Nullable;

import com.crystalgraphics.render.CgFrameClock;
import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.material.CgMaterialInterface;
import com.crystalgraphics.api.paint.CgPaint;
import com.crystalgraphics.api.paint.brush.CgBrush;
import com.crystalgraphics.api.paint.brush.CgTiling;
import com.crystalgraphics.api.paint.effect.CgShadow;
import com.crystalgraphics.api.paint.gradient.CgGradient;
import com.crystalgraphics.api.paint.pattern.CgGrid;
import com.crystalgraphics.api.texture.CgSampler;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.api.vector.CgCornerRadii;
import com.crystalgraphics.media.image.CgImage;
import com.crystalgraphics.media.image.gpu.CgImageTexture;
import com.crystalgraphics.render.ui.CgCanvasTables;
import com.crystalgraphics.render.ui.element.CgUiElements;

import java.util.Arrays;

/**
 * A canvas's boxes, each as elements: its shadow under it, its fill (a colour, a gradient, a grid, an image, a brush's
 * nine-slice or tiles, an SVG brush), its corners and border, an inset shadow over it; glass first when it has a
 * backdrop filter.
 */
final class CgCanvasBoxes {

    /** Past this many pieces a brush's tiling stops. */
    private static final int MAX_TILES = 4096;

    private final CgCanvas canvas;
    private final Tiles tiles = new Tiles();
    private final Sourced sourced = new Sourced();
    /** The layer of the array {@link #picture} last answered. */
    private int pictureLayer;

    CgCanvasBoxes(CgCanvas canvas) {
        this.canvas = canvas;
    }

    void draw(CgCanvasBox box) {
        CgCanvas cv = canvas;
        if (cv.recording == null) throw new IllegalStateException("drawing on a canvas that records nowhere: begin() first");
        float w = box.w, h = box.h;
        if (!(w > 0f && h > 0f) || cv.opacity <= 0f) return;
        if (box.backdrop != null) {
            cv.listPane(box);
            // Over the glass, the box's own paint only where it was given one
            if (!box.filled && box.shadow == null && box.shadows == null
                    && box.borderTop + box.borderRight + box.borderBottom + box.borderLeft <= 0f) {
                return;
            }
        }
        if (box.texture != null && !box.texture.keepsStorage() && cv.listSampled(box)) return;
        cv.pass();
        CgPaint paint = box.paint;
        // A material brush's material is the box's, as one given by material(...) is
        CgMaterialInterface own = box.material != null ? box.material
                : paint instanceof CgBrush mb && mb.material() != null ? CgMaterial.of(mb.material()) : null;
        if (own != null && box.blend != null) {
            throw new IllegalStateException("a box's own material blends as its state says; blend(" + box.blend
                    + ") is the canvas's element's");
        }
        if (own != null) cv.live();   // its picture may change every frame: never kept
        CgMaterialInterface material = own != null ? own
                : CgUiMaterials.element(box.blend != null ? box.blend : CgBlendMode.PREMULTIPLIED);
        shadows(box, false);
        // A box given shadows and nothing to paint is its shadows alone
        if (!box.filled && own == null && (box.shadow != null || box.shadows != null) && !bordered(box)) {
            shadows(box, true);
            return;
        }
        if (paint instanceof CgBrush brush && brush.isSvg()) {
            cv.svg.draw(brush, box.x, box.y, w, h, CgCanvas.mul(brush.tint(), box.argb));
            borderOver(box, material);
        } else if (paint instanceof CgBrush brush && brush.draws()
                && (brush.nineSlice() != null || brush.tiling() != CgTiling.STRETCH)) {
            brushTiles(box, brush, material);
        } else {
            fill(box, material, box.x, box.y, w, h);
        }
        shadows(box, true);
    }

    /** Whether any side of {@code box}'s border would show. */
    private static boolean bordered(CgCanvasBox box) {
        return box.borderTop > 0f && box.borderTopColor >>> 24 != 0 || box.borderRight > 0f && box.borderRightColor >>> 24 != 0
                || box.borderBottom > 0f && box.borderBottomColor >>> 24 != 0
                || box.borderLeft > 0f && box.borderLeftColor >>> 24 != 0;
    }

    /** {@code box}'s shadows of one side, the last listed first, so the first is on top. */
    private void shadows(CgCanvasBox box, boolean inside) {
        CgShadow[] list = box.shadows;
        if (list == null) {
            if (box.shadow != null && box.shadow.inside() == inside) shadow(box, box.shadow);
            return;
        }
        for (int i = list.length - 1; i >= 0; i--) {
            if (list[i].inside() == inside) shadow(box, list[i]);
        }
    }

    /** One element of {@code box}'s paint over a rect of it, its corners and border the box's where they touch. */
    private void fill(CgCanvasBox box, CgMaterialInterface material, float x, float y, float w, float h) {
        float[] record = canvas.clear();
        CgTexture texture = null;
        CgSampler sampler = null;
        int argb = box.argb;
        CgPaint paint = box.paint;
        if (paint instanceof CgPaint.Solid solid) {
            CgUiElements.fill(record, 0, CgUiElements.FILL_COLOR, solid.argb(), 0f);
            emit(box, material, null, null, x, y, w, h, solid.intensity(), true);
            return;
        }
        if (paint instanceof CgGradient gradient) {
            int at = canvas.spatial();
            CgUiElements.fill(record, 0, CgUiElements.FILL_GRADIENT, argb,
                    CgCanvasTables.of(canvas.recording).gradients().add(gradient.scaled(canvas.kx(at), canvas.ky(at))));
        } else if (paint instanceof CgGrid grid) {
            CgUiElements.fill(record, 0, CgUiElements.FILL_GRID, grid.lineColor(), Float.intBitsToFloat(grid.secondColor()));
            // The record's units: device pixels where the transform is baked
            int at = canvas.spatial();
            float kx = canvas.kx(at), ky = canvas.ky(at);
            CgUiElements.uv(record, 0, grid.cellWidth() * kx, grid.cellHeight() * ky, grid.lineWidth() * kx,
                    grid.lineHeight() * ky);
            CgUiElements.flag(record, 0, CgUiElements.FLAG_CHECKER, grid.checker());
        } else if (box.image != null
                || paint instanceof CgBrush pictured && pictured.draws() && pictured.picture() != null) {
            CgBrush brush = box.image == null ? (CgBrush) paint : null;
            CgImage image = brush == null ? box.image : brush.picture();
            texture = picture(image, brush, true, w, h);
            if (texture == null) {
                CgUiElements.fill(record, 0, CgUiElements.FILL_COLOR, 0, 0f);
            } else {
                CgUiElements.fill(record, 0,
                        box.mask ? CgUiElements.FILL_MASK : CgUiElements.image(brush == null ? null : brush.sampler()),
                        brush == null ? argb : CgCanvas.mul(brush.tint(), argb), 0f);
                CgUiElements.layer(record, 0, pictureLayer);
                if (brush == null) {
                    CgUiElements.uv(record, 0, box.u0, box.v0, box.u1, box.v1);
                } else {
                    sampler = brush.sampler();
                    if (brush.hasRegion()) {
                        float tw = image.width(), th = image.height();
                        CgUiElements.uv(record, 0, brush.regionX() / tw, brush.regionY() / th,
                                (brush.regionX() + brush.regionWidth()) / tw,
                                (brush.regionY() + brush.regionHeight()) / th);
                    }
                }
            }
        } else if (paint instanceof CgBrush brush && (!brush.draws() || brush.texture() == null)) {
            // NONE draws nothing; a plain or material brush is its tint over the box, the material's surface on it
            CgUiElements.fill(record, 0, CgUiElements.FILL_COLOR, brush.draws() ? CgCanvas.mul(brush.tint(), argb) : 0, 0f);
        } else if (paint instanceof CgBrush brush) {
            texture = brush.texture();
            sampler = brush.sampler();
            CgUiElements.fill(record, 0, box.mask ? CgUiElements.FILL_MASK : CgUiElements.image(sampler),
                    CgCanvas.mul(brush.tint(), argb), 0f);
            CgUiElements.flag(record, 0, CgUiElements.FLAG_PREMULTIPLIED, brush.premultiplied());
            if (texture.isArray()) CgUiElements.layer(record, 0, brush.layer());
            float tw = texture.getWidth(), th = texture.getHeight();
            if (brush.hasRegion() && tw > 0 && th > 0) {
                CgUiElements.uv(record, 0, brush.regionX() / tw, brush.regionY() / th,
                        (brush.regionX() + brush.regionWidth()) / tw, (brush.regionY() + brush.regionHeight()) / th);
            }
        } else if (box.texture != null) {
            texture = box.texture;
            CgUiElements.fill(record, 0, box.mask ? CgUiElements.FILL_MASK : CgUiElements.FILL_TEXTURE, argb, 0f);
            CgUiElements.flag(record, 0, CgUiElements.FLAG_PREMULTIPLIED, box.premultiplied);
            CgUiElements.uv(record, 0, box.u0, box.v0, box.u1, box.v1);
        } else {
            CgUiElements.fill(record, 0, CgUiElements.FILL_COLOR, box.filled ? argb : 0, 0f);
        }
        emit(box, material, texture, sampler, x, y, w, h, 1f, !(paint instanceof CgGrid));
    }

    /**
     * A brush's nine-slice or tiles, as one element a piece, laid over the whole box and shown inside its border and
     * corners, as an element's own fill is: a transparent border shows what is behind the box.
     */
    private void brushTiles(CgCanvasBox box, CgBrush brush, CgMaterialInterface material) {
        CgCanvas cv = canvas;
        float bt = box.borderTop, br = box.borderRight, bb = box.borderBottom, bl = box.borderLeft;
        boolean rounded = box.radii != null && !box.radii.isNone();
        boolean clipped = rounded || bt + br + bb + bl > 0f;
        if (clipped) {
            cv.save();
            cv.clip(box.x + bl, box.y + bt, box.w - bl - br, box.h - bt - bb, rounded ? box.radii.inset(bt, br, bb, bl) : null);
        }
        CgImage image = brush.picture();
        // Slices and tiles are sized in the file's pixels, so it is decoded whole
        CgTexture texture = image == null ? brush.texture() : picture(image, brush, false, box.w, box.h);
        if (texture == null) {
            if (clipped) cv.restore();
            borderOver(box, material);
            return;
        }
        tiles.prepare(box, brush, texture, image, material);
        CgCanvasTiles.of(brush, image == null ? texture.getWidth() : image.width(),
                image == null ? texture.getHeight() : image.height(), box.x, box.y, box.w, box.h, MAX_TILES, tiles);
        tiles.release();
        if (clipped) cv.restore();
        borderOver(box, material);
    }

    /**
     * The array {@code image} draws from over {@code w x h} units, its layer in {@link #pictureLayer}; null until it
     * has decoded, counted as loading, and for one that cannot be read. One still playing counts as live.
     *
     * <p>{@code sized}: decoded no larger than drawn, the file's size drawn from a smaller decode being its smaller
     * mip. A nearest sampler reads the file's own texels, so pixel art is never resampled.</p>
     */
    @Nullable
    private CgTexture picture(CgImage image, @Nullable CgBrush brush, boolean sized, float w, float h) {
        CgCanvas cv = canvas;
        // The size is asked first: until the header is read there is no bucket to pick
        if (image.width() == 0) {
            if (image.error() == null) cv.loading();
            return null;
        }
        if (sized && (brush == null || brush.sampler() == null || brush.sampler().filter() != CgSampler.Filter.NEAREST)) {
            float scale = cv.linearScale();
            float dw = w * scale, dh = h * scale;
            if (brush != null && brush.hasRegion()) {
                // The size the whole file is drawn at, for its region to be drawn this large
                dw *= image.width() / (float) Math.max(1, brush.regionWidth());
                dh *= image.height() / (float) Math.max(1, brush.regionHeight());
            }
            image = image.sized(dw, dh);
        }
        // A size already decoded is drawn while the right one loads, as a zoom crosses sizes
        if (!image.ready()) {
            CgImage near = image.standIn();
            if (near != null) {
                cv.loading();
                image = near;
            }
        }
        CgImageTexture kept = CgImageTexture.of(image);
        CgTexture array = kept.texture();
        if (array == null) {
            if (image.error() == null) cv.loading();
            return null;
        }
        pictureLayer = kept.layer();
        CgFrameHold hold = cv.hold;
        if (hold != null && image.count() > 1 && image.stream() == null) {
            // Held: the same layer every frame, so it is neither live nor redrawn when playback moves
            pictureLayer = hold.layerFor(pictureLayer, kept.texture().getDepth() - 1);
            return array;
        }
        if (image.animating()) cv.live(image.nextFrameAt(CgFrameClock.seconds()));
        // Held still or not, a pause, seek or setting can change what an animation shows, and the web a remote one
        if (image.count() > 1 || image.remote()) cv.playbackDraws++;
        return array;
    }

    /** {@link CgCanvas#pieces}: the box carries the bounds, and nothing of its own. */
    void pieces(CgCanvasBox box, CgBrush brush, Consumer<CgPieceSink> lay) {
        CgCanvas cv = canvas;
        if (cv.recording == null) throw new IllegalStateException("drawing on a canvas that records nowhere: begin() first");
        CgImage image = brush.picture();
        if (image == null && brush.texture() == null) {
            throw new IllegalArgumentException("pieces need a brush of an image or a texture: " + brush);
        }
        if (!brush.draws() || !(box.w > 0f && box.h > 0f) || cv.opacity <= 0f) return;
        cv.pass();
        CgTexture texture = image == null ? brush.texture() : picture(image, brush, false, box.w, box.h);
        if (texture == null) return;
        tiles.prepare(box, brush, texture, image, CgUiMaterials.element(CgBlendMode.PREMULTIPLIED));
        sourced.width = image == null ? texture.getWidth() : image.width();
        sourced.height = image == null ? texture.getHeight() : image.height();
        sourced.left = brush.hasRegion() ? brush.regionX() : 0f;
        sourced.top = brush.hasRegion() ? brush.regionY() : 0f;
        try {
            lay.accept(sourced);
        } finally {
            tiles.release();
        }
    }

    /** {@link CgPieceSink}'s source pixels as the texture coordinates {@link #tiles} takes. */
    private final class Sourced implements CgPieceSink {
        float width, height, left, top;

        @Override
        public void piece(float x, float y, float w, float h, float sx, float sy, float sw, float sh) {
            if (!(w > 0f && h > 0f && sw > 0f && sh > 0f)) return;
            float u = (left + sx) / width, v = (top + sy) / height;
            tiles.piece(x, y, w, h, u, v, u + sw / width, v + sh / height);
        }
    }

    /** A box's border over what its brush drew: one more element, transparent but its border. */
    private void borderOver(CgCanvasBox box, CgMaterialInterface material) {
        if (box.borderTop + box.borderRight + box.borderBottom + box.borderLeft > 0f) {
            float[] record = canvas.clear();
            CgUiElements.fill(record, 0, CgUiElements.FILL_COLOR, 0, 0f);
            emit(box, material, null, null, box.x, box.y, box.w, box.h, 1f, true);
        }
    }

    /**
     * Where a brush's pieces go: one element each, hard on every side inside the box, so pieces meeting inside a pixel
     * cover it once. Reused, so laying tiles allocates nothing.
     */
    private final class Tiles implements CgCanvasTiles.Sink {
        @Nullable CgBrush brush;
        @Nullable CgTexture texture;
        /** The layer drawn of an array; -1 for a plain texture. */
        int layer;
        @Nullable CgMaterialInterface material;
        int argb;
        boolean mask;
        /** The box the pieces fill: a piece's side on it fades, every other side is hard. */
        float x0, y0, x1, y1;

        void prepare(CgCanvasBox box, CgBrush brush, CgTexture texture, @Nullable CgImage image,
                     CgMaterialInterface material) {
            this.texture = texture;
            layer = image != null ? pictureLayer : texture.isArray() ? brush.layer() : -1;
            this.brush = brush;
            argb = CgCanvas.mul(brush.tint(), box.argb);
            mask = box.mask;
            this.material = material;
            x0 = box.x;
            y0 = box.y;
            x1 = box.x + box.w;
            y1 = box.y + box.h;
        }

        void release() {
            texture = null;
            brush = null;
            material = null;
        }

        @Override
        public void piece(float x, float y, float w, float h, float u0, float v0, float u1, float v1) {
            CgCanvas cv = canvas;
            float[] record = cv.clear();
            CgUiElements.fill(record, 0, mask ? CgUiElements.FILL_MASK : CgUiElements.image(brush.sampler()), argb, 0f);
            CgUiElements.flag(record, 0, CgUiElements.FLAG_PREMULTIPLIED, brush.premultiplied());
            if (layer >= 0) CgUiElements.layer(record, 0, layer);
            CgUiElements.uv(record, 0, u0, v0, u1, v1);
            float e = 1e-3f;
            int at = cv.spatial();
            float[] r = cv.rect(at, x, y, w, h, true, 0f);
            if (r == null) return;
            // Inner sides meet the next piece; outer ones are hard too where they lie on whole pixels
            boolean aligned = at == cv.base && onPixels(r);
            hardSides(record, aligned || x > x0 + e, aligned || y > y0 + e, aligned || x + w < x1 - e,
                    aligned || y + h < y1 - e);
            cv.finish(at, 1f);
            cv.element(material, texture, brush.sampler(), at, r[0], r[1], r[2], r[3]);
        }
    }

    /**
     * One shadow as an element. An outer one is its shape, the box moved and grown by the spread, drawn outside the box;
     * an inset one is the box's own rect, lit by a hole (the padding box shrunk by the spread and moved), drawn inside
     * the padding box. Both are laid out from the box as {@link #fill} snaps it, so their clips meet its edge.
     */
    private void shadow(CgCanvasBox box, CgShadow s) {
        if (s.argb() >>> 24 == 0) return;
        CgCanvas cv = canvas;
        // Its own material, never the box's
        CgMaterialInterface material = s.material();
        if (material != null) cv.live();
        else material = CgUiMaterials.element(box.blend != null ? box.blend : CgBlendMode.PREMULTIPLIED);
        int at = cv.spatial();
        boolean inside = s.inside();
        float kx = cv.kx(at), ky = cv.ky(at);
        // A blur is in the record's units: device pixels where the transform is baked
        float sigma = s.sigma() * (at == cv.base ? cv.linearScale() : 1f);
        float reach = inside ? 0f : 3f * sigma;
        float moved = inside ? 0f : Math.max(Math.abs(s.dx() * kx), Math.abs(s.dy() * ky))
                + Math.max(s.spread(), 0f) * Math.max(Math.abs(kx), Math.abs(ky));
        float[] record = cv.clear();
        float[] r = cv.rect(at, box.x, box.y, box.w, box.h, true, reach + moved);
        if (r == null) return;
        float x0 = r[0], y0 = r[1], x1 = r[2], y1 = r[3];
        CgCornerRadii fit = box.radii == null || box.radii.isNone() ? null : box.radii.fitted(box.w, box.h);
        float[] c = corners;
        if (fit == null) {
            Arrays.fill(c, 0f);
            Arrays.fill(turn, 1f);
        } else {
            for (int corner = 0; corner < 4; corner++) turn[corner] = CgUiElements.sign(fit, 1 << corner);
            c[0] = fit.topLeftX();
            c[1] = fit.topLeftY();
            c[2] = fit.topRightX();
            c[3] = fit.topRightY();
            c[4] = fit.bottomRightX();
            c[5] = fit.bottomRightY();
            c[6] = fit.bottomLeftX();
            c[7] = fit.bottomLeftY();
        }
        float spread = s.spread();
        if (inside) {
            CgUiElements.fill(record, 0, CgUiElements.FILL_INSET_SHADOW, s.argb(), sigma);
            float bt = box.borderTop, br = box.borderRight, bb = box.borderBottom, bl = box.borderLeft;
            // The padding box's corners, CSS's inner border radius
            inset(c, 0, bl, bt);
            inset(c, 2, br, bt);
            inset(c, 4, br, bb);
            inset(c, 6, bl, bb);
            float[] t = turned(kx, ky, 0f);
            CgUiElements.clipRadii(record, 0, t[0], t[1], t[2], t[3], t[4], t[5], t[6], t[7]);
            CgUiElements.clipWidths(record, 0, bt * ky, br * kx, bb * ky, bl * kx);
            CgUiElements.uv(record, 0, (bl + spread + s.dx()) * kx, (bt + spread + s.dy()) * ky,
                    x1 - x0 - (br + spread - s.dx()) * kx, y1 - y0 - (bb + spread - s.dy()) * ky);
            spread(c, turn, box.w - bl - br, box.h - bt - bb, -spread);
            turned(kx, ky, 0f);
            CgUiElements.radii(record, 0, t[0], t[1], t[2], t[3], t[4], t[5], t[6], t[7]);
            cv.finish(at, 1f);
            cv.element(material, null, null, at, x0, y0, x1, y1);
            return;
        }
        float sx0 = x0 + (s.dx() - spread) * kx, sy0 = y0 + (s.dy() - spread) * ky;
        float sx1 = x1 + (s.dx() + spread) * kx, sy1 = y1 + (s.dy() + spread) * ky;
        if (!(sx1 > sx0 && sy1 > sy0)) return;
        // Under an opaque box the clip stands a device pixel inside it, as Blink's does, so no seam shows
        CgPaint paint = box.paint;
        boolean opaque = box.covered || box.filled && box.texture == null && box.image == null && !box.mask
                && box.blend == null && cv.opacity >= 1f
                && (paint == null ? box.argb >>> 24 == 255 : paint instanceof CgPaint.Solid solid && solid.argb() >>> 24 == 255);
        float under = opaque ? (at == cv.base ? 1f : 1f / Math.max(cv.deviceScale(), 1e-4f)) : 0f;
        CgUiElements.fill(record, 0, CgUiElements.FILL_SHADOW, s.argb(), sigma);
        CgUiElements.rect(record, 0, sx0, sy0, sx1, sy1);
        CgUiElements.uv(record, 0, x0 - sx0 + under, y0 - sy0 + under, x1 - sx0 - under, y1 - sy0 - under);
        float[] t = turned(kx, ky, under);
        CgUiElements.clipRadii(record, 0, t[0], t[1], t[2], t[3], t[4], t[5], t[6], t[7]);
        spread(c, turn, box.w, box.h, spread);
        turned(kx, ky, 0f);
        CgUiElements.radii(record, 0, t[0], t[1], t[2], t[3], t[4], t[5], t[6], t[7]);
        cv.finish(at, 1f);
        cv.element(material, null, null, at, sx0 - reach, sy0 - reach, sx1 + reach, sy1 + reach);
    }

    /** A shadow's working corners: x and y radius each, top-left, top-right, bottom-right, bottom-left. */
    private final float[] corners = new float[8];
    /** Each of them round, 1, or cut straight, -1; and the corners as a record takes them. */
    private final float[] turn = new float[4], turned = new float[8];

    /** {@link #corners} less {@code under} in the record's units, a cut one negative. */
    private float[] turned(float kx, float ky, float under) {
        for (int i = 0; i < 8; i++) {
            float sign = turn[i >> 1];
            turned[i] = sign * Math.max(0f, corners[i] * ((i & 1) == 0 ? kx : ky) - under * per(sign));
        }
        return turned;
    }

    private static float per(float turn) {
        return turn < 0f ? CgCornerRadii.CUT_INSET : 1f;
    }

    /** The corner at {@code at} less the borders either side of it; square once either radius is used up. */
    private void inset(float[] c, int at, float side, float end) {
        float per = per(turn[at >> 1]);
        c[at] = Math.max(0f, c[at] - side * per);
        c[at + 1] = Math.max(0f, c[at + 1] - end * per);
    }

    /**
     * The corners of a {@code w} by {@code h} shape grown by {@code spread} on every side, negative to shrink: CSS
     * Backgrounds' outset-adjusted radius, Blink's {@code ComputeOutsetAdjustedBorderRadius}. A radius smaller than the
     * spread grows by less than it, and a square corner stays square. {@code turn} is -1 for a cut corner, whose line
     * moves by the spread.
     */
    static void spread(float[] c, float[] turn, float w, float h, float spread) {
        if (spread == 0f || !(w > 0f && h > 0f)) return;
        for (int i = 0; i < 8; i += 2) {
            float rx = c[i], ry = c[i + 1];
            if (rx == 0f && ry == 0f) continue;
            if (turn[i >> 1] < 0f) {
                c[i] = Math.max(0f, rx + spread * CgCornerRadii.CUT_INSET);
                c[i + 1] = Math.max(0f, ry + spread * CgCornerRadii.CUT_INSET);
                continue;
            }
            float coverage = 2f * Math.min(rx / w, ry / h);
            c[i] = spreadRadius(rx, spread, coverage);
            c[i + 1] = spreadRadius(ry, spread, coverage);
        }
    }

    private static float spreadRadius(float radius, float spread, float coverage) {
        if (radius > spread || coverage > 1f) return Math.max(0f, radius + spread);
        float short_ = 1f - radius / spread;
        return radius + spread * (1f - short_ * short_ * short_ * (1f - coverage * coverage * coverage));
    }

    private void emit(CgCanvasBox box, CgMaterialInterface material, @Nullable CgTexture texture,
                      @Nullable CgSampler sampler, float x, float y, float w, float h, float gain, boolean snapIt) {
        CgCanvas cv = canvas;
        int at = cv.spatial();
        float[] r = cv.rect(at, x, y, w, h, snapIt, 0f);
        if (r == null) return;
        if (at == cv.base && (box.radii == null || box.radii.isNone()) && onPixels(r)) {
            hardSides(cv.record, true, true, true, true);
        }
        radii(box, at);
        if (box.borderTop + box.borderRight + box.borderBottom + box.borderLeft > 0f) {
            float kx = cv.kx(at), ky = cv.ky(at);
            CgUiElements.border(cv.record, 0, box.borderTop * ky, box.borderRight * kx, box.borderBottom * ky,
                    box.borderLeft * kx, box.borderTopColor, box.borderRightColor, box.borderBottomColor,
                    box.borderLeftColor);
        }
        cv.finish(at, gain);
        cv.element(material, texture, sampler, at, r[0], r[1], r[2], r[3]);
    }

    /**
     * Whether {@code r}, in device pixels at the base node, lies on whole pixels. Such a rect has no edge to smooth, and
     * a ramp's corner would reach a pixel past it (about 2 % beside a square corner): Skia draws it without AA
     * ({@code GrQuadUtils}' pixel-aligned quads), and so does this.
     */
    private static boolean onPixels(float[] r) {
        for (int i = 0; i < 4; i++) if (Math.abs(r[i] - Math.round(r[i])) > 1e-3f) return false;
        return true;
    }

    private static void hardSides(float[] record, boolean left, boolean top, boolean right, boolean bottom) {
        CgUiElements.flag(record, 0, CgUiElements.FLAG_HARD_LEFT, left);
        CgUiElements.flag(record, 0, CgUiElements.FLAG_HARD_TOP, top);
        CgUiElements.flag(record, 0, CgUiElements.FLAG_HARD_RIGHT, right);
        CgUiElements.flag(record, 0, CgUiElements.FLAG_HARD_BOTTOM, bottom);
    }

    /** The box's corners into the record. */
    private void radii(CgCanvasBox box, int at) {
        CgCornerRadii radii = box.radii;
        if (radii == null || radii.isNone()) return;
        float kx = canvas.kx(at), ky = canvas.ky(at);
        CgCornerRadii fit = radii.fitted(box.w, box.h);
        CgUiElements.radii(canvas.record, 0, fit, kx, ky);
    }
}
