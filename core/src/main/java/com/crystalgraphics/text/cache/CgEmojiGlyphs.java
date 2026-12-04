package com.crystalgraphics.text.cache;

import com.crystalgraphics.api.text.CgGlyphPicture;
import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.font.CgGlyphKey;
import com.crystalgraphics.api.font.CgGlyphPlacement;
import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;
import com.crystalgraphics.render.CgFrameClock;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Emoji pictures as glyphs: each scaled on a worker for the pixel size it is drawn at, into its own colour
 * atlas, and its shadow cells into the bitmap atlas. An animated one is a cell per frame, made together, and a draw
 * gets the cell of the frame showing; its shadow is its first frame's. While a size is being made, a draw gets the
 * nearest size already made. The registry's, under its monitor; only the finished queue is touched off it.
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
    /** Each picture's cell keys at each size asked, kept so a draw allocates nothing and a stand-in can be found. */
    private final Map<CgGlyphPicture, Sized[]> sizes = new WeakHashMap<>();

    private record Sized(int px, CgGlyphKey[] keys) {
    }

    @Nullable
    CgGlyphAtlas atlas() {
        return atlas;
    }

    /**
     * The picture at {@code emPx}, its frame showing now. While a worker makes that size, the nearest size made
     * ({@link #isStandIn}), or null where none is.
     */
    @Nullable
    CgGlyphPlacement resolve(CgGlyphPicture emoji, int emPx, long frame, int atlasSize) {
        int px = cellPx(emoji, emPx);
        if (atlas == null) {
            atlas = CgGlyphAtlas.createForRegistry(atlasSize, atlasSize, CgGlyphAtlas.Type.COLOUR);
        }
        CgGlyphKey[] keys = keys(emoji, px);
        boolean moves = keys.length > 1;
        int showing = moves ? emoji.frameAt(CgFrameClock.seconds()) : 0;
        CgGlyphPlacement cached = atlas.get(keys[showing], frame);
        if (cached != null) return cached;
        submit(keys[0], () -> moves ? frames(emoji, keys, px) : Collections.singletonList(picture(emoji, keys[0], px)));
        return standIn(emoji, px, showing, frame);
    }

    /** Whether {@code placement}, {@link #resolve}'s answer at {@code emPx}, is another size's cell. */
    static boolean isStandIn(CgGlyphPicture emoji, int emPx, CgGlyphPlacement placement) {
        return placement.hasGeometry() && placement.key().getFontKey().getTargetPx() != cellPx(emoji, emPx);
    }

    /** The made cell nearest {@code px}, a larger one before a smaller, or null. */
    @Nullable
    private CgGlyphPlacement standIn(CgGlyphPicture emoji, int px, int showing, long frame) {
        CgGlyphPlacement best = null;
        int bestScore = Integer.MAX_VALUE;
        for (Sized s : sizes.get(emoji)) {
            int score = Math.abs(s.px() - px) * 2 - (s.px() > px ? 1 : 0);
            if (s.px() == px || score >= bestScore) continue;
            CgGlyphPlacement made = atlas.get(s.keys()[showing], frame);
            if (made == null || !made.hasGeometry()) continue;
            best = made;
            bestScore = score;
        }
        return best;
    }

    private CgGlyphKey[] keys(CgGlyphPicture emoji, int px) {
        Sized[] asked = sizes.get(emoji);
        if (asked != null) {
            for (Sized s : asked) {
                if (s.px() == px) return s.keys();
            }
        }
        CgGlyphKey[] keys = new CgGlyphKey[emoji.frames()];
        for (int i = 0; i < keys.length; i++) keys[i] = key(emoji, px, i);
        Sized[] grown = asked == null ? new Sized[1] : Arrays.copyOf(asked, asked.length + 1);
        grown[grown.length - 1] = new Sized(px, keys);
        sizes.put(emoji, grown);
        return keys;
    }

    /** The picture's shadow cell, from {@code bitmaps}, or null while a worker makes it. */
    @Nullable
    CgGlyphPlacement resolveShadow(CgGlyphPicture emoji, int emPx, CgShadowCell cell, long frame, CgGlyphAtlas bitmaps) {
        CgGlyphKey key = key(emoji, emPx, 0).withShadowCell(cell);
        CgGlyphPlacement cached = bitmaps.get(key, frame);
        if (cached == null) submit(key, () -> Collections.singletonList(shadow(emoji, key, emPx)));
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
            // A moving picture remade for one lost frame brings every frame: those still held stay
            if (into.get(c.key(), frame) != null) continue;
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

    private static CgGlyphKey key(CgGlyphPicture emoji, int px, int frame) {
        return new CgGlyphKey(new CgFontKey(FONT, CgFontStyle.REGULAR, px), emoji.serial() + frame, false);
    }

    /** Runs {@code maker} on a worker, once while {@code asked} is not yet placed. */
    private void submit(CgGlyphKey asked, Maker maker) {
        if (!pending.add(asked)) return;
        working.incrementAndGet();
        CgJob.executor(CgJobLane.INTERACTIVE).execute(() -> {
            List<Cell> cells = null;
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.ASYNC, "worker.emoji")) {
                cells = maker.make();
            } catch (RuntimeException e) {
                LOGGER.warn("[crystalgraphics] emoji: a picture would not scale: {}", e.toString());
            } finally {
                if (cells == null || cells.get(0) == null) cells = Collections.singletonList(empty(asked));
                // The one asked for last, so it stays pending until the rest are in
                for (int i = cells.size() - 1; i >= 0; i--) done.add(cells.get(i));
                working.decrementAndGet();
            }
        });
    }

    private interface Maker {
        List<Cell> make();
    }

    private static Cell empty(CgGlyphKey key) {
        return new Cell(key, null, 0, 0, 0f, 0f, 0f, 0f);
    }

    /** Every frame's cell; one that will not scale is empty. */
    private static List<Cell> frames(CgGlyphPicture emoji, CgGlyphKey[] keys, int px) {
        CgImageData[] pixels = emoji.framePixels(px);
        if (pixels == null) return null;
        List<Cell> cells = new ArrayList<>(keys.length);
        for (int i = 0; i < keys.length; i++) {
            Cell cell = cell(scale(emoji, pixels[i], px), keys[i]);
            cells.add(cell);
        }
        return cells;
    }

    /** The picture contained in an {@code px} square, premultiplied, inside a transparent texel border. */
    private static Cell picture(CgGlyphPicture emoji, CgGlyphKey key, int px) {
        Scaled s = scale(emoji, px);
        return s == null ? null : cell(s, key);
    }

    private static Cell cell(Scaled s, CgGlyphKey key) {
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
        return source == null ? null : scale(emoji, source, px);
    }

    private static Scaled scale(CgGlyphPicture emoji, CgImageData source, int px) {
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
