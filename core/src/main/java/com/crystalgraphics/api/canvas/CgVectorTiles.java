package com.crystalgraphics.api.canvas;

import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.api.texture.CgSampler;
import com.crystalgraphics.api.texture.CgTextures;
import com.crystalgraphics.svg.SvgPicture;
import com.crystalgraphics.gpu.resource.CgTexture2DArray;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.render.CgRenderer;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRecording;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An SVG drawn once into a texture of its own, to be repeated: what a {@code pattern()} of an {@code .svg} samples. The
 * canvas's SVG renderer draws it, so it matches the same file drawn as an icon.
 *
 * <pre>{@code
 * SvgPicture svg = SvgPicture.of("mymod:ui/patterns/star.svg");
 * CgTexture2DArray tile = CgVectorTiles.of(svg, canvas.deviceSize(32, 32), canvas.deviceSize(32, 32));
 * if (tile == null) canvas.loading();            // drawn at the next frame's start
 * else canvas.box(x, y, w, h).fill(CgBrush.texture(tile).premultiplied(true)).draw();
 * }</pre>
 *
 * <ul>
 *   <li>One layer, premultiplied alpha, row 0 the top of the picture, wrapping and filtered.</li>
 *   <li>A size is rounded up to a half-octave of the longer side, so a zoom makes a few tiles, not one a frame.</li>
 *   <li>Any thread asks. The least recently asked tile past {@value #MOST} is released.</li>
 * </ul>
 */
public final class CgVectorTiles {

    private static final int MIN_SIDE = 8, MAX_SIDE = 1024, MOST = 64, BUILDS_PER_FRAME = 8;

    private record Key(SvgPicture svg, int width, int height) {
    }

    private static final class Tile {
        @Nullable
        CgTexture2DArray texture;
        boolean queued = true;
    }

    // Under this class's lock. Access order: the eldest is the one longest unasked
    private static final Map<Key, Tile> TILES = new LinkedHashMap<>(32, 0.75f, true);
    private static final List<Key> QUEUE = new ArrayList<>();

    // The render thread's
    @Nullable
    private static CgRecording recording;
    @Nullable
    private static CgCanvas canvas;

    private CgVectorTiles() {
    }

    /**
     * {@code svg} drawn to fill a tile of about {@code width x height} device pixels; null until it is made, which asking
     * queues.
     */
    @Nullable
    public static synchronized CgTexture2DArray of(SvgPicture svg, int width, int height) {
        int longer = Math.max(width, height);
        if (longer <= 0 || svg.width() <= 0f || svg.height() <= 0f) return null;
        double step = Math.max(0, Math.ceil(2 * Math.log((double) Math.min(longer, MAX_SIDE) / MIN_SIDE) / Math.log(2) - 1e-6));
        double fit = Math.min(MAX_SIDE, MIN_SIDE * Math.pow(2, step / 2)) / longer;
        Key key = new Key(svg, Math.max(1, (int) Math.round(width * fit)), Math.max(1, (int) Math.round(height * fit)));
        Tile tile = TILES.get(key);
        if (tile == null) {
            TILES.put(key, tile = new Tile());
            QUEUE.add(key);
            evict();
        }
        return tile.queued ? null : tile.texture;
    }

    private static void evict() {
        for (Iterator<Tile> each = TILES.values().iterator(); TILES.size() > MOST && each.hasNext(); ) {
            Tile tile = each.next();
            if (tile.queued) continue;
            if (tile.texture != null) tile.texture.release();
            each.remove();
        }
    }

    /** Draws what was asked for since the last call. The engine's, once a frame on the render thread. */
    public static void buildQueued() {
        List<Key> batch;
        synchronized (CgVectorTiles.class) {
            if (QUEUE.isEmpty()) return;
            List<Key> next = QUEUE.subList(0, Math.min(BUILDS_PER_FRAME, QUEUE.size()));
            batch = new ArrayList<>(next);
            next.clear();
        }
        if (recording == null) recording = new CgRecording();
        if (canvas == null) canvas = new CgCanvas();
        CgRecording rec = recording;
        rec.reset();
        List<CgTexture2DArray> made = new ArrayList<>(batch.size());
        for (Key key : batch) {
            int w = key.width(), h = key.height();
            CgTexture2DArray texture = CgTexture2DArray
                    .create("vectorTile", CgTextureDesc.array(w, h, 1, CgFormat.RGBA8_UNORM))
                    .sampler(CgSampler.BILINEAR_WRAP);
            made.add(texture);
            CgGraphTexture target = CgGraphTexture.imported("vectorTile", CgTextures.target("vectorTile", texture, null));
            canvas.begin(rec, target, CgLoad.CLEAR, CgCamera.screen(w, h), 1f);
            // A canvas leaves its top row last in a texture, so it draws upside down for row 0 to be the top
            canvas.translate(0f, h).scale(1f, -1f);
            // Filled edge to edge: canvas.svg keeps the file's shape, and the tile already has it
            canvas.svg(key.svg(), 0f, 0f, w, h);
            canvas.end();
        }
        CgRenderer.executeNow(rec);
        synchronized (CgVectorTiles.class) {
            for (int i = 0; i < batch.size(); i++) {
                Tile tile = TILES.get(batch.get(i));
                if (tile == null) {
                    made.get(i).release();
                    continue;
                }
                tile.texture = made.get(i);
                tile.queued = false;
            }
        }
    }

    /** Releases every tile: at the engine's teardown. */
    public static synchronized void releaseAll() {
        for (Tile tile : TILES.values()) {
            if (tile.texture != null) tile.texture.release();
        }
        TILES.clear();
        QUEUE.clear();
        recording = null;
        canvas = null;
    }
}
