package com.crystalgraphics.api.canvas;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import javax.annotation.Nullable;

import com.crystalgraphics.api.material.CgMaterialInterface;
import com.crystalgraphics.api.paint.CgPaint;
import com.crystalgraphics.api.paint.gradient.CgGradient;
import com.crystalgraphics.api.vector.CgFillRule;
import com.crystalgraphics.api.vector.CgStroke;
import com.crystalgraphics.api.vector.CgStrokeJoin;
import com.crystalgraphics.api.vector.CgVectorPath;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.render.draw.CgInstanceKind;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.ui.CgCanvasPrimitives;
import com.crystalgraphics.render.ui.CgCanvasTables;
import com.crystalgraphics.render.ui.CgUiRecorder;
import com.crystalgraphics.render.ui.element.CgUiElements;
import com.crystalgraphics.render.ui.path.CgPathCache;
import com.crystalgraphics.render.ui.path.CgPathCells;
import com.crystalgraphics.render.ui.path.CgPathFlattener;
import com.crystalgraphics.render.ui.path.CgPathStroker;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;

/**
 * A canvas's vector paths, filled or stroked: each one's exact-area coverage rasterised (into the shared path atlas
 * when it is small, axis-aligned and either on the pixel grid or drawn where it was the last time, else into a sheet or a
 * texture for this frame), then one element painting through it. A brush or grid paints through the path's mask in a layer. The coverage pass and the atlas's cells are
 * shared with SVG icons.
 */
final class CgCanvasPaths {

    /** The least width and height a gradient is laid over: a level line has none, and less loses the shader's precision. */
    private static final float LEAST_SPAN = 1e-3f;
    /** The largest side a path is rasterised at for a frame; what shows is far smaller. */
    private static final int MAX_RASTER = 8192;

    private final CgCanvas canvas;
    /** Records a coverage raster: its own pass, before the element that paints it. */
    final CgUiRecorder coverage = new CgUiRecorder();
    private final CgPathCells cells = new CgPathCells();
    final CgCamera atlasCamera = new CgCamera().screenLens(CgPathCache.SIZE, CgPathCache.SIZE);
    final CgCamera rasterCamera = new CgCamera();

    /** Paths up to this many pixels on a side share a sheet; a larger one has a texture for itself. */
    private static final int SHEET_MAX = 256;
    /** The largest path that has a cell for standing still, in pixels on a side. */
    private static final int STILL_MAX = 256;
    /** A sheet's side: a drawing's first, and the most one grows to. */
    private static final int SHEET_FIRST = 256, SHEET_LAST = 1024;
    /** Positions a pixel is divided into for a cached path off the grid: a thirty-second out at most. */
    private static final int STEPS = 16;

    /**
     * The coverage of the paths drawn for this frame alone, side by side: one raster pass for all of a chunk's, where a
     * texture each would be a pass each. Ended as the chunk that samples it lands.
     */
    private final CgUiRecorder sheet = new CgUiRecorder();
    private final CgCamera sheetCamera = new CgCamera();
    @Nullable private CgGraphTexture sheetTexture;
    private int sheetSize, sheetX, sheetY, sheetRow;

    /** The cells the open atlas pass builds, opened to every canvas once it has executed. */
    private final List<CgPathCache.Entry> building = new ArrayList<>();
    @Nullable private CgGraphTexture buildingIn;
    private final Runnable landing = this::land;

    /** Which paths were drawn, by hash: in which turn last, and whether one shortly before it drew them too. */
    private final int[] seen = new int[1 << 13], seenIn = new int[1 << 13];
    private final boolean[] seenBefore = new boolean[1 << 13];
    private int turn = 1;

    CgCanvasPaths(CgCanvas canvas) {
        this.canvas = canvas;
    }

    /** A new turn of the canvas. */
    void begin() {
        canvas.recorder.beforeLand = landing;
        turn++;
    }

    /** Whether {@code hash} was drawn in one of the last few turns; it has been in this one from now. */
    private boolean seen(int hash) {
        int mask = seen.length - 1, stalest = -1;
        for (int i = 0, at = hash * 0x9E3779B9 >>> 19; i < 8; i++, at = at + 1 & mask) {
            if (seen[at] == hash && seenIn[at] != 0) {
                if (seenIn[at] != turn) seenBefore[at] = seenIn[at] >= turn - 4;
                seenIn[at] = turn;
                return seenBefore[at];
            }
            if (stalest < 0 || seenIn[at] < seenIn[stalest]) stalest = at;
        }
        seen[stalest] = hash;
        seenIn[stalest] = turn;
        seenBefore[stalest] = false;
        return false;
    }

    /** Ends the passes the next chunk samples. */
    private void land() {
        if (sheetTexture != null) {
            sheet.end();
            sheetTexture = null;
        }
        if (buildingIn != null) {
            coverage.end();
            CgPathCache.Entry[] built = building.toArray(new CgPathCache.Entry[0]);
            CgGraphTexture atlas = buildingIn;
            building.clear();
            buildingIn = null;
            canvas.recording.callback("cg.path.ready", null, () -> {
                for (CgPathCache.Entry cell : built) CgPathCache.SHARED.ready(cell);
            }, atlas);
        }
    }

    /** Room for {@code w} by {@code h} in the open sheet, or in a new one; {@link #sheetX}, {@link #sheetY} is its corner. */
    private void sheetRoom(int w, int h) {
        if (sheetTexture != null) {
            if (sheetX + w > sheetSize) {
                sheetX = 0;
                sheetY += sheetRow;
                sheetRow = 0;
            }
            if (sheetY + h <= sheetSize) {
                sheetRow = Math.max(sheetRow, h);
                return;
            }
            sheet.end();
            sheetSize = Math.min(sheetSize * 2, SHEET_LAST);
        } else {
            sheetSize = Math.max(SHEET_FIRST, Integer.highestOneBit(Math.max(w, h) * 2 - 1));
        }
        sheetTexture = CgGraphTexture.transientTexture("canvas_paths", CgTextureDesc.of(sheetSize, sheetSize, CgPathCache.FORMAT));
        sheet.begin(canvas.recording, sheetTexture, CgLoad.CLEAR, sheetCamera.screenLens(sheetSize, sheetSize));
        sheetX = 0;
        sheetY = 0;
        sheetRow = h;
    }

    /**
     * Where a path's raster starts and how long it is along one axis, {@code corner} and {@code size} being its whole
     * extent: cut to the clip {@code lo} to {@code hi} when there is a simple one, and never past {@link #MAX_RASTER}.
     * A size of zero or less says nothing shows.
     */
    static int[] window(int corner, int size, float lo, float hi, boolean clipped) {
        int start = corner, end = corner + size;
        if (clipped) {
            start = Math.max(start, (int) Math.floor(lo));
            end = Math.min(end, (int) Math.ceil(hi));
        }
        return new int[] {start, Math.min(end - start, MAX_RASTER)};
    }

    /** How far a stroke's ink reaches past its path: its half-width, a miter or a square cap further. */
    static float reach(@Nullable CgStroke stroke) {
        return stroke == null ? 0f : stroke.width() * 0.5f
                * Math.max(1.4142135f, stroke.join() == CgStrokeJoin.MITER ? stroke.miterLimit() : 1f);
    }

    /** Drops what is recorded and not landed, and the atlas cells this canvas claimed: they will never be built. */
    void abandon() {
        coverage.abandon();
        sheet.abandon();
        sheetTexture = null;
        building.clear();
        buildingIn = null;
        CgPathCache.SHARED.abandon(canvas);
    }

    /** Paths drawn from the atlas, and those rasterised for their frame alone, by why. */
    private static final int PATH_CACHED = CgTrace.name("paths-cached"), PATH_PENDING = CgTrace.name("paths-drawn-pending"),
            PATH_LARGE = CgTrace.name("paths-drawn-large"), PATH_TURNED = CgTrace.name("paths-drawn-turned"),
            PATH_OFF_GRID = CgTrace.name("paths-drawn-off-grid");

    /** {@code path} filled ({@code stroke} null) or stroked in {@code paint}, the element drawn as {@code material}. */
    void draw(CgVectorPath path, @Nullable CgStroke stroke, CgPaint paint, CgMaterialInterface material) {
        CgCanvas cv = canvas;
        if (cv.recording == null) throw new IllegalStateException("drawing on a canvas that records nowhere: begin() first");
        if (!(paint instanceof CgPaint.Solid) && !(paint instanceof CgGradient)) {
            paintThrough(path, stroke, paint);
            return;
        }
        if (path.isEmpty() || cv.opacity <= 0f) return;
        if (cv.listPath(path, stroke, paint, material)) return;
        float a = cv.a, b = cv.b, c = cv.c, d = cv.d, tx = cv.tx, ty = cv.ty;
        float scale = (float) Math.sqrt(Math.max(a * a + b * b, c * c + d * d));
        if (!(scale > 0f)) return;
        float fade = 1f;
        if (stroke != null && stroke.width() * scale < 1f) {
            // A hairline: a device pixel wide, faded by how much thinner it is
            fade = stroke.width() * scale;
            stroke = stroke.width(1f / scale);
        }
        float reach = reach(stroke);
        float lx0 = path.minX() - reach, ly0 = path.minY() - reach, lx1 = path.maxX() + reach, ly1 = path.maxY() + reach;
        boolean onGrid = cv.snap;
        // Off the grid, a path worth a cell is one drawn at this very place the last time: a moving one would claim a
        // cell a frame
        boolean inPlace = !onGrid && !cv.subpixelPaths;
        int most = inPlace ? STILL_MAX : CgPathCache.MAX_PX;
        boolean small = b == 0f && c == 0f && a > 0f && d > 0f && (lx1 - lx0) * a <= most && (ly1 - ly0) * d <= most;
        inPlace &= small;
        float fx = 0f, fy = 0f;
        if (inPlace) {
            fx = (float) Math.rint((tx - Math.floor(tx)) * STEPS) / STEPS;
            fy = (float) Math.rint((ty - Math.floor(ty)) * STEPS) / STEPS;
            inPlace = seen(((((path.hashCode() * 31 + Objects.hashCode(stroke)) * 31 + Float.floatToIntBits(a)) * 31
                    + Float.floatToIntBits(d)) * 31 + (int) (fx * STEPS)) * 31 + (int) (fy * STEPS));
        }
        boolean cached = small && (onGrid || cv.subpixelPaths || inPlace);
        CgPathCache.Entry cell = null;
        // A cached path sits on the pixel grid: its translation snapped, its raster built without it, or with the part of
        // a pixel it stood at. Off the grid (a picture's) the raster is the same and lands where the transform says, filtered
        float rtx = inPlace ? fx : cached ? 0f : tx, rty = inPlace ? fy : cached ? 0f : ty;
        float placeX = inPlace ? (float) Math.floor(tx) : cached ? (onGrid ? Math.round(tx) : tx) : 0f;
        float placeY = inPlace ? (float) Math.floor(ty) : cached ? (onGrid ? Math.round(ty) : ty) : 0f;
        float[] bounds = cv.affineBounds(lx0, ly0, lx1, ly1, a, b, c, d, rtx, rty);
        int cornerX = (int) Math.floor(bounds[0]) - CgPathCache.PAD, cornerY = (int) Math.floor(bounds[1]) - CgPathCache.PAD;
        int w = (int) Math.ceil(bounds[2]) + CgPathCache.PAD - cornerX, h = (int) Math.ceil(bounds[3]) + CgPathCache.PAD - cornerY;
        float ex0 = placeX + cornerX, ey0 = placeY + cornerY, ex1 = ex0 + w, ey1 = ey0 + h;
        if (cv.clippedOut(ex0, ey0, ex1, ey1)) return;
        boolean cut = false;
        if (!cached) {
            // A path much larger than what shows is rasterised through the clip: whole, a 256-unit rect under a 75 times
            // scale is a 19,200 pixel texture, which no device holds
            boolean clipped = cv.clipNode == cv.base;
            int[] across = window(cornerX, w, cv.clipX0, cv.clipX1, clipped), down = window(cornerY, h, cv.clipY0, cv.clipY1, clipped);
            cut = across[1] != w || down[1] != h;
            cornerX = across[0];
            w = across[1];
            cornerY = down[0];
            h = down[1];
            if (w <= 0 || h <= 0) return;
            ex0 = cornerX;
            ey0 = cornerY;
            ex1 = ex0 + w;
            ey1 = ey0 + h;
        }

        CgGraphTexture texture;
        float u0, v0, u1, v1;
        if (cached) cell = cell(path, inPlace ? new Placed(stroke, fx, fy) : stroke, w, h, !inPlace);
        if (cell != null) {
            texture = cell.texture();
            if (cell.takeBuild()) build(cell, path, stroke, cornerX, cornerY, rtx, rty);
            u0 = cell.x() / (float) CgPathCache.SIZE;
            u1 = (cell.x() + w) / (float) CgPathCache.SIZE;
            // A render target's row 0 is its bottom
            v0 = 1f - cell.y() / (float) CgPathCache.SIZE;
            v1 = 1f - (cell.y() + h) / (float) CgPathCache.SIZE;
            cv.pathDraws++;
            CgTrace.add(CgChannels.GL, PATH_CACHED, 1);
        } else {
            CgTrace.add(CgChannels.GL, cached ? PATH_PENDING : b != 0f || c != 0f || !(a > 0f && d > 0f) ? PATH_TURNED
                    : !small ? PATH_LARGE
                    : PATH_OFF_GRID, 1);
            if (w <= SHEET_MAX && h <= SHEET_MAX && !cut) {
                // Before the sheet: beginning the canvas's pass lands what is open
                cv.pass();
                sheetRoom(w, h);
                texture = sheetTexture;
                raster(sheet, false, path, stroke, a, b, c, d, rtx - cornerX + sheetX, rty - cornerY + sheetY,
                        sheetX, sheetY, sheetX + w, sheetY + h);
                float side = sheetSize;
                u0 = sheetX / side;
                u1 = (sheetX + w) / side;
                v0 = 1f - sheetY / side;
                v1 = 1f - (sheetY + h) / side;
                sheetX += w;
            } else {
                canvas.recorder.end();
                texture = CgGraphTexture.transientTexture("canvas_path", CgTextureDesc.of(w, h, CgPathCache.FORMAT));
                coverage.begin(canvas.recording, texture, CgLoad.CLEAR, rasterCamera.screenLens(w, h));
                raster(coverage, true, path, stroke, a, b, c, d, rtx - cornerX, rty - cornerY, 0f, 0f, w, h);
                coverage.end();
                u0 = 0f;
                u1 = 1f;
                v0 = 1f;
                v1 = 0f;
            }
        }

        cv.pass();
        float[] record = cv.clear();
        int tint = (Math.round(255f * fade) << 24) | 0x00FFFFFF;
        float gain = 1f;
        if (paint instanceof CgPaint.Solid solid) {
            CgUiElements.fill(record, 0, CgUiElements.FILL_COLOR, CgCanvas.mul(solid.argb(), tint), 0f);
            gain = solid.intensity();
        } else {
            CgUiElements.fill(record, 0, CgUiElements.FILL_GRADIENT, tint,
                    CgCanvasTables.of(cv.recording).gradients()
                            .add(((CgGradient) paint).scaled(cv.kx(cv.base), cv.ky(cv.base))));
        }
        CgUiElements.uv(record, 0, u0, v0, u1, v1);
        paintFrame(record, path, ex0, ey0, cached, placeX, placeY);
        CgUiElements.rect(record, 0, ex0, ey0, ex1, ey1);
        cv.finish(cv.base, gain);
        cv.element(material, texture, null, cv.base, ex0, ey0, ex1, ey1);
    }

    /** A brush or grid on a path: the paint over the path's bounds, in a layer masked by its fill or its stroke. */
    private void paintThrough(CgVectorPath path, @Nullable CgStroke stroke, CgPaint paint) {
        float reach = reach(stroke);
        float x = path.minX() - reach, y = path.minY() - reach;
        float w = path.maxX() - path.minX() + 2f * reach, h = path.maxY() - path.minY() + 2f * reach;
        try (CgCanvasLayer l = canvas.layer(x, y, w, h).mask(path)) {
            l.maskStroke = stroke;
            canvas.box(x, y, w, h).fill(paint).draw();
        }
    }

    /** A path's stroke, null for a fill, and the part of a pixel it stands at: what a cell off the grid is drawn with. */
    private record Placed(@Nullable CgStroke stroke, float x, float y) {
    }

    /** The cell for a cached path: claimed, built or pending; null when this canvas rasterises it for its frame. */
    @Nullable
    private CgPathCache.Entry cell(CgVectorPath path, @Nullable Object style, int w, int h, boolean insists) {
        CgPathCache.Key key = new CgPathCache.Key(path, style, canvas.a, canvas.d);
        CgPathCache.Entry cell = CgPathCache.SHARED.find(key);
        if (cell == null) cell = CgPathCache.SHARED.claim(key, w, h, canvas, insists);
        // Another canvas's cell, not built yet: drawing it would read a build that may not have executed
        if (cell == null || !cell.ready() && cell.owner() != canvas) return null;
        return cell;
    }

    /** A claimed cell's raster, recorded into this recording with the chunk's other new cells, in one pass. */
    private void build(CgPathCache.Entry cell, CgVectorPath path, @Nullable CgStroke stroke, int cornerX, int cornerY,
                       float rtx, float rty) {
        CgGraphTexture atlas = atlasFor(cell);
        cell.origin(-cornerX, -cornerY);
        if (buildingIn != atlas) {
            // The canvas's pass may have read the atlas: this one writes it after, and the next reads what it wrote
            canvas.recorder.end();
            canvas.pass();
            coverage.begin(canvas.recording, atlas, CgLoad.load(), atlasCamera);
            // Coverage adds, and an atlas cell outlives the frame: a compositor's redraw would thicken it
            coverage.once();
            buildingIn = atlas;
        }
        raster(coverage, false, path, stroke, canvas.a, 0f, 0f, canvas.d, rtx + cell.x() - cornerX, rty + cell.y() - cornerY,
                cell.x(), cell.y(), cell.x() + cell.width(), cell.y() + cell.height());
        building.add(cell);
    }

    /**
     * A claimed cell's atlas, its generation's release and clear recorded first when this canvas owes them: the clear
     * opens the generation to every canvas once it has executed.
     */
    CgGraphTexture atlasFor(CgPathCache.Entry cell) {
        CgGraphTexture atlas = cell.texture();
        CgGraphTexture released = cell.takeRelease();
        if (released != null) canvas.recording.release(released);
        if (cell.takeClear()) {
            canvas.recorder.end();
            canvas.recording.raster("path-atlas-clear").color(atlas, CgLoad.CLEAR).camera(atlasCamera).once().end();
            CgPathCache.Generation generation = cell.generation();
            canvas.recording.callback("cg.path.atlas-ready", null, () -> CgPathCache.SHARED.ready(generation), atlas);
        }
        return atlas;
    }

    /**
     * Draws {@code path}'s exact-area coverage under the affine with {@code into}, inside the rect given; {@code alone}
     * opens its pass with nothing to draw too, for its clear.
     */
    private void raster(CgUiRecorder into, boolean alone, CgVectorPath path, @Nullable CgStroke stroke, float ra, float rb,
                        float rc, float rd, float rtx, float rty, float x0, float y0, float x1, float y1) {
        List<CgPathFlattener.Contour> local = CgPathFlattener.flatten(path, ra, rb, rc, rd, rtx, rty);
        boolean evenOdd = false;
        if (stroke != null) {
            float scale = (float) Math.sqrt(Math.max(ra * ra + rb * rb, rc * rc + rd * rd));
            local = CgPathStroker.outline(local, stroke, CgPathFlattener.TOLERANCE / scale);
        } else {
            evenOdd = path.fillRule() == CgFillRule.EVEN_ODD;
        }
        List<CgPathFlattener.Contour> device = CgPathFlattener.transform(local, ra, rb, rc, rd, rtx, rty);
        int n = cells.fill(device, evenOdd, 0f, 0f);
        if (n > 0) {
            into.draw(CgInstanceKind.CURVE, CgCanvasPrimitives.coverage(), null, null, null, 0, cells.records(), 0, n,
                    x0, y0, x1, y1);
        } else if (alone) {
            into.openPass();
        }
    }

    /**
     * The element's paint frame: from a pixel's offset from its corner {@code (ex0, ey0)} to the path's own box, 0 to
     * 1, through the transform's inverse. A cached path's translation is its snapped place.
     */
    private void paintFrame(float[] record, CgVectorPath path, float ex0, float ey0, boolean cached, float placeX, float placeY) {
        CgCanvas cv = canvas;
        float a = cv.a, b = cv.b, c = cv.c, d = cv.d;
        float det = a * d - b * c;
        float ia = d / det, ib = -b / det, ic = -c / det, id = a / det;
        float ttx = cached ? placeX : cv.tx, tty = cached ? placeY : cv.ty;
        float bw = Math.max(path.maxX() - path.minX(), LEAST_SPAN), bh = Math.max(path.maxY() - path.minY(), LEAST_SPAN);
        // local = inverse * (corner + e - t); unit = (local - min) / size
        float ox = ex0 - ttx, oy = ey0 - tty;
        float lx = ia * ox + ic * oy, ly = ib * ox + id * oy;
        CgUiElements.paintFrame(record, 0, ia / bw, ib / bh, ic / bw, id / bh, (lx - path.minX()) / bw,
                (ly - path.minY()) / bh, bw, bh);
    }
}
