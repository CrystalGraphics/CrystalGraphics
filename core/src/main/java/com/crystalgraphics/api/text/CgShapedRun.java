package com.crystalgraphics.api.text;

import javax.annotation.Nullable;
import javax.annotation.Nullable;
import com.crystalgraphics.api.emoji.CgEmoji;
import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.text.font.CgColorGlyphs;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.text.layout.CgLineBreaker;
import com.crystalgraphics.text.layout.CgReshapeContext;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.Accessors;

import java.util.List;
import java.util.Set;

/**
 * Result of shaping a single directional run of text.
 *
 * <p>A shaped run contains the glyph IDs, cluster IDs, advances, and offsets
 * produced by HarfBuzz for a contiguous run of text with a single direction
 * (LTR or RTL). {@code glyphIds}, {@code clusterIds}, {@code advancesX},
 * {@code offsetsX}, and {@code offsetsY} all have the same length — one
 * entry per shaped glyph.</p>
 *
 * <h3>Construction</h3>
 * <p>Built via the implicit no-arg constructor plus fluent chain accessors
 * ({@code @Getter @Setter @Accessors(fluent = true, chain = true)}), e.g.
 * {@code new CgShapedRun().fontKey(k).resolvedFont(f).rtl(false).glyphIds(ids)...}.
 * Not treated as immutable once built — callers that hand out a {@code CgShapedRun}
 * to other code should not assume it won't be mutated further.</p>
 *
 * <h3>Glyph ID semantics</h3>
 * <p>{@code glyphIds} contains <strong>glyph indices</strong> (from
 * {@code HBGlyphInfo.getCodepoint()}) — NOT Unicode codepoints. After shaping,
 * HarfBuzz repurposes the "codepoint" field to hold the font-specific glyph
 * slot index that maps 1:1 to FreeType's glyph index.</p>
 *
 * <h3>Cluster IDs</h3>
 * <p>{@code clusterIds} contains byte offsets into the original UTF-8 input text,
 * as reported by {@code HBGlyphInfo.getCluster()}. These are used for cursor/
 * selection mapping (back-mapping shaped glyphs to source characters) and are
 * NOT used for atlas lookup.</p>
 *
 * <h3>Coordinate units (Logical Layout Space)</h3>
 * <p>All advance and offset values are in <strong>logical layout pixels</strong>,
 * converted from HarfBuzz's 26.6 fixed-point format by dividing by 64. These
 * values are part of the logical layout space in the three-space model and must
 * never be mutated by draw-time transforms such as UI scale or PoseStack.</p>
 *
 * <h3>Source position, not source text</h3>
 * <p>{@link #sourceStart}/{@link #sourceEnd} record this run's character range
 * within its paragraph — needed by {@link CgLineBreaker}
 * to re-shape sub-ranges when splitting an overflowing run at a word or grapheme
 * boundary. The paragraph text itself is supplied separately, once per paragraph,
 * via {@link CgReshapeContext} — this run does not
 * carry its own copy of the source string.</p>
 *
 * <h3>Resolved font</h3>
 * <p>{@link #resolvedFont} is the concrete {@link CgFont} this run was shaped
 * with, as opposed to {@link #fontKey} which only identifies it. Carrying the
 * resolved handle directly on the run lets later pipeline stages (glyph baking,
 * rendering) skip a second font-table lookup by key. Excluded from equality —
 * it is fully determined by {@link #fontKey}.</p>
 *
 * <h3>Public Text API</h3>
 * <p>This type lives in {@code api/text} because it is publicly exposed through
 * {@link CgTextLayout#lines()} — any consumer of a layout result necessarily
 * works with shaped runs. The internal shaping machinery produces this type but
 * does not own it.</p>
 *
 * <h3>Rich-text span fields</h3>
 * <p>{@link #argbColor}, {@link #decorations}, {@link #fontFeatures}, and
 * {@link #baselineShift} mirror {@link CgStyleSpan}'s fields — copied onto whichever
 * run resulted from shaping that span's sub-range. Landed here ahead of the splitting
 * logic that actually populates them: nothing constructs a run with non-default values
 * for these fields yet (see the BiDi-∩-style-span splitting work that does).</p>
 *
 * @see CgTextLayout
 * @see CgStyleSpan
 */
@Getter
@Setter
@Accessors(fluent = true, chain = true)
@EqualsAndHashCode
@ToString
public final class CgShapedRun {

    /** Font this run was shaped with. */
    private CgFontKey fontKey;

    /** Resolved font handle for {@link #fontKey}; see class Javadoc. */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private CgFont resolvedFont;

    /** {@code true} if this run is right-to-left. */
    private boolean rtl;

    /**
     * The run's level in the bidi algorithm, which reorders a line: digits after right-to-left text are level 2 and move
     * with it, though they read left to right. 0 where unset.
     */
    private int bidiLevel;

    /**
     * HarfBuzz glyph IDs (= FreeType glyph indices).
     * NOT Unicode codepoints.
     */
    private int[] glyphIds;

    /**
     * HarfBuzz cluster IDs (byte offsets into UTF-8 source text).
     * Used for cluster/selection mapping only.
     */
    private int[] clusterIds;

    /** Per-glyph horizontal advance in logical layout pixels. */
    private float[] advancesX;

    /** Per-glyph horizontal offset in logical layout pixels. */
    private float[] offsetsX;

    /** Per-glyph vertical offset in logical layout pixels, positive down. */
    private float[] offsetsY;

    /** Sum of all {@code advancesX} values (total run width in logical layout pixels). */
    private float totalAdvance;

    /**
     * Start index (inclusive) into the paragraph text for this run's segment.
     * See {@link com.crystalgraphics.text.layout.CgReshapeContext}.
     */
    @EqualsAndHashCode.Exclude
    private int sourceStart;

    /**
     * End index (exclusive) into the paragraph text for this run's segment.
     * See {@link com.crystalgraphics.text.layout.CgReshapeContext}.
     */
    @EqualsAndHashCode.Exclude
    private int sourceEnd;

    /** Override color, {@code 0} = inherit the draw's default color. See {@link CgStyleSpan#argbColor()}. */
    private int argbColor;

    /** See {@link CgStyleSpan#decorations()}. */
    private Set<CgTextDecoration> decorations = Set.of();

    /** See {@link CgStyleSpan#decorationArgb()} — {@code 0} means "draw it in the text's own colour". */
    private int decorationArgb;

    /** See {@link CgStyleSpan#palette()}; null takes the paragraph's. */
    @Nullable
    private CgFontPalette palette;

    /** OpenType features to enable for this run's shaping. See {@link CgStyleSpan#fontFeatures()}. */
    private List<CgFontFeature> fontFeatures = List.of();

    /** Vertical baseline offset in logical pixels; {@code 0} = none. See {@link CgStyleSpan#baselineShift()}. */
    private float baselineShift;

    /** See {@link CgStyleSpan#shiftX()}. */
    private float shiftX;

    /** See {@link CgStyleSpan#shiftY()}. */
    private float shiftY;

    /** See {@link CgStyleSpan#decorationShift()}. */
    private float decorationShift;

    /** See {@link CgStyleSpan#decorationScale()}. */
    private float decorationScale = 1f;

    /** See {@link CgStyleSpan#decorationLook()}. */
    @Nullable
    private CgDecorationLook decorationLook;

    /** The language the run was shaped in; null where it was guessed. */
    private String language;

    /** Whether the run draws a truncated line's ellipsis: its source range is the marker's, not the text's. */
    private boolean marker;

    /** Whether lowercase letters were shaped as capitals: small capitals made from a smaller size of the font. */
    private boolean upper;

    /** Whether the run was shaped top to bottom, its glyphs standing upright in a vertical line. */
    private boolean upright;

    /** The room a run of no glyphs holds, whose line grows to fit it; null for text. */
    private CgInlineBox inlineBox;

    /** See {@link CgStyleSpan#extent()}; null takes the paragraph's fonts and line height. */
    @Nullable
    private CgInlineExtent extent;

    /** Takes what shaping this run's text again needs from {@code from}: a run cut or copied from it calls this. */
    public CgShapedRun shapedAs(CgShapedRun from) {
        this.fontFeatures = from.fontFeatures;
        this.bidiLevel = from.bidiLevel;
        this.language = from.language;
        this.upper = from.upper;
        this.upright = from.upright;
        this.inlineBox = from.inlineBox;
        this.extent = from.extent;
        this.shiftX = from.shiftX;
        this.shiftY = from.shiftY;
        return this;
    }

    /**
     * {@code true} when this run requested {@link CgFontStyle#BOLD}/{@link CgFontStyle#BOLD_ITALIC}
     * but {@link #resolvedFont}'s family had no distinct bold face to shape against (see
     * {@code CgFontFamilyGroup#resolve} falling back to {@link CgFontStyle#REGULAR}) — a signal
     * to the rasterizer to synthesize bold via {@code FTFace.outlineEmbolden}/an equivalent MSDF
     * shape-dilation pass, rather than silently rendering as plain regular weight.
     */
    private boolean syntheticBold;

    /**
     * The slant this run's face does not have, as a skew (horizontal shift per unit of height, rightward positive);
     * 0 for none. {@code 0.25} is Chromium's fake italic, and an {@code oblique} angle's is its tangent. A distance-field
     * glyph is drawn with its quad sheared by it; a bitmap glyph is rasterised sheared.
     */
    private float syntheticSkew;

    /**
     * Per-glyph "is a line break immediately before this glyph provably safe" flag, from
     * HarfBuzz's {@code HB_GLYPH_FLAG_UNSAFE_TO_BREAK} (inverted — {@code true} here means
     * safe). {@code null} means unknown (e.g. a hand-built fixture, or a shaper that didn't
     * populate it) — callers must treat that conservatively as "always re-shape", the same
     * as before this field existed. See {@link CgLineBreaker#findBestFittingBoundary}, the
     * only consumer: a {@code true} entry lets it slice this run's existing glyph/advance
     * data at that boundary instead of calling {@link com.crystalgraphics.text.layout.RunReshaper#reshape}.
     */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private boolean[] safeToBreakBefore;

    /**
     * The picture this run is, from a {@code <namespace:name>} token ({@code sourceStart} to {@code sourceEnd}): one
     * glyph, one em wide, never split. Null for a run of text. A copy of a run carries it.
     */
    private CgEmoji emoji;

    /**
     * How many glyphs this run bakes to in a {@link CgBakedGlyphs}: one per glyph, but a colour emoji bakes as each of
     * its layers. Count a layout's baked glyphs run by run with this, never with {@code glyphIds().length}.
     *
     * <pre>{@code
     * int at = 0;
     * for (CgShapedRun run : line) { mark(at, at + run.bakedGlyphCount()); at += run.bakedGlyphCount(); }
     * }</pre>
     */
    public int bakedGlyphCount() {
        if (glyphIds == null) return 0;
        if (emoji != null) return glyphIds.length;
        CgColorGlyphs colour = resolvedFont == null ? CgColorGlyphs.NONE : CgColorGlyphs.of(resolvedFont);
        if (colour.isEmpty()) return glyphIds.length;
        int count = 0;
        for (int glyphId : glyphIds) {
            int glyph = colour.find(glyphId);
            count += glyph < 0 ? 1 : colour.layerCount(glyph);
        }
        return count;
    }

    // Fluent chain accessors (fontKey(x) / fontKey()) generated by @Getter @Setter @Accessors above.
    // Construct with the implicit no-arg constructor, then set only the fields this run needs:
    // new CgShapedRun().fontKey(k).resolvedFont(f).rtl(false).glyphIds(ids)...
}
