package com.crystalgraphics.text.color;

import com.crystalgraphics.text.font.CgColorGlyphs;
import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontData;
import com.crystalgraphics.api.text.CgFontPalette;
import com.crystalgraphics.api.text.CgGlyphPicture;
import com.crystalgraphics.api.text.CgGlyphSerials;
import com.crystalgraphics.harfbuzz.HBFont;
import com.crystalgraphics.harfbuzz.HBPaintList;
import com.crystalgraphics.image.CgImageFrames;
import com.crystalgraphics.image.codec.CgImageException;
import com.crystalgraphics.image.codec.CgDecodeRequest;
import com.crystalgraphics.image.codec.CgImageCodecs;
import com.crystalgraphics.render.ui.svg.CgSvgScene;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.io.CgTextureIO.CgImageData;
import com.crystalgraphics.util.trace.CgChannels;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A font's colour glyphs as pictures, read through HarfBuzz's paint call: {@code CBDT} and {@code sbix} strikes, and
 * {@code COLR} version 1 paintings and {@code SVG} documents, rasterised at the size drawn. {@code COLR} version 0 stays layers
 * ({@code CgColorGlyphs}), which draw sharp at any size.
 *
 * <pre>{@code
 * CgColorFont colour = CgColorFont.of(font);          // null: a font with no such glyphs
 * CgGlyphPicture picture = colour == null ? null : colour.picture(glyphId, CgFontPalette.NORMAL);
 * }</pre>
 *
 * <p>One per font data, whatever its sizes. Safe on any thread.</p>
 */
public final class CgColorFont {

    private static final Logger LOGGER = LogManager.getLogger("CrystalGraphics");
    /** Shared with emoji packs' serials, which start from 1: a font's start far above them. */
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
    private static final CgColorFont NONE =
            new CgColorFont(null, 0, false, CgColorGlyphs.NONE, null, new int[0], new int[0]);

    // Threads: every call takes its monitor, held for the call alone; HarfBuzz is built without threads
    @Nullable
    private final HBFont font;
    private final float upem;
    /** Whether the font stores pictures, {@code CBDT} or {@code sbix}. */
    private final boolean strikes;
    /** Which glyphs {@code COLR} version 1 paints. */
    private final CgColorGlyphs colr;
    @Nullable
    private final CgSvgGlyphs svg;
    /** Which glyphs have an {@code SVG} document. */
    private final int[] svgRanges;
    /** CPAL's palettes, as {@code HBFont.palettes()} answers. */
    private final int[] palettes;
    private final Map<Key, CgGlyphPicture> pictures = new ConcurrentHashMap<>();

    private record Key(int glyphId, CgFontPalette palette) {
    }

    private CgColorFont(@Nullable HBFont font, int upem, boolean strikes, CgColorGlyphs colr, @Nullable CgSvgGlyphs svg,
                        int[] svgRanges, int[] palettes) {
        this.svgRanges = svgRanges;
        this.palettes = palettes;
        this.font = font;
        this.upem = upem;
        this.strikes = strikes;
        this.colr = colr;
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
        private final int serial = CgGlyphSerials.take(1);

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
            return new CgColorFont(hb, hb.upem(), (formats & HBFont.PNG) != 0, CgColorGlyphs.of(data), svg,
                    svg == null ? new int[0] : CgSvgGlyphs.ranges(data), hb.palettes());
        } catch (RuntimeException e) {
            LOGGER.warn("[crystalgraphics] colour glyphs of a font would not open: {}", e.toString());
            return NONE;
        }
    }

    /** The picture glyph {@code glyphId} is in {@code palette}, or null for one the font draws another way. */
    @Nullable
    public CgGlyphPicture picture(int glyphId, CgFontPalette palette) {
        CgGlyphPicture p = pictures.computeIfAbsent(new Key(glyphId, palette), this::probe);
        return p == BLANK ? null : p;
    }

    /** {@code BLANK} for "not a picture": the map holds no nulls. */
    private CgGlyphPicture probe(Key key) {
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "color.probe")) {
            return probed(key);
        }
    }

    // Answered from the tables' indexes where they have one: painting a glyph to ask costs half a millisecond, on the
    // thread laying out
    private CgGlyphPicture probed(Key key) {
        int glyphId = key.glyphId();
        // HarfBuzz's order: a COLR painting, then an SVG document, then a stored picture
        if (colr.isPainting(glyphId)) {
            int[] box = new int[4];
            synchronized (font) {
                if (!font.glyphExtents(glyphId, box) || box[2] <= 0 || box[3] >= 0) return BLANK;
            }
            return new Painting(key, box[0] / upem, box[1] / upem, box[2] / upem, -box[3] / upem);
        }
        if (svg != null && CgSvgGlyphs.document(svgRanges, glyphId) >= 0) return probeSvg(key);
        if (!strikes) return BLANK;
        HBPaintList paint = paint(key, PROBE_PPEM);
        int at = imageAt(paint, HBPaintList.FORMAT_PNG);
        if (at < 0) return BLANK;
        int[] ops = paint.ops();
        // index, width, height, format, slant, hasExtents, xBearing, yBearing, boxWidth, boxHeight (negative)
        if (ops[at + 5] == 0 || ops[at + 8] <= 0 || ops[at + 9] >= 0) return BLANK;
        return new Strike(key, ops[at + 6] / upem, ops[at + 7] / upem, ops[at + 8] / upem, -ops[at + 9] / upem);
    }

    /**
     * The advance by the font's ascent and descent, widened to the glyph's fallback outline: reading the document to
     * measure it would cost milliseconds on the thread laying out.
     */
    private CgGlyphPicture probeSvg(Key key) {
        int glyphId = key.glyphId();
        float left, right, top, bottom;
        synchronized (font) {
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
        return new Drawing(key, left - margin, top + margin, right - left + 2f * margin, top - bottom + 2f * margin);
    }

    private HBPaintList paint(Key key, int ppem) {
        synchronized (font) {
            font.setPpem(ppem, ppem);
            return font.paintGlyph(key.glyphId(), key.palette().select(palettes), FOREGROUND, key.palette().overrides());
        }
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
    private CgImageData decode(Key key, int emPx) {
        int glyphId = key.glyphId();
        HBPaintList paint = paint(key, emPx);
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

        private final int serial = CgGlyphSerials.take(1);
        final Key key;
        private final float left, top, width, height;

        private Picture(Key key, float left, float top, float width, float height) {
            this.key = key;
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

        private Strike(Key key, float left, float top, float width, float height) {
            super(key, left, top, width, height);
        }

        @Override
        public int maxPx() {
            return MAX_PX;
        }

        @Override
        public CgImageData pixels(int emPx) {
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.ASYNC, "color.strike")) {
                return decode(key, emPx);
            }
        }
    }

    /** A picture drawn for the size asked: its pixels cover the box rounded outward to whole pixels. */
    private abstract class Vector extends Picture implements CgPaintedPicture {

        private Vector(Key key, float left, float top, float width, float height) {
            super(key, left, top, width, height);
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
            byte[] rgba;
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.ASYNC, zone())) {
                rgba = draw(emPx, left, top, width, height);
            }
            return rgba == null ? null : new CgImageData(ByteBuffer.wrap(rgba), width, height, 4);
        }

        abstract String zone();

        @Override
        public CgPaintProgram program(int emPx) {
            int left = (int) Math.floor(boxLeft() * emPx), top = (int) Math.ceil(boxTop() * emPx);
            int width = (int) Math.ceil((boxLeft() + boxWidth()) * emPx) - left;
            int height = top - (int) Math.floor((boxTop() - boxHeight()) * emPx);
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.ASYNC, "color.compile")) {
                return compile(emPx, left, top, width, height);
            }
        }

        @Nullable
        abstract CgPaintProgram compile(int emPx, int left, int top, int width, int height);

        @Nullable
        abstract byte[] draw(int emPx, int left, int top, int width, int height);
    }

    private final class Painting extends Vector {

        private Painting(Key key, float left, float top, float width, float height) {
            super(key, left, top, width, height);
        }

        @Override
        String zone() {
            return "color.paint";
        }

        @Override
        byte[] draw(int emPx, int left, int top, int width, int height) {
            HBPaintList paint = paint(key, emPx);
            return new CgPaintRaster(font, width, height, emPx / upem, left, top).draw(paint);
        }

        @Override
        CgPaintProgram compile(int emPx, int left, int top, int width, int height) {
            return new CgPaintCompiler(font, width, height, emPx / upem, left, top).compile(paint(key, emPx));
        }
    }

    private final class Drawing extends Vector {

        private Drawing(Key key, float left, float top, float width, float height) {
            super(key, left, top, width, height);
        }

        @Override
        String zone() {
            return "color.svg";
        }

        @Override
        byte[] draw(int emPx, int left, int top, int width, int height) {
            int glyphId = key.glyphId();
            // Curves in more segments the larger it draws
            int steps = Math.max(4, Math.min(32, emPx / 12));
            try {
                CgSvgScene scene = svg.glyph(CgSvgGlyphs.document(svgRanges, glyphId), () -> document(key), glyphId,
                        (int) upem, steps, key.palette().colours(palettes));
                return scene == null ? null
                        : CgSvgGlyphs.draw(scene, (int) upem, emPx, left, top, width, height, FOREGROUND);
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("[crystalgraphics] SVG glyph {} would not read: {}", glyphId, e.toString());
                return null;
            }
        }

        @Override
        CgPaintProgram compile(int emPx, int left, int top, int width, int height) {
            int glyphId = key.glyphId();
            int steps = Math.max(4, Math.min(32, emPx / 12));
            try {
                CgSvgScene scene = svg.glyph(CgSvgGlyphs.document(svgRanges, glyphId), () -> document(key), glyphId,
                        (int) upem, steps, key.palette().colours(palettes));
                return scene == null ? null
                        : CgSvgGlyphs.compile(scene, (int) upem, emPx, left, top, width, height, FOREGROUND);
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("[crystalgraphics] SVG glyph {} would not read: {}", glyphId, e.toString());
                return null;
            }
        }

        private byte[] document(Key key) {
            HBPaintList paint = paint(key, PROBE_PPEM);
            int at = imageAt(paint, HBPaintList.FORMAT_SVG);
            if (at < 0) throw new IllegalStateException("no SVG document");
            return paint.image(paint.ops()[at]);
        }
    }
}
