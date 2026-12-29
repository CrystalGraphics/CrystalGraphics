package com.crystalgraphics.text.layout;

import com.crystalgraphics.text.unicode.CgBidi;
import com.crystalgraphics.text.unicode.CgGraphemes;
import com.crystalgraphics.api.text.CgInlineBox;
import com.crystalgraphics.api.text.CgInlineExtent;
import com.crystalgraphics.api.text.CgLineShape;
import com.crystalgraphics.api.text.CgDecorationLook;
import com.crystalgraphics.api.text.CgDecorationRules;
import com.crystalgraphics.api.text.CgCjkRules;
import com.crystalgraphics.api.text.CgHyphens;
import com.crystalgraphics.api.text.CgJustify;
import com.crystalgraphics.api.text.CgTextFlow;
import com.crystalgraphics.api.text.CgDecorationStyle;
import com.crystalgraphics.text.color.CgColorFont;
import com.crystalgraphics.api.text.CgFontPalette;
import com.crystalgraphics.api.text.CgFontVariantEmoji;
import com.crystalgraphics.api.text.CgGlyphPicture;
import com.crystalgraphics.api.emoji.CgEmojiTokens;
import javax.annotation.Nullable;
import java.util.Arrays;
import java.util.Collections;
import com.crystalgraphics.harfbuzz.HBFont;
import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontFamilyGroup;
import com.crystalgraphics.api.font.CgFontSettings;
import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.text.font.CgColorGlyphs;
import com.crystalgraphics.api.font.CgFontMetrics;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.text.CgBakedGlyphs;
import com.crystalgraphics.api.text.CgTextDecorationRect;
import com.crystalgraphics.api.text.CgParagraphKnobs;
import com.crystalgraphics.api.text.CgShapedParagraph;
import com.crystalgraphics.api.text.CgShapedRun;
import com.crystalgraphics.api.text.CgStyleSpan;
import com.crystalgraphics.api.text.CgStyledText;
import com.crystalgraphics.api.text.CgTextAlign;
import com.crystalgraphics.api.text.CgTextDecoration;
import com.crystalgraphics.api.text.CgTextDirection;
import com.crystalgraphics.api.text.CgTextOrientation;
import com.crystalgraphics.api.text.CgTextLayout;

import com.crystalgraphics.api.text.CgWordBreak;
import java.util.ArrayList;
import java.util.BitSet;
import com.crystalgraphics.api.text.CgFontFeature;

import java.util.List;
import java.util.Objects;
import java.util.function.ToDoubleFunction;
import java.util.Locale;
import java.util.TreeSet;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;

/**
 * Internal implementation of the text layout pipeline.
 *
 * <p>Font-fallback resolution and HarfBuzz shaping ({@link CgFontFamily#resolveRuns}/
 * {@link CgFontFamily#requireShapingFont}) are called directly — those members are public
 * specifically so this class (living in {@code text/layout}, not {@code api/font}) can reach
 * them without an {@code api/font}-resident bridge subclass. There used to be one
 * ({@code CgTextLayoutBuilder}); it added a layer of indirection for zero behavioral benefit
 * once the two members it existed solely to reach were made public, so it was removed.</p>
 *
 * <h3>Shape / wrap split</h3>
 * <p>{@link #shape}/{@link #shapeStyled} do the expensive, one-time part — paragraph
 * splitting, BiDi (∩ style-span) analysis, HarfBuzz shaping — and return a
 * {@link CgShapedParagraph}. {@link #wrap} does the cheap, re-runnable part — line
 * breaking and baking — since by that point shaping has already happened; it is what
 * {@link CgShapedParagraph#layout(float, float)} calls into. There is no public
 * {@code layout(String, ...)} entry point on this class anymore — that role now
 * belongs to {@code api.text.CgTextLayout.Request}, which calls {@link #shape}/
 * {@link #shapeStyled} then {@link CgShapedParagraph#layout}. Stateless — every method
 * is {@code static}, so this class is never instantiated.</p>
 */
public final class CgTextLayoutEngine {

    private static final CgLineBreaker LINE_BREAKER = new CgLineBreaker();
    private static final CgTextShaper SHAPER = new CgTextShaper();

    private CgTextLayoutEngine() {}

    /**
     * Shapes plain text against a single family — paragraph splitting, tab-stop expansion
     * (see {@link CgParagraphKnobs#tabStopWidth()}), BiDi analysis, and HarfBuzz shaping —
     * without line-breaking or baking. Call {@link CgShapedParagraph#layout} on the result
     * to wrap it at a width.
     */
    public static CgShapedParagraph shape(String text, CgFontFamily family, CgParagraphKnobs knobs) {
        if (text == null) throw new IllegalArgumentException("text must not be null");
        if (family == null) throw new IllegalArgumentException("family must not be null");
        if (knobs == null) knobs = CgParagraphKnobs.DEFAULT;

        List<CgShapedParagraph.Slice> slices = new ArrayList<>();
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "shape.runs")) {
            for (int[] range : paragraphRanges(text)) {
                String paragraph = text.substring(range[0], range[1]);
                CgTextDirection direction = knobs.direction();
                float tabStop = knobs.tabStopWidth();
                boolean emoji = knobs.emoji();
                CgFontVariantEmoji variant = knobs.variantEmoji();
                CgTextOrientation orientation = knobs.orientation();
                List<CgShapedRun> runs = paragraph.isEmpty()
                        ? new ArrayList<>()
                        : CgShapedRunCache.runs(paragraph, family, direction, tabStop, emoji, variant, orientation,
                                () -> shapeParagraphText(paragraph, family, direction, tabStop, emoji, variant,
                                        orientation));
                slices.add(new CgShapedParagraph.Slice(paragraph, range[0],
                        spaced(runs, paragraph, knobs),
                        new CgReshapeContext(paragraph)));
            }
        }

        RunReshaper reshaper;
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "shape.reshaper")) {
            reshaper = createRunReshaper(knobs);
        }
        List<CgShapedRun> ellipsisRuns;
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "shape.ellipsis")) {
            ellipsisRuns = shapeEllipsis(knobs.ellipsisMarker(), family, knobs.direction(), knobs.emoji(),
                    knobs.variantEmoji(), knobs.orientation());
        }

        return new CgShapedParagraph(slices, strut(family, knobs), reshaper, ellipsisRuns, knobs);
    }

    /**
     * Shapes rich text: {@code text}'s style spans are intersected with each BiDi run so a
     * bold/italic sub-range resolves against {@code group}'s corresponding face instead of
     * always the regular one, and the resulting runs carry that span's color/decoration/
     * features/baseline-shift (see {@link CgShapedRun}'s rich-span fields).
     *
     * <p>Family resolution is driven by {@code bold}/{@code italic} against {@code group}, plus
     * per-codepoint fallback inside {@link CgFontFamily#resolveRuns}. There is deliberately no
     * per-span family override — one existed as an unconsumed {@code CgStyleSpan} field and was
     * removed rather than implemented. {@link CgParagraphKnobs#tabStopWidth()} is not implemented
     * for this overload (v1 limitation — see that field's javadoc).</p>
     */
    public static CgShapedParagraph shapeStyled(CgStyledText text, CgFontFamilyGroup group, CgParagraphKnobs knobs) {
        if (text == null) throw new IllegalArgumentException("text must not be null");
        if (group == null) throw new IllegalArgumentException("group must not be null");
        if (knobs == null) knobs = CgParagraphKnobs.DEFAULT;

        CgFontFamily regular = group.resolve(CgFontStyle.REGULAR);
        String plainText = text.plainText();

        List<CgShapedParagraph.Slice> slices = new ArrayList<>();
        for (int[] range : paragraphRanges(plainText)) {
            String paragraph = plainText.substring(range[0], range[1]);
            List<CgShapedRun> runs;
            if (paragraph.isEmpty()) {
                runs = new ArrayList<>();
            } else {
                List<CgStyleSpan> paragraphSpans = rebaseSpans(text.spans(), range[0], range[1]);
                CgParagraphKnobs set = knobs;
                runs = tabbed(paragraph, regular, knobs.tabStopWidth(), (from, to) ->
                        splitAndShapeRunsStyled(paragraph.substring(from, to), rebaseSpans(paragraphSpans, from, to),
                                group, set.direction(), set.emoji(), set.variantEmoji(), set.orientation()));
            }
            slices.add(new CgShapedParagraph.Slice(paragraph, range[0],
                    spaced(runs, paragraph, knobs),
                    new CgReshapeContext(paragraph)));
        }

        RunReshaper reshaper = createRunReshaper(knobs);
        List<CgShapedRun> ellipsisRuns = shapeEllipsis(knobs.ellipsisMarker(), regular, knobs.direction(), knobs.emoji(),
                knobs.variantEmoji(), knobs.orientation());

        return new CgShapedParagraph(slices, strut(regular, knobs), reshaper, ellipsisRuns, knobs);
    }

    /**
     * Wraps already-{@linkplain #shape shaped}/{@linkplain #shapeStyled styled} paragraph
     * slices at {@code maxWidth}/{@code maxHeight} — line-breaking, justifiable tagging,
     * max-lines/ellipsis truncation, alignment, and baking. No shaping happens here; this
     * is exactly what {@link CgShapedParagraph#layout(float, float)} calls, and is why it
     * is {@code static} — nothing here depends on the shaping hooks.
     */
    public static CgTextLayout wrap(List<CgShapedParagraph.Slice> slices, CgFontMetrics metrics, RunReshaper reshaper,
                                     List<CgShapedRun> ellipsisRuns, float maxWidth, float maxHeight, CgParagraphKnobs knobs) {
        return wrap(slices, metrics, reshaper, ellipsisRuns, maxWidth, maxHeight, knobs, CgLineShape.NONE);
    }

    /** {@link #wrap} with lines narrowed at each height as {@code shape} says. */
    public static CgTextLayout wrap(List<CgShapedParagraph.Slice> slices, CgFontMetrics metrics, RunReshaper reshaper,
                                     List<CgShapedRun> ellipsisRuns, float maxWidth, float maxHeight, CgParagraphKnobs knobs,
                                     CgLineShape shape) {
        if (slices.isEmpty()) {
            return new CgTextLayout(new ArrayList<>(), 0, 0, wholePixels(metrics, knobs.pixelsPerUnit()), CgBakedGlyphs.EMPTY);
        }
        metrics = wholePixels(metrics, knobs.pixelsPerUnit());

        List<List<CgShapedRun>> allLines = new ArrayList<>();
        List<boolean[]> justifiableByLine = new ArrayList<>();
        List<Float> lineWidths = new ArrayList<>();
        // what alignment measures a line by: the spaces it ends with hang past the edge, as in CSS
        List<Float> inkedWidths = new ArrayList<>();
        // and how far left of that each line starts, for spaces that hang off its left end
        List<Float> leftHangs = new ArrayList<>();
        List<CgReshapeContext> contexts = new ArrayList<>();
        // where each line's paragraph starts in the string
        List<Integer> textStarts = new ArrayList<>();
        List<CgTextAlign> aligns = new ArrayList<>();
        CgTextFlow flow = knobs.flow();
        float indent = flow.indent() + (maxWidth > 0 ? flow.indentFraction() * maxWidth : 0f);
        CgTextAlign lastAlign = flow.alignLast() != null ? flow.alignLast()
                : knobs.align() == CgTextAlign.JUSTIFY ? CgTextAlign.START : knobs.align();
        float totalHeight = 0.0f;
        float lineHeight = metrics.getLineHeight();

        CgHyphens hyphens = knobs.flow().hyphens();
        CgCjkRules cjk = knobs.flow().cjk();
        CgLineBreaker breaker = knobs.wordBreak() == CgWordBreak.NORMAL && knobs.breakLongWords()
                && hyphens.equals(CgHyphens.MANUAL) && cjk.equals(CgCjkRules.DEFAULT) && !flow.breakSpaces() ? LINE_BREAKER
                : new CgLineBreaker(knobs.wordBreak(), knobs.breakLongWords(), hyphens, cjk, flow.breakSpaces());
        // What a line is beside depends on how far down it is, so on how tall those above it are
        CgFontMetrics own = metrics;
        ToDoubleFunction<List<CgShapedRun>> heightOf = shape.cuts().isEmpty() ? null : line -> knobs.lineHeightOverride() > 0 && !boxed(line)
                ? knobs.lineHeightOverride() : computeLineMetrics(line, own, knobs.lineHeightOverride(), knobs.pixelsPerUnit()).getLineHeight();
        float shapeTop = 0f, usual = heightOf == null ? lineHeight : (float) heightOf.applyAsDouble(List.of());
        for (int p = 0; p < slices.size(); p++) {
            CgShapedParagraph.Slice slice = slices.get(p);
            // The lines indented are the first of all, or of each paragraph; `hanging` indents all the others
            boolean opens = p == 0 || flow.indentEachLine();
            float firstIndent = opens != flow.indentHanging() ? indent : 0f;
            float laterIndent = flow.indentHanging() ? indent : 0f;
            if (p == 0) firstIndent -= hangingStart(slice, flow.cjk());
            if (maxHeight > 0 && totalHeight + lineHeight > maxHeight) {
                break;
            }

            String paragraph = slice.text();
            if (paragraph.isEmpty()) {
                allLines.add(new ArrayList<>());
                justifiableByLine.add(new boolean[0]);
                lineWidths.add(0f);
                inkedWidths.add(0f);
                leftHangs.add(0f);
                contexts.add(slice.context());
                textStarts.add(slice.start());
                aligns.add(lastAlign);
                totalHeight += lineHeight;
                shapeTop += usual;
                continue;
            }

            float remainingHeight = maxHeight > 0 ? maxHeight - totalHeight : 0;
            List<List<CgShapedRun>> paraLines;
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "wrap.breakLines")) {
                paraLines = breaker.breakLines(slice.runs(), maxWidth, remainingHeight, metrics, slice.context(),
                        reshaper, firstIndent, laterIndent, shape, shapeTop, heightOf);
            }

            BitSet lineBreakBoundaries;
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "wrap.breakBoundaries")) {
                lineBreakBoundaries = collectLineBreakBoundaries(paragraph);
            }
            try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "wrap.justify")) {
                for (int i = 0; i < paraLines.size(); i++) {
                    float y = shapeTop, taken = shape.right(y, usual);
                    float room = (i == 0 ? firstIndent : laterIndent) + shape.left(y, usual);
                    if (heightOf != null) shapeTop += (float) heightOf.applyAsDouble(paraLines.get(i));
                    if (cjk.trimStart() || cjk.spaceFirst() && i > 0) room -= trimmedStart(paraLines.get(i), slice.context());
                    List<CgShapedRun> line = indented(overhung(paraLines.get(i)), room);
                    boolean spread = flow.spread() != CgTextFlow.Spread.NONE;
                    CgTextAlign align = spread ? CgTextAlign.JUSTIFY : i == paraLines.size() - 1 ? lastAlign : knobs.align();
                    if (align == CgTextAlign.JUSTIFY && maxWidth > 0 && flow.justify() != CgJustify.NONE) {
                        float ink = lineWidth(line) - hanging(line, slice.context(), flow)
                                - hangingEnd(line, slice.context(), cjk, p == slices.size() - 1 && i == paraLines.size() - 1,
                                maxWidth);
                        List<CgShapedRun> stretched = justified(line, slice.context(), flow.justify(), maxWidth - taken - ink,
                                flow.spread() == CgTextFlow.Spread.AROUND);
                        if (spread && stretched == line) align = CgTextAlign.CENTER;
                        line = stretched;
                    }
                    allLines.add(line);
                    justifiableByLine.add(computeJustifiable(paragraph, lineBreakBoundaries, line));
                    // The space a line wraps at takes no room. On a paragraph's last line it takes what fits, as CSS's
                    // conditionally hanging spaces do: so the narrowest a paragraph can be doesn't count it
                    float full = lineWidth(line), hung = hanging(line, slice.context(), flow);
                    lineWidths.add(i < paraLines.size() - 1 ? full - hung
                            : maxWidth > 0 ? Math.max(full - hung, Math.min(full, maxWidth)) : full);
                    // Alignment shares out what the line leaves, so what is taken on the right counts as used
                    inkedWidths.add(taken + lineWidth(line) - hanging(line, slice.context(), flow) - hangingEnd(line, slice.context(),
                            cjk, p == slices.size() - 1 && i == paraLines.size() - 1, maxWidth));
                    leftHangs.add(hangingLeft(line, slice.context(), flow));
                    contexts.add(slice.context());
                    textStarts.add(slice.start());
                    aligns.add(knobs.direction() == CgTextDirection.RTL ? fromRight(align) : align);
                }
            }
            totalHeight += paraLines.size() * lineHeight;
        }

        boolean truncated = knobs.maxLines() > 0 && allLines.size() > knobs.maxLines();
        if (truncated) {
            while (allLines.size() > knobs.maxLines()) {
                int last = allLines.size() - 1;
                allLines.remove(last);
                justifiableByLine.remove(last);
                lineWidths.remove(last);
                inkedWidths.remove(last);
                leftHangs.remove(last);
                textStarts.remove(last);
            }
            if (knobs.ellipsisMarker() != null && !ellipsisRuns.isEmpty() && !allLines.isEmpty()) {
                int lastIdx = allLines.size() - 1;
                List<CgShapedRun> withEllipsis = applyEllipsis(allLines.get(lastIdx), ellipsisRuns, maxWidth,
                        contexts.get(lastIdx), reshaper);
                allLines.set(lastIdx, withEllipsis);
                lineWidths.set(lastIdx, lineWidth(withEllipsis));
                inkedWidths.set(lastIdx, lineWidth(withEllipsis));
                leftHangs.set(lastIdx, 0f);
                justifiableByLine.set(lastIdx, new boolean[countGlyphs(withEllipsis)]);
            }
        }

        float totalWidth = 0;
        for (float w : lineWidths) {
            if (w > totalWidth) totalWidth = w;
        }

        int[] decorationStart = new int[allLines.size() + 1];
        CgBakedGlyphs baked;
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "wrap.bakeGlyphs")) {
            baked = bakeGlyphs(allLines, justifiableByLine, metrics, knobs.lineHeightOverride(),
                    knobs.palette(), new CgDecorationLook(knobs.decorationStyle(), knobs.underlineThickness(),
                            knobs.underlineOffset(), knobs.flow().decorations()), decorationStart, contexts.stream().map(c -> c == null ? null : c.sourceText()).toList(),
                    textStarts.stream().mapToInt(Integer::intValue).toArray(), knobs.pixelsPerUnit());
        }

        float boxWidth = maxWidth > 0 ? maxWidth : totalWidth;
        applyAlignment(baked, decorationStart, inkedWidths, leftHangs, aligns, boxWidth);

        float finalTotalHeight = 0f;
        for (float h : baked.lineHeight()) {
            finalTotalHeight += h;
        }

        return new CgTextLayout(allLines, totalWidth, finalTotalHeight, metrics, baked);
    }

    private static float lineWidth(List<CgShapedRun> line) {
        float width = 0;
        for (CgShapedRun run : line) {
            width += run.totalAdvance();
        }
        return width;
    }

    /** {@code line} with {@code indent} of room before it, as a run of no glyphs; the same list for none. */
    /**
     * {@code line} with each box drawn over the text beside it as far as it says it may: the pen steps back before or
     * after it. Left to right only.
     */
    private static List<CgShapedRun> overhung(List<CgShapedRun> line) {
        if (!boxed(line)) return line;
        List<CgShapedRun> out = null;
        for (int i = line.size() - 1; i >= 0; i--) {
            CgShapedRun run = line.get(i);
            CgInlineBox box = run.inlineBox();
            if (box == null || run.rtl()) continue;
            float start = reach(box.startOverhang(), line, i - 1), end = reach(box.endOverhang(), line, i + 1);
            if (start <= 0f && end <= 0f) continue;
            if (out == null) out = new ArrayList<>(line);
            if (end > 0f) out.add(i + 1, stepBack(run, end, run.sourceEnd()));
            if (start > 0f) out.add(i, stepBack(run, start, run.sourceStart()));
        }
        return out == null ? line : out;
    }

    private static float reach(float overhang, List<CgShapedRun> line, int beside) {
        if (overhang <= 0f || beside < 0 || beside >= line.size()) return 0f;
        CgShapedRun text = line.get(beside);
        if (text.inlineBox() != null || text.rtl() || text.glyphIds().length == 0) return 0f;
        return Math.min(overhang, text.totalAdvance() / 2f);
    }

    /** A run of nothing that moves the pen {@code by} back, at {@code at} in the text. */
    private static CgShapedRun stepBack(CgShapedRun near, float by, int at) {
        return new CgShapedRun()
                .fontKey(near.fontKey()).resolvedFont(near.resolvedFont()).rtl(false)
                .glyphIds(new int[0]).clusterIds(new int[0])
                .advancesX(new float[0]).offsetsX(new float[0]).offsetsY(new float[0])
                .totalAdvance(-by).sourceStart(at).sourceEnd(at);
    }

    private static List<CgShapedRun> indented(List<CgShapedRun> line, float indent) {
        if (indent == 0f || line.isEmpty()) return line;
        CgShapedRun first = line.get(0);
        List<CgShapedRun> out = new ArrayList<>(line.size() + 1);
        out.add(new CgShapedRun()
                .fontKey(first.fontKey()).resolvedFont(first.resolvedFont()).rtl(false)
                .glyphIds(new int[0]).clusterIds(new int[0])
                .advancesX(new float[0]).offsetsX(new float[0]).offsetsY(new float[0])
                .totalAdvance(indent).sourceStart(first.sourceStart()).sourceEnd(first.sourceStart()));
        out.addAll(line);
        return out;
    }

    /**
     * {@code line} with {@code spare} shared among the places {@code justify} stretches, as extra advance after each.
     * The spaces it ends with hang past the edge and take none.
     * With {@code ends}, one share more is left over, half at each end.
     */
    private static List<CgShapedRun> justified(List<CgShapedRun> line, CgReshapeContext context, CgJustify justify,
                                               float spare, boolean ends) {
        if (spare <= 0f || context == null) return line;
        String text = context.sourceText();
        int end = 0;
        for (CgShapedRun run : line) end = Math.max(end, run.sourceEnd());
        while (end > 0 && CgLineBreaker.hangs(text.charAt(end - 1))) end--;
        List<int[]> places = new ArrayList<>();     // run, glyph
        for (int r = 0; r < line.size(); r++) {
            CgShapedRun run = line.get(r);
            if (run.glyphIds().length == 0 || run.sourceStart() == run.sourceEnd()) continue;
            int[] chars = Utf8ClusterMapper.byteOffsetToCharOffset(text.substring(run.sourceStart(), run.sourceEnd()));
            int[] clusters = run.clusterIds();
            for (int i = 0; i < clusters.length; i++) {
                // A cluster is stretched once, after its last glyph
                if (i < clusters.length - 1 && clusters[i + 1] == clusters[i]) continue;
                int at = run.sourceStart() + chars[clusters[i]];
                int after = at + Character.charCount(text.codePointAt(at));
                if (after >= end) continue;
                boolean space = text.charAt(at) == ' ' || text.charAt(at) == '\u00a0';
                if (justify == CgJustify.INTER_CHARACTER || space
                        || justify == CgJustify.AUTO && CgLineBreaker.isCjk(text.codePointAt(at))
                        && CgLineBreaker.isCjk(text.codePointAt(after))) {
                    places.add(new int[]{r, i});
                }
            }
        }
        if (places.isEmpty()) return line;
        float each = spare / (places.size() + (ends ? 1 : 0));
        List<CgShapedRun> out = new ArrayList<>(line);
        for (int i = 0; i < places.size(); ) {
            int r = places.get(i)[0];
            CgShapedRun run = out.get(r);
            float[] advances = run.advancesX().clone();
            float added = 0f;
            for (; i < places.size() && places.get(i)[0] == r; i++) {
                advances[places.get(i)[1]] += each;
                added += each;
            }
            out.set(r, withAdvances(run, advances, added));
        }
        return ends ? indented(out, each / 2f) : out;
    }

    /** {@code r} under new advances, {@code added} wider in all. The shared run is never changed. */
    private static CgShapedRun withAdvances(CgShapedRun r, float[] advances, float added) {
        return new CgShapedRun()
                .fontKey(r.fontKey()).resolvedFont(r.resolvedFont()).rtl(r.rtl())
                .glyphIds(r.glyphIds()).clusterIds(r.clusterIds())
                .advancesX(advances).offsetsX(r.offsetsX()).offsetsY(r.offsetsY())
                .totalAdvance(r.totalAdvance() + added)
                .sourceStart(r.sourceStart()).sourceEnd(r.sourceEnd())
                .argbColor(r.argbColor()).decorations(r.decorations()).decorationArgb(r.decorationArgb()).palette(r.palette())
                .shapedAs(r).baselineShift(r.baselineShift()).decorationShift(r.decorationShift()).decorationScale(r.decorationScale()).decorationLook(r.decorationLook())
                .safeToBreakBefore(r.safeToBreakBefore())
                .syntheticBold(r.syntheticBold()).syntheticSkew(r.syntheticSkew()).emoji(r.emoji());
    }

    /** The half of an opening bracket's blank trimmed from the start of a line. */
    private static float trimmedStart(List<CgShapedRun> line, CgReshapeContext context) {
        if (line.isEmpty() || context == null) return 0f;
        CgShapedRun first = line.get(0);
        if (first.rtl() || first.advancesX().length == 0 || first.sourceStart() >= first.sourceEnd()) return 0f;
        return CgCjk.opensFullwidth(context.sourceText().charAt(first.sourceStart())) ? first.advancesX()[0] / 2f : 0f;
    }

    /** How far the text's first character sits outside the margin: a hanging quote. */
    private static float hangingStart(CgShapedParagraph.Slice slice, CgCjkRules cjk) {
        if (!cjk.hangFirst() || slice.runs().isEmpty() || slice.text().isEmpty()) return 0f;
        CgShapedRun first = slice.runs().get(0);
        if (first.rtl() || first.advancesX().length == 0) return 0f;
        return CgCjk.opens(slice.text().codePointAt(0)) ? first.advancesX()[0] : 0f;
    }

    /** How much of a line's last mark hangs past its end, beyond the spaces after it. */
    private static float hangingEnd(List<CgShapedRun> line, CgReshapeContext context, CgCjkRules cjk, boolean last,
                                    float maxWidth) {
        if (line.isEmpty() || context == null || !cjk.hangsEnd() && !(cjk.hangLast() && last)) return 0f;
        CgShapedRun run = line.get(line.size() - 1);
        float[] advances = run.advancesX();
        if (run.rtl() || advances.length == 0) return 0f;
        String text = context.sourceText();
        int at = run.sourceEnd() - 1, glyph = advances.length - 1;
        while (at >= run.sourceStart() && glyph >= 0 && CgLineBreaker.hangs(text.charAt(at))) {
            at--;
            glyph--;
        }
        if (at < run.sourceStart() || glyph < 0) return 0f;
        if (cjk.hangLast() && last && CgCjk.closes(text.charAt(at))) return advances[glyph];
        if (!CgCjk.stop(text.charAt(at))) return 0f;
        // allow-end hangs only what would not fit
        return cjk.forceEnd() || cjk.allowEnd() && maxWidth > 0 && lineWidth(line) > maxWidth ? advances[glyph] : 0f;
    }

    /** The advance of the spaces a line ends with that hang past it. */
    private static float hanging(List<CgShapedRun> line, CgReshapeContext context, CgTextFlow flow) {
        if (line.isEmpty() || context == null || flow.breakSpaces()) return 0f;
        String source = context.sourceText();
        CgShapedRun last = logicallyLast(line);
        // Right to left, spaces hang only off the line's left end
        if (last.rtl()) {
            return last.advancesX() == null || !atLeftEnd(line, last) ? 0f : CgLineBreaker.trailingSpaces(source, last);
        }
        // Back from where the line's text ends, run by run: a mark of the other direction can stand after it
        int end = 0;
        for (CgShapedRun run : line) end = Math.max(end, run.sourceEnd());
        float width = 0f;
        for (boolean more = true; more; ) {
            more = false;
            for (CgShapedRun run : line) {
                if (run.sourceEnd() != end || run.sourceStart() >= end) continue;
                float[] advances = run.advancesX();
                if (run.rtl() || advances == null) return width;
                // A tab is a run of its own with no glyph: its whole advance hangs
                if (advances.length == 0) {
                    if (!CgLineBreaker.hanging(source, run)) return width;
                    width += run.totalAdvance();
                    end = run.sourceStart();
                } else {
                    for (int glyph = advances.length - 1;
                         glyph >= 0 && end > run.sourceStart() && CgLineBreaker.hangs(source.charAt(end - 1)); glyph--, end--) {
                        width += advances[glyph];
                    }
                }
                more = end == run.sourceStart();
                break;
            }
        }
        return width;
    }

    /** The run a line's text ends in: a mark of the other direction can stand after it. */
    private static CgShapedRun logicallyLast(List<CgShapedRun> line) {
        CgShapedRun last = line.get(0);
        for (CgShapedRun run : line) if (run.sourceEnd() > last.sourceEnd()) last = run;
        return last;
    }

    /** Whether no run with glyphs is left of {@code run}: an indent, a step back or a tab has none. */
    private static boolean atLeftEnd(List<CgShapedRun> line, CgShapedRun run) {
        for (CgShapedRun each : line) {
            if (each == run) return true;
            if (each.glyphIds().length > 0) return false;
        }
        return false;
    }

    /** How far left of its aligned place a line starts: the width of the spaces that hang off that end. */
    private static float hangingLeft(List<CgShapedRun> line, CgReshapeContext context, CgTextFlow flow) {
        return !line.isEmpty() && logicallyLast(line).rtl() ? hanging(line, context, flow) : 0f;
    }

    private static CgTextAlign fromRight(CgTextAlign align) {
        return align == CgTextAlign.START ? CgTextAlign.RIGHT : align == CgTextAlign.END ? CgTextAlign.LEFT : align;
    }

    private static int countGlyphs(List<CgShapedRun> line) {
        int count = 0;
        for (CgShapedRun run : line) {
            count += run.glyphIds().length;
        }
        return count;
    }

    /**
     * Drops trailing runs from {@code lastLine} until {@code ellipsisRuns} fits within
     * {@code maxWidth} (unbounded width just appends it), then appends {@code ellipsisRuns}.
     * Trims at whole-run granularity, not per-glyph — a deliberate v1 simplification;
     * precise glyph-level trimming would need to re-shape a partial run the same way
     * {@link CgLineBreaker}'s own forced-wrap binary search does, which this intentionally
     * doesn't do here to avoid needing to track which paragraph's reshape context the
     * (possibly truncated) last line belongs to.
     */
    /**
     * {@code lastLine} with the ellipsis after as much of it as fits: its last run reshaped shorter a character at a
     * time, and a run with nothing left dropped. No space is left before the ellipsis, as CSS has it.
     */
    private static List<CgShapedRun> applyEllipsis(List<CgShapedRun> lastLine, List<CgShapedRun> ellipsisRuns,
                                                   float maxWidth, CgReshapeContext context, RunReshaper reshaper) {
        float ellipsisWidth = 0;
        for (CgShapedRun r : ellipsisRuns) {
            ellipsisWidth += r.totalAdvance();
        }

        List<CgShapedRun> trimmed = new ArrayList<>(lastLine);
        while (!trimmed.isEmpty()) {
            CgShapedRun last = trimmed.get(trimmed.size() - 1);
            float before = lineWidth(trimmed) - last.totalAdvance();
            int start = last.sourceStart(), end = last.sourceEnd();
            while (end > start && context.sourceText().charAt(end - 1) == ' ') end--;
            for (; end > start; end = CgGraphemes.previous(context.sourceText(), end)) {
                CgShapedRun cut = end == last.sourceEnd() ? last : reshaper.reshape(context, last, start, end);
                if (maxWidth <= 0 || before + cut.totalAdvance() + ellipsisWidth <= maxWidth) {
                    trimmed.set(trimmed.size() - 1, cut);
                    trimmed.addAll(ellipsisRuns);
                    return trimmed;
                }
            }
            trimmed.remove(trimmed.size() - 1);
        }
        trimmed.addAll(ellipsisRuns);
        return trimmed;
    }

    /**
     * Offsets every glyph and decoration on each line by {@code align}'s horizontal adjustment within
     * {@code boxWidth} (mutates {@code baked}'s {@code penX} array in place — safe, since
     * {@link #bakeGlyphs} just built these arrays fresh for this call). {@code START}/
     * {@code END} are treated as {@code LEFT}/{@code RIGHT} (see {@link CgTextAlign}'s
     * javadoc — no direction-aware swap yet).
     */
    private static void applyAlignment(CgBakedGlyphs baked, int[] decorationStart, List<Float> lineWidths,
                                       List<Float> leftHangs, List<CgTextAlign> aligns, float boxWidth) {
        int[] lineStart = baked.lineStart();
        float[] penX = baked.penX();
        for (int lineIndex = 0; lineIndex < lineWidths.size(); lineIndex++) {
            float offset = alignmentOffset(aligns.get(lineIndex), boxWidth, lineWidths.get(lineIndex)) - leftHangs.get(lineIndex);
            if (offset == 0f) continue;
            for (int i = lineStart[lineIndex]; i < lineStart[lineIndex + 1]; i++) {
                penX[i] += offset;
            }
            CgTextDecorationRect[] decorations = baked.decorations();
            for (int i = decorationStart[lineIndex]; i < decorationStart[lineIndex + 1]; i++) {
                CgTextDecorationRect each = decorations[i];
                decorations[i] = piece(each, each.x0() + offset, each.x1() + offset, each.y(), each.thickness());
            }
        }
    }

    private static float alignmentOffset(CgTextAlign align, float boxWidth, float lineWidth) {
        return switch (align) {
            case RIGHT, END -> boxWidth - lineWidth;
            case CENTER -> (boxWidth - lineWidth) / 2f;
            default -> 0f;
        };
    }

    /** Splits {@code text} into paragraphs at its forced breaks, as {@link #paragraphRanges} has them. */
    static List<String> splitParagraphs(String text) {
        List<String> paragraphs = new ArrayList<>();
        for (int[] range : paragraphRanges(text)) {
            paragraphs.add(text.substring(range[0], range[1]));
        }
        return paragraphs;
    }

    /**
     * {@code [start, end)} char ranges for each paragraph, split where CSS forces a line: {@code \r\n}, {@code \r},
     * {@code \n}, and UAX #14's other hard breaks (vertical tab, form feed, NEL, {@code U+2028}, {@code U+2029}).
     */
    static List<int[]> paragraphRanges(String text) {
        List<int[]> ranges = new ArrayList<>();
        int len = text.length();
        int start = 0;

        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c == '\r') {
                ranges.add(new int[]{start, i});
                if (i + 1 < len && text.charAt(i + 1) == '\n') {
                    i++;
                }
                start = i + 1;
            } else if (c == '\n' || c == 0x0B || c == 0x0C || c == 0x85 || c == 0x2028 || c == 0x2029) {
                ranges.add(new int[]{start, i});
                start = i + 1;
            }
        }

        ranges.add(new int[]{start, len});
        return ranges;
    }

    /** Where the run of one level starting at {@code from} ends. A null {@code levels} is all level 0. */
    private static int runEnd(byte[] levels, int from, int length) {
        if (levels == null) return length;
        int end = from + 1;
        while (end < length && levels[end] == levels[from]) end++;
        return end;
    }

    private static List<CgShapedRun> splitAndShapeRuns(String text, CgFontFamily family, CgTextDirection direction,
                                                       boolean emoji, CgFontVariantEmoji variant,
                                                       CgTextOrientation orientation) {
        List<CgEmojiTokens.Token> tokens = emoji ? CgEmojiTokens.find(text) : List.of();
        byte[] levels;
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "shape.bidi")) {
            levels = CgBidi.levels(neutral(text, tokens), direction);
        }
        List<CgShapedRun> runs = new ArrayList<CgShapedRun>();

        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "shape.collectRuns")) {
            int length = text.length(), start = 0;
            do {
                int end = runEnd(levels, start, length);
                int level = levels == null || start == length ? 0 : levels[start];
                boolean rtl = (level % 2) != 0;
                int before = runs.size();
                collectWithPictures(text, start, end, rtl, family, runs, null, tokens, variant, orientation);
                for (int k = before; k < runs.size(); k++) runs.get(k).bidiLevel(level);
                start = end;
            } while (start < length);
        }

        return runs;
    }

    /**
     * Like {@link #splitAndShapeRuns}, but carrying style spans — in two levels, and which boundary
     * belongs to which level is the whole of it.
     *
     * <p><b>Only a boundary that changes what HarfBuzz PRODUCES gets its own shaping call</b>
     * ({@link #changesShaping}: a bold/italic face, or font features). Everything else a span carries
     * — colour, decoration, decoration colour, baseline shift — is applied to already-shaped glyphs by
     * {@link #applyStyle}, so those boundaries only {@link #sliceForStyle slice} the shaped output.</p>
     *
     * <p>Shaping each side of a decoration boundary separately drops the KERN PAIR across it, because a
     * kern is a GPOS adjustment between two glyphs in one buffer and there is no second glyph in the
     * other buffer. The label moves, so anything laid out after it moves too. Measured on IBM Plex Sans
     * at 10px logical: underlining the {@code E} of {@code Edit} — one character, no colour change —
     * widened the word by 0.0098em, which pushed every later item of a menu bar off its pixel grid the
     * moment Alt was pressed. A ligature spanning such a boundary now survives for the same reason, and
     * takes the style of whichever slice holds its first character.</p>
     */
    private static List<CgShapedRun> splitAndShapeRunsStyled(String text, List<CgStyleSpan> spans, CgFontFamilyGroup group,
                                                       CgTextDirection direction, boolean emoji,
                                                       CgFontVariantEmoji variant, CgTextOrientation orientation) {
        List<CgEmojiTokens.Token> tokens = emoji ? CgEmojiTokens.find(text) : List.of();
        byte[] levels = CgBidi.levels(neutral(text, tokens), direction);
        List<CgShapedRun> runs = new ArrayList<>();

        int length = text.length();
        for (int bidiStart = 0, bidiEnd = -1; bidiEnd < 0 || bidiStart < length; bidiStart = bidiEnd) {
            bidiEnd = runEnd(levels, bidiStart, length);
            int level = levels == null || bidiStart == length ? 0 : levels[bidiStart];
            boolean rtl = (level % 2) != 0;

            for (int[] shapeRange : shapingSegments(bidiStart, bidiEnd, spans)) {
                CgStyleSpan shaping = spanAt(spans, shapeRange[0]);
                CgFontFamilyGroup own = shaping == null || shaping.family() == null ? group : shaping.family();
                CgFontFamilyGroup.Resolved face = shaping == null
                        ? own.resolve(CgStyleSpan.NORMAL_WEIGHT, false, 0f)
                        : own.resolve(shaping.weight(), shaping.italic(), shaping.oblique());
                CgFontFamily resolvedFamily = face.family();
                if (shaping != null && shaping.box() != null) {
                    float width = shaping.box().width() + shaping.startSpace() + shaping.endSpace();
                    runs.add(makeTabRun(resolvedFamily, shapeRange[0], width).inlineBox(shaping.box()).bidiLevel(level));
                    continue;
                }

                // Features must reach the shaper, not just the run: they change which glyphs
                // HarfBuzz produces (ligatures, small caps, tabular figures), so applying them
                // after shaping the way argbColor/decorations are applied would do nothing at all.
                List<CgShapedRun> shaped = new ArrayList<>();
                collectWithPictures(text, shapeRange[0], shapeRange[1], rtl, resolvedFamily, shaped,
                        shaping == null ? null : shaping.fontFeatures(), tokens, variant, orientation);

                for (CgShapedRun run : shaped) {
                    for (int[] styleRange : intersectWithSpans(run.sourceStart(), run.sourceEnd(), spans)) {
                        CgShapedRun piece = sliceForStyle(text, run, styleRange[0], styleRange[1]);
                        if (piece == null) continue;
                        CgStyleSpan span = spanAt(spans, styleRange[0]);
                        runs.add((span == null ? piece : padded(applyStyle(piece, span, face), span)).bidiLevel(level));
                    }
                }
            }
        }

        return runs;
    }

    /**
     * Whether a span changes what the shaper emits, and therefore has to be shaped on its own.
     *
     * <p>A face does: a weight, italic or an oblique angle resolve a different {@code CgFontFamily}, or another
     * instance of a variable one. Features do: they
     * select different glyphs outright. Nothing else a {@link CgStyleSpan} carries reaches HarfBuzz.</p>
     */
    private static boolean changesShaping(CgStyleSpan span) {
        return span != null && (span.weight() != CgStyleSpan.NORMAL_WEIGHT || span.italic() || span.oblique() != 0f
                || span.family() != null || span.box() != null
                || (span.fontFeatures() != null && !span.fontFeatures().isEmpty()));
    }

    /** {@link #intersectWithSpans} over the spans that {@link #changesShaping}. */
    private static List<int[]> shapingSegments(int start, int end, List<CgStyleSpan> spans) {
        List<CgStyleSpan> shapingSpans = null;
        for (CgStyleSpan span : spans) {
            if (!changesShaping(span)) continue;
            if (shapingSpans == null) shapingSpans = new ArrayList<>();
            shapingSpans.add(span);
        }
        return shapingSpans == null ? List.of(new int[]{start, end})
                : intersectWithSpans(start, end, shapingSpans);
    }

    /**
     * {@code run} narrowed to the glyphs whose source characters fall in {@code [from, to)}, without
     * re-shaping — so every advance, offset and kern stays exactly as HarfBuzz emitted it.
     *
     * <p>Answers {@code run} itself when the range covers it, and {@code null} when it covers no glyph
     * (an empty slice, which a caller drops rather than adding a zero-glyph run).</p>
     *
     * <p>A glyph belongs to the slice holding the FIRST CHARACTER of its cluster, so a ligature or a
     * mark sequence straddling the boundary stays whole and takes one side's style rather than being
     * cut in half. Glyphs for a character range are contiguous in either direction — clusters ascend
     * with glyph index for LTR and descend for RTL — so the first and last matching indices bound the
     * slice both ways.</p>
     */
    private static CgShapedRun sliceForStyle(String text, CgShapedRun run, int from, int to) {
        int runStart = run.sourceStart();
        int runEnd = run.sourceEnd();
        if (from <= runStart && to >= runEnd) return run;
        // A token a span boundary cuts through takes the style it starts in
        if (run.emoji() != null) return from <= runStart ? run : null;

        int[] glyphIds = run.glyphIds();
        if (glyphIds.length == 0) return null;
        int[] clusters = run.clusterIds();
        int[] byteToChar = Utf8ClusterMapper.byteOffsetToCharOffset(text.substring(runStart, runEnd));

        int first = -1;
        int last = -1;
        for (int g = 0; g < glyphIds.length; g++) {
            int cluster = Math.min(Math.max(clusters[g], 0), byteToChar.length - 1);
            int ch = runStart + byteToChar[cluster];
            if (ch < from || ch >= to) continue;
            if (first < 0) first = g;
            last = g;
        }
        if (first < 0) return null;
        return CgLineBreaker.sliceRun(run, first, last + 1,
                Math.max(from, runStart), Math.min(to, runEnd));
    }

    /**
     * Shapes {@code marker} once (at shape time, not per-{@code layout()} call) against
     * {@code family} so {@link CgTextLayoutEngine#wrap} never needs to re-shape anything —
     * matching its own "no re-shape" contract.
     */
    private static List<CgShapedRun> shapeEllipsis(String marker, CgFontFamily family, CgTextDirection direction,
                                                   boolean emoji, CgFontVariantEmoji variant,
                                                   CgTextOrientation orientation) {
        if (marker == null || marker.isEmpty()) {
            return List.of();
        }
        List<CgShapedRun> runs = splitAndShapeRuns(marker, family, direction, emoji, variant, orientation);
        for (CgShapedRun run : runs) run.marker(true);
        return runs;
    }

    /**
     * Expands {@code \t} into a synthetic zero-glyph advance-only run reaching the next
     * tab-stop column, splitting {@code paragraph} at each tab so the surrounding text still
     * goes through the normal BiDi+shape path unchanged. The paragraph's own character
     * offsets are never altered (tabs are never replaced by literal spaces), so source
     * positions and (for the styled overload, not yet wired to this) span indices stay valid.
     *
     * <p><strong>v1 simplification:</strong> the running column is tracked assuming the
     * paragraph is not yet line-wrapped — real column position after a soft-wrap is not
     * tracked. See {@link CgParagraphKnobs#tabStopWidth()}.</p>
     */
    private static List<CgShapedRun> shapeParagraphText(String paragraph, CgFontFamily family, CgTextDirection direction,
                                                        float tabStopWidth, boolean emoji,
                                                        CgFontVariantEmoji variant, CgTextOrientation orientation) {
        return tabbed(paragraph, family, tabStopWidth, (from, to) ->
                splitAndShapeRuns(paragraph.substring(from, to), family, direction, emoji, variant, orientation));
    }

    /** A paragraph's shaped text between two tabs, its runs counting from {@code from}. */
    private interface Segment {
        List<CgShapedRun> shape(int from, int to);
    }

    /** {@code paragraph} shaped between its tabs, each tab an advance to the next stop; whole where there is no stop. */
    private static List<CgShapedRun> tabbed(String paragraph, CgFontFamily family, float tabStopWidth, Segment segment) {
        int length = paragraph.length();
        if (tabStopWidth <= 0 || paragraph.indexOf('\t') < 0) return segment.shape(0, length);
        List<CgShapedRun> result = new ArrayList<>();
        float column = 0f;
        int from = 0;
        for (int i = 0; i <= length; i++) {
            if (i < length && paragraph.charAt(i) != '\t') continue;
            if (i > from) {
                for (CgShapedRun run : segment.shape(from, i)) {
                    CgShapedRun placed = offsetRunSource(run, from);
                    result.add(placed);
                    column += placed.totalAdvance();
                }
            }
            if (i == length) break;
            float advance = tabStopWidth - (column % tabStopWidth);
            if (advance <= 0.0001f) advance = tabStopWidth;
            result.add(makeTabRun(family, i, advance));
            column += advance;
            from = i + 1;
        }
        return result;
    }

    /** {@code runs} with {@link #spaced(CgShapedRun, String, CgParagraphKnobs)} applied. */
    private static List<CgShapedRun> spaced(List<CgShapedRun> runs, String source, CgParagraphKnobs knobs) {
        if (unspaced(knobs)) return runs;
        List<CgShapedRun> out = new ArrayList<>(runs.size());
        for (CgShapedRun r : runs) out.add(spaced(r, source, knobs));
        return out;
    }

    private static boolean unspaced(CgParagraphKnobs knobs) {
        CgCjkRules cjk = knobs.flow().cjk();
        return knobs.letterSpacing() == 0f && knobs.wordSpacing() == 0f && !cjk.trim() && !cjk.autospaceAlpha()
                && !cjk.autospaceNumeric();
    }

    /**
     * {@code r} with the room the knobs add after each character's last glyph: {@code letterSpacing}, as Slate adds it
     * to each advance it shapes ({@code SlateTextShaper.cpp:436}); {@code wordSpacing} on a space or a no-break space;
     * ideograph autospacing; and less between adjacent fullwidth punctuation. A cluster of several glyphs spaces once.
     * The shared run is never changed: a new one is made.
     *
     * @param source the paragraph {@code r}'s source range is in, which its clusters are UTF-8 offsets into
     */
    private static CgShapedRun spaced(CgShapedRun r, String source, CgParagraphKnobs knobs) {
        if (unspaced(knobs) || r.glyphIds().length == 0) return r;
        float letterSpacing = knobs.letterSpacing(), wordSpacing = knobs.wordSpacing();
        CgCjkRules cjk = knobs.flow().cjk();
        float em = r.fontKey() == null ? 0f : r.fontKey().getTargetPx();
        int[] chars = Utf8ClusterMapper.byteOffsetToCharOffset(source.substring(r.sourceStart(), r.sourceEnd()));
        float[] advances = r.advancesX().clone();
        int[] clusters = r.clusterIds();
        float added = 0f;
        for (int i = 0; i < advances.length; i++) {
            if (i < advances.length - 1 && clusters[i + 1] == clusters[i]) continue;
            int at = r.sourceStart() + chars[clusters[i]];
            float more = letterSpacing;
            if (at < r.sourceEnd()) {
                int c = source.codePointAt(at), next = at + Character.charCount(c);
                if (c == ' ' || c == '\u00a0') more += wordSpacing;
                if (next < source.length()) {
                    int d = source.codePointAt(next);
                    if (CgCjk.spaced(c, d, cjk)) more += 0.125f * em;
                    // Only a mark drawn fullwidth has the blank to give up
                    else if (cjk.trim() && CgCjk.trims(c, d) && advances[i] >= 0.9f * em) more -= 0.5f * em;
                }
            }
            advances[i] += more;
            added += more;
        }
        return withAdvances(r, advances, added);
    }

    /** Rebuilds {@code r} with its source position shifted by {@code offset} — same shape data. */
    private static CgShapedRun offsetRunSource(CgShapedRun r, int offset) {
        if (offset == 0) return r;
        return new CgShapedRun()
                .fontKey(r.fontKey()).resolvedFont(r.resolvedFont()).rtl(r.rtl())
                .glyphIds(r.glyphIds()).clusterIds(r.clusterIds())
                .advancesX(r.advancesX()).offsetsX(r.offsetsX()).offsetsY(r.offsetsY())
                .totalAdvance(r.totalAdvance())
                .sourceStart(r.sourceStart() + offset).sourceEnd(r.sourceEnd() + offset)
                .argbColor(r.argbColor()).decorations(r.decorations()).decorationArgb(r.decorationArgb()).palette(r.palette())
                .shapedAs(r).baselineShift(r.baselineShift()).decorationShift(r.decorationShift()).decorationScale(r.decorationScale()).decorationLook(r.decorationLook())
                .safeToBreakBefore(r.safeToBreakBefore())
                .syntheticBold(r.syntheticBold()).syntheticSkew(r.syntheticSkew()).emoji(r.emoji());
    }

    /** A zero-glyph run whose only purpose is to advance the pen by a tab stop's width. */
    private static CgShapedRun makeTabRun(CgFontFamily family, int sourceIndex, float advance) {
        return new CgShapedRun()
                .fontKey(family.getPrimarySource().getKey()).resolvedFont(family.getPrimaryFont()).rtl(false)
                .glyphIds(new int[0]).clusterIds(new int[0])
                .advancesX(new float[0]).offsetsX(new float[0]).offsetsY(new float[0])
                .totalAdvance(advance).sourceStart(sourceIndex).sourceEnd(sourceIndex + 1);
    }

    /**
     * Partitions {@code [start,end)} at every {@code spans} boundary falling strictly inside
     * it, so each resulting sub-range lies entirely within one span or entirely outside all
     * of them — never straddling a span boundary.
     */
    private static List<int[]> intersectWithSpans(int start, int end, List<CgStyleSpan> spans) {
        TreeSet<Integer> cuts = new TreeSet<>();
        cuts.add(start);
        cuts.add(end);
        for (CgStyleSpan span : spans) {
            if (span.start() > start && span.start() < end) cuts.add(span.start());
            if (span.end() > start && span.end() < end) cuts.add(span.end());
        }

        List<Integer> sorted = new ArrayList<>(cuts);
        List<int[]> result = new ArrayList<>(sorted.size() - 1);
        for (int i = 0; i < sorted.size() - 1; i++) {
            result.add(new int[]{sorted.get(i), sorted.get(i + 1)});
        }
        return result;
    }

    /** The span whose {@code [start,end)} contains {@code position}, or {@code null}. */
    private static CgStyleSpan spanAt(List<CgStyleSpan> spans, int position) {
        for (CgStyleSpan span : spans) {
            if (position >= span.start() && position < span.end()) {
                return span;
            }
        }
        return null;
    }

    /**
     * Rebuilds {@code run} with {@code span}'s rich fields — same shape data, richer styling — and the bold and slant
     * {@code face} says its family cannot draw, for the rasterizer and the batch to fake. See
     * {@link CgFontFamilyGroup#resolve(float, boolean, float)}.
     */
    private static CgShapedRun applyStyle(CgShapedRun run, CgStyleSpan span, CgFontFamilyGroup.Resolved face) {

        // Advances are left exactly as HarfBuzz shaped them — matching Skia/Chromium, which
        // don't widen advances for synthetic oblique either. An earlier attempt to compensate
        // here for perceived glyph-to-glyph overlap was actually chasing a different bug (a
        // stale pre-shear glyph metrics bbox squishing the real, wider rendered bitmap into a
        // too-narrow quad — see FTFace#outlineShear); once that's fixed at the source, advances
        // don't need adjusting.
        return new CgShapedRun()
                .fontKey(run.fontKey()).resolvedFont(run.resolvedFont()).rtl(run.rtl())
                .glyphIds(run.glyphIds()).clusterIds(run.clusterIds()).advancesX(run.advancesX())
                .offsetsX(run.offsetsX()).offsetsY(run.offsetsY()).totalAdvance(run.totalAdvance())
                .sourceStart(run.sourceStart()).sourceEnd(run.sourceEnd())
                .argbColor(span.argbColor()).decorations(span.decorations()).decorationArgb(span.decorationArgb()).palette(span.palette())
                .shapedAs(run).extent(span.extent()).baselineShift(span.baselineShift() + run.baselineShift())
                .shiftX(span.shiftX()).shiftY(span.shiftY())
                .decorationShift(span.decorationShift()).decorationScale(span.decorationScale()).decorationLook(span.decorationLook())
                .safeToBreakBefore(run.safeToBreakBefore())
                .syntheticBold(face.syntheticBold()).syntheticSkew(face.syntheticSkew()).emoji(run.emoji());
    }

    /** {@code run} with the room {@code span} adds at whichever of its ends the run holds. */
    private static CgShapedRun padded(CgShapedRun run, CgStyleSpan span) {
        float before = run.sourceStart() <= span.start() ? span.startSpace() : 0f;
        float after = run.sourceEnd() >= span.end() ? span.endSpace() : 0f;
        if (before == 0f && after == 0f || run.advancesX().length == 0) return run;
        // Glyphs are in drawing order: right to left, the range's start is at the right
        float left = run.rtl() ? after : before, right = run.rtl() ? before : after;
        float[] advances = run.advancesX().clone(), offsets = run.offsetsX().clone();
        advances[0] += left;
        offsets[0] += left;
        advances[advances.length - 1] += right;
        return withAdvances(run, advances, left + right).offsetsX(offsets);
    }

    /**
     * Clamps {@code spans} to {@code [rangeStart,rangeEnd)} and rebases surviving spans'
     * indices to be relative to {@code rangeStart} — used to slice a {@code CgStyledText}'s
     * paragraph-spanning span list down to one paragraph's local coordinates.
     */
    private static List<CgStyleSpan> rebaseSpans(List<CgStyleSpan> spans, int rangeStart, int rangeEnd) {
        List<CgStyleSpan> rebased = new ArrayList<>();
        for (CgStyleSpan span : spans) {
            int clampedStart = Math.max(span.start(), rangeStart);
            int clampedEnd = Math.min(span.end(), rangeEnd);
            if (clampedStart < clampedEnd) {
                rebased.add(CgStyleSpan.builder()
                        .start(clampedStart - rangeStart)
                        .end(clampedEnd - rangeStart)
                        .weight(span.weight())
                        .italic(span.italic())
                        .oblique(span.oblique())
                        .decorations(span.decorations())
                        .decorationArgb(span.decorationArgb())
                        .palette(span.palette())
                        .argbColor(span.argbColor())
                        .fontFeatures(span.fontFeatures())
                        .baselineShift(span.baselineShift())
                        .decorationShift(span.decorationShift()).decorationScale(span.decorationScale()).decorationLook(span.decorationLook())
                        .family(span.family())
                        .box(span.box())
                        .extent(span.extent())
                        .shiftX(span.shiftX()).shiftY(span.shiftY())
                        // Room at an end belongs to the paragraph that end is in
                        .startSpace(span.start() >= rangeStart ? span.startSpace() : 0f)
                        .endSpace(span.end() <= rangeEnd ? span.endSpace() : 0f)
                        .build());
            }
        }
        return rebased;
    }

    /** {@code text} with each token's chars an object replacement, so BiDi sees a neutral; indices unchanged. */
    private static String neutral(String text, List<CgEmojiTokens.Token> tokens) {
        if (tokens.isEmpty()) return text;
        char[] chars = text.toCharArray();
        for (CgEmojiTokens.Token t : tokens) Arrays.fill(chars, t.start(), t.end(), '\uFFFC');
        return new String(chars);
    }

    /**
     * {@link #collectShapedRuns} over {@code [start,end)} with each token starting in it as a picture run, in visual
     * order for {@code rtl}. A token that started before {@code start} was taken there.
     */
    private static void collectWithPictures(String text, int start, int end, boolean rtl, CgFontFamily family,
                                            List<CgShapedRun> out, List<CgFontFeature> features,
                                            List<CgEmojiTokens.Token> tokens, CgFontVariantEmoji variant,
                                            CgTextOrientation orientation) {
        if (tokens.isEmpty()) {
            collectShapedRuns(text, start, end, rtl, family, out, features, variant, orientation);
            return;
        }
        List<List<CgShapedRun>> pieces = new ArrayList<>();
        int at = start;
        for (CgEmojiTokens.Token t : tokens) {
            if (t.end() <= at || t.start() >= end) continue;
            if (t.start() >= start) {
                if (t.start() > at) pieces.add(shaped(text, at, t.start(), rtl, family, features, variant, orientation));
                pieces.add(List.of(pictureRun(family, t, rtl, orientation != CgTextOrientation.HORIZONTAL)));
            }
            at = t.end();
        }
        if (at < end) pieces.add(shaped(text, at, end, rtl, family, features, variant, orientation));
        if (rtl) Collections.reverse(pieces);
        for (List<CgShapedRun> piece : pieces) out.addAll(piece);
    }

    private static List<CgShapedRun> shaped(String text, int start, int end, boolean rtl, CgFontFamily family,
                                            List<CgFontFeature> features, CgFontVariantEmoji variant,
                                            CgTextOrientation orientation) {
        List<CgShapedRun> out = new ArrayList<>();
        collectShapedRuns(text, start, end, rtl, family, out, features, variant, orientation);
        return out;
    }

    /** One glyph, one em of the family's size wide, standing for the token's chars. */
    private static CgShapedRun pictureRun(CgFontFamily family, CgEmojiTokens.Token token, boolean rtl,
                                          boolean upright) {
        CgFontKey key = family.getPrimarySource().getKey();
        float em = key.getTargetPx();
        // Upright: the square's own left and baseline, turned about its middle on the central baseline
        CgFontMetrics metrics = family.getPrimaryFont().getMetrics();
        float x = upright ? metrics.getAscender() : 0f;
        float y = upright ? em / 2f + (metrics.getDescender() - metrics.getAscender()) / 2f : 0f;
        return new CgShapedRun()
                .fontKey(key).resolvedFont(family.getPrimaryFont()).rtl(rtl).upright(upright)
                .glyphIds(new int[]{0}).clusterIds(new int[]{0})
                .advancesX(new float[]{em}).offsetsX(new float[]{x}).offsetsY(new float[]{y})
                .safeToBreakBefore(new boolean[]{true})
                .totalAdvance(em).sourceStart(token.start()).sourceEnd(token.end())
                .emoji(token.emoji());
    }

    /**
     * Resolves font-fallback runs for {@code text[start,end)} via {@link CgFontFamily#resolveRuns}
     * (splitting the range by glyph coverage across {@code family}'s primary and fallback
     * sources), then shapes each resulting {@link CgFontFamily.ResolvedFontRun} through HarfBuzz.
     */
    /**
     * @param features OpenType features to enable for this range's shaping, or {@code null}/empty
     *                 for none. Applied at shaping time because they determine which glyphs exist
     *                 at all — unlike colour or decorations, which are stamped onto the run
     *                 afterwards.
     */
    private static void collectShapedRuns(String text, int start, int end, boolean rtl, CgFontFamily family,
                                          List<CgShapedRun> out, List<CgFontFeature> features,
                                          CgFontVariantEmoji variant, CgTextOrientation orientation) {
        List<CgFontFamily.ResolvedFontRun> resolvedRuns;
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "shape.resolveRuns")) {
            resolvedRuns = family.resolveRuns(text, start, end, variant);
        }
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.TEXT, "shape.harfbuzz")) {
            CgFontSettings settings = family.settings();
            List<CgFontFeature> all = settings.features();
            if (features != null && !features.isEmpty()) {
                all = new ArrayList<>(all);
                all.addAll(features);
            }
            for (CgFontFamily.ResolvedFontRun resolvedRun : resolvedRuns) {
                List<CgFontFeature> own = resolvedRun.getSource().defaultFeatures();
                List<CgFontFeature> forRun = all;
                if (!own.isEmpty()) {
                    // The face's declared features come first, so the text's own win
                    forRun = new ArrayList<>(own);
                    forRun.addAll(all);
                }
                CgFontSynthesis.shape(SHAPER, text, resolvedRun, rtl, settings, forRun, orientation, out);
            }
        }
    }

    /**
     * Creates a reshaper the line breaker can call when it needs to split an already-shaped
     * run at a word or wrap boundary: re-shapes the fragment through HarfBuzz with the run's own
     * font, so glyph clusters stay correct and a bold run, or a weight's instance of a variable
     * face, stays in that face.
     */
    private static RunReshaper createRunReshaper(final CgParagraphKnobs knobs) {
        return (context, run, subStart, subEnd) -> {
            // The run's own font: a weight's instance of a variable face is in no family the group holds
            CgFont resolvedFont = run.resolvedFont();
            HBFont hbFont = resolvedFont.getHbFontInternal();
            CgShapedRun fragment;
            synchronized (resolvedFont.faceLock()) {
                fragment = SHAPER.shape(context.sourceText(), subStart, subEnd,
                        run.fontKey(), resolvedFont, run.rtl(), hbFont, run.fontFeatures(), run.language(), run.upper(),
                        run.upright());
            }
            // shaper.shape() only knows glyph/advance/cluster data -- it has no idea this
            // sub-range came from a run carrying rich styling (a colored/decorated/bold
            // span the line breaker had to split). Without copying these over, any styled
            // run that genuinely needs splitting across lines silently reverts to
            // plain/unstyled for the split-off fragment(s).
            return spaced(fragment, context.sourceText(), knobs)
                    .argbColor(run.argbColor())
                    .decorations(run.decorations())
                    .decorationArgb(run.decorationArgb())
                    .palette(run.palette())
                    .extent(run.extent())
                    .baselineShift(run.baselineShift()).shiftX(run.shiftX()).shiftY(run.shiftY())
                    .decorationShift(run.decorationShift()).decorationScale(run.decorationScale()).decorationLook(run.decorationLook())
                    .syntheticBold(run.syntheticBold())
                    .syntheticSkew(run.syntheticSkew());
        };
    }

    /**
     * Bakes {@code lines} (and their parallel {@code justifiableByLine} flags) into a flat
     * {@link CgBakedGlyphs} — one walk over the final line/run tree, pen positions relative
     * to the layout's own origin (the caller's own draw {@code x, y} is added later, once,
     * by whoever resolves atlas placements).
     *
     * <p>Each line's height/baseline uses the real max-over-metrics of every glyph's own
     * resolved font on that line ({@link #computeLineMetrics}) — not one uniform value —
     * so a line mixing e.g. a bold run with taller metrics than the regular face gets that
     * taller height. {@code fallbackMetrics} is used only for glyphs whose run has no
     * resolved font (hand-built fixtures in tests). {@code lineHeightOverride > 0} replaces
     * every line's height uniformly instead (see {@link CgParagraphKnobs#lineHeightOverride()}).</p>
     */
    static CgBakedGlyphs bakeGlyphs(List<List<CgShapedRun>> lines, List<boolean[]> justifiableByLine,
                                    CgFontMetrics fallbackMetrics, float lineHeightOverride) {
        return bakeGlyphs(lines, justifiableByLine, fallbackMetrics, lineHeightOverride, CgFontPalette.NORMAL,
                new CgDecorationLook(CgDecorationStyle.SOLID, 0f, Float.NaN, CgDecorationRules.DEFAULT), new int[lines.size() + 1], null, new int[lines.size()], 0f);
    }

    static CgBakedGlyphs bakeGlyphs(List<List<CgShapedRun>> lines,
                                     List<boolean[]> justifiableByLine,
                                     CgFontMetrics fallbackMetrics,
                                     float lineHeightOverride,
                                    CgFontPalette palette, CgDecorationLook look, int[] decorationStart,
                                    List<String> sources, int[] lineTextStart, float pixelsPerUnit) {
        int glyphCount = 0;
        for (List<CgShapedRun> line : lines) {
            for (CgShapedRun run : line) {
                glyphCount += run.bakedGlyphCount();
            }
        }

        CgFontKey[] fontKeys = new CgFontKey[glyphCount];
        CgFont[] fonts = new CgFont[glyphCount];
        int[] glyphIds = new int[glyphCount];
        float[] penX = new float[glyphCount];
        float[] penY = new float[glyphCount];
        float[] offsetX = new float[glyphCount];
        int[] argbColor = new int[glyphCount];
        boolean[] justifiable = new boolean[glyphCount];
        boolean[] syntheticBold = new boolean[glyphCount];
        float[] syntheticSkew = new float[glyphCount];
        byte[] colourLayer = new byte[glyphCount];
        CgGlyphPicture[] emoji = null;
        boolean[] upright = null;
        float[] lineHeights = new float[lines.size()], lineAscents = new float[lines.size()];
        int[] lineStart = new int[lines.size() + 1];
        List<CgTextDecorationRect> decorationRects = new ArrayList<>();

        int index = 0;
        float cumulativeY = 0f;
        for (int lineIndex = 0; lineIndex < lines.size(); lineIndex++) {
            List<CgShapedRun> line = lines.get(lineIndex);
            boolean[] lineJustifiable = justifiableByLine.get(lineIndex);
            lineStart[lineIndex] = index;

            CgFontMetrics lineMetrics = computeLineMetrics(line, fallbackMetrics, lineHeightOverride, pixelsPerUnit);
            float thisLineHeight = lineHeightOverride > 0 && !boxed(line) ? lineHeightOverride : lineMetrics.getLineHeight();
            lineHeights[lineIndex] = thisLineHeight;
            lineAscents[lineIndex] = lineMetrics.getAscender();

            float lineBaseline = cumulativeY + lineMetrics.getAscender();
            Stroke[] strokes = new Stroke[CgTextDecoration.values().length];
            float penXCursor = 0;
            int glyphInLine = 0;
            for (int r = 0; r < line.size(); r++) {
                CgShapedRun run = line.get(r);
                CgFontKey fontKey = run.fontKey();
                CgFont font = run.resolvedFont();
                int[] ids = run.glyphIds();
                float[] advances = run.advancesX();
                float[] offsetsX = run.offsetsX();
                float[] offsetsY = run.offsetsY();
                float runStartX = penXCursor;
                // Applied here, at bake, because this is the only place a glyph's final pen
                // position is decided. Negative moves the run up the screen (superscript), matching
                // the sign convention of penY itself, where the baseline grows downward.
                //
                // Deliberately does NOT feed line height. A shifted span can therefore overhang its
                // line box, which is the same thing CSS `vertical-align` does for superscripts by
                // default -- growing the line to fit would change the layout of every line that
                // merely contains a shifted span, which is a much bigger behavioural change than
                // "the glyph moves". If line-box growth is wanted later it belongs with the
                // per-line metrics pass, not here.
                float baselineShift = run.baselineShift();
                CgGlyphPicture token = run.emoji();
                CgColorGlyphs colour = font == null || token != null ? CgColorGlyphs.NONE : CgColorGlyphs.of(font);
                CgFontPalette colours = run.palette() != null ? run.palette() : palette;
                int[] layerColours = colour.isEmpty() ? null : colour.colours(colours);
                CgColorFont strikes = font == null || token != null ? null : CgColorFont.of(font);
                for (int i = 0; i < ids.length; i++) {
                    // A pack token is its picture, and so is a colour font's strike or painting, which wins over
                    // layers as in a browser; otherwise a colour emoji is its layers, bottom first, at one position
                    CgGlyphPicture picture = token != null || strikes == null ? token : strikes.picture(ids[i], colours);
                    int colourGlyph = picture != null || colour.isEmpty() ? -1 : colour.find(ids[i]);
                    int layers = colourGlyph < 0 ? 1 : colour.layerCount(colourGlyph);
                    if (picture == null && font != null && font.isPictureOnly()) picture = CgColorFont.BLANK;
                    for (int layer = 0; layer < layers; layer++) {
                        fontKeys[index] = fontKey;
                        fonts[index] = font;
                        glyphIds[index] = colourGlyph < 0 ? ids[i] : colour.layerGlyph(colourGlyph, layer);
                        penX[index] = penXCursor + offsetsX[i] + run.shiftX();
                        penY[index] = lineBaseline + offsetsY[i] + baselineShift + run.shiftY();
                        offsetX[index] = offsetsX[i];
                        argbColor[index] = run.argbColor();
                        justifiable[index] = layer == layers - 1 && lineJustifiable[glyphInLine];
                        syntheticBold[index] = run.syntheticBold();
                        syntheticSkew[index] = run.syntheticSkew();
                        if (run.upright()) {
                            if (upright == null) upright = new boolean[glyphCount];
                            upright[index] = true;
                        }
                        if (colourGlyph >= 0) {
                            int argb = colour.layerArgb(colourGlyph, layer, layerColours);
                            colourLayer[index] = argb == CgColorGlyphs.FOREGROUND
                                    ? CgBakedGlyphs.LAYER : (byte) (CgBakedGlyphs.LAYER | CgBakedGlyphs.OWN_COLOUR);
                            if (argb != CgColorGlyphs.FOREGROUND) argbColor[index] = argb;
                        }
                        if (picture != null) {
                            if (emoji == null) emoji = new CgGlyphPicture[glyphCount];
                            emoji[index] = picture;
                            colourLayer[index] = (byte) (CgBakedGlyphs.LAYER | CgBakedGlyphs.OWN_COLOUR);
                            argbColor[index] = 0xFFFFFFFF;
                            syntheticBold[index] = false;
                            syntheticSkew[index] = 0f;
                        }
                        index++;
                    }
                    penXCursor += advances[i];
                    glyphInLine++;
                }
                if (ids.length == 0) {
                    // Zero-glyph advance-only run (tab stop) — still moves the pen.
                    penXCursor += run.totalAdvance();
                }
                if (!run.decorations().isEmpty() && penXCursor > runStartX) {
                    CgDecorationLook drawn = run.decorationLook() == null ? look : run.decorationLook();
                    for (CgTextDecoration kind : run.decorations()) {
                        CgTextDecorationRect whole = buildDecorationSegment(run, kind, fontKey, font, fallbackMetrics,
                                runStartX + run.shiftX(), penXCursor + run.shiftX(),
                                lineBaseline + run.decorationShift() + run.shiftY(), drawn.thickness(), drawn.underlineOffset());
                        decorate(decorationRects, strokes, whole, kind, drawn.style(), drawn.rules(), line, r,
                                sources == null ? null : sources.get(lineIndex), lineBaseline + run.baselineShift() + run.shiftY());
                    }
                }
            }
            cumulativeY += thisLineHeight;
            for (Stroke each : strokes) if (each != null) each.draw(decorationRects);
            decorationStart[lineIndex + 1] = decorationRects.size();
        }
        lineStart[lines.size()] = glyphCount;

        return new CgBakedGlyphs(glyphCount, fontKeys, fonts, glyphIds, penX, penY, offsetX, argbColor, justifiable,
                lineHeights, lineAscents, lineStart, lineTextStart, decorationRects.toArray(CgTextDecorationRect.NONE), syntheticBold, syntheticSkew,
                colourLayer, emoji, upright);
    }

    /** A decoration line being built from the runs it goes on across: those that are drawn alike are one line. */
    private static final class Stroke {

        private final CgTextDecoration kind;
        private final CgDecorationStyle style;
        private final List<float[]> gaps = new ArrayList<>();
        /** Where its waves are counted from: one line's go on through a change of font. */
        private final float phase;
        private CgTextDecorationRect line;

        Stroke(CgTextDecorationRect line, CgTextDecoration kind, CgDecorationStyle style, @Nullable Stroke before) {
            this.line = line;
            this.kind = kind;
            this.style = style;
            this.phase = before != null && before.style == style && meets(before.line, line) ? before.phase : line.x0();
        }

        private static boolean meets(CgTextDecorationRect a, CgTextDecorationRect b) {
            return Math.abs(a.x1() - b.x0()) < 0.01f && a.y() == b.y() && a.thickness() == b.thickness();
        }

        boolean goesOnAs(CgTextDecorationRect next, CgDecorationStyle nextStyle) {
            return style == nextStyle && meets(line, next) && line.argbColor() == next.argbColor() && Objects.equals(line.fontKey(), next.fontKey());
        }

        void draw(List<CgTextDecorationRect> out) {
            List<CgTextDecorationRect> drawn = gaps.isEmpty() ? out : new ArrayList<>();
            styled(drawn, line, kind, style, phase);
            if (drawn != out) for (CgTextDecorationRect each : drawn) between(out, each, gaps);
        }
    }

    /**
     * {@code whole}, run {@code r}'s decoration, as drawn: not under the spaces its line ends with, short of the ends
     * by the insets, and broken round the ink it would cross.
     */
    private static void decorate(List<CgTextDecorationRect> out, Stroke[] strokes, CgTextDecorationRect whole, CgTextDecoration kind,
                                 CgDecorationStyle style, CgDecorationRules rules, List<CgShapedRun> line, int r,
                                 String source, float baseline) {
        CgShapedRun run = line.get(r);
        float x0 = whole.x0(), x1 = whole.x1();
        float[] advances = run.advancesX();
        if (source != null && !run.rtl() && ends(line, r)) {
            for (int at = run.sourceEnd() - 1, glyph = advances.length - 1;
                 at >= run.sourceStart() && glyph >= 0 && source.charAt(at) == ' '; at--, glyph--) {
                x1 -= advances[glyph];
            }
        }
        if (r == 0 || !line.get(r - 1).decorations().contains(kind)) x0 += rules.insetStart();
        if (ends(line, r) || !line.get(r + 1).decorations().contains(kind)) x1 -= rules.insetEnd();
        if (x1 <= x0) return;
        CgFont font = run.resolvedFont();
        List<float[]> gaps = new ArrayList<>();
        if (rules.skipInk() != CgDecorationRules.SkipInk.NONE && kind != CgTextDecoration.STRIKETHROUGH && font != null
                && run.emoji() == null && (rules.skipInk() == CgDecorationRules.SkipInk.ALL || source == null
                || !hasIdeograph(source, run))) {
            float t = whole.thickness(), top = whole.y() - baseline - t / 2f;
            float pen = whole.x0();
            int[] ids = run.glyphIds();
            for (int i = 0; i < ids.length; i++) {
                float[] ink = CgSkipInk.crossing(font, ids[i], top, top + t);
                if (ink != null) {
                    // The gap clears the ink by the line's own thickness
                    gaps.add(new float[] {pen + run.offsetsX()[i] + ink[0] - t, pen + run.offsetsX()[i] + ink[1] + t});
                }
                pen += advances[i];
            }
        }
        CgTextDecorationRect part = piece(whole, x0, x1, whole.y(), whole.thickness());
        Stroke last = strokes[kind.ordinal()];
        if (last != null && last.goesOnAs(part, style)) {
            last.line = piece(last.line, last.line.x0(), x1, part.y(), part.thickness());
        } else {
            if (last != null) last.draw(out);
            strokes[kind.ordinal()] = last = new Stroke(part, kind, style, last);
        }
        last.gaps.addAll(gaps);
    }

    /** What of {@code line} is in none of {@code gaps}, which are in order. Its dots are where they would be with none. */
    private static void between(List<CgTextDecorationRect> out, CgTextDecorationRect line, List<float[]> gaps) {
        float from = line.x0();
        for (float[] gap : gaps) {
            if (gap[1] <= from) continue;
            if (gap[0] >= line.x1()) break;
            if (gap[0] > from) out.add(piece(line, from, gap[0], line.y(), line.thickness()));
            from = gap[1];
        }
        if (from < line.x1()) out.add(piece(line, from, line.x1(), line.y(), line.thickness()));
    }

    /** Whether run {@code r} is the last of its line with glyphs of the text. */
    private static boolean ends(List<CgShapedRun> line, int r) {
        return r == line.size() - 1;
    }

    private static boolean hasIdeograph(String source, CgShapedRun run) {
        for (int i = run.sourceStart(); i < run.sourceEnd(); i++) {
            if (CgCjk.ideograph(source.charAt(i))) return true;
        }
        return false;
    }

    /**
     * {@code line}, a solid decoration, as the rectangles that draw it in {@code style}. How dots, dashes and waves are
     * spaced is Blink's ({@code styled_stroke_data.cc}, {@code decoration_line_painter.cc}, BSD-3-Clause).
     */
    private static void styled(List<CgTextDecorationRect> out, CgTextDecorationRect line, CgTextDecoration kind,
                               CgDecorationStyle style, float phase) {
        float x0 = line.x0(), x1 = line.x1(), y = line.y(), t = line.thickness(), length = x1 - x0;
        // The second line a pixel clear of the first: above an overline, below the others
        float second = kind == CgTextDecoration.OVERLINE ? -t - 1f : t + 1f;
        switch (style) {
            case SOLID -> out.add(line);
            case DOUBLE -> {
                out.add(line);
                out.add(piece(line, x0, x1, y + second, t));
            }
            case DOTTED, DASHED -> {
                boolean dotted = style == CgDecorationStyle.DOTTED;
                if (dotted && t > 3f) {
                    float apart = length < 2f * t ? 2f * t : t + gap(length, t, t) - 0.01f;
                    for (float x = x0; x + t <= x1 + 0.5f; x += apart) dot(out, line, x);
                    return;
                }
                float on = dotted ? t : t >= 3f ? 2f * t : 3f * t, off = dotted ? t : t >= 3f ? t : 2f * t;
                if (length <= 2f * on) {
                    out.add(line);
                    return;
                }
                if (length <= 2f * on + off) {
                    float fit = length / (2f * on + off);
                    on *= fit;
                    off *= fit;
                } else if (!dotted) {
                    off = gap(length, on, off);
                }
                for (float x = x0; x < x1; x += on + off) out.add(piece(line, x, Math.min(x1, x + on), y, t));
            }
            case WAVY -> {
                float wavelength = 1f + 2f * Math.round(2f * t + 0.5f), reach = 0.5f + Math.round(3f * t + 0.5f), step = 0.5f;
                float middle = y - t / 2f + 0.5f + (kind == CgTextDecoration.STRIKETHROUGH ? 0f : second);
                for (float x = x0; x < x1; x += step) {
                    float to = Math.min(x1, x + step);
                    float at = ((x + to) / 2f - phase) / wavelength;
                    float s = alongWave(at - (float) Math.floor(at));
                    // A column of the stroke is as tall as its slope makes it
                    float slope = 3f * reach * (1f - 6f * s + 6f * s * s) / (wavelength * (1.5f - 3f * s + 3f * s * s));
                    out.add(piece(line, x, to, middle + 3f * reach * s * (1f - s) * (1f - 2f * s),
                            t * (float) Math.sqrt(1f + slope * slope)));
                }
            }
        }
    }

    /** The gap nearest {@code gap} that ends a line of {@code length} on a whole dash. */
    private static float gap(float length, float dash, float gap) {
        float fewer = (float) Math.floor((length + gap) / (dash + gap)), more = fewer + 1f;
        float wide = (length - fewer * dash) / (fewer - 1f), narrow = (length - more * dash) / (more - 1f);
        return narrow <= 0f || Math.abs(wide - gap) < Math.abs(narrow - gap) ? wide : narrow;
    }

    /** A round dot, in half-pixel columns. */
    private static void dot(List<CgTextDecorationRect> out, CgTextDecorationRect line, float x) {
        float t = line.thickness(), step = 0.5f;
        for (float at = 0f; at < t; at += step) {
            float to = Math.min(t, at + step), from = (at + to) - t;
            out.add(piece(line, x + at, x + to, line.y(), (float) Math.sqrt(Math.max(0f, t * t - from * from))));
        }
    }

    /** How far along one wave's curve its {@code x} is, which runs from 0 to 1: the curve's own x is {@code 1.5s(1-s) + s³}. */
    private static float alongWave(float x) {
        float low = 0f, high = 1f;
        for (int i = 0; i < 12; i++) {
            float s = (low + high) / 2f;
            if (1.5f * s * (1f - s) + s * s * s < x) low = s;
            else high = s;
        }
        return (low + high) / 2f;
    }

    private static CgTextDecorationRect piece(CgTextDecorationRect of, float x0, float x1, float y, float thickness) {
        return new CgTextDecorationRect(x0, x1, y, thickness, of.argbColor(), of.fontKey(), of.underText());
    }

    /**
     * Builds one baked decoration rectangle for {@code run}, per Blink's fallback formulas
     * (see {@link CgTextDecorationRect} javadoc). {@code fontSizePx} comes from the run's own
     * {@link CgFontKey#getTargetPx()} — the same face/size actually used to shape this run —
     * falling back to {@code fallbackMetrics}' ascender+descender when {@code fontKey} is
     * {@code null} (hand-built test fixtures without a resolved font).
     */
    private static CgTextDecorationRect buildDecorationSegment(CgShapedRun run, CgTextDecoration kind,
                                                               CgFontKey fontKey, CgFont font,
                                                               CgFontMetrics fallbackMetrics,
                                                               float x0, float x1, float baseline,
                                                               float asked, float underlineAt) {
        CgFontMetrics metrics = font != null ? font.getMetrics() : fallbackMetrics;
        float fontSizePx = fontKey != null ? fontKey.getTargetPx() : (metrics.getAscender() + metrics.getDescender());
        fontSizePx *= run.decorationScale();
        // Blink's TextDecorationInfo and DecorationLinePainter: auto is a tenth of the font size, a negative knob is
        // from-font, and a line is drawn whole pixels thick, at least one, its top on a pixel
        boolean fromFont = asked < 0f;
        float thickness = asked > 0f ? Math.round(asked) : fontSizePx / 10f;
        if (fromFont && kind == CgTextDecoration.STRIKETHROUGH && metrics.hasStrikeout()) {
            thickness = metrics.getStrikeoutThickness();
        } else if (fromFont && kind != CgTextDecoration.STRIKETHROUGH && metrics.hasUnderline()) {
            thickness = metrics.getUnderlineThickness();
        }
        thickness = Math.max(1f, (float) Math.floor(thickness));
        // y is the line's middle. A line-through's is two thirds of the way down the ascent, an overline grows up from
        // the text's top, and an underline with no offset keeps a gap below the baseline
        float y = switch (kind) {
            case STRIKETHROUGH -> baseline - metrics.getAscender() * run.decorationScale() / 3f;
            case OVERLINE -> baseline - metrics.getAscender() * run.decorationScale() - thickness / 2f;
            default -> baseline + thickness / 2f
                    + (Float.isNaN(underlineAt) ? Math.max(1f, (float) Math.ceil(thickness / 2f)) : underlineAt);
        };
        y = (float) Math.floor(y - thickness / 2f + 0.5f) + thickness / 2f;
        // THE DECORATION'S OWN COLOUR WHERE IT HAS ONE, and the glyphs' otherwise -- CSS's
        // `text-decoration-color: currentColor` default, in the one line that can express it. The rect
        // has carried its own colour since it was written; nothing upstream could ever say what it was.
        int argb = run.decorationArgb() != 0 ? run.decorationArgb() : run.argbColor();
        return new CgTextDecorationRect(x0, x1, y, thickness, argb, fontKey, kind != CgTextDecoration.STRIKETHROUGH);
    }

    /** Whether something in {@code line} can be taller than its fonts are: a box, or text with an extent of its own. */
    private static boolean boxed(List<CgShapedRun> line) {
        for (CgShapedRun run : line) {
            if (run.inlineBox() != null || run.extent() != null) return true;
        }
        return false;
    }

    private static CgFontMetrics strut(CgFontFamily family, CgParagraphKnobs knobs) {
        return knobs.strut() != null ? knobs.strut() : family.getLayoutMetrics();
    }

    private static CgFontMetrics wholePixels(CgFontMetrics metrics, float pixelsPerUnit) {
        return pixelsPerUnit > 0 ? metrics.wholePixels(pixelsPerUnit) : metrics;
    }

    /**
     * The max-over-metrics ({@link CgFontFamily#combineMetrics}) of every distinct resolved
     * font actually used by {@code line}'s runs, falling back to {@code fallbackMetrics} for
     * any run without a resolved font (and for an empty line).
     */
    private static CgFontMetrics computeLineMetrics(List<CgShapedRun> line, CgFontMetrics fallbackMetrics,
                                                  float lineHeightOverride, float pixelsPerUnit) {
        if (line.isEmpty()) {
            return fallbackMetrics;
        }
        List<CgFontMetrics> collected = new ArrayList<>(line.size() + 1);
        // THE STRUT, CSS 2.1 §10.8.1: every line holds the family's own metrics, glyph or not. Without it a line drawn
        // only in a fallback font (all emoji, from Twemoji) took that font's shorter ascent, and its baseline rose
        // until a letter of the family's own came back onto it.
        collected.add(fallbackMetrics);
        for (CgShapedRun run : line) {
            // One with an extent of its own is measured as that, below
            if (run.extent() != null) continue;
            CgFont font = run.resolvedFont();
            collected.add(font != null ? font.getMetrics() : fallbackMetrics);
        }
        CgFontMetrics fonts = wholePixels(CgFontFamily.combineMetrics(collected), pixelsPerUnit);
        if (!boxed(line)) return fonts;
        // CSS 2.1 §10.8.1: half the leading is above the text and half below, and a box is measured against both.
        // The ascent and descent kept here leave that half out, as a line of text alone has them
        float height = lineHeightOverride > 0 ? lineHeightOverride : fonts.getLineHeight();
        float half = fonts.halfLeading(height, pixelsPerUnit);
        // Below, where rounding the half above left the odd pixel
        float under = height - fonts.getAscender() - fonts.getDescender() - half;
        float ascent = fonts.getAscender(), descent = fonts.getDescender(), top = 0, bottom = 0;
        for (CgShapedRun run : line) {
            CgInlineBox box = run.inlineBox();
            if (box == null && run.extent() != null) {
                CgInlineExtent extent = run.extent();
                if (extent.usedFonts() && run.resolvedFont() != null) {
                    extent = extent.with(CgInlineExtent.of(run.resolvedFont().getMetrics(), 0f, pixelsPerUnit), 0f);
                }
                ascent = Math.max(ascent, extent.above() - run.baselineShift() - half);
                descent = Math.max(descent, extent.below() + run.baselineShift() - under);
                continue;
            }
            if (box == null) continue;
            if (box.edge() == CgInlineBox.Edge.TOP) top = Math.max(top, box.ascent() + box.descent());
            else if (box.edge() == CgInlineBox.Edge.BOTTOM) bottom = Math.max(bottom, box.ascent() + box.descent());
            else {
                ascent = Math.max(ascent, box.ascent() - run.baselineShift() - half);
                descent = Math.max(descent, box.descent() + run.baselineShift() - under);
            }
        }
        float held = Math.max(height, ascent + descent + half + under);
        // A box against an edge grows the line away from that edge
        if (top > held) {
            descent += top - held;
            held = top;
        }
        if (bottom > held) {
            ascent += bottom - held;
            held = bottom;
        }
        return new CgFontMetrics(ascent, descent, fonts.getLineGap(), held,
                fonts.getXHeight(), fonts.getCapHeight(), fonts.getUnderlineOffset(), fonts.getUnderlineThickness(),
                fonts.getStrikeoutOffset(), fonts.getStrikeoutThickness());
    }

    /**
     * The offsets a paragraph may break at, its end among them, once for the whole paragraph so per-line justifiable
     * tagging doesn't run {@link CgWebLineBreaks} per line.
     */
    static BitSet collectLineBreakBoundaries(String paragraphText) {
        BitSet boundaries = new BitSet(paragraphText.length() + 1);
        for (int at : CgWebLineBreaks.opportunities(paragraphText)) boundaries.set(at);
        if (!paragraphText.isEmpty()) boundaries.set(paragraphText.length());
        return boundaries;
    }

    /**
     * Tags each glyph in {@code line} as justifiable (Seam A — see {@link CgBakedGlyphs})
     * by mapping its HarfBuzz cluster id (a UTF-8 byte offset into its run's source
     * substring) back to a UTF-16 char offset in {@code paragraphText}, then checking
     * whether a UAX#14 boundary falls exactly there. The last flagged glyph on the line
     * is un-flagged per the seam's contract (no justification point at line end).
     */
    static boolean[] computeJustifiable(String paragraphText, BitSet lineBreakBoundaries,
                                         List<CgShapedRun> line) {
        int glyphCount = 0;
        for (CgShapedRun run : line) {
            glyphCount += run.glyphIds().length;
        }

        boolean[] result = new boolean[glyphCount];
        int index = 0;
        int lastJustifiableIndex = -1;
        for (CgShapedRun run : line) {
            int runStart = run.sourceStart();
            // A hyphen a break added stands for no text
            if (runStart == run.sourceEnd()) {
                index += run.glyphIds().length;
                continue;
            }
            int[] byteToChar = Utf8ClusterMapper.byteOffsetToCharOffset(
                    paragraphText.substring(runStart, run.sourceEnd()));
            for (int cluster : run.clusterIds()) {
                int absoluteCharOffset = runStart + byteToChar[cluster];
                if (lineBreakBoundaries.get(absoluteCharOffset)) {
                    result[index] = true;
                    lastJustifiableIndex = index;
                }
                index++;
            }
        }
        if (lastJustifiableIndex >= 0) {
            result[lastJustifiableIndex] = false;
        }
        return result;
    }
}
