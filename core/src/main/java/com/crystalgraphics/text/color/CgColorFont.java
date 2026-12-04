package com.crystalgraphics.text.color;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontData;
import com.crystalgraphics.api.text.CgGlyphPicture;
import com.crystalgraphics.harfbuzz.HBFont;
import com.crystalgraphics.harfbuzz.HBPaintList;
import com.crystalgraphics.image.CgImageFrames;
import com.crystalgraphics.image.codec.CgImageException;
import com.crystalgraphics.image.codec.CgDecodeRequest;
import com.crystalgraphics.image.codec.CgImageCodecs;
import com.crystalgraphics.util.io.CgTextureIO.CgImageData;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A font's colour glyphs as pictures, read through HarfBuzz's paint call: {@code CBDT} and {@code sbix} strikes, and
 * {@code COLR} version 1 paintings, rasterised at the size drawn. {@code COLR} version 0 stays layers
 * ({@code CgColorGlyphs}), which draw sharp at any size.
 *
 * <pre>{@code
 * CgColorFont colour = CgColorFont.of(font);          // null: a font with no such glyphs
 * CgGlyphPicture picture = colour == null ? null : colour.picture(glyphId);
 * }</pre>
 *
 * <p>One per font data, whatever its sizes. Safe on any thread.</p>
 */
public final class CgColorFont {

    private static final Logger LOGGER = LogManager.getLogger("CrystalGraphics");
    /** Shared with emoji packs' serials, which start from 1: a font's start far above them. */
    private static final AtomicInteger SERIALS = new AtomicInteger(1 << 24);
    /** What a picture's presence is asked at; the strike drawn is chosen again for each size. */
    private static final int PROBE_PPEM = 64;
    /** The largest side a stored picture is made at: strikes stop below this. */
    private static final int MAX_PX = 256;
    /** The largest em a painting is rasterised at; drawn larger, it is magnified. */
    private static final int MAX_PAINT_PX = 512;
    /** A painting's text-colour parts draw in this: a picture is cached for every text colour at once. */
    private static final int FOREGROUND = 0xFF000000;

    // Threads: guarded by CgColorFont.class
    private static final Map<CgFontData, CgColorFont> BY_DATA = new WeakHashMap<>();
    private static final CgColorFont NONE = new CgColorFont(null, 0, false);

    @Nullable
    private final HBFont font;
    private final float upem;
    /** Whether the font paints, {@code COLR} version 1. */
    private final boolean paints;
    private final Map<Integer, CgGlyphPicture> pictures = new ConcurrentHashMap<>();

    private CgColorFont(@Nullable HBFont font, int upem, boolean paints) {
        this.font = font;
        this.upem = upem;
        this.paints = paints;
    }

    /** {@code font}'s colour pictures, or null where it has none. */
    @Nullable
    public static CgColorFont of(CgFont font) {
        CgFontData data = font.getData();
        synchronized (CgColorFont.class) {
            CgColorFont known = BY_DATA.get(data);
            if (known == null) {
                known = read(data);
                BY_DATA.put(data, known);
            }
            return known == NONE ? null : known;
        }
    }

    /** A glyph of a picture-only face with no picture: nothing is drawn, and nothing tries to rasterise it. */
    public static final CgGlyphPicture BLANK = new CgGlyphPicture() {
        private final int serial = SERIALS.incrementAndGet();

        @Override public int serial() { return serial; }
        @Override public float boxLeft() { return 0f; }
        @Override public float boxTop() { return 0f; }
        @Override public float boxWidth() { return 0f; }
        @Override public float boxHeight() { return 0f; }
        @Override public int maxPx() { return 1; }
        @Override public CgImageData pixels(int emPx) { return null; }
    };

    /** Whether {@code data} stores colour pictures: what lets a face FreeType cannot size be used at all. */
    public static boolean storesPictures(CgFontData data) {
        HBFont hb = open(data);
        try {
            return (hb.colourFormats() & HBFont.PNG) != 0;
        } finally {
            hb.destroy();
        }
    }

    /** HarfBuzz's own font over {@code data}, sized in font units. The caller destroys it. */
    public static HBFont open(CgFontData data) {
        HBFont hb = data.file() != null ? HBFont.createFromFile(data.file().toString(), data.faceIndex())
                : HBFont.createFromMemory(data.bytes(), 0);
        int upem = hb.upem();
        hb.setScale(upem, upem);
        return hb;
    }

    private static CgColorFont read(CgFontData data) {
        try {
            HBFont hb = open(data);
            int formats = hb.colourFormats();
            if ((formats & (HBFont.PNG | HBFont.PAINT)) == 0) {
                hb.destroy();
                return NONE;
            }
            hb.setPpem(PROBE_PPEM, PROBE_PPEM);
            return new CgColorFont(hb, hb.upem(), (formats & HBFont.PAINT) != 0);
        } catch (RuntimeException e) {
            LOGGER.warn("[crystalgraphics] colour glyphs of a font would not open: {}", e.toString());
            return NONE;
        }
    }

    /** The picture glyph {@code glyphId} is, or null for one the font draws another way. */
    @Nullable
    public CgGlyphPicture picture(int glyphId) {
        CgGlyphPicture p = pictures.computeIfAbsent(glyphId, this::probe);
        return p == BLANK ? null : p;
    }

    /** {@code BLANK} for "not a picture": the map holds no nulls. */
    private CgGlyphPicture probe(int glyphId) {
        HBPaintList paint = paint(glyphId, PROBE_PPEM);
        int at = imageAt(paint);
        if (at >= 0) {
            int[] ops = paint.ops();
            // index, width, height, format, slant, hasExtents, xBearing, yBearing, boxWidth, boxHeight (negative)
            if (ops[at + 5] == 0 || ops[at + 8] <= 0 || ops[at + 9] >= 0) return BLANK;
            return new Strike(glyphId, ops[at + 6] / upem, ops[at + 7] / upem, ops[at + 8] / upem, -ops[at + 9] / upem);
        }
        if (!paints || isOutlineAlone(paint, glyphId)) return BLANK;
        int[] box = new int[4];
        synchronized (this) {
            if (!font.glyphExtents(glyphId, box) || box[2] <= 0 || box[3] >= 0) return BLANK;
        }
        return new Painting(glyphId, box[0] / upem, box[1] / upem, box[2] / upem, -box[3] / upem);
    }

    private HBPaintList paint(int glyphId, int ppem) {
        synchronized (this) {
            font.setPpem(ppem, ppem);
            return font.paintGlyph(glyphId, 0, FOREGROUND, null);
        }
    }

    /**
     * Whether the glyph paints as its own outline in the text colour: an ordinary glyph of a colour font. A painting
     * always has its clip box first; HarfBuzz gives an unpainted glyph none.
     */
    private static boolean isOutlineAlone(HBPaintList paint, int glyphId) {
        int[] ops = paint.ops();
        for (int i = 0; i < ops.length; ) {
            switch (ops[i++]) {
                case HBPaintList.PUSH_TRANSFORM:
                    i += 6;
                    break;
                case HBPaintList.PUSH_CLIP_GLYPH:
                    if (ops[i++] != glyphId) return false;
                    break;
                case HBPaintList.SOLID:
                    if (ops[i] == 0) return false;
                    i += 2;
                    break;
                case HBPaintList.POP_TRANSFORM:
                case HBPaintList.POP_CLIP:
                    break;
                default:
                    return false;
            }
        }
        return true;
    }

    /** The first operand of the list's PNG image, or -1: a stored picture paints as its image alone. */
    private static int imageAt(HBPaintList paint) {
        int[] ops = paint.ops();
        for (int i = 0; i < ops.length; ) {
            switch (ops[i++]) {
                case HBPaintList.IMAGE:
                    return ops[i + 3] == HBPaintList.FORMAT_PNG ? i : -1;
                case HBPaintList.PUSH_TRANSFORM:
                    i += 6;
                    break;
                case HBPaintList.PUSH_CLIP_RECT:
                    i += 4;
                    break;
                case HBPaintList.POP_TRANSFORM:
                case HBPaintList.POP_CLIP:
                    break;
                default:
                    return -1;
            }
        }
        return -1;
    }

    @Nullable
    private CgImageData decode(int glyphId, int emPx) {
        HBPaintList paint = paint(glyphId, emPx);
        int at = imageAt(paint);
        if (at < 0) return null;
        try {
            CgImageFrames frames = CgImageCodecs.decode(paint.image(paint.ops()[at]),
                    CgDecodeRequest.of("colour glyph " + glyphId)).frames();
            return new CgImageData(frames.pixels(0), frames.width(), frames.height(), 4);
        } catch (CgImageException e) {
            LOGGER.warn("[crystalgraphics] colour glyph {} would not decode: {}", glyphId, e.toString());
            return null;
        }
    }

    private abstract class Picture implements CgGlyphPicture {

        private final int serial = SERIALS.incrementAndGet();
        final int glyphId;
        private final float left, top, width, height;

        private Picture(int glyphId, float left, float top, float width, float height) {
            this.glyphId = glyphId;
            this.left = left;
            this.top = top;
            this.width = width;
            this.height = height;
        }

        @Override
        public int serial() {
            return serial;
        }

        @Override
        public float boxLeft() {
            return left;
        }

        @Override
        public float boxTop() {
            return top;
        }

        @Override
        public float boxWidth() {
            return width;
        }

        @Override
        public float boxHeight() {
            return height;
        }
    }

    private final class Strike extends Picture {

        private Strike(int glyphId, float left, float top, float width, float height) {
            super(glyphId, left, top, width, height);
        }

        @Override
        public int maxPx() {
            return MAX_PX;
        }

        @Override
        public CgImageData pixels(int emPx) {
            return decode(glyphId, emPx);
        }
    }

    private final class Painting extends Picture {

        private Painting(int glyphId, float left, float top, float width, float height) {
            super(glyphId, left, top, width, height);
        }

        @Override
        public int maxPx() {
            return MAX_PAINT_PX;
        }

        @Override
        public boolean pixelAligned() {
            return true;
        }

        @Override
        public CgImageData pixels(int emPx) {
            int left = (int) Math.floor(boxLeft() * emPx), top = (int) Math.ceil(boxTop() * emPx);
            int width = (int) Math.ceil((boxLeft() + boxWidth()) * emPx) - left;
            int height = top - (int) Math.floor((boxTop() - boxHeight()) * emPx);
            HBPaintList paint = paint(glyphId, emPx);
            byte[] rgba;
            synchronized (CgColorFont.this) {
                rgba = new CgPaintRaster(font, width, height, emPx / upem, left, top).draw(paint);
            }
            return new CgImageData(ByteBuffer.wrap(rgba), width, height, 4);
        }
    }
}
