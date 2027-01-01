package com.crystalgraphics.text.cache;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;
import com.crystalgraphics.freetype.FTBitmap;
import com.crystalgraphics.freetype.FTFace;
import com.crystalgraphics.freetype.FTLoadFlags;
import com.crystalgraphics.freetype.FTRenderMode;
import com.crystalgraphics.freetype.FreeTypeException;
import com.crystalgraphics.freetype.FreeTypeLibrary;
import com.crystalgraphics.msdfgen.FreeTypeMSDFIntegration;
import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.api.font.CgFontVariation;
import com.crystalgraphics.api.font.CgGlyphKey;
import com.crystalgraphics.text.msdf.CgMsdfGenerator;
import com.crystalgraphics.text.shadow.CgShadowCell;
import com.crystalgraphics.text.shadow.CgShadowCoverage;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * FreeType faces and msdfgen fonts of one thread's own, to generate glyphs from without touching a {@code CgFont}'s.
 *
 * <p>Each worker in {@link CgGlyphGenerationExecutor} owns one instance, and {@link CgFontRegistry} one for the
 * glyphs it makes in the frame.
 * It manages thread-local FreeType faces and msdfgen font handles,
 * rasterizing bitmap or MSDF glyphs from {@link CgGlyphGenerationJob}
 * descriptors into {@link CgGlyphGenerationResult} payloads.</p>
 */
final class CgWorkerFontContext {

    private final FreeTypeLibrary ftLibrary;
    /** One face per FONT, keyed by {@link #perFont}: a job sets the size it rasterises at. */
    private final Map<CgFontKey, FTFace> bitmapFaces = new HashMap<CgFontKey, FTFace>();
    /** The size each face was last set to. */
    private final Map<FTFace, Float> sizes = new HashMap<FTFace, Float>();
    private FreeTypeMSDFIntegration msdfIntegration;
    /** Likewise per font: MSDF outlines are loaded in em units and have no size. */
    private final Map<CgFontKey, FreeTypeMSDFIntegration.Font> msdfFonts = new HashMap<CgFontKey, FreeTypeMSDFIntegration.Font>();

    CgWorkerFontContext() {
        this.ftLibrary = FreeTypeLibrary.create();
    }

    /**
     * Instrumented separately from {@code freetype.rasterize}, which covers only the *synchronous*
     * render-thread fallback in {@code CgFontRegistry}. This is the same work on a background
     * worker, and without its own scope it was invisible: a cross-thread report showed MSDF
     * generation but nothing of the bitmap glyphs generated alongside it.
     */
    CgGlyphGenerationResult generateBitmap(CgGlyphGenerationJob job) {
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.ASYNC, "worker.rasterizeBitmap")) {
            return generateBitmapInternal(job);
        }
    }

    private CgGlyphGenerationResult generateBitmapInternal(CgGlyphGenerationJob job) {
        FTFace face = getBitmapFace(job);
        size(face, job.getEffectiveTargetPx());

        CgGlyphKey key = job.getAtlasKey();
        boolean synthesize = key.isSyntheticBold() || key.getSyntheticSkew() != 0;
        int loadFlags = FTLoadFlags.FT_LOAD_DEFAULT;
        boolean useSubPixel = job.getSubPixelBucket() > 0
                && job.getEffectiveTargetPx() < CgGlyphKey.SUB_PIXEL_BUCKET_MAX_PX;
        if (useSubPixel || synthesize) {
            loadFlags = FTLoadFlags.FT_LOAD_NO_BITMAP;
        }
        if (synthesize) loadFlags |= FTLoadFlags.FT_LOAD_NO_HINTING;

        loadGlyphOrFallback(face, key.getGlyphId(), loadFlags);
        CgFontRegistry.applySyntheticStyle(face, key.isSyntheticBold(), key.getSyntheticSkew(),
                job.getEffectiveTargetPx());
        if (useSubPixel) {
            face.outlineTranslate(job.getSubPixelBucket() * 16L, 0L);
        }
        face.renderGlyph(FTRenderMode.FT_RENDER_MODE_NORMAL);

        FTBitmap bitmap = face.getGlyphBitmap();
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        if (width == 0 || height == 0) {
            return CgGlyphGenerationResult.emptyBitmap(
                    job.getSourceFontKey(),
                    job.getAtlasKey(),
                    job.getBitmapRasterKey());
        }

        byte[] pixels = bordered(CgFontRegistry.normalizeBitmapBuffer(bitmap), width, height);
        // Bearing/size MUST come from this bitmap's own left/top/width/height, NOT from
        // FTGlyphMetrics (the outline's sub-pixel-precise bounding box). FreeType hints/
        // grid-fits the outline to the pixel grid during rendering -- a per-glyph, per-size,
        // non-linear adjustment -- and bakes the result into bitmap.left/top/width/height,
        // but FT_Glyph_Metrics is NOT updated to match; it stays the pre-hint "ideal" value.
        // Sizing/positioning the quad from FTGlyphMetrics while its UV rect covers the
        // hint-adjusted bitmap pixels mismatches the two by an amount that varies per glyph
        // outline and per effective pixel size -- exactly the inconsistent, scale-dependent
        // glyph distortion this was causing (worse for synthetic bold/italic, whose
        // embolden/shear further perturbs the hinting-vs-outline divergence).
        float bearingX = bitmap.getLeft() - BORDER;
        float bearingY = bitmap.getTop() + BORDER;
        width += 2 * BORDER;
        height += 2 * BORDER;
        float metricsWidth = width;
        float metricsHeight = height;
        return CgGlyphGenerationResult.bitmap(
                job.getSourceFontKey(),
                job.getAtlasKey(),
                job.getBitmapRasterKey(),
                pixels,
                width,
                height,
                bearingX,
                bearingY,
                metricsWidth,
                metricsHeight);
    }

    /**
     * Blank texels round a bitmap glyph. Without them its quad ends at its ink, so drawn between pixels its edges cannot
     * fade into the next one and jump a whole pixel instead.
     */
    private static final int BORDER = 1;

    private static byte[] bordered(byte[] pixels, int width, int height) {
        int wide = width + 2 * BORDER;
        byte[] out = new byte[wide * (height + 2 * BORDER)];
        for (int row = 0; row < height; row++) {
            System.arraycopy(pixels, row * width, out, (row + BORDER) * wide + BORDER, width);
        }
        return out;
    }

    /**
     * A text-shadow cell, built by its {@link CgShadowCell#build recipe} from this thread's FreeType face
     * and msdfgen font. Its plane bounds are device pixels, so a downsampled cell's texels are stretched
     * back over the glyph's true extent by the same metric scale a glyph uses.
     */
    CgGlyphGenerationResult generateShadowCell(CgGlyphGenerationJob job) {
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.ASYNC, "worker.shadowCell")) {
            CgGlyphKey key = job.getAtlasKey();
            int glyphId = key.getGlyphId();
            float px = job.getEffectiveTargetPx();
            boolean bold = key.isSyntheticBold();
            CgShadowCoverage coverage = key.getShadowCell().build(new CgShadowCell.GlyphSource() {
                @Override
                public CgShadowCoverage coverage() {
                    return unhintedCoverage(getBitmapFace(job), glyphId, px, bold);
                }

                @Override
                public CgShadowCoverage grown(float growPx) {
                    CgMsdfGenerator.TrueDistance d = CgMsdfGenerator.trueDistance(getMsdfFont(job), glyphId, px,
                            growPx, bold);
                    return d == null ? null
                            : CgShadowCoverage.fromDistance(d.distancePx(), d.width(), d.height(), d.left(), d.top(),
                                    growPx);
                }
            });
            if (coverage == null) {
                return CgGlyphGenerationResult.emptyBitmap(job.getSourceFontKey(), key, job.getBitmapRasterKey());
            }
            return CgGlyphGenerationResult.bitmap(job.getSourceFontKey(), key, job.getBitmapRasterKey(),
                    coverage.data(), coverage.width(), coverage.height(),
                    coverage.left(), coverage.top(),
                    coverage.width() * (float) coverage.texel(), coverage.height() * (float) coverage.texel());
        }
    }

    CgGlyphGenerationResult generateMsdf(CgGlyphGenerationJob job) {
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.ASYNC, "worker.msdf")) {
            FreeTypeMSDFIntegration.Font msdfFont = getMsdfFont(job);
            return CgMsdfGenerator.prepareGlyph(
                    job.getAtlasKey(),
                    job.getSourceFontKey(),
                    msdfFont,
                    job.getMsdfAtlasKey(),
                    job.getMsdfConfig());
        }
    }

    void close() {
        for (FreeTypeMSDFIntegration.Font font : msdfFonts.values()) {
            try {
                font.destroy();
            } catch (Exception ignored) {
            }
        }
        msdfFonts.clear();

        if (msdfIntegration != null) {
            try {
                msdfIntegration.destroy();
            } catch (Exception ignored) {
            }
            msdfIntegration = null;
        }

        for (FTFace face : bitmapFaces.values()) {
            try {
                face.destroy();
            } catch (Exception ignored) {
            }
        }
        bitmapFaces.clear();
        sizes.clear();

        try {
            ftLibrary.destroy();
        } catch (Exception ignored) {
        }
    }

    private FTFace getBitmapFace(CgGlyphGenerationJob job) {
        CgFontKey key = perFont(job.getSourceFontKey());
        FTFace cached = bitmapFaces.get(key);
        if (cached != null && !cached.isDestroyed()) {
            return cached;
        }
        FTFace created = job.getFontData().openFace(ftLibrary);
        applyVariations(created, key.getVariations());
        bitmapFaces.put(key, created);
        return created;
    }

    /* Only on a change: setting a size, even the one it has, makes a hinted font run its setup again */
    private void size(FTFace face, float px) {
        Float at = sizes.get(face);
        if (at != null && at == px) return;
        CgFont.setSize(face, px);
        sizes.put(face, px);
    }

    private FreeTypeMSDFIntegration.Font getMsdfFont(CgGlyphGenerationJob job) {
        CgFontKey key = perFont(job.getSourceFontKey());
        FreeTypeMSDFIntegration.Font cached = msdfFonts.get(key);
        if (cached != null && !cached.isDestroyed()) {
            return cached;
        }
        if (msdfIntegration == null) {
            msdfIntegration = FreeTypeMSDFIntegration.create();
        }
        FreeTypeMSDFIntegration.Font created = job.getFontData().openMsdfFont(msdfIntegration);
        applyVariations(created, key.getVariations());
        msdfFonts.put(key, created);
        return created;
    }

    /**
     * The font without its size. Keying by the sized key made a native copy of the font per size per
     * worker, for faces whose size every job sets anyway.
     */
    private static CgFontKey perFont(CgFontKey key) {
        return key.getTargetPx() == 1 ? key : key.withTargetPx(1);
    }

    private static void applyVariations(FTFace face, List<CgFontVariation> variations) {
        if (variations == null || variations.isEmpty()) {
            return;
        }
        face.setVariationCoordinates(toVariationTags(variations), toVariationValues(variations));
    }

    private static void applyVariations(FreeTypeMSDFIntegration.Font font, List<CgFontVariation> variations) {
        if (variations == null || variations.isEmpty()) {
            return;
        }
        font.setVariations(toVariationTags(variations), toVariationValues(variations));
    }

    private static String[] toVariationTags(List<CgFontVariation> variations) {
        String[] tags = new String[variations.size()];
        for (int i = 0; i < variations.size(); i++) {
            tags[i] = variations.get(i).getTag();
        }
        return tags;
    }

    private static float[] toVariationValues(List<CgFontVariation> variations) {
        float[] values = new float[variations.size()];
        for (int i = 0; i < variations.size(); i++) {
            values[i] = variations.get(i).getValue();
        }
        return values;
    }

    /**
     * FreeType's coverage raster at {@code px}, unhinted, synthetic style applied as the bitmap tier applies
     * it: the raster Skia blurs for a glyph's shadow. Unhinted so a shadow matches the distance-field text
     * it most often sits under.
     */
    /** A glyph's coverage for a shadow cell: never sheared, since a shadow's quad takes the slant. */
    private CgShadowCoverage unhintedCoverage(FTFace face, int glyphId, float px, boolean bold) {
        try {
            size(face, px);
            int flags = FTLoadFlags.FT_LOAD_NO_HINTING;
            if (bold) flags |= FTLoadFlags.FT_LOAD_NO_BITMAP;
            face.loadGlyph(glyphId, flags);
            CgFontRegistry.applySyntheticStyle(face, bold, 0, px);
            face.renderGlyph(FTRenderMode.FT_RENDER_MODE_NORMAL);
        } catch (FreeTypeException e) {
            return null;
        }
        FTBitmap bitmap = face.getGlyphBitmap();
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        if (width == 0 || height == 0) return null;
        return new CgShadowCoverage(CgFontRegistry.normalizeBitmapBuffer(bitmap), width, height, bitmap.getLeft(), bitmap.getTop(), 1);
    }

    private static void loadGlyphOrFallback(FTFace face, int glyphIndex, int loadFlags) {
        try {
            face.loadGlyph(glyphIndex, loadFlags);
        } catch (FreeTypeException e) {
            face.loadGlyph(0, loadFlags);
        }
    }
}
