package com.crystalgraphics.media.subtitle;

import javax.annotation.Nullable;
import java.util.Set;

/**
 * A run of a cue's words that look alike.
 *
 * <pre>{@code
 * for (CgCueSpan span : cue.spans()) {
 *     if (span.ruby() == null) say(span.text(), span.color());
 *     else sayWithReading(span.text(), span.ruby());
 * }
 * }</pre>
 *
 * @param text      the words, character references read
 * @param ruby      the reading written over them ({@code <ruby>}); null without one
 * @param color     ARGB, 0 where the cue names none
 * @param rubyColor the reading's, as {@code color}
 * @param classes   the other classes of the {@code <c>} tags round this run alone, such as {@code sup}
 */
public record CgCueSpan(String text, @Nullable String ruby, int color, int rubyColor, boolean italic, boolean bold,
                        boolean underline, Set<String> classes) {
}
