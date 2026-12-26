package com.crystalgraphics.api.text;

import lombok.Builder;

import javax.annotation.Nullable;

/**
 * How a paragraph's lines are filled and what runs along them: CSS Text's line-level properties. All in logical pixels.
 *
 * <pre>{@code
 * CgTextLayout.of(story, font).maxWidth(300f)
 *         .align(CgTextAlign.JUSTIFY)
 *         .flow(CgTextFlow.builder().indent(24f).build())
 *         .build();
 * }</pre>
 *
 * <ul>
 *   <li>Justifying, indenting by a fraction and aligning need a {@code maxWidth}.</li>
 *   <li>A paragraph's lines end where a newline does, so each newline starts a "last line" of its own.</li>
 * </ul>
 *
 * @param indent         added before the first line, negative to pull it out
 * @param indentFraction more of the same, as a share of {@code maxWidth}
 * @param indentHanging  indents every line but those {@code indent} would
 * @param indentEachLine indents the first line after each newline too, not the first of all alone
 * @param alignLast      how the last line before a newline or the end is aligned; null follows {@code align},
 *                       a justified one starting
 * @param justify        what {@link CgTextAlign#JUSTIFY} stretches
 * @param hyphens        where a word may be divided; soft hyphens alone by default
 * @param cjk            break strictness, spacing and hanging punctuation
 * @param decorations    where underlines and the like are left out
 * @param breakSpaces    CSS {@code white-space: break-spaces}: a space takes room at a line's end instead of hanging
 *                       past it, and a line may break after each one
 * @param spread         how lines shorter than the width given are spread across it, over what {@code align} says
 */
@Builder(toBuilder = true)
public record CgTextFlow(float indent, float indentFraction, boolean indentHanging, boolean indentEachLine,
                         @Nullable CgTextAlign alignLast, @Nullable CgJustify justify, @Nullable CgHyphens hyphens,
                         @Nullable CgCjkRules cjk, @Nullable CgDecorationRules decorations,
                         boolean breakSpaces, @Nullable Spread spread) {

    /**
     * How CSS ruby text or its base fills the room its longer partner leaves. Every line is stretched where
     * {@code justify} allows, and one with nowhere to stretch is centred.
     *
     * <pre>{@code CgTextFlow.builder().spread(CgTextFlow.Spread.AROUND).build();}</pre>
     */
    public enum Spread {
        NONE,
        /** Nothing left at the line's ends. */
        BETWEEN,
        /** Half a gap left at each end. */
        AROUND
    }

    public static final CgTextFlow DEFAULT = builder().build();

    public CgTextFlow {
        if (justify == null) justify = CgJustify.AUTO;
        if (hyphens == null) hyphens = CgHyphens.MANUAL;
        if (cjk == null) cjk = CgCjkRules.DEFAULT;
        if (decorations == null) decorations = CgDecorationRules.DEFAULT;
        if (spread == null) spread = Spread.NONE;
    }
}
