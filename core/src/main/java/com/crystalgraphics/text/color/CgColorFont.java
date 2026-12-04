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
import com.crystalgraphics.render.ui.svg.CgSvgScene;
import com.crystalgraphics.util.io.CgTextureIO.CgImageData;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A font's colour glyphs as pictures, read through HarfBuzz's paint call: {@code CBDT} and {@code sbix} strikes, and
 * {@code COLR} version 1 paintings and {@code SVG} documents, rasterised at the size drawn. {@code COLR} version 0 stays layers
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
    /** The largest em a painting or document is rasterised at; drawn larger, it is magnified. */
    private static final int MAX_VECTOR_PX = 512;
    /** A painting's text-colour parts draw in this: a picture is cached for every text colour at once. */
    private static final int FOREGROUND = 0xFF000000;

    // Threads: guarded by CgColorFont.class
    private static final Map<CgFontData, CgColorFont> BY_DATA = new WeakHashMap<>();
    private static final CgColorFont NONE = new CgColorFont(null, 0, false, null, new int[0], new int[0]);

    @Nullable
    private final HBFont font;
    private final float upem;
    /** Whether the font paints, {@code COLR} version 1. */
    private final boolean paints;
    @Nullable
    private final CgSvgGlyphs svg;
    /** Which glyphs have an {@code SVG} document. */
    private final int[] svgRanges;
    /** Palette 0's colours, ARGB. */
    private final int[] palette;
    private final Map<Integer, CgGlyphPicture> pictures = new ConcurrentHashMap<>();

    private CgColorFont(@Nullable HBFont font, int upem, boolean paints, @Nullable CgSvgGlyphs svg, int[] svgRanges,
                        int[] palette) {
        this.svgRanges = svgRanges;
        this.palette = palette;
        this.font = font;
        this.upem = upem;
        this.paints = paints;
        this.svg = svg;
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
            return (hb.colourFormats() & (HBFont.PNG | HBFont.SVG)) != 0;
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
            if ((formats & (HBFont.PNG | HBFont.PAINT | HBFont.SVG)) == 0) {
                hb.destroy();
                return NONE;
            }
            hb.setPpem(PROBE_PPEM, PROBE_PPEM);
            CgSvgGlyphs svg = (formats & HBFont.SVG) != 0 ? new CgSvgGlyphs() : null;
            return new CgColorFont(hb, hb.upem(), (formats & HBFont.PAINT) != 0, svg,
                    svg == null ? new int[0] : CgSvgGlyphs.ranges(data), firstPalette(hb.palettes()));
        } catch (RuntimeException e) {
            LOGGER.warn("[crystalgraphics] colour glyphs of a font would not open: {}", e.toString());
            return NONE;
        }
    }

    /** Palette 0's colours, ARGB; none for a font with no {@code CPAL}. */
    private static int[] firstPalette(int[] palettes) {
        if (palettes.length < 2 || palettes[0] == 0) return new int[0];
        int count = palettes[0], each = palettes[1];
        return Arrays.copyOfRange(palettes, 2 + count, 2 + count + each);
    }

    /** The picture glyph {@code glyphId} is, or null for one the font draws another way. */
    @Nullable
    public CgGlyphPicture picture(int glyphId) {
        CgGlyphPicture p = pictures.computeIfAbsent(glyphId, this::probe);
        return p == BLANK ? null : p;
    }

    /** {@code BLANK} for "not a picture": the map holds no nulls. */
    private CgGlyphPicture probe(int glyphId) {
        // Asked of the index before painting, which would copy the glyph's whole document; a painting still wins
        if (!paints && CgSvgGlyphs.within(svgRanges, glyphId)) return probeSvg(glyphId);
        HBPaintList paint = paint(glyphId, PROBE_PPEM);
        int at = imageAt(paint, HBPaintList.FORMAT_SVG);
        if (at >= 0) return svg == null ? BLANK : probeSvg(glyphId);
        at = imageAt(paint, HBPaintList.FORMAT_PNG);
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

    /**
     * The advance by the font's ascent and descent, widened to the glyph's fallback outline: reading the document to
     * measure it would cost milliseconds on the thread laying out.
     */
    private CgGlyphPicture probeSvg(int glyphId) {
        float left, right, top, bottom;
        synchronized (this) {
            int[] line = new int[3], outline = new int[4];
            boolean hasLine = font.horizontalExtents(line);
            left = 0f;
            right = font.glyphAdvance(glyphId) / upem;
            top = hasLine ? line[0] / upem : 0.9f;
            bottom = hasLine ? line[1] / upem : -0.25f;
            if (font.glyphExtents(glyphId, outline) && outline[2] > 0) {
                left = Math.min(left, outline[0] / upem);
                right = Math.max(right, (outline[0] + outline[2]) / upem);
                top = Math.max(top, outline[1] / upem);
                bottom = Math.min(bottom, (outline[1] + outline[3]) / upem);
            }
        }
        // Colour art overshoots its fallback by strokes and shading
        float margin = 0.08f;
        if (!(right > left && top > bottom)) return BLANK;
        return new Drawing(glyphId, left - margin, top + margin, right - left + 2f * margin, top - bottom + 2f * margin);
    }

    @Nullable
    private CgSvgScene svgScene(int glyphId, byte[] document, int steps) {
        try {
            return svg.glyph(document, glyphId, (int) upem, steps, palette);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[crystalgraphics] SVG glyph {} would not read: {}", glyphId, e.toString());
            return null;
        }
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

    /** The first operand of the list's image in {@code format}, or -1: a stored picture paints as its image alone. */
    private static int imageAt(HBPaintList paint, int format) {
        int[] ops = paint.ops();
        for (int i = 0; i < ops.length; ) {
            switch (ops[i++]) {
                case HBPaintList.IMAGE:
                    return ops[i + 3] == format ? i : -1;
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
        int at = imageAt(paint, HBPaintList.FORMAT_PNG);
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

    /** A picture drawn for the size asked: its pixels cover the box rounded outward to whole pixels. */
    private abstract class Vector extends Picture {

        private Vector(int glyphId, float left, float top, float width, float height) {
            super(glyphId, left, top, width, height);
        }

        @Override
        public int maxPx() {
            return MAX_VECTOR_PX;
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
            byte[] rgba = draw(emPx, left, top, width, height);
            return rgba == null ? null : new CgImageData(ByteBuffer.wrap(rgba), width, height, 4);
        }

        @Nullable
        abstract byte[] draw(int emPx, int left, int top, int width, int height);
    }

    private final class Painting extends Vector {

        private Painting(int glyphId, float left, float top, float width, float height) {
            super(glyphId, left, top, width, height);
        }

        @Override
        byte[] draw(int emPx, int left, int top, int width, int height) {
            HBPaintList paint = paint(glyphId, emPx);
            synchronized (CgColorFont.this) {
                return new CgPaintRaster(font, width, height, emPx / upem, left, top).draw(paint);
            }
        }
    }

    private final class Drawing extends Vector {

        private Drawing(int glyphId, float left, float top, float width, float height) {
            super(glyphId, left, top, width, height);
        }

        @Override
        byte[] draw(int emPx, int left, int top, int width, int height) {
            HBPaintList paint = paint(glyphId, emPx);
            int at = imageAt(paint, HBPaintList.FORMAT_SVG);
            if (at < 0) return null;
            // Curves in more segments the larger it draws
            CgSvgScene scene = svgScene(glyphId, paint.image(paint.ops()[at]), Math.max(4, Math.min(32, emPx / 12)));
            return scene == null ? null
                    : CgSvgGlyphs.draw(scene, (int) upem, emPx, left, top, width, height, FOREGROUND);
        }
    }
}
