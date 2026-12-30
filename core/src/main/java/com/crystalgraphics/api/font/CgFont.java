package com.crystalgraphics.api.font;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import com.crystalgraphics.text.font.CgColorGlyphs;
import com.crystalgraphics.api.text.CgFontPalette;
import com.crystalgraphics.text.color.CgColorFont;
import com.crystalgraphics.freetype.FTFace;
import com.crystalgraphics.freetype.FTLoadFlags;
import com.crystalgraphics.freetype.FTVariationAxisInfo;
import com.crystalgraphics.freetype.FreeTypeException;
import com.crystalgraphics.freetype.FreeTypeLibrary;
import com.crystalgraphics.harfbuzz.HBFont;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;
import com.crystalgraphics.text.FreeTypeHarfBuzzIntegration;
import com.crystalgraphics.text.font.Sfnt;
import com.crystalgraphics.msdfgen.FreeTypeMSDFIntegration;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Public API handle for a loaded font.
 *
 * <p>A {@code CgFont} can exist in two modes:</p>
 * <ul>
 *   <li><strong>Unsized/base</strong> — created from bytes/path/style only. It keeps
 *       enough native state for glyph coverage queries and can lazily vend cached
 *       size-bound variants via {@link #atSize(int)}.</li>
 *   <li><strong>Size-bound</strong> — created with a concrete target pixel size. This
 *       is the renderable/shapable form used by {@link com.crystalgraphics.text.layout.CgTextLayoutEngine} and
 *       {@code CgTextBatch}.</li>
 * </ul>
 *
 * <p>This preserves the existing atlas/shaping architecture, which still requires a
 * concrete pixel size internally, while letting callers treat the uploaded font data
 * as a reusable logical font asset.</p>
 *
 * <pre>{@code
 * CgFont inter = CgFont.load("assets/fonts/Inter-Regular.ttf", CgFontStyle.REGULAR).atSize(16);
 *
 * // one face of a collection: MS Gothic is face 0 of msgothic.ttc, MS UI Gothic face 1
 * CgFont uiGothic = CgFont.load("C:/Windows/Fonts/msgothic.ttc", 1, CgFontStyle.REGULAR, 16);
 * }</pre>
 *
 * <p>A font loaded from a path is opened from its file by every native that reads it. One loaded
 * from bytes goes into native memory once, a collection face copied out first, so
 * {@link #getFontBytes()} is always one font; {@link #getFaceIndex()} and the key remember which
 * face it was. See {@link #getData()}.</p>
 */
public class CgFont {

    private static final Logger LOGGER = Logger.getLogger(CgFont.class.getName());

    private final String logicalName;
    private final int faceIndex;
    private final CgFontStyle style;
    private final List<CgFontVariation> variations;
    private final CgFontData data;
    private final boolean sizeBound;
    private final CgFontKey key;
    private final CgFontMetrics metrics;
    private final List<CgFontAxisInfo> variationAxes;
    private final CgFont baseFont;
    private final Map<Float, CgFont> sizedVariants;
    /** This face at other axis values, unsized, by their canonical list: the base font's alone. */
    private final Map<List<CgFontVariation>, CgFont> axisVariants;

    private FreeTypeLibrary ftLibrary;
    private FTFace ftFace;
    private HBFont hbFont;
    /** @see #faceLock() */
    private final Object faceLock = new Object();

    private FreeTypeMSDFIntegration msdfFtInstance;
    private FreeTypeMSDFIntegration.Font msdfFtFont;

    private boolean disposed;
    private Runnable disposeListener;
    /** @see #isPictureOnly() */
    private boolean pictureOnly;

    private CgFont(String logicalName,
                   int faceIndex,
                   CgFontStyle style,
                   CgFontData data,
                   List<CgFontVariation> variations,
                   boolean sizeBound,
                   Float targetPx,
                   CgFontMetrics metrics,
                   List<CgFontAxisInfo> variationAxes,
                   FreeTypeLibrary ftLibrary,
                   FTFace ftFace,
                   HBFont hbFont,
                   CgFont baseFont) {
        this.logicalName = logicalName;
        this.faceIndex = faceIndex;
        this.style = style;
        this.data = data;
        this.variations = variations;
        this.sizeBound = sizeBound;
        this.key = sizeBound ? new CgFontKey(logicalName, faceIndex, style, targetPx.floatValue(), variations) : null;
        this.metrics = metrics;
        this.variationAxes = variationAxes;
        this.ftLibrary = ftLibrary;
        this.ftFace = ftFace;
        this.hbFont = hbFont;
        this.baseFont = baseFont;
        this.sizedVariants = baseFont == null ? new HashMap<Float, CgFont>() : null;
        this.axisVariants = baseFont == null ? new HashMap<List<CgFontVariation>, CgFont>() : null;
        this.disposed = false;
    }

    public static CgFont load(String fontPath, CgFontStyle style) {
        return load(fontPath, style, Collections.<CgFontVariation>emptyList());
    }

    public static CgFont load(String fontPath,
                              CgFontStyle style,
                              List<CgFontVariation> variations) {
        return loadUnsized(fileOf(fontPath, 0), fontPath, 0, style, variations);
    }

    public static CgFont load(String fontPath, CgFontStyle style, float targetPx) {
        return load(fontPath, style, targetPx, Collections.<CgFontVariation>emptyList());
    }

    public static CgFont load(String fontPath,
                              CgFontStyle style,
                              float targetPx,
                              List<CgFontVariation> variations) {
        return loadSized(fileOf(fontPath, 0), fontPath, 0, style, targetPx, variations, null);
    }

    /**
     * Face {@code faceIndex} of a font file on disk, size-bound.
     *
     * <pre>{@code
     * CgFont uiGothic = CgFont.load("C:/Windows/Fonts/msgothic.ttc", 1, CgFontStyle.REGULAR, 16);
     * }</pre>
     *
     * @throws IllegalArgumentException if the file is not a collection and {@code faceIndex != 0},
     *                                  or the collection has no such face
     */
    public static CgFont load(String fontPath, int faceIndex, CgFontStyle style, float targetPx) {
        return loadSized(fileOf(fontPath, faceIndex), fontPath, faceIndex, style, targetPx,
                Collections.<CgFontVariation>emptyList(), null);
    }

    public static CgFont load(byte[] fontData, String logicalName, CgFontStyle style) {
        return load(fontData, logicalName, style, Collections.<CgFontVariation>emptyList());
    }

    /**
     * {@code fontData} at a CSS weight, unsized: a variable font instanced at {@code weight} (clamped to its range), a
     * static one as it is. A variable font loaded without one draws its default instance, which may be its thinnest.
     *
     * <pre>{@code
     * CgFont regular = CgFont.loadAtWeight(bytes, "mymod:fonts/Brand.ttf", 400).atSize(16);
     * CgFont bold = CgFont.loadAtWeight(bytes, "mymod:fonts/Brand.ttf", 700).atSize(16);
     * }</pre>
     */
    /** Whether {@code fontData} is a single variable font with a weight axis: one {@link #loadAtWeight} instances. */
    public static boolean hasWeightAxis(byte[] fontData) {
        return Sfnt.weightAxis(CgWebFonts.decode(fontData)) != null;
    }

    public static CgFont loadAtWeight(byte[] fontData, String logicalName, int weight) {
        fontData = CgWebFonts.decode(fontData);
        float[] axis = Sfnt.weightAxis(fontData);
        CgFontStyle style = weight >= 600 ? CgFontStyle.BOLD : CgFontStyle.REGULAR;
        if (axis == null) {
            return load(fontData, logicalName, style);
        }
        float at = Math.max(axis[0], Math.min(axis[2], weight));
        List<CgFontVariation> variations = at == axis[1] ? Collections.<CgFontVariation>emptyList()
                : Collections.singletonList(new CgFontVariation("wght", at));
        return load(fontData, logicalName, style, variations);
    }

    public static CgFont load(byte[] fontData,
                              String logicalName,
                              CgFontStyle style,
                              List<CgFontVariation> variations) {
        return load(fontData, logicalName, 0, style, variations);
    }

    public static CgFont load(byte[] fontData, String logicalName,
                              CgFontStyle style, float targetPx) {
        return load(fontData, logicalName, style, targetPx, Collections.<CgFontVariation>emptyList());
    }

    public static CgFont load(byte[] fontData, String logicalName,
                              CgFontStyle style, float targetPx,
                              List<CgFontVariation> variations) {
        return load(fontData, logicalName, 0, style, targetPx, variations);
    }

    /**
     * Face {@code faceIndex} of {@code fontData}, unsized. {@code fontData} is the whole file — a
     * collection or a single font — and the key records {@code (logicalName, faceIndex)}.
     */
    public static CgFont load(byte[] fontData, String logicalName, int faceIndex,
                              CgFontStyle style, List<CgFontVariation> variations) {
        return loadUnsized(faceOf(fontData, logicalName, faceIndex, style),
                logicalName, faceIndex, style, variations);
    }

    public static CgFont load(byte[] fontData, String logicalName, int faceIndex,
                              CgFontStyle style, float targetPx) {
        return load(fontData, logicalName, faceIndex, style, targetPx, Collections.<CgFontVariation>emptyList());
    }

    public static CgFont load(byte[] fontData, String logicalName, int faceIndex,
                              CgFontStyle style, float targetPx, List<CgFontVariation> variations) {
        return loadSized(faceOf(fontData, logicalName, faceIndex, style),
                logicalName, faceIndex, style, targetPx, variations, null);
    }

    /** Face {@code faceIndex} of an installed font file, unsized, at {@code variations}. For {@link CgSystemFonts}. */
    static CgFont loadInstalledFace(Path file, int faceIndex, String logicalName,
                                    CgFontStyle style, List<CgFontVariation> variations) {
        return loadUnsized(CgFontData.ofFile(file, faceIndex), logicalName, faceIndex, style, variations);
    }

    private static CgFontData faceOf(byte[] fontData, String logicalName, int faceIndex, CgFontStyle style) {
        validateFontBytes(fontData, logicalName, style);
        return CgFontData.ofBytes(Sfnt.extractFace(CgWebFonts.decode(fontData), faceIndex));
    }

    private static CgFontData fileOf(String fontPath, int faceIndex) {
        if (fontPath == null) {
            throw new IllegalArgumentException("fontPath must not be null");
        }
        Path file = Paths.get(fontPath).toAbsolutePath();
        // The natives read no web font: one on disk is decoded into memory
        byte[] web = webFont(file);
        return web == null ? CgFontData.ofFile(file, faceIndex)
                : CgFontData.ofBytes(Sfnt.extractFace(CgWebFonts.decode(web), faceIndex));
    }

    /** The bytes of {@code file} if it is a web font; null otherwise, or when it cannot be read. */
    private static byte[] webFont(Path file) {
        byte[] magic = new byte[4];
        try (DataInputStream in = new DataInputStream(Files.newInputStream(file))) {
            in.readFully(magic);
            return CgWebFonts.isWoff(magic) ? Files.readAllBytes(file) : null;
        } catch (IOException unreadable) {
            return null;
        }
    }

    private static CgFont loadUnsized(CgFontData data,
                                      String logicalName,
                                      int faceIndex,
                                      CgFontStyle style,
                                      List<CgFontVariation> variations) {
        validate(data, logicalName, style);
        List<CgFontVariation> canonicalVariations = CgFontKey.canonicalizeVariations(variations);
        LoadedNativeState state = loadNativeState(data, canonicalVariations, null, false);
        CgFont font = new CgFont(logicalName, faceIndex, style, data, canonicalVariations,
                false, null, null, state.variationAxes,
                state.ftLibrary, state.ftFace, null, null);
        font.pictureOnly = state.pictureOnly;
        return font;
    }

    private static CgFont loadSized(CgFontData data,
                                    String logicalName,
                                    int faceIndex,
                                    CgFontStyle style,
                                    float targetPx,
                                    List<CgFontVariation> variations,
                                    CgFont baseFont) {
        validate(data, logicalName, style);
        if (targetPx <= 0) {
            throw new IllegalArgumentException("targetPx must be > 0, got: " + targetPx);
        }
        List<CgFontVariation> canonicalVariations = CgFontKey.canonicalizeVariations(variations);
        LoadedNativeState state = loadNativeState(data, canonicalVariations, Float.valueOf(targetPx), true);
        CgFont font = new CgFont(logicalName, faceIndex, style, data, canonicalVariations,
                true, Float.valueOf(targetPx), state.metrics, state.variationAxes,
                state.ftLibrary, state.ftFace, state.hbFont, baseFont);
        font.pictureOnly = state.pictureOnly;
        return font;
    }

    /**
     * The single chokepoint every {@code load(...)} overload funnels through, which is why the
     * profiling scope lives here rather than on the public entry points.
     *
     * <p>Font loading is a startup cost that had never been measured — it creates a FreeType
     * library and face, optionally an HarfBuzz font, and parses the whole font file. Cheap per call
     * but called once per font per size, and entirely on whichever thread asked.
     */
    private static LoadedNativeState loadNativeState(CgFontData data,
                                                     List<CgFontVariation> variations,
                                                     Float targetPx,
                                                     boolean createHbFont) {
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "font.loadNative")) {
            CgTrace.add(CgChannels.TEXT, "font.loadNative.count", 1);
            if (data.file() == null) {
                CgTrace.counter(CgChannels.TEXT, "font.loadNative.bytes", data.bytes().length);
            }
            return loadNativeStateInternal(data, variations, targetPx, createHbFont);
        }
    }

    private static LoadedNativeState loadNativeStateInternal(CgFontData data,
                                                             List<CgFontVariation> variations,
                                                             Float targetPx,
                                                             boolean createHbFont) {
        FreeTypeLibrary ftLib = FreeTypeLibrary.create();
        FTFace face = null;
        HBFont hbFont = null;
        try {
            face = data.openFace(ftLib);
            applyVariationsToFace(face, variations);
            // A face of stored pictures alone has no size to set: HarfBuzz shapes and measures it instead
            boolean pictureOnly = false;
            try {
                setSize(face, targetPx != null ? targetPx : 16f);
            } catch (FreeTypeException e) {
                if (!CgColorFont.storesPictures(data)) {
                    if (targetPx != null) throw e;
                } else {
                    pictureOnly = true;
                }
            }

            List<CgFontAxisInfo> availableAxes = extractVariationAxes(face);
            CgFontMetrics metrics = null;
            if (createHbFont && pictureOnly) {
                float px = targetPx;
                hbFont = CgColorFont.open(data);
                // 26.6 pixels, as the FreeType-backed font gives the shaper
                hbFont.setScale(Math.round(px * 64), Math.round(px * 64));
                hbFont.setPpem(Math.round(px), Math.round(px));
                applyVariationsToHbFont(hbFont, variations);
                metrics = pictureMetrics(hbFont, px);
            } else if (createHbFont) {
                hbFont = FreeTypeHarfBuzzIntegration.createHBFontFromFTFace(face);
                applyVariationsToHbFont(hbFont, variations);
                metrics = extractMetrics(face, targetPx.floatValue(), data);
            }
            return new LoadedNativeState(ftLib, face, hbFont, availableAxes, metrics, pictureOnly);
        } catch (RuntimeException e) {
            destroyQuietly(hbFont, face, ftLib);
            throw e;
        } catch (Error e) {
            destroyQuietly(hbFont, face, ftLib);
            throw e;
        }
    }

    public boolean isSizeBound() {
        return sizeBound;
    }

    public String getLogicalName() {
        return logicalName;
    }

    /** Which face of the file this is; 0 unless it was loaded out of a collection. */
    public int getFaceIndex() {
        return faceIndex;
    }

    public CgFontStyle getStyle() {
        return style;
    }

    public float getTargetPx() {
        requireSizeBound("This font has no target pixel size. Call atSize(int) first.");
        return key.getTargetPx();
    }

    public CgFont atSize(float targetPx) {
        checkNotDisposed();
        if (targetPx <= 0) {
            throw new IllegalArgumentException("targetPx must be > 0, got: " + targetPx);
        }
        if (sizeBound && key.getTargetPx() == targetPx) {
            return this;
        }
        if (baseFont != null) {
            return baseFont.atSize(targetPx);
        }

        // Locked: one base font backs families on every thread that shapes text.
        synchronized (sizedVariants) {
            Float cacheKey = CgFontKey.exact(targetPx);
            CgFont cached = sizedVariants.get(cacheKey);
            if (cached != null && !cached.isDisposed()) {
                return cached;
            }
            CgFont sized = loadSized(data, logicalName, faceIndex, style, targetPx, variations, this);
            sizedVariants.put(cacheKey, sized);
            return sized;
        }
    }

    public CgFontKey getKey() {
        requireSizeBound("This font has no size-bound key. Call atSize(int) first.");
        return key;
    }

    public CgFontMetrics getMetrics() {
        requireSizeBound("This font has no size-bound metrics. Call atSize(int) first.");
        return metrics;
    }

    public List<CgFontVariation> getVariations() {
        return variations;
    }

    public List<CgFontAxisInfo> getVariationAxes() {
        return variationAxes;
    }

    /**
     * The family the file names itself, such as {@code "IBM Plex Sans"}, or the logical name it was loaded under.
     *
     * <pre>{@code
     * CgFont font = CgFont.load(bytes, "upload", CgFontStyle.REGULAR);
     * title.setText(font.getFamilyName() + " " + font.getStyleName());   // "IBM Plex Sans Regular"
     * }</pre>
     */
    public String getFamilyName() {
        checkNotDisposed();
        synchronized (faceLock()) {
            String name = ftFace == null ? null : ftFace.getFamilyName();
            return name == null ? logicalName : name;
        }
    }

    /** The style the file names itself, such as {@code "Bold Italic"}; empty when it names none. */
    public String getStyleName() {
        checkNotDisposed();
        synchronized (faceLock()) {
            String name = ftFace == null ? null : ftFace.getStyleName();
            return name == null ? "" : name;
        }
    }

    /** How many glyphs the face holds, ligatures and alternates included; 0 for one of stored pictures alone. */
    public int getGlyphCount() {
        checkNotDisposed();
        synchronized (faceLock()) {
            return ftFace == null ? 0 : ftFace.getNumGlyphs();
        }
    }

    public boolean isVariableFont() {
        return !variationAxes.isEmpty();
    }

    /** The axis tagged {@code tag} ({@code "wght"}, {@code "slnt"}, {@code "ital"}...), or null when this face has none. */
    public CgFontAxisInfo axis(String tag) {
        for (CgFontAxisInfo axis : variationAxes) {
            if (axis.getTag().equals(tag)) return axis;
        }
        return null;
    }

    /**
     * This face at {@code variations} instead of its own, at the same size: one instance of a variable font. Made once
     * per set of values and kept, as {@link #atSize} keeps sizes, so asking again is a map lookup.
     *
     * <pre>{@code
     * CgFont plex = CgFont.load("assets/fonts/IBMPlexSans-Variable.ttf", CgFontStyle.REGULAR, 24);
     * CgFont semibold = plex.withVariations(List.of(new CgFontVariation("wght", 600)));
     * CgFont leaning = slanted.withVariations(List.of(new CgFontVariation("slnt", -10)));   // OpenType slant: negative leans right
     * }</pre>
     *
     * <ul>
     *   <li>Values are not clamped: read {@link #getVariationAxes()} for each axis's range first. FreeType clamps an
     *       out-of-range value, but the key would still name the value asked for.</li>
     *   <li>The list replaces this font's variations, it does not add to them; the same list returns this font.</li>
     *   <li>Each instance is its own native face and its own glyphs in the atlas: round an animated value before
     *       asking, or every frame makes another.</li>
     * </ul>
     */
    public CgFont withVariations(List<CgFontVariation> variations) {
        checkNotDisposed();
        List<CgFontVariation> wanted = CgFontKey.canonicalizeVariations(variations);
        if (wanted.equals(this.variations)) {
            return this;
        }
        CgFont root = baseFont != null ? baseFont : this;
        CgFont variant;
        synchronized (root.axisVariants) {
            variant = root.axisVariants.get(wanted);
            if (variant == null || variant.isDisposed()) {
                variant = loadUnsized(data, logicalName, faceIndex, style, wanted);
                root.axisVariants.put(wanted, variant);
            }
        }
        return sizeBound ? variant.atSize(key.getTargetPx()) : variant;
    }

    public boolean canDisplayCodePoint(int codePoint) {
        int glyph = getGlyphIndex(codePoint);
        if (glyph == 0 || !pictureOnly) return glyph != 0;
        // A picture face's glyph with no picture would draw blank: another face's job, unless it is invisible anyway
        if (Character.isWhitespace(codePoint) || codePoint == 0x200D || codePoint >= 0xFE00 && codePoint <= 0xFE0F
                || codePoint >= 0xE0000 && codePoint <= 0xE007F) {
            return true;
        }
        CgColorFont colour = CgColorFont.of(this);
        return colour != null && colour.picture(glyph, CgFontPalette.NORMAL) != null;
    }

    /** Whether this face draws {@code codePoint} in colours of its own: layers, a painting or a stored picture. */
    public boolean isColourGlyph(int codePoint) {
        int glyph = getGlyphIndex(codePoint);
        if (glyph == 0) return false;
        if (CgColorGlyphs.of(this).find(glyph) >= 0) return true;
        CgColorFont colour = CgColorFont.of(this);
        return colour != null && colour.picture(glyph, CgFontPalette.NORMAL) != null;
    }

    /** Whether this face holds stored pictures alone: FreeType cannot size or rasterise it. */
    public boolean isPictureOnly() {
        return pictureOnly;
    }

    private static CgFontMetrics pictureMetrics(HBFont font, float px) {
        int[] extents = new int[3];
        boolean found = font.horizontalExtents(extents);
        float ascender = found ? extents[0] / 64f : px * 0.8f;
        float descender = found ? Math.abs(extents[1]) / 64f : px * 0.2f;
        float lineGap = found ? Math.max(0f, extents[2] / 64f) : 0f;
        float thickness = px / 14f;
        return new CgFontMetrics(ascender, descender, lineGap, ascender + descender + lineGap, ascender * 0.5f,
                ascender * 0.7f, px * 0.12f, thickness, -px * 0.3f, thickness);
    }

    /**
     * Sparse cmap cache, one lazily-allocated 256-entry block per codepoint block.
     *
     * <p>{@link #getGlyphIndex} is a JNI call into FreeType, and font-family resolution calls it
     * <em>per character of every string shaped</em> to decide which face covers each cluster.
     * Measured on a 1000-label UI, that made font resolution 18% of all shaping time — for an
     * answer that is a property of the font file and can never change.
     *
     * <p>Entries store {@code glyphIndex + 1} so that the array's natural zero-fill means
     * "not yet looked up". That is what makes this safe to publish without synchronisation: a
     * thread seeing a partially-populated block simply recomputes the entries it finds as zero,
     * and {@code int} writes are atomic, so the worst case is a duplicated lookup rather than a
     * wrong answer. Storing the raw index would make 0 ambiguous between "uncached" and the
     * legitimate "no glyph" result, and a racing reader could then report a covered character as
     * uncovered.
     */
    private final int[][] glyphIndexCache = new int[(Character.MAX_CODE_POINT >> 8) + 1][];

    public int getGlyphIndex(int codePoint) {
        checkNotDisposed();
        if (codePoint < 0 || codePoint > Character.MAX_CODE_POINT) {
            return 0;
        }
        if (ftFace == null) {
            return 0;
        }

        int blockIndex = codePoint >>> 8;
        int[] block = glyphIndexCache[blockIndex];
        if (block == null) {
            block = new int[256];
            glyphIndexCache[blockIndex] = block;
        }

        int slot = codePoint & 0xFF;
        int cached = block[slot];
        if (cached != 0) {
            return cached - 1;
        }

        int index;
        synchronized (faceLock) {
            // Asked from a worker, dispose() may have freed the face since the checks above
            if (ftFace == null) return 0;
            index = ftFace.getCharIndex(codePoint);
        }
        block[slot] = index + 1;
        return index;
    }

    /**
     * The font as standalone bytes. An installed font is opened from its file and holds none until
     * asked; the first call reads the file.
     */
    public byte[] getFontBytes() {
        checkNotDisposed();
        return data.bytes();
    }

    /** Where this font's data lives — one object shared by every size of it. @see CgFontData */
    public CgFontData getData() {
        checkNotDisposed();
        return data;
    }

    public boolean isDisposed() {
        return disposed;
    }

    public void setDisposeListener(Runnable listener) {
        this.disposeListener = listener;
    }

    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;

        if (sizedVariants != null) {
            List<CgFont> variants;
            synchronized (sizedVariants) {
                variants = new ArrayList<CgFont>(sizedVariants.values());
                sizedVariants.clear();
            }
            for (CgFont variant : variants) {
                if (variant != null) {
                    variant.dispose();
                }
            }
        }

        if (axisVariants != null) {
            List<CgFont> variants;
            synchronized (axisVariants) {
                variants = new ArrayList<CgFont>(axisVariants.values());
                axisVariants.clear();
            }
            for (CgFont variant : variants) {
                variant.dispose();
            }
        }

        if (baseFont != null) {
            baseFont.detachSizedVariant(this);
        }

        if (disposeListener != null) {
            try {
                disposeListener.run();
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Error in dispose listener", e);
            }
            disposeListener = null;
        }

        if (msdfFtFont != null) {
            try {
                msdfFtFont.destroy();
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Error destroying MSDF font", e);
            }
            msdfFtFont = null;
        }
        if (msdfFtInstance != null) {
            try {
                msdfFtInstance.destroy();
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Error destroying MSDF FreeTypeIntegration", e);
            }
            msdfFtInstance = null;
        }

        if (hbFont != null) {
            try {
                hbFont.destroy();
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Error destroying HBFont", e);
            }
            hbFont = null;
        }
        synchronized (faceLock) {
            if (ftFace != null) {
                try {
                    ftFace.destroy();
                } catch (Exception e) {
                    LOGGER.log(Level.WARNING, "Error destroying FTFace", e);
                }
                ftFace = null;
            }
        }
        if (ftLibrary != null) {
            try {
                ftLibrary.destroy();
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Error destroying FreeTypeLibrary", e);
            }
            ftLibrary = null;
        }
    }

    /**
     * Held by everything that uses this font's FreeType face or the HarfBuzz font over it: shaping, rasterising, a
     * code point's glyph index. Neither is thread-safe, and rasterising moves the face to another size that shaping
     * must not see. Each sized font has a face of its own, so this is a lock per face.
     *
     * <pre>{@code
     * synchronized (font.faceLock()) {
     *     shaper.shape(text, start, end, key, font, rtl, hbFont);
     * }
     * }</pre>
     */
    public Object faceLock() {
        return faceLock;
    }

    /**
     * The HarfBuzz font over this face: the layout engine's seam, public because it lives in {@code text/layout}, as
     * {@code CgFontFamily.requireShapingFont}. Not ordinary API: shape through {@code CgTextLayout}. Hold
     * {@link #faceLock()} while using it.
     */
    public HBFont getHbFontInternal() {
        checkNotDisposed();
        requireSizeBound("Text shaping requires a size-bound font. Call atSize(int) first.");
        return hbFont;
    }

    /**
     * Sets {@code face} to {@code px} pixels to an em, which need not be a whole number: FreeType takes 64ths of one.
     *
     * <pre>{@code
     * CgFont.setSize(face, 13.6f);   // 85% of 16px
     * }</pre>
     */
    public static void setSize(FTFace face, float px) {
        face.setCharSize(0, Math.max(1, Math.round(px * 64f)), 72, 72);
    }

    public FTFace getFtFace() {
        checkNotDisposed();
        requireSizeBound("Glyph rasterization requires a size-bound font. Call atSize(int) first.");
        return ftFace;
    }

    public void restoreBaseFontSizeForShaping() {
        checkNotDisposed();
        requireSizeBound("Cannot restore shaping size on an unsized font.");
        if (ftFace == null || pictureOnly) {
            return;
        }
        synchronized (faceLock) {
            setSize(ftFace, key.getTargetPx());
            // Not for an instance: the sync gives HarfBuzz a FreeType face of its own, at the font's default axes,
            // and the face it was made over is already back at this size
            if (hbFont != null && !hbFont.isDestroyed() && variations.isEmpty()) {
                FreeTypeHarfBuzzIntegration.syncFontMetrics(hbFont, ftFace);
                // The sync takes the scale from the face's whole pixels to the em, which a font may force: 17.33px
                // would shape as 17px from the second restore on
                int scale = Math.round(key.getTargetPx() * 64);
                hbFont.setScale(scale, scale);
            }
        }
    }

    public FreeTypeMSDFIntegration.Font getMsdfFont() {
        checkNotDisposed();
        requireSizeBound("MSDF generation requires a size-bound font. Call atSize(int) first.");
        if (msdfFtFont != null) {
            return msdfFtFont;
        }

        if (!FreeTypeMSDFIntegration.isAvailable()) {
            LOGGER.warning("MSDF FreeTypeIntegration is not available; "
                    + "MSDF generation will be skipped for font: " + logicalName);
            return null;
        }

        try {
            msdfFtInstance = FreeTypeMSDFIntegration.create();
            msdfFtFont = data.openMsdfFont(msdfFtInstance);
            applyVariationsToMsdfFont(msdfFtFont, variations);
            return msdfFtFont;
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Failed to initialize MSDF font for: " + logicalName, e);
            if (msdfFtFont != null) {
                try {
                    msdfFtFont.destroy();
                } catch (Exception ignored) {
                }
                msdfFtFont = null;
            }
            if (msdfFtInstance != null) {
                try {
                    msdfFtInstance.destroy();
                } catch (Exception ignored) {
                }
                msdfFtInstance = null;
            }
            return null;
        }
    }

    private void detachSizedVariant(CgFont variant) {
        if (sizedVariants == null || variant == null || !variant.sizeBound) {
            return;
        }
        synchronized (sizedVariants) {
            CgFont cached = sizedVariants.get(Float.valueOf(variant.key.getTargetPx()));
            if (cached == variant) {
                sizedVariants.remove(Float.valueOf(variant.key.getTargetPx()));
            }
        }
    }

    private static void validateFontBytes(byte[] fontData, String logicalName, CgFontStyle style) {
        if (fontData == null || fontData.length == 0) {
            throw new IllegalArgumentException("fontData must not be null or empty");
        }
        if (logicalName == null) {
            throw new IllegalArgumentException("logicalName must not be null");
        }
        if (style == null) {
            throw new IllegalArgumentException("style must not be null");
        }
    }

    private static void validate(CgFontData data, String logicalName, CgFontStyle style) {
        if (data == null) {
            throw new IllegalArgumentException("font data must not be null");
        }
        if (logicalName == null) {
            throw new IllegalArgumentException("logicalName must not be null");
        }
        if (style == null) {
            throw new IllegalArgumentException("style must not be null");
        }
    }

    private static void destroyQuietly(HBFont hbFont, FTFace face, FreeTypeLibrary library) {
        if (hbFont != null) {
            try {
                hbFont.destroy();
            } catch (Exception ignored) {
            }
        }
        if (face != null) {
            try {
                face.destroy();
            } catch (Exception ignored) {
            }
        }
        if (library != null) {
            try {
                library.destroy();
            } catch (Exception ignored) {
            }
        }
    }

    private static void applyVariationsToFace(FTFace face, List<CgFontVariation> variations) {
        if (variations == null || variations.isEmpty()) {
            return;
        }
        face.setVariationCoordinates(toVariationTags(variations), toVariationValues(variations));
    }

    private static void applyVariationsToHbFont(HBFont hbFont, List<CgFontVariation> variations) {
        if (variations == null || variations.isEmpty()) {
            return;
        }
        hbFont.setVariations(toVariationTags(variations), toVariationValues(variations));
    }

    private static void applyVariationsToMsdfFont(FreeTypeMSDFIntegration.Font font,
                                                  List<CgFontVariation> variations) {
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

    private static CgFontMetrics extractMetrics(FTFace face, float targetPx, CgFontData data) {
        int unitsPerEM = face.getUnitsPerEM();
        float scale = (float) targetPx / unitsPerEM;

        float ascender = face.getAscender() * scale;
        float descender = Math.abs(face.getDescender() * scale);
        float faceHeight = face.getHeight() * scale;
        float lineGap = faceHeight - ascender - descender;
        if (lineGap < 0) {
            lineGap = 0;
        }
        Sfnt.LineMetrics line = Sfnt.lineMetrics(data.bytes());
        if (line != null) {
            ascender = line.ascent() * scale;
            descender = line.descent() * scale;
            lineGap = line.gap() * scale;
        }
        float lineHeight = ascender + descender + lineGap;

        float xHeight = measureGlyphHeight(face, 'x', scale);
        float capHeight = measureGlyphHeight(face, 'H', scale);
        if (xHeight <= 0) {
            xHeight = ascender * 0.5f;
        }
        if (capHeight <= 0) {
            capHeight = ascender * 0.7f;
        }

        // THE FONT'S OWN DECORATION LINES, which FreeType's face record carries only half of and the bindings not
        // at all. Both tables store the TOP of the line y-up; the metrics hold its CENTRE y-down, which is what
        // the layout positions a rect by.
        Sfnt.Decorations lines = Sfnt.decorations(data.bytes());
        float underlineThickness = lines.underlineThickness() * scale;
        float underlineOffset = (lines.underlineThickness() / 2f - lines.underlinePosition()) * scale;
        float strikeoutThickness = lines.strikeoutSize() * scale;
        float strikeoutOffset = (lines.strikeoutSize() / 2f - lines.strikeoutPosition()) * scale;

        return new CgFontMetrics(ascender, descender, lineGap, lineHeight, xHeight, capHeight,
                underlineOffset, underlineThickness, strikeoutOffset, strikeoutThickness);
    }

    private static float measureGlyphHeight(FTFace face, int charCode, float scale) {
        try {
            int glyphIndex = face.getCharIndex(charCode);
            if (glyphIndex == 0) {
                return 0;
            }
            face.loadGlyph(glyphIndex, FTLoadFlags.FT_LOAD_DEFAULT);
            return face.getGlyphMetrics().getHoriBearingY() / 64.0f;
        } catch (FreeTypeException e) {
            return 0;
        }
    }

    private static List<CgFontAxisInfo> extractVariationAxes(FTFace face) {
        FTVariationAxisInfo[] axes = face.getVariationAxes();
        if (axes == null || axes.length == 0) {
            return Collections.emptyList();
        }
        List<CgFontAxisInfo> mapped = new ArrayList<CgFontAxisInfo>(axes.length);
        for (FTVariationAxisInfo axis : axes) {
            mapped.add(new CgFontAxisInfo(
                    axis.getTag(),
                    axis.getName(),
                    axis.getMinValue(),
                    axis.getDefaultValue(),
                    axis.getMaxValue()));
        }
        return Collections.unmodifiableList(mapped);
    }

    private void checkNotDisposed() {
        if (disposed) {
            throw new IllegalStateException("CgFont has been disposed: " + logicalName);
        }
    }

    private void requireSizeBound(String message) {
        if (!sizeBound) {
            throw new IllegalStateException(message);
        }
    }

    @Override
    public String toString() {
        return "CgFont{logicalName=" + logicalName
                + (faceIndex != 0 ? ", faceIndex=" + faceIndex : "")
                + ", style=" + style
                + ", sizeBound=" + sizeBound
                + ", targetPx=" + (sizeBound ? key.getTargetPx() : "unsized")
                + ", disposed=" + disposed + "}";
    }

    private static final class LoadedNativeState {
        private final boolean pictureOnly;
        private final FreeTypeLibrary ftLibrary;
        private final FTFace ftFace;
        private final HBFont hbFont;
        private final List<CgFontAxisInfo> variationAxes;
        private final CgFontMetrics metrics;

        private LoadedNativeState(FreeTypeLibrary ftLibrary,
                                  FTFace ftFace,
                                  HBFont hbFont,
                                  List<CgFontAxisInfo> variationAxes,
                                  CgFontMetrics metrics, boolean pictureOnly) {
            this.ftLibrary = ftLibrary;
            this.ftFace = ftFace;
            this.hbFont = hbFont;
            this.pictureOnly = pictureOnly;
            this.variationAxes = variationAxes;
            this.metrics = metrics;
        }
    }
}
