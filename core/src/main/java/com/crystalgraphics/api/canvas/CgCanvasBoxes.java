package com.crystalgraphics.api.canvas;

import java.util.function.Consumer;

import javax.annotation.Nullable;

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
import com.crystalgraphics.image.CgImage;
import com.crystalgraphics.image.gpu.CgImageTexture;
import com.crystalgraphics.render.ui.CgCanvasTables;
import com.crystalgraphics.render.ui.element.CgUiElements;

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
            cv.backdrop.pane(box);
            // Over the glass, the box's own paint only where it was given one
            if (!box.filled && box.shadow == null
                    && box.borderTop + box.borderRight + box.borderBottom + box.borderLeft <= 0f) {
                return;
            }
        }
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
        if (box.shadow != null && !box.shadow.inside()) shadow(box, material);
        if (paint instanceof CgBrush brush && brush.isSvg()) {
            cv.svg.draw(brush, box.x, box.y, w, h, CgCanvas.mul(brush.tint(), box.argb));
            borderOver(box, material);
        } else if (paint instanceof CgBrush brush && brush.draws()
                && (brush.nineSlice() != null || brush.tiling() != CgTiling.STRETCH)) {
            brushTiles(box, brush, material);
        } else {
            fill(box, material, box.x, box.y, w, h);
        }
        if (box.shadow != null && box.shadow.inside()) shadow(box, material);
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
            CgUiElements.fill(record, 0, CgUiElements.FILL_GRADIENT, argb,
                    CgCanvasTables.of(canvas.recording).gradients().add(gradient));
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
                CgUiElements.fill(record, 0, box.mask ? CgUiElements.FILL_MASK : CgUiElements.FILL_TEXTURE,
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
            CgUiElements.fill(record, 0, box.mask ? CgUiElements.FILL_MASK : CgUiElements.FILL_TEXTURE,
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
            CgImage drawn = image.sized(dw, dh);
            // The size already decoded is drawn while the right one loads
            if (drawn != image && !drawn.ready() && image.loaded()) cv.loading();
            else image = drawn;
        }
        CgImageTexture kept = CgImageTexture.of(image);
        CgTexture array = kept.texture();
        if (array == null) {
            if (image.error() == null) cv.loading();
            return null;
        }
        pictureLayer = kept.layer();
        if (image.animating()) cv.live();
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
            CgUiElements.fill(record, 0, mask ? CgUiElements.FILL_MASK : CgUiElements.FILL_TEXTURE, argb, 0f);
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

    private void shadow(CgCanvasBox box, CgMaterialInterface material) {
        CgCanvas cv = canvas;
        CgShadow s = box.shadow;
        float[] record = cv.clear();
        boolean inside = s.inside();
        int at = cv.spatial();
        // A blur is in the record's units: device pixels where the transform is baked
        float sigma = s.sigma() * (at == cv.base ? cv.linearScale() : 1f);
        float x = box.x, y = box.y, w = box.w, h = box.h;
        if (inside) {
            // The hole is the box less its border and spread, offset; in the box's units from its corner
            float hx0 = box.borderLeft + s.spread() + s.dx(), hy0 = box.borderTop + s.spread() + s.dy();
            float hx1 = w - box.borderRight - s.spread() + s.dx(), hy1 = h - box.borderBottom - s.spread() + s.dy();
            float kx = cv.kx(at), ky = cv.ky(at);
            CgUiElements.fill(record, 0, CgUiElements.FILL_INSET_SHADOW, s.argb(), sigma);
            CgUiElements.uv(record, 0, hx0 * kx, hy0 * ky, hx1 * kx, hy1 * ky);
            emitShadow(box, material, at, x, y, w, h, 0f, 0f);
        } else {
            CgUiElements.fill(record, 0, CgUiElements.FILL_SHADOW, s.argb(), sigma);
            emitShadow(box, material, at, x + s.dx() - s.spread(), y + s.dy() - s.spread(), w + 2 * s.spread(),
                    h + 2 * s.spread(), s.spread(), 3f * sigma);
        }
    }

    /** A shadow's element; its ink reaches {@code reach} past its rect, in the record's units. */
    private void emitShadow(CgCanvasBox box, CgMaterialInterface material, int at, float x, float y, float w,
                            float h, float grow, float reach) {
        CgCanvas cv = canvas;
        float[] r = cv.rect(at, x, y, w, h, false, reach);
        if (r == null) return;
        radii(box, at, grow);
        cv.finish(at, 1f);
        cv.element(material, null, null, at, r[0] - reach, r[1] - reach, r[2] + reach, r[3] + reach);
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
        radii(box, at, 0f);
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

    /** The box's corners into the record, grown by a shadow's spread. */
    private void radii(CgCanvasBox box, int at, float grow) {
        CgCornerRadii radii = box.radii;
        if (radii == null || radii.isNone()) return;
        float kx = canvas.kx(at), ky = canvas.ky(at);
        CgCornerRadii fit = radii.fitted(box.w, box.h);
        CgUiElements.radii(canvas.record, 0,
                grown(fit.topLeftX(), grow) * kx, grown(fit.topLeftY(), grow) * ky,
                grown(fit.topRightX(), grow) * kx, grown(fit.topRightY(), grow) * ky,
                grown(fit.bottomRightX(), grow) * kx, grown(fit.bottomRightY(), grow) * ky,
                grown(fit.bottomLeftX(), grow) * kx, grown(fit.bottomLeftY(), grow) * ky);
    }

    /** A radius grown by a shadow's spread, as CSS grows it: a square corner stays square. */
    private static float grown(float r, float spread) {
        return r > 0f ? Math.max(0f, r + spread) : 0f;
    }
}
