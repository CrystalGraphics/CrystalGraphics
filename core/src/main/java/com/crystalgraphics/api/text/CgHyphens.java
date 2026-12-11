package com.crystalgraphics.api.text;

import lombok.Builder;

import javax.annotation.Nullable;

/**
 * Where a word may be divided with a hyphen, CSS {@code hyphens} and its companions.
 *
 * <pre>{@code
 * CgHyphens.AUTO_ENGLISH                                          // divide English words
 * CgHyphens.builder().language("en").minWord(8).character("=")    // longer words only, marked =
 * CgHyphens.NONE                                                   // not even at a soft hyphen
 * }</pre>
 *
 * <ul>
 *   <li>{@code AUTO} needs a language with patterns, {@code assets/crystalgraphics/text/hyphen/<tag>.pat.txt} in TeX's
 *       format; English ships. Without them only soft hyphens (U+00AD) divide.</li>
 *   <li>The limits are Chromium's unless given: words of 5 or more, 2 characters before, 2 after.</li>
 * </ul>
 *
 * @param character what marks a divided word; null for U+2010, or {@code -} where the font lacks it
 * @param minWord   0 for the usual
 */
@Builder(toBuilder = true)
public record CgHyphens(Mode mode, @Nullable String language, @Nullable String character, int minWord, int minPrefix,
                        int minSuffix) {

    public enum Mode { NONE, MANUAL, AUTO }

    public static final CgHyphens MANUAL = builder().build();
    public static final CgHyphens NONE = builder().mode(Mode.NONE).build();
    public static final CgHyphens AUTO_ENGLISH = builder().mode(Mode.AUTO).language("en").build();

    public CgHyphens {
        if (mode == null) mode = Mode.MANUAL;
        if (minPrefix <= 0) minPrefix = 2;
        if (minSuffix <= 0) minSuffix = 2;
        minWord = Math.max(minWord <= 0 ? 5 : minWord, minPrefix + minSuffix);
    }
}
