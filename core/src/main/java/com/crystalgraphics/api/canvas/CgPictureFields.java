package com.crystalgraphics.api.canvas;

import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.font.CgGlyphKey;
import com.crystalgraphics.api.font.CgGlyphPlacement;
import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.render.CgFrameClock;
import com.crystalgraphics.text.atlas.CgGlyphAtlas;
import com.crystalgraphics.render.ui.effect.CgAlphaDistanceField;
import com.crystalgraphics.util.io.CgTextureIO;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Pictures' silhouettes as distance fields, for drawing a picture's outline, glows and shadows
 * ({@code CgCanvas.pictureEffects}). A picture file's field is built once on a worker, then placed in an atlas of its
 * own, so a picture never takes a glyph's place.
 *
 * <pre>{@code
 * CgPictureField field = CgPictureFields.of("mymod:textures/gui/icon.png");   // null until built
 * if (field == null) canvas.loading();
 * else canvas.pictureEffects(field, x, y, w, h, style, tint, false);           // what draws under the picture
 * }</pre>
 *
 * <ul>
 *   <li>Asked on any thread; never waits. A path that fails to load is logged once and stays null.</li>
 *   <li>The field is at most {@link #MAX_TEXELS} texels on its long side, with a range of {@link #RANGE} texels: an
 *       effect reaches half the range past the edge, in the picture's own proportion.</li>
 * </ul>
 */
public final class CgPictureFields {

    private static final Logger LOGGER = Logger.getLogger(CgPictureFields.class.getName());

    /** The most texels a picture's long side becomes in its field. */
    public static final int MAX_TEXELS = 96;
    /** The field's range in texels: an effect reaches half of it past the picture's edge. */
    public static final float RANGE = 48f;

    private static final Map<String, Entry> ENTRIES = new ConcurrentHashMap<>();
    @Nullable private static CgGlyphAtlas atlas;

    private CgPictureFields() {
    }

    /** {@code path}'s field, as {@link CgTextureIO#load} reads it; null while it builds or if the picture failed. */
    @Nullable
    public static CgPictureField of(String path) {
        return of(path, () -> {
            CgTextureIO.CgImageData image = CgTextureIO.load(path);
            if (image == null) return null;
            ByteBuffer pixels = image.pixels();
            int w = image.width(), h = image.height(), channels = image.channels();
            byte[] alpha = new byte[w * h];
            for (int i = 0; i < alpha.length; i++) alpha[i] = channels == 4 ? pixels.get(i * 4 + 3) : (byte) 0xFF;
            return new Alpha(alpha, w, h);
        });
    }

    /**
     * The field of any picture, by a key naming it: a region of a sheet, a rasterised icon, a picture read back from
     * the GPU. {@code alpha} runs once, on a worker; null from it means the picture failed.
     *
     * <pre>{@code
     * CgPictureField f = CgPictureFields.of("mymod:sheet#heart", () -> new CgPictureFields.Alpha(bytes, 16, 16));
     * }</pre>
     */
    @Nullable
    public static CgPictureField of(String key, Supplier<Alpha> alpha) {
        Entry e = ENTRIES.get(key);
        if (e == null) e = ENTRIES.computeIfAbsent(key, k -> new Entry(k, alpha));
        return e.placed();
    }

    /** A picture's coverage: one byte a pixel, row-major from the top. */
    public record Alpha(byte[] alpha, int width, int height) {
    }

    /** Drops every field and the atlas: at the engine's teardown, beside the font registry's. */
    public static synchronized void releaseAll() {
        ENTRIES.clear();
        if (atlas != null) {
            atlas.delete();
            atlas = null;
        }
    }

    /** One picture's field: its build, then its placement, placed again if the atlas ever drops it. */
    private static final class Entry {
        final String path;
        final CgJob<CgAlphaDistanceField> build;
        @Nullable CgPictureField field;
        boolean failed;

        Entry(String path, Supplier<Alpha> alpha) {
            this.path = path;
            this.build = CgJob.run(() -> {
                Alpha a = alpha.get();
                return a == null ? null : CgAlphaDistanceField.of(a.alpha(), a.width(), a.height(), MAX_TEXELS, RANGE);
            });
        }

        @Nullable
        synchronized CgPictureField placed() {
            if (failed || !build.isDone()) return null;
            CgAlphaDistanceField f = build.result();
            if (f == null) {
                failed = true;
                LOGGER.log(Level.WARNING, "a picture's silhouette draws nothing: " + path + " did not load");
                return null;
            }
            long frame = CgFrameClock.frameIndex();
            CgGlyphKey key = new CgGlyphKey(new CgFontKey("picture:" + path, CgFontStyle.REGULAR, f.width()), 0, true);
            CgGlyphAtlas a = atlas();
            CgGlyphPlacement p = a.get(key, frame);
            if (p == null) {
                // Plane bounds are the field's own texels, top down: the picture is the field less its padding
                p = a.allocateMsdf(key, f.texels(), f.width(), f.height(), 0f, 0f, 0f, f.height(), f.width(), 0f,
                        f.width(), f.height(), f.range(), frame);
                if (p == null) {
                    failed = true;
                    LOGGER.log(Level.WARNING, "a picture's silhouette draws nothing: " + path + "'s field is larger than"
                            + " an atlas page");
                    return null;
                }
            }
            if (field == null || field.placement() != p) field = new CgPictureField(p, f.pad(), f.width(), f.height());
            return field;
        }
    }

    private static synchronized CgGlyphAtlas atlas() {
        if (atlas == null) {
            atlas = CgGlyphAtlas.createForRegistry(1024, 1024, CgGlyphAtlas.Type.MTSDF, 2, CgGlyphAtlas.DEFAULT_MAX_PAGES);
        }
        return atlas;
    }
}
