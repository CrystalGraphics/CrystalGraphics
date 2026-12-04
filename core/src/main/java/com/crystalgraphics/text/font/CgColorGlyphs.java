package com.crystalgraphics.text.font;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontData;
import com.crystalgraphics.api.text.CgFontPalette;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * A font's colour glyphs, from its {@code COLR} version 0 and {@code CPAL} tables (the OpenType specification): each is a
 * stack of ordinary outline glyphs, drawn bottom to top, each in one colour of a palette. Colour emoji
 * fonts such as Segoe UI Emoji and Twemoji Mozilla are made this way.
 *
 * <pre>{@code
 * CgColorGlyphs colour = CgColorGlyphs.of(font);
 * int glyph = colour.find(glyphId);                     // -1: an ordinary glyph
 * int[] colours = colour.colours(CgFontPalette.NORMAL);
 * for (int i = 0; i < colour.layerCount(glyph); i++) {
 *     draw(colour.layerGlyph(glyph, i), colour.layerArgb(glyph, i, colours));   // 0: the text's own colour
 * }
 * }</pre>
 *
 * <ul>
 *   <li>A layer's colour is {@link #FOREGROUND} where the font says to use the text's colour (palette index 0xFFFF).</li>
 *   <li>COLR version 1's paintings are only listed here ({@link #isPainting}): {@code text.color.CgColorFont} draws
 *       them.</li>
 *   <li>Read once per font file, from disk for an installed font, and kept while the font's data is.</li>
 * </ul>
 *
 * <h3>What generating the shipped emoji font costs</h3>
 * <p>Every layer of the Twemoji this jar ships: 22,827 distinct glyphs, for 4,009 emoji. As bitmaps (24 to 70 px)
 * 0.15 s on one thread, 7 µs each; as distance fields 195 s on one thread, 55 s on five, 8.5 ms each. Generation
 * alone, without atlas packing or upload, on 8 logical cores with about 3 busy elsewhere (2026-12). So text of a fixed
 * size, such as an emoji picker, should ask for bitmaps.</p>
 */
public final class CgColorGlyphs {

    /** A layer's colour that means "the text's colour". */
    public static final int FOREGROUND = 0;

    /** A font with no colour glyphs. */
    public static final CgColorGlyphs NONE = new CgColorGlyphs(new int[0], new int[0], new int[0], new int[0], new int[0],
            new int[0], new int[0]);

    private static final int COLR = Sfnt.tag("COLR");
    private static final int CPAL = Sfnt.tag("CPAL");

    // Threads: guarded by CgColorGlyphs.class
    private static final Map<CgFontData, CgColorGlyphs> BY_DATA = new WeakHashMap<CgFontData, CgColorGlyphs>();

    /** Base glyph ids, ascending, and for each its first layer and count. */
    private final int[] baseGlyphs;
    private final int[] firstLayer;
    private final int[] layerCount;
    private final int[] layerGlyphs;
    private final int[] layerColour;
    /** CPAL as {@link CgFontPalette#select} reads it: count, colours each, a type each, then every palette's ARGB. */
    private final int[] palettes;
    /** Glyph ids COLR version 1 paints, ascending. */
    private final int[] paintings;

    private CgColorGlyphs(int[] baseGlyphs, int[] firstLayer, int[] layerCount, int[] layerGlyphs, int[] layerColour,
                          int[] palettes, int[] paintings) {
        this.paintings = paintings;
        this.baseGlyphs = baseGlyphs;
        this.firstLayer = firstLayer;
        this.layerCount = layerCount;
        this.layerGlyphs = layerGlyphs;
        this.layerColour = layerColour;
        this.palettes = palettes;
    }

    /** {@code font}'s colour glyphs; {@link #NONE} for a font without them, or one whose tables cannot be read. */
    public static CgColorGlyphs of(CgFont font) {
        return of(font.getData());
    }

    /** As {@link #of(CgFont)}, for the font's data. */
    public static CgColorGlyphs of(CgFontData data) {
        if (data == null) return NONE;
        synchronized (CgColorGlyphs.class) {
            CgColorGlyphs known = BY_DATA.get(data);
            if (known != null) return known;
        }
        CgColorGlyphs read = read(data);
        synchronized (CgColorGlyphs.class) {
            CgColorGlyphs raced = BY_DATA.putIfAbsent(data, read);
            return raced != null ? raced : read;
        }
    }

    /** Whether this font has any colour glyph. */
    public boolean isEmpty() {
        return baseGlyphs.length == 0;
    }

    /** Whether COLR version 1 paints {@code glyphId}: asked at layout, without running the painting. */
    public boolean isPainting(int glyphId) {
        return Arrays.binarySearch(paintings, glyphId) >= 0;
    }

    /** The colour glyph whose base is {@code glyphId}, or -1 for an ordinary glyph. */
    public int find(int glyphId) {
        int at = Arrays.binarySearch(baseGlyphs, glyphId);
        return at >= 0 && layerCount[at] > 0 ? at : -1;
    }

    /** How many layers colour glyph {@code glyph} has. */
    public int layerCount(int glyph) {
        return layerCount[glyph];
    }

    /** Layer {@code i}'s outline glyph, bottom first. */
    public int layerGlyph(int glyph, int i) {
        return layerGlyphs[firstLayer[glyph] + i];
    }

    /** The colours {@code palette} gives this font: what {@link #layerArgb} reads. */
    public int[] colours(CgFontPalette palette) {
        return palette.colours(palettes);
    }

    /** Layer {@code i}'s colour from {@code colours} as straight ARGB, or {@link #FOREGROUND}. */
    public int layerArgb(int glyph, int i, int[] colours) {
        int index = layerColour[firstLayer[glyph] + i];
        if (index >= colours.length) return FOREGROUND;
        // Clear black would read as the text's colour
        return colours[index] == FOREGROUND ? 0x00FFFFFF : colours[index];
    }

    private static CgColorGlyphs read(CgFontData data) {
        try {
            Map<Integer, ByteBuffer> tables = data.file() != null
                    ? Sfnt.readTables(data.file(), data.faceIndex(), COLR, CPAL)
                    : Sfnt.readTables(data.bytes(), COLR, CPAL);
            ByteBuffer colr = tables.get(COLR);
            ByteBuffer cpal = tables.get(CPAL);
            return colr == null || cpal == null ? NONE : parse(colr, cpal);
        } catch (IOException | RuntimeException unreadable) {
            return NONE;
        }
    }

    /** COLR's version 0 records and CPAL's palettes; version 1 keeps the version 0 header and records. */
    static CgColorGlyphs parse(ByteBuffer colr, ByteBuffer cpal) {
        int baseCount = u16(colr, 2);
        int baseOffset = (int) u32(colr, 4);
        int layerOffset = (int) u32(colr, 8);
        int layerTotal = u16(colr, 12);

        int[] layerGlyphs = new int[layerTotal];
        int[] layerColour = new int[layerTotal];
        for (int i = 0; i < layerTotal; i++) {
            int record = layerOffset + 4 * i;
            layerGlyphs[i] = u16(colr, record);
            layerColour[i] = u16(colr, record + 2);   // 0xFFFF is past every palette: the text's colour
        }
        int[] baseGlyphs = new int[baseCount];
        int[] firstLayer = new int[baseCount];
        int[] layerCount = new int[baseCount];
        for (int i = 0; i < baseCount; i++) {
            int record = baseOffset + 6 * i;
            baseGlyphs[i] = u16(colr, record);
            firstLayer[i] = u16(colr, record + 2);
            int count = u16(colr, record + 4);
            layerCount[i] = firstLayer[i] + count <= layerTotal ? count : 0;
        }
        return new CgColorGlyphs(baseGlyphs, firstLayer, layerCount, layerGlyphs, layerColour, palettes(cpal),
                paintings(colr));
    }

    /** Version 1's BaseGlyphList: a count, then (glyph id, paint offset) records in glyph order. */
    private static int[] paintings(ByteBuffer colr) {
        if (u16(colr, 0) < 1 || colr.limit() < 18) return new int[0];
        int list = (int) u32(colr, 14);
        if (list == 0) return new int[0];
        int[] glyphs = new int[(int) u32(colr, list)];
        for (int i = 0; i < glyphs.length; i++) glyphs[i] = u16(colr, list + 4 + 6 * i);
        return glyphs;
    }

    /** Every palette as straight ARGB with its type; CPAL stores each colour as blue, green, red, alpha. */
    private static int[] palettes(ByteBuffer cpal) {
        int version = u16(cpal, 0);
        int entries = u16(cpal, 2);
        int count = u16(cpal, 4);
        int recordsOffset = (int) u32(cpal, 8);
        int[] out = new int[2 + count + count * entries];
        out[0] = count;
        out[1] = entries;
        // Version 1 follows the index array with offsets, the first to a type per palette
        long types = version >= 1 ? u32(cpal, 12 + 2 * count) : 0;
        for (int p = 0; p < count; p++) {
            if (types != 0) out[2 + p] = (int) u32(cpal, (int) types + 4 * p);
            int first = u16(cpal, 12 + 2 * p);
            for (int i = 0; i < entries; i++) {
                int at = recordsOffset + 4 * (first + i);
                int b = cpal.get(at) & 0xFF, g = cpal.get(at + 1) & 0xFF, r = cpal.get(at + 2) & 0xFF, a = cpal.get(at + 3) & 0xFF;
                out[2 + count + p * entries + i] = (a << 24) | (r << 16) | (g << 8) | b;
            }
        }
        return out;
    }

    private static int u16(ByteBuffer buffer, int index) {
        return buffer.getShort(index) & 0xFFFF;
    }

    private static long u32(ByteBuffer buffer, int index) {
        return buffer.getInt(index) & 0xFFFFFFFFL;
    }
}
