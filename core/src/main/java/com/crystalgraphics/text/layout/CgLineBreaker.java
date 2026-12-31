package com.crystalgraphics.text.layout;

import com.crystalgraphics.text.unicode.CgBidi;
import com.crystalgraphics.text.unicode.CgGraphemes;
import com.crystalgraphics.api.text.CgLineShape;
import com.crystalgraphics.api.text.CgCjkRules;
import com.crystalgraphics.api.text.CgHyphens;
import java.util.BitSet;
import com.crystalgraphics.api.font.CgFontMetrics;
import com.crystalgraphics.api.text.CgShapedRun;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;

import com.crystalgraphics.api.text.CgWordBreak;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import javax.annotation.Nullable;
import java.util.function.ToDoubleFunction;

/**
 * Stateless line breaker that splits shaped runs into visual lines.
 *
 * <p>This class is <strong>pure Java</strong> — no GL imports, no native calls,
 * no mutable state. It operates on pre-shaped {@link CgShapedRun} objects and
 * produces lines of runs in <strong>visual order</strong> (after BiDi reordering).</p>
 *
 * <h3>Algorithm</h3>
 * <ol>
 *   <li>Accumulate runs onto the current line until adding a run would exceed
 *       {@code maxWidth} (if positive).</li>
 *   <li>When a run overflows, split it at real Unicode line-break boundaries
 *       ({@link CgWebLineBreaks}) — the largest fitting
 *       prefix is found via binary search rather than linear scan, since a full
 *       re-shape is required to measure each candidate. If no word-level boundary
 *       produces a fitting prefix at all (a single token wider than the line on
 *       its own), fall back to forced grapheme-cluster-level breaking
 *       ({@link CgGraphemes}) so the token still gets
 *       sliced to fit — never severing a combining-character sequence or
 *       surrogate pair. Word-level wrapping resumes immediately for whatever
 *       text follows the forced break.</li>
 *   <li>After gathering all logical runs for a line, apply per-line BiDi visual
 *       reordering using {@link CgBidi#reorderVisually}.</li>
 *   <li>Stop adding lines when total height exceeds {@code maxHeight} (if positive).</li>
 * </ol>
 *
 * <h3>Break opportunities</h3>
 * <p>Word-level break opportunities are whatever {@link CgWebLineBreaks}
 * reports for the {@linkplain Locale#ROOT root locale} (UAX #14 — spaces, hyphens,
 * CJK ideograph boundaries, punctuation classes, etc., not a hardcoded character
 * list). When none of those fit, grapheme-cluster boundaries from
 * {@link CgGraphemes} are used instead, guaranteeing
 * {@code maxWidth} is respected even for a single unbreakable token.</p>
 *
 * @see CgShapedRun
 * @see CgTextLayout
 */
public class CgLineBreaker {

    private static final char SOFT_HYPHEN = '\u00ad';
    private static final int[] NO_BREAKS = new int[0];

    private final CgHyphens hyphens;
    private final CgCjkRules cjk;
    private final CgWordBreak wordBreak;
    private final boolean breakLongWords;
    private final boolean breakSpaces;

    public CgLineBreaker() {
        this(CgWordBreak.NORMAL, true);
    }

    /** @param breakLongWords whether a word wider than a whole line is split, or left to overflow */
    public CgLineBreaker(CgWordBreak wordBreak, boolean breakLongWords) {
        this(wordBreak, breakLongWords, CgHyphens.MANUAL);
    }

    CgLineBreaker(CgWordBreak wordBreak, boolean breakLongWords, CgHyphens hyphens) {
        this(wordBreak, breakLongWords, hyphens, CgCjkRules.DEFAULT);
    }

    CgLineBreaker(CgWordBreak wordBreak, boolean breakLongWords, CgHyphens hyphens, CgCjkRules cjk) {
        this(wordBreak, breakLongWords, hyphens, cjk, false);
    }

    CgLineBreaker(CgWordBreak wordBreak, boolean breakLongWords, CgHyphens hyphens, CgCjkRules cjk,
                  boolean breakSpaces) {
        this.breakSpaces = breakSpaces;
        this.cjk = cjk;
        this.hyphens = hyphens;
        this.wordBreak = wordBreak;
        this.breakLongWords = breakLongWords;
    }

    /**
     * Break shaped runs into visual lines with optional intra-run word wrapping.
     *
     * <p>When a run overflows and carries source-text context, the breaker splits
     * it at Unicode line-break boundaries (falling back to forced grapheme-cluster
     * breaking when nothing fits), re-shapes the fragments via the {@code reshaper},
     * and places them across lines. If no reshaper is provided or the run lacks
     * source context, whole-run wrapping is used.</p>
     *
     * @param runs       shaped runs in logical (paragraph) order
     * @param maxWidth   maximum line width in pixels; {@code <= 0} means unbounded
     * @param maxHeight  maximum total layout height in pixels; {@code <= 0} means unbounded
     * @param metrics    font metrics for line height calculation
     * @param context    the paragraph's source-text context; may be {@code null} if
     *                   {@code reshaper} is also {@code null}
     * @param reshaper   callback for re-shaping run fragments; may be {@code null}
     * @return list of lines; each line is a list of {@link CgShapedRun} in visual order
     */
    public List<List<CgShapedRun>> breakLines(List<CgShapedRun> runs,
                                               float maxWidth, float maxHeight,
                                               CgFontMetrics metrics,
                                               CgReshapeContext context,
                                               RunReshaper reshaper) {
        return breakLines(runs, maxWidth, maxHeight, metrics, context, reshaper, 0f, 0f);
    }

    /** As above, the first line starting {@code firstIndent} in and every later one {@code laterIndent}. */
    List<List<CgShapedRun>> breakLines(List<CgShapedRun> runs, float maxWidth, float maxHeight, CgFontMetrics metrics,
                                       CgReshapeContext context, RunReshaper reshaper, float firstIndent,
                                       float laterIndent) {
        return breakLines(runs, maxWidth, maxHeight, metrics, context, reshaper, firstIndent, laterIndent,
                CgLineShape.NONE, 0f, null);
    }

    /**
     * As above, each line as wide as {@code shape} leaves it, the first of these {@code top} down the paragraph.
     *
     * @param heightOf how tall a line is, which decides what the next is beside; null is the font's own height
     */
    List<List<CgShapedRun>> breakLines(List<CgShapedRun> runs, float maxWidth, float maxHeight, CgFontMetrics metrics,
                                       CgReshapeContext context, RunReshaper reshaper, float firstIndent,
                                       float laterIndent, CgLineShape shape, float top,
                                       @Nullable ToDoubleFunction<List<CgShapedRun>> heightOf) {
        if (runs == null || runs.isEmpty()) {
            return Collections.emptyList();
        }
        if (metrics == null) {
            throw new IllegalArgumentException("metrics must not be null");
        }

        // A box sized to its text, then less its padding, is a few millionths short of it. Browsers lay out in
        // 64ths of a pixel, so that much over still fits
        if (maxWidth > 0) maxWidth += 1f / 64f;

        List<List<CgShapedRun>> lines = new ArrayList<List<CgShapedRun>>();
        List<CgShapedRun> currentLine = new ArrayList<CgShapedRun>();
        float totalHeight = 0.0f;
        float lineHeight = metrics.getLineHeight();
        // Where the current line starts and ends, which `shape` moves line by line
        float lineTop = top, tall = heightOf == null ? lineHeight : (float) heightOf.applyAsDouble(List.of());
        float currentWidth = firstIndent + shape.left(lineTop, tall);
        float limit = maxWidth - shape.right(lineTop, tall);

        // With a shape, lines differ: a run is cut one line at a time and the rest looked at again
        boolean shaped = !shape.cuts().isEmpty();
        Deque<CgShapedRun> pending = new ArrayDeque<CgShapedRun>(runs);
        // Where the paragraph may wrap: read only when a line has to end between two runs
        int[] paragraphBreaks = null;
        while (!pending.isEmpty()) {
            CgShapedRun run = pending.poll();
            float remainingWidth = maxWidth > 0 ? limit - currentWidth : Float.MAX_VALUE;

            if (maxWidth > 0 && run.totalAdvance() - overlap(currentLine, run) - hangs(context, run) - spaces(context, run)
                    - edgeGap(context, run, run.sourceEnd()) > remainingWidth && !allHangs(context, run)) {
                // Try to split the run against the CURRENT line's remaining space first —
                // finalizing the line before even attempting a split (the old behavior) threw
                // away however much of the run would still have fit, leaving the line short of
                // maxWidth whenever a multi-run paragraph (styled/BiDi-split text) handed us a
                // large run while the current line still had room left.
                // allowGraphemeFallback only when the current line is already empty -- then
                // remainingWidth == maxWidth, i.e. this attempt already IS against a fresh
                // line, so a forced mid-word split here is the genuine last resort (a single
                // token wider than a whole line). When the line already has content,
                // remainingWidth is just whatever's left over; forcing a mid-word split to
                // grab that small sliver instead of moving the whole word to a fresh line
                // (where it likely fits fine on its own) would split a word that didn't need
                // to be split at all -- that case defers to the fresh-line retry below.
                boolean allowGraphemeFallback = currentLine.isEmpty();
                float nextTop = lineTop + (currentLine.isEmpty() ? 0f : heightOf == null ? lineHeight : (float) heightOf.applyAsDouble(currentLine));
                float fullWidth = maxWidth - laterIndent - shape.left(nextTop, tall) - shape.right(nextTop, tall);
                List<CgShapedRun> fragments = (context != null && reshaper != null)
                        ? splitAtLineBreaks(context, run, remainingWidth, shaped ? Float.MAX_VALUE : fullWidth, reshaper,
                                allowGraphemeFallback)
                        : null;

                if ((fragments == null || fragments.size() <= 1) && !currentLine.isEmpty()) {
                    // A run starts wherever a style or a font changes, which is not by itself a place to wrap
                    List<CgShapedRun> carried = Collections.emptyList();
                    if (context != null && reshaper != null && run.sourceEnd() > run.sourceStart()) {
                        if (paragraphBreaks == null) paragraphBreaks = wrapsAt(context.sourceText());
                        int at = lastAtOrBefore(paragraphBreaks, run.sourceStart());
                        if (at > currentLine.get(0).sourceStart()) {
                            if (at < run.sourceStart()) carried = cutFrom(context, currentLine, at, reshaper);
                        } else if (!breakLongWords && at != run.sourceStart()) {
                            // The word began this line, so it overflows it, up to its first place to wrap
                            List<CgShapedRun> parts = splitAtLineBreaks(context, run, 0f, fullWidth, reshaper, true);
                            CgShapedRun kept = parts == null ? run : parts.get(0);
                            if (parts != null) for (int i = parts.size() - 1; i > 0; i--) pending.addFirst(parts.get(i));
                            currentWidth += kept.totalAdvance() - overlap(currentLine, kept);
                            currentLine.add(kept);
                            continue;
                        }
                    }
                    // Nothing from this run fits the remaining space — finalize the current
                    // line and retry the split against a fresh, full-width line.
                    lines.add(reorderVisually(currentLine));
                    lineTop += heightOf == null ? lineHeight : (float) heightOf.applyAsDouble(currentLine);
                    totalHeight += lineHeight;
                    if (maxHeight > 0 && totalHeight + lineHeight > maxHeight) {
                        return lines;
                    }
                    currentLine = new ArrayList<CgShapedRun>();
                    currentWidth = laterIndent + shape.left(lineTop, tall);
                    limit = maxWidth - shape.right(lineTop, tall);
                    remainingWidth = fullWidth;
                    if (!carried.isEmpty()) {
                        pending.addFirst(run);
                        for (int i = carried.size() - 1; i >= 0; i--) pending.addFirst(carried.get(i));
                        continue;
                    }
                    if (context != null && reshaper != null && run.totalAdvance() > remainingWidth) {
                        fragments = splitAtLineBreaks(context, run, remainingWidth, shaped ? Float.MAX_VALUE : fullWidth, reshaper,
                                true);
                    }
                }

                if (fragments != null && fragments.size() > 1) {
                    if (shaped) {
                        for (int i = fragments.size() - 1; i > 0; i--) pending.addFirst(fragments.get(i));
                        fragments = fragments.subList(0, 1);
                    }
                    for (CgShapedRun fragment : fragments) {
                        float fragRemaining = maxWidth > 0 ? limit - currentWidth : Float.MAX_VALUE;
                        // The space a piece ends with hangs past the edge, as it did where the split was chosen
                        if (maxWidth > 0 && fragment.totalAdvance() - overlap(currentLine, fragment) - hangs(context, fragment)
                                - spaces(context, fragment) - edgeGap(context, fragment, fragment.sourceEnd())
                                > fragRemaining && !allHangs(context, fragment)
                                && !currentLine.isEmpty()) {
                            lines.add(reorderVisually(currentLine));
                            lineTop += heightOf == null ? lineHeight : (float) heightOf.applyAsDouble(currentLine);
                            totalHeight += lineHeight;
                            if (maxHeight > 0 && totalHeight + lineHeight > maxHeight) {
                                return lines;
                            }
                            currentLine = new ArrayList<CgShapedRun>();
                            currentWidth = laterIndent + shape.left(lineTop, tall);
                            limit = maxWidth - shape.right(lineTop, tall);
                        }
                        if (fragment.glyphIds().length > 0) {
                            currentWidth += fragment.totalAdvance() - overlap(currentLine, fragment);
                            currentLine.add(fragment);
                        }
                    }
                    continue;
                }
            }

            // Whole-run placement: the run fits as-is, or no splitting was possible/available.
            currentWidth += run.totalAdvance() - overlap(currentLine, run);
            currentLine.add(run);
        }

        // Finalize last line
        if (!currentLine.isEmpty()) {
            lines.add(reorderVisually(currentLine));
        }

        return lines;
    }

    /*
     * How much narrower the line is with {@code next} at its end, one of the two a box reaching over the other: what
     * the layout takes off once the line is made (CgTextLayoutEngine.overhung). Uncounted here, a line measured at its
     * own width would not fit in it.
     */
    private static float overlap(List<CgShapedRun> line, CgShapedRun next) {
        if (line.isEmpty()) return 0f;
        CgShapedRun last = line.get(line.size() - 1);
        boolean boxed = next.inlineBox() != null;
        if (boxed == (last.inlineBox() != null) || last.rtl() || next.rtl()) return 0f;
        CgShapedRun text = boxed ? last : next;
        if (text.glyphIds().length == 0) return 0f;
        float overhang = boxed ? next.inlineBox().startOverhang() : last.inlineBox().endOverhang();
        return Math.max(0f, Math.min(overhang, text.totalAdvance() / 2f));
    }

    /**
     * Break shaped runs into visual lines.
     *
     * <p>Backward-compatible overload without intra-run reshaping support.
     * BiDi reordering is applied per line from the logical runs.</p>
     *
     * @param runs       shaped runs in logical (paragraph) order
     * @param maxWidth   maximum line width in pixels; {@code <= 0} means unbounded
     * @param maxHeight  maximum total layout height in pixels; {@code <= 0} means unbounded
     * @param metrics    font metrics for line height calculation
     * @return list of lines; each line is a list of {@link CgShapedRun} in visual order
     */
    public List<List<CgShapedRun>> breakLines(List<CgShapedRun> runs,
                                               float maxWidth, float maxHeight,
                                               CgFontMetrics metrics) {
        return breakLines(runs, maxWidth, maxHeight, metrics, null, null);
    }

    private int[] wrapsAt(String paragraph) {
        int[] boundaries = breakOpportunities(paragraph, wordBreak, cjk.lineBreak());
        return breakSpaces ? afterEverySpace(paragraph, boundaries) : boundaries;
    }

    private static int lastAtOrBefore(int[] ascending, int at) {
        int found = Arrays.binarySearch(ascending, at);
        if (found >= 0) return at;
        int before = -found - 2;
        return before < 0 ? -1 : ascending[before];
    }

    /** Takes what {@code line} holds from the source offset {@code at} off it, cutting the run {@code at} is inside. */
    private List<CgShapedRun> cutFrom(CgReshapeContext context, List<CgShapedRun> line, int at, RunReshaper reshaper) {
        List<CgShapedRun> taken = new ArrayList<CgShapedRun>();
        while (!line.isEmpty()) {
            CgShapedRun last = line.get(line.size() - 1);
            if (last.sourceEnd() <= at) break;
            line.remove(line.size() - 1);
            if (last.sourceStart() >= at) {
                taken.add(0, last);
                continue;
            }
            List<CgShapedRun> parts = buildFragments(context, last, last.sourceStart(), last.sourceEnd(),
                    at - last.sourceStart(), Float.MAX_VALUE, reshaper);
            line.add(parts.get(0));
            taken.addAll(0, parts.subList(1, parts.size()));
            break;
        }
        return taken;
    }

    /**
     * Where {@code segment} may wrap: offsets to break after, ascending, excluding 0 and its length.
     */
    static int[] breakOpportunities(String segment, CgWordBreak wordBreak, CgCjkRules.LineBreak rule) {
        if (rule == CgCjkRules.LineBreak.ANYWHERE) return CgGraphemes.boundaries(segment);
        return switch (wordBreak) {
            case NORMAL -> CgCjk.apply(segment, CgWebLineBreaks.opportunities(segment), rule);
            case KEEP_ALL -> Arrays.stream(CgWebLineBreaks.opportunities(segment))
                    .filter(at -> !(isCjk(segment.codePointBefore(at)) && isCjk(segment.codePointAt(at)))).toArray();
            // Any character, but a space stays at the end of its line
            case BREAK_ALL -> Arrays.stream(CgGraphemes.boundaries(segment))
                    .filter(at -> segment.charAt(at) != ' ').toArray();
        };
    }

    /** {@code boundaries} and one after each space {@code segment} holds. */
    private static int[] afterEverySpace(String segment, int[] boundaries) {
        int[] all = new int[boundaries.length + segment.length()];
        int count = 0, next = 0;
        for (int at = 1; at < segment.length(); at++) {
            boolean given = next < boundaries.length && boundaries[next] == at;
            if (given) next++;
            if (given || hangs(segment.charAt(at - 1))) all[count++] = at;
        }
        return Arrays.copyOf(all, count);
    }

    /**
     * Splits a run at line-break boundaries ({@link CgWebLineBreaks}). Finds the largest boundary whose
     * re-shaped prefix still fits {@code availableWidth} via binary search — width
     * is assumed to grow monotonically with included text, the same assumption
     * production line breakers make for this purpose.
     *
     * <p>Falls back to {@link #splitAtGraphemeBreaks} when no word-level boundary fits AND
     * {@code allowGraphemeFallback} is {@code true} (including when the segment has no
     * line-break boundaries at all, e.g. a single unbroken token) — see that parameter's
     * doc for why this is conditional.</p>
     *
     * @param context               the paragraph's source-text context
     * @param run                   the run to split
     * @param availableWidth        remaining width on the current line
     * @param maxLineWidth          full line width for subsequent fragments
     * @param reshaper              callback to re-shape text sub-ranges
     * @param allowGraphemeFallback whether to force a mid-word character split when no word
     *                              boundary fits {@code availableWidth}. Pass {@code true}
     *                              only when {@code availableWidth} is itself a full, fresh
     *                              line's width — that is the actual "last resort" case (the
     *                              token doesn't fit a whole line on its own). Pass
     *                              {@code false} when {@code availableWidth} is merely
     *                              whatever's left over on an already-partially-filled line:
     *                              forcing a mid-word break there to grab a small leftover
     *                              sliver, instead of moving the whole token to a fresh line
     *                              where it likely fits fine, splits a word that didn't need
     *                              to be split at all.
     * @return list of re-shaped fragments, or {@code null} if no split was possible
     */
    private List<CgShapedRun> splitAtLineBreaks(CgReshapeContext context, CgShapedRun run,
                                                 float availableWidth,
                                                 float maxLineWidth,
                                                 RunReshaper reshaper,
                                                 boolean allowGraphemeFallback) {
        // A picture moves to the next line whole
        if (run.emoji() != null) return null;
        String sourceText = context.sourceText();
        int runStart = run.sourceStart();
        int runEnd = run.sourceEnd();
        String segment = sourceText.substring(runStart, runEnd);
        if (segment.isEmpty()) {
            return null;
        }

        int[] boundaries;
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "lineBreak.collectBoundaries")) {
            boundaries = breakOpportunities(segment, wordBreak, cjk.lineBreak());
            if (breakSpaces) boundaries = afterEverySpace(segment, boundaries);
        }
        // A break after a soft hyphen shows a hyphen, so it is searched for apart, with the hyphen's width
        int[] divisions = wordBreak == CgWordBreak.BREAK_ALL ? NO_BREAKS : divisions(sourceText, runStart, runEnd);
        if (segment.indexOf(SOFT_HYPHEN) >= 0) {
            boundaries = Arrays.stream(boundaries).filter(at -> segment.charAt(at - 1) != SOFT_HYPHEN).toArray();
        }
        CgTrace.add(CgChannels.TEXT, "lineBreak.splitCalls", 1);
        CgTrace.add(CgChannels.TEXT, "lineBreak.segmentChars", segment.length());
        int best;
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "lineBreak.findBoundary")) {
            best = findBestFittingBoundary(context, boundaries, run, runStart, availableWidth, reshaper);
        }

        if (divisions.length > 0 && !run.rtl()) {
            CgShapedRun mark = hyphen(run, reshaper);
            int divided = findBestFittingBoundary(context, divisions, run, runStart, availableWidth - mark.totalAdvance(),
                    reshaper);
            // The word that overflows whole where even its first division does not fit
            if (divided <= 0 && best <= 0 && allowGraphemeFallback && !breakLongWords
                    && (boundaries.length == 0 || divisions[0] < boundaries[0])) {
                divided = divisions[0];
            }
            if (divided > Math.max(best, 0)) {
                List<CgShapedRun> parts = buildFragments(context, run, runStart, runEnd, divided, maxLineWidth, reshaper);
                if (parts.size() < 2) return null;
                parts.add(1, mark.sourceStart(runStart + divided).sourceEnd(runStart + divided));
                return parts;
            }
        }

        if (best <= 0) {
            // Nothing at word granularity fits. Only force a character-level break when this
            // is genuinely a last resort (see allowGraphemeFallback's doc) — otherwise defer
            // to the whole-run relocation path, which moves the token to a fresh line intact.
            if (!allowGraphemeFallback) return null;
            if (!breakLongWords) {
                // The word overflows its line whole; what follows it still wraps
                if (boundaries.length == 0 || boundaries[0] >= segment.length()) return null;
                List<CgShapedRun> kept = buildFragments(context, run, runStart, runEnd, boundaries[0], maxLineWidth,
                        reshaper);
                return kept.size() > 1 ? kept : null;
            }
            // Counted, deliberately NOT scoped: this path recurses back through buildFragments into
            // splitAtLineBreaks, so a scope here re-enters itself and its total double-counts
            // (measured 154.9 ms against a 30.4 ms parent). The count is the diagnostic that
            // matters anyway -- it says how often word-level breaking failed and a whole second,
            // character-level breaking pass had to run.
            //
            // Worth knowing what a high ratio means: it is a property of the TEXT, not a defect.
            // Prose breaks at word boundaries and never comes here. Text with almost no break
            // opportunities -- CJK, symbol ranges, one enormous token -- comes here on nearly every
            // line. A 3363-char string containing a single space measured 105 fallbacks across 133
            // splits and 30 ms of breakLines, while 1000 realistically-wrapped Latin labels
            // measured 0.748 ms total. Check this counter before concluding line breaking is slow.
            CgTrace.add(CgChannels.TEXT, "lineBreak.graphemeFallbacks", 1);
            return splitAtGraphemeBreaks(context, run, availableWidth, maxLineWidth, reshaper);
        }

        List<CgShapedRun> fragments = buildFragments(context, run, runStart, runEnd, best, maxLineWidth, reshaper);
        return fragments.size() > 1 ? fragments : null;
    }

    /**
     * Forces a break at a grapheme-cluster boundary ({@link CgGraphemes})
     * when no word-level break fits — guarantees {@code maxWidth} is respected even for a
     * single unbreakable token, at the cost of splitting mid-word. Never severs a
     * combining-character sequence or surrogate pair, since grapheme-cluster boundaries
     * are exactly the positions where doing so is safe.
     *
     * <p>If even a single grapheme cluster doesn't fit {@code availableWidth}, it is placed
     * anyway — an empty fragment would make no progress, and a one-cluster-wide overflow is
     * the unavoidable minimum once a line is narrower than a single glyph.</p>
     *
     * @return list of re-shaped fragments, or {@code null} if the segment is a single
     *         atomic grapheme cluster with no boundary to split at at all
     */
    private List<CgShapedRun> splitAtGraphemeBreaks(CgReshapeContext context, CgShapedRun run,
                                                      float availableWidth,
                                                      float maxLineWidth,
                                                      RunReshaper reshaper) {
        String sourceText = context.sourceText();
        int runStart = run.sourceStart();
        int runEnd = run.sourceEnd();
        String segment = sourceText.substring(runStart, runEnd);

        // Slice of the paragraph-wide boundary set, not a fresh scan of this segment -- see
        // CgReshapeContext#graphemeBoundaries for why that is equivalent and why it matters.
        int[] all;
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "lineBreak.graphemeCollect")) {
            all = context.graphemeBoundaries();
        }
        int from = lowerBound(all, runStart + 1); // strictly after the segment start
        int to = lowerBound(all, runEnd);         // strictly before the segment end
        CgTrace.add(CgChannels.TEXT, "lineBreak.graphemeBoundaries", to - from);
        if (to <= from) {
            return null;
        }

        int best;
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "lineBreak.graphemeFind")) {
            best = findBestFittingBoundary(context, all, from, to, runStart, run, runStart, availableWidth, reshaper);
        }
        if (best <= 0) {
            best = all[from] - runStart;
        }

        List<CgShapedRun> fragments = buildFragments(context, run, runStart, runEnd, best, maxLineWidth, reshaper);
        return fragments.size() > 1 ? fragments : null;
    }

    /**
     * Re-shapes the head/tail fragments at {@code breakPos} (absolute index into the run's
     * source text). Recurses back into {@link #splitAtLineBreaks} for the tail if it still
     * overflows a fresh line — so a forced grapheme break doesn't force everything after it
     * to also break mid-word; normal word wrapping resumes as soon as it can.
     */
    private List<CgShapedRun> buildFragments(CgReshapeContext context, CgShapedRun run,
                                              int runStart, int runEnd, int breakPos,
                                              float maxLineWidth, RunReshaper reshaper) {
        List<CgShapedRun> fragments = new ArrayList<CgShapedRun>();

        // When HarfBuzz has told us this boundary is safe to break at, the already-shaped glyphs
        // on either side are exactly what a fresh shape would produce -- that is precisely what
        // HB_GLYPH_FLAG_UNSAFE_TO_BREAK being absent means -- so the run can be sliced instead of
        // re-shaped. measurePrefixWidth already takes this path when *measuring* candidate
        // boundaries; this extends it to actually building the fragments, which was still paying
        // two HarfBuzz calls per split. Measured at 1000 wrapped labels, breakLines was 43% of a
        // reshape and larger than shaping itself.
        int splitGlyph;
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "lineBreak.safeGlyphBoundary")) {
            splitGlyph = sliceFastPathDisabled ? -1 : safeGlyphBoundary(context, run, runStart, breakPos);
        }

        // RTL glyphs are in visual order, so the logical prefix is the UPPER part of the array and
        // the suffix the lower — the mirror image of the LTR split. Getting this backwards would
        // silently render the two halves of every wrapped RTL line in the wrong places.
        boolean rtl = run.rtl();
        int glyphCount = run.glyphIds().length;
        CgShapedRun head;
        if (splitGlyph >= 0) {
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "lineBreak.sliceRun")) {
                head = rtl ? sliceRun(run, splitGlyph, glyphCount, runStart, runStart + breakPos)
                           : sliceRun(run, 0, splitGlyph, runStart, runStart + breakPos);
            }
        } else {
            // The slow half of the split, and previously unscoped -- which made it invisible and
            // let its cost be attributed to sliceRun by subtraction. A fragment reshape is a full
            // HarfBuzz call, so a handful of these outweighs thousands of array copies.
            CgTrace.add(CgChannels.TEXT, "lineBreak.fragmentReshapes", 1);
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "lineBreak.fragmentReshape")) {
                head = reshaper.reshape(context, run, runStart, runStart + breakPos);
            }
        }
        if (head != null) {
            fragments.add(head);
        }

        int tailStart = runStart + breakPos;
        if (tailStart < runEnd) {
            CgShapedRun tail;
            if (splitGlyph >= 0) {
                try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "lineBreak.sliceRun")) {
                    tail = rtl ? sliceRun(run, 0, splitGlyph, tailStart, runEnd)
                               : sliceRun(run, splitGlyph, glyphCount, tailStart, runEnd);
                }
            } else {
                CgTrace.add(CgChannels.TEXT, "lineBreak.fragmentReshapes", 1);
                try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "lineBreak.fragmentReshape")) {
                    tail = reshaper.reshape(context, run, tailStart, runEnd);
                }
            }
            if (tail != null) {
                if (tail.totalAdvance() > maxLineWidth) {
                    // maxLineWidth here IS a full, fresh line's width (the tail starts a new
                    // line), so grapheme fallback is the genuine last resort -- true.
                    List<CgShapedRun> tailFragments = splitAtLineBreaks(context, tail, maxLineWidth, maxLineWidth, reshaper, true);
                    if (tailFragments != null) {
                        fragments.addAll(tailFragments);
                    } else {
                        fragments.add(tail);
                    }
                } else {
                    fragments.add(tail);
                }
            }
        }

        return fragments;
    }


    /**
     * Glyph index at {@code breakPos} if the run can be <em>sliced</em> there instead of
     * re-shaped, else {@code -1}.
     *
     * <p>Same conditions {@link #measurePrefixWidth} uses for its measuring fast path, and for the
     * same reasons:
     * <ul>
     *   <li><b>LTR only.</b> HarfBuzz emits LTR glyphs in source order, so a prefix of the glyph
     *       array corresponds to a prefix of the text. RTL glyph order is visual, so the same
     *       slice would take the wrong glyphs.</li>
     *   <li><b>Exact cluster boundary.</b> The break must land on a glyph's cluster start, or the
     *       split would cut a cluster in half.</li>
     *   <li><b>Marked safe.</b> If HarfBuzz flagged the glyph unsafe-to-break, shaping across the
     *       boundary is context-dependent (ligatures, kerning) and slicing would produce different
     *       glyphs than a real re-shape.</li>
     * </ul>
     */
    /**
     * Test-only escape hatch forcing every split <em>and every width measurement</em> through
     * {@code reshaper}, bypassing {@link #sliceRun} and {@link #measurePrefixWidth}'s fast path.
     *
     * <p>Exists so a test can wrap identical text both ways and assert the two produce identical
     * layouts — the only way to show these paths are correct rather than merely faster. It
     * deliberately gates both: measurement decides *which* boundary is chosen, so a wrong fast
     * measurement changes the resulting layout just as surely as a wrong slice, and a hatch that
     * covered only slicing would leave half the risk untested.
     *
     * <p>Never set outside tests.
     */
    static boolean sliceFastPathDisabled = false;

    private static int safeGlyphBoundary(CgReshapeContext context, CgShapedRun run,
                                         int runStart, int breakPos) {
        boolean[] safeToBreakBefore = run.safeToBreakBefore();
        int[] clusterIds = run.clusterIds();
        if (safeToBreakBefore == null || clusterIds == null) {
            return -1;
        }

        String runText = context.sourceText().substring(runStart, run.sourceEnd());
        int[] byteToChar = Utf8ClusterMapper.byteOffsetToCharOffset(runText);
        int glyphIndex = run.rtl()
                ? rtlGlyphIndexAtCharOffset(clusterIds, byteToChar, breakPos)
                : glyphIndexAtCharOffset(clusterIds, byteToChar, breakPos);
        if (glyphIndex <= 0 || glyphIndex >= clusterIds.length) {
            // 0 would make an empty head; past the end makes an empty tail. Both mean there is
            // nothing to split, so fall back rather than fabricate a zero-glyph fragment.
            return -1;
        }
        // HarfBuzz's unsafe-to-break flag belongs to the glyph whose cluster *starts* at the break
        // offset. Under LTR that glyph begins the tail and sits at glyphIndex. Under RTL the array
        // is visually ordered, so the glyph starting that cluster is the top of the suffix — one
        // below the split. Checking glyphIndex there tests the wrong boundary, which is what made
        // sliced RTL diverge from a real reshape by a glyph's advance.
        int flagIndex = run.rtl() ? glyphIndex - 1 : glyphIndex;
        return safeToBreakBefore[flagIndex] ? glyphIndex : -1;
    }

    /**
     * RTL counterpart of {@link #glyphIndexAtCharOffset}.
     *
     * <p>HarfBuzz emits RTL glyphs in <em>visual</em> order, so cluster ids run downward as the
     * glyph index rises: the logically-first character is the last glyph in the array. A logical
     * break therefore splits the array the other way round from LTR — everything at and above the
     * returned index is the logical <em>prefix</em>, everything below it the suffix.
     *
     * <p>Returns the lowest glyph index whose cluster is still below {@code breakPos} in byte
     * terms, which is the first glyph belonging to the logical prefix. Requires an exact cluster
     * boundary for the same reason LTR does — landing mid-cluster would cut a cluster in half.
     */
    private static int rtlGlyphIndexAtCharOffset(int[] clusterIds, int[] byteToChar, int charOffset) {
        int index = -1;
        for (int i = clusterIds.length - 1; i >= 0; i--) {
            int cluster = clusterIds[i];
            if (cluster < 0 || cluster >= byteToChar.length) {
                return -1;
            }
            int charAt = byteToChar[cluster];
            if (charAt < charOffset) {
                index = i;
            } else if (charAt == charOffset) {
                // Exact boundary: this glyph starts the suffix, so the prefix begins one above it.
                return index;
            } else {
                break;
            }
        }
        return -1;
    }

    /**
     * Builds a fragment from {@code run}'s glyphs in {@code [glyphFrom, glyphTo)} without calling
     * HarfBuzz. Only valid at a boundary {@link #safeGlyphBoundary} approved.
     *
     * <p>Carries over every field a re-shaped fragment would have — including the rich-span data
     * ({@code argbColor}, decorations, features, baseline shift, synthetic bold/italic) that
     * {@code createRunReshaper} has to copy manually after shaping. Because this slices the source
     * run it inherits them directly, and keeps the same {@code resolvedFont} that actually produced
     * these glyphs.
     *
     * <p><b>Cluster ids are rebased.</b> A shaped run's clusters are UTF-8 byte offsets relative to
     * that run's own start, which is what a re-shaped fragment produces. Slicing without
     * subtracting the split point's offset would leave the tail's clusters relative to the original
     * run instead, and everything downstream that maps glyphs back to source text would be wrong.
     *
     * <p>Package-private because {@code CgTextLayoutEngine} slices for the other reason: a style span
     * that changes nothing the shaper produces. The counters below still say {@code lineBreak} and are
     * the sum of both callers.
     */
    static CgShapedRun sliceRun(CgShapedRun run, int glyphFrom, int glyphTo,
                                int sourceStart, int sourceEnd) {
        int count = glyphTo - glyphFrom;
        // Counted because the recursive head/tail split makes total copied glyphs quadratic in run
        // length if the tail is re-sliced on every line: comparing this against the run's actual
        // glyph count is what distinguishes "slicing is inherently the cost" from "we are copying
        // the same tail over and over".
        CgTrace.add(CgChannels.TEXT, "lineBreak.slicedGlyphs", count);
        CgTrace.add(CgChannels.TEXT, "lineBreak.sliceCalls", 1);

        // Source arrays hoisted out of the copy loop. Five of the six are copied verbatim, so they
        // go through Arrays.copyOfRange (System.arraycopy, an intrinsic) rather than an
        // element-at-a-time loop that re-invoked five accessors per glyph.
        //
        // Worth doing because this method copies far more than it looks: buildFragments recurses on
        // the tail, so a paragraph wrapped into N lines re-copies the shrinking remainder N times.
        // Measured on a 3363-char paragraph: 66,636 glyphs copied for 6,726 real ones, 9.9x
        // amplification. This does not remove that amplification — it makes each copy cheap. The
        // quadratic itself needs buildFragments to iterate over the original run with a moving
        // offset instead of slicing a fresh tail per line, which is a genuine restructure of
        // RTL-sensitive code and is tracked separately in PERFORMANCE_TODO.
        int[] srcGlyphIds = run.glyphIds();
        int[] srcClusters = run.clusterIds();
        float[] srcAdvances = run.advancesX();
        float[] srcOffsetsX = run.offsetsX();
        float[] srcOffsetsY = run.offsetsY();
        boolean[] srcSafe = run.safeToBreakBefore();

        int[] glyphIds = Arrays.copyOfRange(srcGlyphIds, glyphFrom, glyphTo);
        float[] advancesX = Arrays.copyOfRange(srcAdvances, glyphFrom, glyphTo);
        float[] offsetsX = Arrays.copyOfRange(srcOffsetsX, glyphFrom, glyphTo);
        float[] offsetsY = Arrays.copyOfRange(srcOffsetsY, glyphFrom, glyphTo);
        boolean[] safeToBreakBefore = Arrays.copyOfRange(srcSafe, glyphFrom, glyphTo);

        // Rebase by the SMALLEST cluster in the slice, which is the fragment's own logical start.
        // For LTR that is at glyphFrom, but RTL clusters descend with glyph index, so there it is
        // the last glyph in the range. Using glyphFrom unconditionally would leave every RTL tail
        // with negative cluster ids and break every glyph-to-source mapping downstream.
        int clusterBase = run.rtl() ? srcClusters[glyphTo - 1] : srcClusters[glyphFrom];
        int[] clusterIds = new int[count];
        float totalAdvance = 0f;
        for (int i = 0; i < count; i++) {
            clusterIds[i] = srcClusters[glyphFrom + i] - clusterBase;
            totalAdvance += advancesX[i];
        }

        return new CgShapedRun()
                .fontKey(run.fontKey())
                .resolvedFont(run.resolvedFont())
                .rtl(run.rtl())
                .glyphIds(glyphIds)
                .clusterIds(clusterIds)
                .advancesX(advancesX)
                .offsetsX(offsetsX)
                .offsetsY(offsetsY)
                .totalAdvance(totalAdvance)
                .sourceStart(sourceStart)
                .sourceEnd(sourceEnd)
                .safeToBreakBefore(safeToBreakBefore)
                .argbColor(run.argbColor())
                .decorations(run.decorations())
                .decorationArgb(run.decorationArgb())
                .palette(run.palette())
                .shapedAs(run)
                .baselineShift(run.baselineShift())
                .extent(run.extent())
                .decorationShift(run.decorationShift()).decorationScale(run.decorationScale()).decorationLook(run.decorationLook())
                .syntheticBold(run.syntheticBold())
                .syntheticSkew(run.syntheticSkew());
    }

    /**
     * Binary-searches {@code boundaries} (sorted ascending) for the largest offset whose
     * prefix {@code [runStart, runStart+boundary)} fits within {@code availableWidth}.
     * Assumes prefix width grows monotonically with boundary position.
     *
     * <p>Each candidate's width is normally measured by asking {@code reshaper} to actually
     * re-shape that prefix through HarfBuzz — correct, but a real re-shape call per binary-
     * search step. {@link #measurePrefixWidth} skips that call when HarfBuzz already told us
     * (via {@link CgShapedRun#safeToBreakBefore()}) that slicing the run's own already-
     * shaped glyph/advance arrays at this exact boundary is provably safe — see that
     * method's javadoc for the LTR-only scope of this fast path.</p>
     *
     * @return the largest fitting boundary, or {@code -1} if even the first one doesn't fit
     */
    /** Whether {@code c} hangs past the end of its line: a space, a tab or an ideographic space, as in Blink. */
    static boolean hangs(char c) {
        return c == ' ' || c == '\t' || c == '\u3000';
    }

    /** Whether every character of {@code run} hangs, and there is one. */
    static boolean hanging(String source, CgShapedRun run) {
        int at = run.sourceStart();
        while (at < run.sourceEnd() && hangs(source.charAt(at))) at++;
        return at == run.sourceEnd() && at > run.sourceStart();
    }

    /** Whether {@code run} is nothing but hanging space, which fits however full its line is. */
    private boolean allHangs(CgReshapeContext context, CgShapedRun run) {
        return !breakSpaces && context != null && !run.rtl() && hanging(context.sourceText(), run);
    }

    /** The advance of the spaces ending {@code run} that hang outside its line. */
    private float spaces(CgReshapeContext context, CgShapedRun run) {
        return breakSpaces || context == null ? 0f : trailingSpaces(context.sourceText(), run);
    }

    /** The advance of the hanging spaces {@code run}'s text ends with: its last glyphs, or its first right to left. */
    static float trailingSpaces(String text, CgShapedRun run) {
        float[] advances = run.advancesX();
        // A tab is a run of its own with no glyph
        if (advances.length == 0 && hanging(text, run)) return run.totalAdvance();
        float width = 0f;
        int glyph = run.rtl() ? 0 : advances.length - 1, step = run.rtl() ? 1 : -1;
        // A space is one glyph of its own
        for (int at = run.sourceEnd(); at > run.sourceStart() && glyph >= 0 && glyph < advances.length
                && hangs(text.charAt(at - 1)); at--, glyph += step) {
            width += advances[glyph];
        }
        return width;
    }

    /** The room autospacing left after {@code end}, where a line ends there: no part of the line. */
    private float edgeGap(CgReshapeContext context, CgShapedRun run, int end) {
        if (context == null || run.fontKey() == null || end <= 0) return 0f;
        String text = context.sourceText();
        return end < text.length() && CgCjk.spaced(text.codePointBefore(end), text.codePointAt(end), cjk)
                ? 0.125f * run.fontKey().getTargetPx() : 0f;
    }

    /** The advance of a comma or stop ending {@code run} that may hang outside its line. */
    private float hangs(CgReshapeContext context, CgShapedRun run) {
        if (!cjk.hangsEnd() || context == null || run.rtl() || run.sourceEnd() <= run.sourceStart()) return 0f;
        float[] advances = run.advancesX();
        return advances.length > 0 && CgCjk.stop(context.sourceText().charAt(run.sourceEnd() - 1))
                ? advances[advances.length - 1] : 0f;
    }

    /** The offsets within the segment a hyphenated break may fall at: after soft hyphens, and where patterns say. */
    private int[] divisions(String text, int runStart, int runEnd) {
        if (hyphens.mode() == CgHyphens.Mode.NONE) return NO_BREAKS;
        CgHyphenator patterns = hyphens.mode() == CgHyphens.Mode.AUTO ? CgHyphenator.of(hyphens.language()) : null;
        if (patterns == null && text.indexOf(SOFT_HYPHEN) < 0) return NO_BREAKS;
        BitSet at = new BitSet();
        for (int i = 0; i < text.length(); ) {
            if (!Character.isLetter(text.charAt(i))) {
                i++;
                continue;
            }
            int from = i;
            boolean soft = false;
            for (; i < text.length() && (Character.isLetter(text.charAt(i)) || text.charAt(i) == SOFT_HYPHEN); i++) {
                if (text.charAt(i) != SOFT_HYPHEN) continue;
                soft = true;
                if (i + 1 > runStart && i + 1 < runEnd) at.set(i + 1 - runStart);
            }
            // A word the author divided is divided there alone
            if (soft || patterns == null || i - from < hyphens.minWord()) continue;
            byte[] breaks = patterns.breaks(text.substring(from, i));
            for (int k = hyphens.minPrefix(); k <= i - from - hyphens.minSuffix(); k++) {
                if ((breaks[k] & 1) != 0 && from + k > runStart && from + k < runEnd) at.set(from + k - runStart);
            }
        }
        return at.stream().toArray();
    }

    /** The hyphen a divided word ends its line with, in {@code run}'s own face and style. */
    private CgShapedRun hyphen(CgShapedRun run, RunReshaper reshaper) {
        String mark = hyphens.character() != null ? hyphens.character() : "\u2010";
        if (mark.isEmpty()) return reshaper.reshape(new CgReshapeContext(" "), run, 0, 0);
        CgShapedRun shaped = reshaper.reshape(new CgReshapeContext(mark), run, 0, mark.length());
        if (hyphens.character() == null && shaped.glyphIds().length > 0 && shaped.glyphIds()[0] == 0) {
            shaped = reshaper.reshape(new CgReshapeContext("-"), run, 0, 1);
        }
        return shaped;
    }

    /** Sums {@code advances[from, to)}. */
    static boolean isCjk(int codePoint) {
        return switch (Character.UnicodeScript.of(codePoint)) {
            case HAN, HIRAGANA, KATAKANA, HANGUL, BOPOMOFO -> true;
            default -> false;
        };
    }

    private static float sumAdvances(float[] advances, int from, int to) {
        float sum = 0f;
        for (int i = from; i < to; i++) sum += advances[i];
        return sum;
    }

    /** Index of the first element of {@code sorted} that is {@code >= key}, else {@code length}. */
    private static int lowerBound(int[] sorted, int key) {
        int lo = 0, hi = sorted.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (sorted[mid] < key) lo = mid + 1; else hi = mid;
        }
        return lo;
    }

    /**
     * Whole-array form: candidates are {@code boundaries[0..length)} already relative to
     * {@code runStart}.
     */
    private int findBestFittingBoundary(CgReshapeContext context, int[] boundaries, CgShapedRun run, int runStart,
                                         float availableWidth, RunReshaper reshaper) {
        return findBestFittingBoundary(context, boundaries, 0, boundaries.length, 0, run, runStart,
                availableWidth, reshaper);
    }

    /**
     * Sub-range form, so a caller can search a slice of a shared, paragraph-wide boundary array
     * without copying it. Candidate break positions are {@code boundaries[i] - offset}, i.e. the
     * array holds absolute offsets into the source text and {@code offset} rebases them onto the
     * run being split.
     *
     * @param from   first index to consider, inclusive
     * @param to     last index to consider, exclusive
     * @param offset subtracted from each entry to make it relative to {@code runStart}
     */
    private int findBestFittingBoundary(CgReshapeContext context, int[] boundaries, int from, int to, int offset,
                                         CgShapedRun run, int runStart,
                                         float availableWidth, RunReshaper reshaper) {
        // Built once per search, not once per step. The byte->char map depends only on
        // (sourceText, runStart, run), every one of which is fixed for the whole binary search,
        // but measurePrefixWidth used to rebuild it on each iteration -- a substring copy of the
        // entire remaining run plus a full UTF-8 scan of it, per step.
        //
        // That made line breaking superlinear in run length for no reason: ~12 steps per line and
        // one line per ~80 chars means a 3363-char paragraph rebuilt a 3363-char String and its
        // int[] map roughly 480 times. Measured on text-3d, where two such paragraphs made
        // wrap.breakLines 31.9 ms -- four times what HarfBuzz spent actually shaping the same text
        // (8.1 ms), which is backwards: breaking lines should be far cheaper than shaping them.
        // TRIED AND REVERTED: prefix-summing advancesX here to make each fast-path measurement O(1)
        // instead of O(glyphs). Asymptotically better and measurably nothing -- graphemeFind was
        // 4.83 ms before and 4.55 ms after, inside run-to-run noise -- while adding a
        // float[glyphs+1] allocation per search (~238 of them, ~13 KB each, on a cold frame).
        // The summation was never the cost; glyphIndexAtCharOffset's linear scan over clusterIds is.
        // Binary-searching that (clusterIds are monotonic, ascending for LTR and descending for RTL)
        // is the change worth making if this path ever matters.
        int[] byteToChar = null;
        if (!sliceFastPathDisabled && run.safeToBreakBefore() != null) {
            byteToChar = Utf8ClusterMapper.byteOffsetToCharOffset(
                    context.sourceText().substring(runStart, run.sourceEnd()));
        }

        int lo = from, hi = to - 1, best = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int breakPos = boundaries[mid] - offset;
            // The space a line breaks after hangs past the edge, as in CSS: counted, a word that just fits didn't, and
            // the next line began with the space
            int inked = breakPos;
            while (!breakSpaces && inked > 0 && hangs(context.sourceText().charAt(runStart + inked - 1))) inked--;
            if (inked > 0 && cjk.hangsEnd() && CgCjk.stop(context.sourceText().charAt(runStart + inked - 1))) inked--;
            float width = measurePrefixWidth(context, run, runStart, inked, reshaper, byteToChar)
                    - edgeGap(context, run, runStart + inked);
            if (width <= availableWidth) {
                best = breakPos;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return best;
    }

    /**
     * Measures the width of {@code run}'s prefix ending {@code breakPos} chars after
     * {@code runStart}, via the unsafe-to-break fast path when possible, else by asking
     * {@code reshaper} to actually re-shape the prefix.
     *
     * <h3>Fast path — LTR only</h3>
     * <p>Applies only when {@code !run.rtl()}: HarfBuzz emits glyphs for an LTR run in the
     * same order as the source text, so summing {@code advancesX[0, glyphIndex)} for the
     * glyph exactly at the boundary gives the correct prefix width. For an RTL run, glyph
     * array order is <em>visual</em> (reversed from logical), so the same summation would
     * total the wrong subset of glyphs — RTL runs always take the re-shape path.</p>
     *
     * <p>Even for an LTR run, the fast path only applies when {@code breakPos} lands exactly
     * on a glyph boundary that HarfBuzz marked safe (via {@link CgShapedRun#safeToBreakBefore()});
     * any other case (unknown data, no exact cluster match, or the boundary marked unsafe)
     * falls back to re-shaping — so output is always identical to the non-optimized path,
     * this only ever changes how many re-shape calls that output costs.</p>
     *
     * @param byteToChar byte-offset-to-char-offset map for {@code [runStart, run.sourceEnd())},
     *                   built once per binary search by {@link #findBestFittingBoundary} — it is
     *                   invariant across the search, and rebuilding it per step is what made line
     *                   breaking superlinear in run length. {@code null} disables the fast path.
     */
    private static float measurePrefixWidth(CgReshapeContext context, CgShapedRun run, int runStart,
                                             int breakPos, RunReshaper reshaper, int[] byteToChar) {
        boolean[] safeToBreakBefore = run.safeToBreakBefore();
        if (!sliceFastPathDisabled && safeToBreakBefore != null && byteToChar != null) {
            float[] advances = run.advancesX();

            if (run.rtl()) {
                // Mirror of the LTR case, for the same reason the split itself mirrors: RTL glyphs
                // are in visual order, so the logical prefix is the TOP of the array. Without this
                // every binary-search step measuring a candidate boundary re-shaped the prefix
                // through HarfBuzz purely to learn its width — measured at 2000 extra shape calls
                // for 1000 wrapped Arabic labels, twice the shaping the text itself needed.
                int glyphIndex = rtlGlyphIndexAtCharOffset(run.clusterIds(), byteToChar, breakPos);
                int glyphCount = run.clusterIds().length;
                // glyphIndex <= 0 means no exact cluster boundary, or a prefix starting at glyph 0
                // (the whole run) — neither is a usable measurement, so fall through to a reshape.
                if (glyphIndex > 0 && safeToBreakBefore[glyphIndex - 1]) {
                    // Suffix sum [glyphIndex, glyphCount) == total - prefix[glyphIndex].
                    CgTrace.add(CgChannels.TEXT, "lineBreak.measureFastPath", 1);
                    return sumAdvances(advances, glyphIndex, glyphCount);
                }
            } else {
                int glyphIndex = glyphIndexAtCharOffset(run.clusterIds(), byteToChar, breakPos);
                if (glyphIndex >= 0 && (glyphIndex == 0 || safeToBreakBefore[glyphIndex])) {
                    CgTrace.add(CgChannels.TEXT, "lineBreak.measureFastPath", 1);
                    return sumAdvances(advances, 0, glyphIndex);
                }
            }
        }

        // Counted, not assumed: the fast path silently degrading to a HarfBuzz re-shape per
        // binary-search step is the difference between line breaking costing microseconds and
        // costing more than shaping the text did. Which of these two counters dominates decides
        // where any further work belongs.
        CgTrace.add(CgChannels.TEXT, "lineBreak.measureReshape", 1);
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "lineBreak.reshape")) {
            CgShapedRun prefix = reshaper.reshape(context, run, runStart, runStart + breakPos);
            return prefix != null ? prefix.totalAdvance() : Float.MAX_VALUE;
        }
    }

    /**
     * @return the index of the glyph whose cluster maps to exactly {@code charOffset}
     *         (i.e. the first glyph of the prefix ending there), or {@code -1} if no glyph
     *         starts exactly at that char offset (no exact cluster-boundary match)
     */
    private static int glyphIndexAtCharOffset(int[] clusterIds, int[] byteToChar, int charOffset) {
        for (int i = 0; i < clusterIds.length; i++) {
            if (byteToChar[clusterIds[i]] == charOffset) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Reorder runs within a single line from logical to visual order using
     * {@link CgBidi#reorderVisually}.
     *
     * <p>If all runs are LTR, no reordering is needed and the input order is
     * preserved. For mixed-direction lines, each run's BiDi level is used to
     * determine the correct visual placement.</p>
     *
     * @param logicalRuns runs in logical order
     * @return runs in visual order
     */
    private List<CgShapedRun> reorderVisually(List<CgShapedRun> logicalRuns) {
        if (logicalRuns.size() <= 1) {
            return new ArrayList<>(logicalRuns);
        }

        // Check if any run is RTL — if not, skip reordering
        boolean hasRtl = false;
        for (CgShapedRun run : logicalRuns) {
            if (run.rtl()) {
                hasRtl = true;
                break;
            }
        }
        if (!hasRtl) {
            return new ArrayList<>(logicalRuns);
        }

        // Each run's own embedding level: digits inside right-to-left text are 2, and reorder with it
        byte[] levels = new byte[logicalRuns.size()];
        for (int i = 0; i < logicalRuns.size(); i++) {
            CgShapedRun run = logicalRuns.get(i);
            levels[i] = (byte) (run.bidiLevel() != 0 ? run.bidiLevel() : run.rtl() ? 1 : 0);
        }

        Object[] objects = logicalRuns.toArray();
        CgBidi.reorderVisually(levels, objects);

        List<CgShapedRun> visualRuns = new ArrayList<CgShapedRun>(objects.length);
        for (Object obj : objects) {
            visualRuns.add((CgShapedRun) obj);
        }
        return visualRuns;
    }
}
