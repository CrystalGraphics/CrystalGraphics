package com.crystalgraphics.api.text;

import lombok.Builder;

/**
 * Where a decoration line is left out: CSS {@code text-decoration-skip-ink} and {@code text-decoration-inset}.
 *
 * <pre>{@code
 * CgTextFlow.builder().decorations(CgDecorationRules.builder().skipInk(CgDecorationRules.SkipInk.AUTO).build())
 * CgDecorationRules.builder().insetStart(2f).insetEnd(2f).build()      // two pixels short at each end
 * }</pre>
 *
 * @param skipInk    whether an underline or overline breaks round the letters it would cross
 * @param insetStart how much later the line starts; negative reaches further
 */
@Builder(toBuilder = true)
public record CgDecorationRules(SkipInk skipInk, float insetStart, float insetEnd) {

    /** {@code AUTO} leaves lines under Chinese and Japanese characters whole. */
    public enum SkipInk { NONE, AUTO, ALL }

    public static final CgDecorationRules DEFAULT = builder().build();

    public CgDecorationRules {
        if (skipInk == null) skipInk = SkipInk.NONE;
    }
}
