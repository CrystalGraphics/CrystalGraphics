package com.crystalgraphics.api.text;

import javax.annotation.Nullable;
import com.crystalgraphics.api.font.CgFontFamilyGroup;
import lombok.Builder;

import java.util.List;
import java.util.Set;

/**
 * A styled range within a {@link CgStyledText}'s plain text.
 *
 * <p>{@code fontFeatures}/{@code decorations} default to an empty
 * collection when unset (via the builder or a {@code null} constructor argument) rather than
 * {@code null}, so consumers never need a null-check before iterating them. {@code argbColor}
 * of {@code 0} means "inherit the draw's default color" — not literal transparent black, since
 * a span never has a reason to render fully invisible.</p>
 *
 * <h3>Every field here is consumed</h3>
 * <p>Three of them once were not — {@code fontFeatures}, {@code baselineShift} and a
 * {@code fontFamilyOverride} that no longer exists. All three were carried faithfully from here
 * onto {@code CgShapedRun} and then dropped at the last step, so setting one did nothing and said
 * nothing. The first two were wired up on 2026-07-29 (see {@code CgSpanEffectTest});
 * {@code fontFamilyOverride} was <strong>removed</strong> rather than implemented, because
 * per-span family resolution has no consumer asking for it and an API that advertises a
 * capability it does not have is worse than one that does not offer it.</p>
 *
 * <p>Per-span family selection is still available through {@code weight}/{@code italic}/{@code oblique} plus
 * {@code CgFontFamilyGroup}, and per-<em>codepoint</em> fallback is what
 * {@code CgFontFamily.resolveRuns} already does. Reinstate an override only alongside a real
 * implementation.</p>
 *
 * <h3>Any span splits the shaping run at its boundaries</h3>
 * <p>Worth knowing when comparing spanned against unspanned text: a span's start and end become run
 * boundaries, and separately-shaped runs lose the kerning that would have applied across them. So
 * adding even a colour-only span can change a string's measured width slightly. That is inherent to
 * per-span shaping, not a defect.</p>
 *
 * @param start              start index (inclusive) into the owning {@code CgStyledText}'s plain text
 * @param end                end index (exclusive); must be {@code > start}
 * @param weight             CSS's {@code font-weight}, 1 to 1000; {@code 0} (the builder's default) is normal, 400.
 *                           Bold is 700; a variable face draws any weight, a static one its nearest face
 * @param italic             CSS's {@code font-style: italic}
 * @param oblique            CSS's {@code font-style: oblique}'s angle in degrees, positive leaning right; 0 upright.
 *                           Ignored when {@code italic}. A face without the slant leans synthetically at that angle
 * @param decorations        underline/strikethrough/overline, any combination; empty = none
 * @param argbColor          override color, {@code 0} = inherit the draw's default color
 * @param fontFeatures       OpenType feature tags applied at shaping time, e.g. {@code kern=0} or {@code smcp=1}; empty = none
 * @param baselineShift      vertical baseline offset in logical pixels, negative = up the screen; {@code 0} = none (super/subscript)..
 * @param family             the family this range is shaped in, loaded at its own size: a {@code <span>} of another
 *                           {@code font-family} or {@code font-size}. Null takes the text's
 * @param box                room this range holds instead of text; the range is one {@code U+FFFC}
 * @param startSpace         room before the range's first character, such as an inline element's padding and border
 * @param endSpace           the same after its last
 * @param palette            the palette a colour font draws this range in; null takes the text's
 * @param extent             how much of the line this range takes; null takes the text's fonts and line height
 * @param decorationShift    how far {@code decorations} are from the line's baseline, in logical pixels, negative = up: a raised
 *                           link's underline rises with it, and one round a raised word stays where it is
 * @param decorationScale    how big the text {@code decorations} were asked for is, against this range's own: one line under words of
 *                           several sizes is as thick all along. 0 is 1
 * @param decorationLook     how {@code decorations} are drawn; null is as the text has it
 * @param shiftX             how far right the range is drawn from where it is laid, in logical pixels: CSS {@code position: relative}.
 *                           Line breaking, line height and hit testing keep the laid place
 * @param shiftY             the same, down
 */
@Builder(toBuilder = true)
public record CgStyleSpan(
        int start,
        int end,
        float weight,
        boolean italic,
        float oblique,
        Set<CgTextDecoration> decorations,
        int argbColor,
        List<CgFontFeature> fontFeatures,
        float baselineShift,
        int decorationArgb,
        @Nullable CgFontFamilyGroup family,
        @Nullable CgInlineBox box,
        float startSpace,
        float endSpace,
        @Nullable CgFontPalette palette,
        @Nullable CgInlineExtent extent,
        float decorationShift,
        float decorationScale,
        @Nullable CgDecorationLook decorationLook,
        float shiftX,
        float shiftY
) {

    /** A span drawn where it is laid. */
    public CgStyleSpan(int start, int end, float weight, boolean italic, float oblique,
                       Set<CgTextDecoration> decorations, int argbColor, List<CgFontFeature> fontFeatures,
                       float baselineShift, int decorationArgb, @Nullable CgFontFamilyGroup family,
                       @Nullable CgInlineBox box, float startSpace, float endSpace, @Nullable CgFontPalette palette,
                       @Nullable CgInlineExtent extent, float decorationShift, float decorationScale,
                       @Nullable CgDecorationLook decorationLook) {
        this(start, end, weight, italic, oblique, decorations, argbColor, fontFeatures, baselineShift, decorationArgb,
                family, box, startSpace, endSpace, palette, extent, decorationShift, decorationScale, decorationLook, 0f, 0f);
    }

    /** CSS's {@code normal} weight. */
    public static final float NORMAL_WEIGHT = 400f;

    /** CSS's {@code bold} weight. */
    public static final float BOLD_WEIGHT = 700f;

    /** A span that keeps the text's own family, holds no box and adds no room at its ends. */
    public CgStyleSpan(int start, int end, float weight, boolean italic, float oblique,
                       Set<CgTextDecoration> decorations, int argbColor, List<CgFontFeature> fontFeatures,
                       float baselineShift, int decorationArgb) {
        this(start, end, weight, italic, oblique, decorations, argbColor, fontFeatures, baselineShift, decorationArgb,
                null, null, 0f, 0f);
    }

    /** A span in the text's own palette. */
    public CgStyleSpan(int start, int end, float weight, boolean italic, float oblique,
                       Set<CgTextDecoration> decorations, int argbColor, List<CgFontFeature> fontFeatures,
                       float baselineShift, int decorationArgb, @Nullable CgFontFamilyGroup family,
                       @Nullable CgInlineBox box, float startSpace, float endSpace) {
        this(start, end, weight, italic, oblique, decorations, argbColor, fontFeatures, baselineShift, decorationArgb,
                family, box, startSpace, endSpace, null);
    }

    /** A span as tall as the text's own lines have it. */
    public CgStyleSpan(int start, int end, float weight, boolean italic, float oblique,
                       Set<CgTextDecoration> decorations, int argbColor, List<CgFontFeature> fontFeatures,
                       float baselineShift, int decorationArgb, @Nullable CgFontFamilyGroup family,
                       @Nullable CgInlineBox box, float startSpace, float endSpace, @Nullable CgFontPalette palette) {
        this(start, end, weight, italic, oblique, decorations, argbColor, fontFeatures, baselineShift, decorationArgb,
                family, box, startSpace, endSpace, palette, null);
    }

    /** A span whose decorations are at the line's own baseline. */
    public CgStyleSpan(int start, int end, float weight, boolean italic, float oblique,
                       Set<CgTextDecoration> decorations, int argbColor, List<CgFontFeature> fontFeatures,
                       float baselineShift, int decorationArgb, @Nullable CgFontFamilyGroup family,
                       @Nullable CgInlineBox box, float startSpace, float endSpace, @Nullable CgFontPalette palette,
                       @Nullable CgInlineExtent extent) {
        this(start, end, weight, italic, oblique, decorations, argbColor, fontFeatures, baselineShift, decorationArgb,
                family, box, startSpace, endSpace, palette, extent, 0f, 1f, null);
    }

    public CgStyleSpan {
        if (start < 0 || end <= start) {
            throw new IllegalArgumentException("Invalid span range: start=" + start + ", end=" + end);
        }
        if (weight <= 0f) weight = NORMAL_WEIGHT;
        if (decorationScale <= 0f) decorationScale = 1f;
        decorations = decorations == null || decorations.isEmpty() ? Set.of() : Set.copyOf(decorations);
        fontFeatures = fontFeatures == null ? List.of() : List.copyOf(fontFeatures);
    }

    /** Whether this weight draws a family's bold face: 600 and above, CSS's rule for a family with two weights. */
    public boolean bold() {
        return weight >= 600f;
    }
}
