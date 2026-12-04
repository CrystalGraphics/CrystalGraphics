package com.crystalgraphics.text.cache;

import com.crystalgraphics.api.text.CgGlyphPicture;
import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.font.CgGlyphKey;
import com.crystalgraphics.api.font.CgGlyphPlacement;
import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;
import com.crystalgraphics.text.atlas.CgGlyphAtlas;
import com.crystalgraphics.text.shadow.CgShadowCell;
import com.crystalgraphics.text.shadow.CgShadowCoverage;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.io.CgTextureIO;
import com.crystalgraphics.util.io.CgTextureIO.CgImageData;
import com.crystalgraphics.util.trace.CgChannels;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.util.HashSet;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Emoji pictures as glyphs: each scaled on a worker for the pixel size it is drawn at, into its own colour
 * atlas, and its shadow cells into the bitmap atlas. The registry's, under its monitor; only the finished queue is
 * touched off it.
 */
final class CgEmojiGlyphs {

    private static final Logger LOGGER = LogManager.getLogger("CrystalGraphics");

    private static final String FONT = "crystalgraphics:emoji";

    /** A finished cell for the atlas {@code key} belongs to; no texels where there is nothing to place. */
    private record Cell(CgGlyphKey key, byte[] texels, int width, int height, float left, float top, float planeWidth,
                        float planeHeight) {
    }

    private final Queue<Cell> done = new ConcurrentLinkedQueue<>();
    private final Set<CgGlyphKey> pending = new HashSet<>();
    private final AtomicInteger working = new AtomicInteger();
    private CgGlyphAtlas atlas;

    @Nullable
    CgGlyphAtlas atlas() {
        return atlas;
    }

    /** The picture at {@code emPx}, or null while a worker makes it. */
    @Nullable
    CgGlyphPlacement resolve(CgGlyphPicture emoji, int emPx, long frame, int atlasSize) {
        int px = cellPx(emoji, emPx);
        CgGlyphKey key = key(emoji, px);
        if (atlas == null) {
            atlas = CgGlyphAtlas.createForRegistry(atlasSize, atlasSize, CgGlyphAtlas.Type.COLOUR);
        }
        CgGlyphPlacement cached = atlas.get(key, frame);
        if (cached == null) submit(key, () -> picture(emoji, key, px));
        return cached;
    }

    /** The picture's shadow cell, from {@code bitmaps}, or null while a worker makes it. */
    @Nullable
    CgGlyphPlacement resolveShadow(CgGlyphPicture emoji, int emPx, CgShadowCell cell, long frame, CgGlyphAtlas bitmaps) {
        CgGlyphKey key = key(emoji, emPx).withShadowCell(cell);
        CgGlyphPlacement cached = bitmaps.get(key, frame);
        if (cached == null) submit(key, () -> shadow(emoji, key, emPx));
        return cached;
    }

    boolean hasFinished() {
        return !done.isEmpty();
    }

    /** Places what workers have finished. */
    void commit(long frame, CgGlyphAtlas bitmaps) {
        for (Cell c; (c = done.poll()) != null; ) {
            pending.remove(c.key());
            CgGlyphAtlas into = c.key().getShadowCell() != null ? bitmaps : atlas;
            if (c.texels() == null) {
                // Recorded, so a picture that will not decode is not asked for every frame
                into.markEmpty(c.key());
            } else if (c.key().getShadowCell() != null) {
                into.allocateBitmap(c.key(), c.texels(), c.width(), c.height(), c.left(), c.top(), c.planeWidth(),
                        c.planeHeight(), frame);
            } else {
                into.allocateMsdf(c.key(), c.texels(), c.width(), c.height(), c.left(), c.top(), c.left(),
                        c.top() - c.planeHeight(), c.left() + c.planeWidth(), c.top(), c.planeWidth(),
                        c.planeHeight(), 0f, frame);
            }
        }
    }

    /** How many cells are asked for and not yet finished. */
    int working() {
        return working.get();
    }

    void delete() {
        if (atlas != null && !atlas.isDeleted()) atlas.delete();
    }

    private static int cellPx(CgGlyphPicture emoji, int emPx) {
        // Never above the picture itself: drawn larger, it is magnified
        float side = Math.max(emoji.boxWidth(), emoji.boxHeight());
        return Math.max(1, Math.min(emPx, (int) (emoji.maxPx() / side)));
    }

    private static CgGlyphKey key(CgGlyphPicture emoji, int px) {
        return new CgGlyphKey(new CgFontKey(FONT, CgFontStyle.REGULAR, px), emoji.serial(), false);
    }

    private void submit(CgGlyphKey key, Maker maker) {
        if (!pending.add(key)) return;
        working.incrementAndGet();
        CgJob.executor(CgJobLane.INTERACTIVE).execute(() -> {
            Cell cell = null;
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.ASYNC, "worker.emoji")) {
                cell = maker.make();
            } catch (RuntimeException e) {
                LOGGER.warn("[crystalgraphics] emoji: a picture would not scale: {}", e.toString());
            } finally {
                done.add(cell != null ? cell : new Cell(key, null, 0, 0, 0f, 0f, 0f, 0f));
                working.decrementAndGet();
            }
        });
    }

    private interface Maker {
        Cell make();
    }

    /** The picture contained in an {@code px} square, premultiplied, inside a transparent texel border. */
    private static Cell picture(CgGlyphPicture emoji, CgGlyphKey key, int px) {
        Scaled s = scale(emoji, px);
        if (s == null) return null;
        int width = s.width + 2, height = s.height + 2;
        byte[] texels = new byte[width * height * 4];
        for (int y = 0; y < s.height; y++) {
            System.arraycopy(s.rgba, y * s.width * 4, texels, ((y + 1) * width + 1) * 4, s.width * 4);
        }
        float left = s.left - 1f;
        float top = s.top + 1f;
        return new Cell(key, texels, width, height, left, top, width, height);
    }

    /** As a glyph's shadow cell, from the picture's alpha. It has no outline to grow. */
    private static Cell shadow(CgGlyphPicture emoji, CgGlyphKey key, int px) {
        Scaled s = scale(emoji, px);
        if (s == null) return null;
        byte[] alpha = new byte[s.width * s.height];
        for (int i = 0; i < alpha.length; i++) alpha[i] = s.rgba[i * 4 + 3];
        CgShadowCoverage shape = new CgShadowCoverage(alpha, s.width, s.height,
                Math.round(s.left), Math.round(s.top), 1);
        CgShadowCoverage built = key.getShadowCell().build(new CgShadowCell.GlyphSource() {
            @Override
            public CgShadowCoverage coverage() {
                return shape;
            }

            @Override
            public CgShadowCoverage grown(float growPx) {
                return null;
            }
        });
        if (built == null) return null;
        return new Cell(key, built.data(), built.width(), built.height(), built.left(), built.top(),
                built.width() * (float) built.texel(), built.height() * (float) built.texel());
    }

    /** Premultiplied pixels and where their top-left goes from the glyph's origin, y up. */
    private record Scaled(byte[] rgba, int width, int height, float left, float top) {
    }

    /** The picture contained and centred in its box at an em of {@code px}, or null where it will not decode. */
    private static Scaled scale(CgGlyphPicture emoji, int px) {
        CgImageData source = emoji.pixels(px);
        if (source == null) return null;
        if (emoji.pixelAligned()) {
            return premultiplied(source, source.width(), source.height(), (float) Math.floor(emoji.boxLeft() * px),
                    (float) Math.ceil(emoji.boxTop() * px));
        }
        float boxW = emoji.boxWidth() * px, boxH = emoji.boxHeight() * px;
        float ratio = Math.min(boxW / source.width(), boxH / source.height());
        int w = Math.max(1, Math.round(source.width() * ratio));
        int h = Math.max(1, Math.round(source.height() * ratio));
        return premultiplied(source, w, h, emoji.boxLeft() * px + (boxW - w) * 0.5f,
                emoji.boxTop() * px - (boxH - h) * 0.5f);
    }

    private static Scaled premultiplied(CgImageData source, int w, int h, float left, float top) {
        CgImageData scaled = CgTextureIO.resize(source, w, h, true);
        byte[] rgba = new byte[w * h * 4];
        scaled.pixels().get(rgba);
        return new Scaled(rgba, w, h, left, top);
    }
}
