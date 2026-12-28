package com.crystalgraphics.api.text;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontKey;

/**
 * Flat, per-glyph baked layout data for a single {@link CgTextLayout} — pen positions,
 * resolved font/glyph identity, and per-line metadata, computed once by the layout
 * engine's bake step instead of being re-derived by every consumer that walks
 * {@link CgTextLayout#lines()}'s line/run tree.
 *
 * <h3>Coordinate space</h3>
 * <p>{@link #penX}/{@link #penY} are relative to the layout's own {@code (0,0)}
 * origin — callers translate by their own draw position, they do not recompute it.
 * Both already include the glyph's own HarfBuzz offset ({@code CgShapedRun.offsetsX}/
 * {@code offsetsY}) added on top of the pen cursor.</p>
 *
 * <h3>{@code offsetX} — kept separate from {@code penX}</h3>
 * <p>The raw per-glyph horizontal offset (the same value already folded into
 * {@link #penX}), kept as its own array because render-time sub-pixel bucket selection
 * needs the glyph's local offset in isolation, not the fully-accumulated pen position —
 * matching the pre-baking behavior this replaces.</p>
 *
 * <h3>{@code argbColor} — override color, {@code 0} = inherit the draw's default</h3>
 * <p>Copied from each glyph's originating {@code CgShapedRun.argbColor()} (itself
 * copied from the {@code CgStyleSpan} that produced the run — see phases 8/9). {@code 0}
 * means the glyph has no per-span color override and should render with whatever default
 * color the draw call specifies; a renderer resolves the effective color as
 * {@code argbColor[i] != 0 ? argbColor[i] : draw.rgba}.</p>
 *
 * <h3>{@code justifiable} — Seam A, unconsumed</h3>
 * <p>{@code true} for a glyph immediately following a UAX#14 word/space boundary,
 * excluding the last such position on its line — a valid justification expansion
 * point. Nothing reads this array yet; it exists so a future justification pass
 * doesn't need to re-run
 * {@link com.crystalgraphics.text.layout.CgWebLineBreaks} over already-baked text to reconstruct it.</p>
 *
 * <h3>{@code lineHeight} / {@code lineStart} — per-line indexing</h3>
 * <p>{@code lineStart[lineIndex]} is the glyph index where that line's glyphs begin;
 * {@code lineStart[lineCount]} is a sentinel equal to {@code glyphCount}, so a line's
 * glyph range is always {@code [lineStart[i], lineStart[i + 1])}. {@code lineHeight[lineIndex]}
 * is that line's height. Both arrays have one entry per line (plus the sentinel on
 * {@code lineStart}) even though every line shares the same height today — real
 * per-line metrics land later without changing this shape.</p>
 * <p>{@code lineTextStart[lineIndex]} is where that line's paragraph starts in the string laid out: a run's
 * {@code sourceStart} counts from there.</p>
 * <p>{@code lineAscent[lineIndex]} is how far that line's baseline is below its top, half the leading left out: a
 * caller drawing the layout adds {@link com.crystalgraphics.api.font.CgFontMetrics#halfLeading} once for them all.</p>
 *
 * <h3>{@code decorations} — baked underline/strikethrough rectangles</h3>
 * <p>One {@link CgTextDecorationRect} per contiguous {@link CgShapedRun} whose
 * active {@link CgTextDecoration} on {@link CgShapedRun#getDecorations()} — one rect per
 * simultaneously-active decoration on a run, not just one per run — see
 * {@link CgTextDecorationRect} for the formulas. Empty for layouts with no decorated
 * spans (the common case).</p>
 *
 * <h3>{@code syntheticBold}/{@code syntheticSkew} — per-glyph faux style</h3>
 * <p>Copied from each glyph's originating run's {@code syntheticBold()}/{@code syntheticSkew()}: an embolden
 * and a slant the face does not have. Read by {@code CgResolvedGlyphs} when building each glyph's
 * {@code CgGlyphKey}, so synthesized and plain glyphs never collide in the atlas, and by the batch, which shears a
 * distance-field glyph's quad by the skew.</p>
 *
 * <h3>{@code upright} — turned back in a vertical line</h3>
 * <p>True for a glyph shaped top to bottom ({@link CgTextOrientation}): the batch turns its quad a quarter turn
 * anticlockwise about its pen point ({@code penX}, {@code penY}), so it stands upright once its line is turned
 * clockwise. The array is null where the layout holds none.</p>
 *
 * <h3>{@code emoji} — a picture in place of a glyph</h3>
 * <p>The picture of each glyph that is one, else null; the array itself is null where the layout holds none. Such a
 * glyph's {@code fontKey} and {@code font} are the family's primary (its size and metrics), its {@code colourLayer}
 * {@code LAYER | OWN_COLOUR} with a white {@code argbColor}, so only the draw's alpha reaches it.</p>
 *
 * <h3>{@code colourLayer} — one layer of a colour glyph</h3>
 * <p>A colour emoji (a {@code COLR} glyph) bakes as its layers, bottom first, each an ordinary glyph at the emoji's pen
 * position, the last taking its advance. {@link #LAYER} marks each: an outline skips it, as stroking a layer would draw
 * lines inside the picture. {@link #OWN_COLOUR} marks one whose {@code argbColor} is the font's palette colour, which
 * the draw's colour does not tint; a layer without it takes the text's colour, as the font asks.
 * {@link CgShapedRun#bakedGlyphCount()} is how many glyphs a run bakes to.</p>
 */
public record CgBakedGlyphs(
        int glyphCount,
        CgFontKey[] fontKeys,
        CgFont[] fonts,
        int[] glyphIds,
        float[] penX,
        float[] penY,
        float[] offsetX,
        int[] argbColor,
        boolean[] justifiable,
        float[] lineHeight,
        float[] lineAscent,
        int[] lineStart,
        int[] lineTextStart,
        CgTextDecorationRect[] decorations,
        boolean[] syntheticBold,
        float[] syntheticSkew,
        byte[] colourLayer,
        CgGlyphPicture[] emoji,
        boolean[] upright
) {

    /** Shared empty instance for zero-glyph layouts (e.g. an empty-string layout). */
    public static final CgBakedGlyphs EMPTY = new CgBakedGlyphs(
            0, new CgFontKey[0], new CgFont[0], new int[0],
            new float[0], new float[0], new float[0], new int[0], new boolean[0],
            new float[0], new float[0], new int[]{0}, new int[0], CgTextDecorationRect.NONE, new boolean[0], new float[0], new byte[0],
            null, null);

    /** {@link #colourLayer}: a layer of a colour glyph, which an outline skips. */
    public static final byte LAYER = 1;

    /** {@link #colourLayer}: its {@code argbColor} is the font's own colour, never tinted by the draw's. */
    public static final byte OWN_COLOUR = 2;
}
