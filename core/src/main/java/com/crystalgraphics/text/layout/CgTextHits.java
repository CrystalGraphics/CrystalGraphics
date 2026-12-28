package com.crystalgraphics.text.layout;

import com.crystalgraphics.api.text.CgBakedGlyphs;
import com.crystalgraphics.api.text.CgShapedRun;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.text.unicode.CgGraphemes;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * One line of a layout as its letters and where each is, for a caret, a press and a selection. A letter is a grapheme
 * cluster; x runs from where the line's first run starts, so add the line's own place; offsets are into the string the
 * layout was made of.
 *
 * <pre>{@code
 * CgTextHits line = CgTextHits.of(layout, index, text);
 * int caret = line.caretAt(x - lineLeft);                          // the offset a press puts the caret at
 * line.spans(from, to, (x0, x1) -> fill(lineLeft + x0, x1 - x0));  // what is selected of this line
 * }</pre>
 *
 * <ul>
 *   <li>A ligature's width is shared evenly among its letters.</li>
 *   <li>A truncated line's ellipsis and a wrapped word's hyphen are no letters of the text.</li>
 * </ul>
 */
public final class CgTextHits {

    /** An x range of a line. */
    public interface Spans {
        void span(float from, float to);
    }

    /** The letters from left to right as drawn: offsets, left edge, right edge, direction. */
    private final int[] starts, ends;
    private final float[] left, right;
    private final boolean[] rtl;
    private int size;
    private int first, last;
    private float width;

    private CgTextHits(int capacity) {
        starts = new int[capacity];
        ends = new int[capacity];
        left = new float[capacity];
        right = new float[capacity];
        rtl = new boolean[capacity];
    }

    public static CgTextHits of(CgTextLayout layout, int line, CharSequence text) {
        CgBakedGlyphs baked = layout.baked();
        int base = baked.lineTextStart()[line];
        List<CgShapedRun> runs = layout.lines().get(line);
        int capacity = 0;
        for (CgShapedRun run : runs) capacity += Math.max(1, run.sourceEnd() - run.sourceStart());
        CgTextHits out = new CgTextHits(capacity);
        out.first = out.last = Math.min(base, text.length());
        boolean any = false;
        float x = 0f;
        for (CgShapedRun run : runs) {
            float next = x + run.totalAdvance();
            int from = base + run.sourceStart(), to = base + run.sourceEnd();
            if (run.inlineBox() != null) to = Math.max(to, from + 1);
            if (!run.marker() && from < to && to <= text.length()) {
                if (!any || from < out.first) out.first = from;
                if (!any || to > out.last) out.last = to;
                any = true;
                if (run.glyphIds().length == 0) out.add(text, from, to, x, next, run.rtl());
                else out.add(text, run, from, to, x);
            }
            x = next;
        }
        out.width = x;
        return out;
    }

    /** A shaped run's clusters, each the glyphs that share a cluster id. */
    private void add(CharSequence text, CgShapedRun run, int from, int to, float x) {
        int[] ids = run.clusterIds(), chars = Utf8ClusterMapper.byteOffsetToCharOffset(text.subSequence(from, to).toString());
        float[] advances = run.advancesX();
        // where each cluster starts in the text, in order, so one's end is the next one's start
        int[] at = new int[ids.length];
        for (int i = 0; i < ids.length; i++) at[i] = from + chars[Math.min(ids[i], chars.length - 1)];
        int[] ordered = at.clone();
        Arrays.sort(ordered);
        for (int i = 0; i < ids.length; ) {
            float wide = 0f;
            int glyph = i;
            for (; glyph < ids.length && at[glyph] == at[i]; glyph++) wide += advances[glyph];
            int start = at[i], end = to;
            int found = Arrays.binarySearch(ordered, start);
            while (found < ordered.length && ordered[found] <= start) found++;
            if (found < ordered.length) end = ordered[found];
            if (start < end) add(text, start, end, x, x + wide, run.rtl());
            x += wide;
            i = glyph;
        }
    }

    /** {@code from} to {@code to} drawn between two edges, shared among its letters. */
    private void add(CharSequence text, int from, int to, float x0, float x1, boolean backwards) {
        List<Integer> cuts = new ArrayList<>(2);
        for (int i = from; i < to; i = Math.min(to, CgGraphemes.next(text, i))) cuts.add(i);
        float each = (x1 - x0) / cuts.size();
        for (int i = 0; i < cuts.size(); i++) {
            int letter = backwards ? cuts.size() - 1 - i : i;
            starts[size] = cuts.get(letter);
            ends[size] = letter + 1 < cuts.size() ? cuts.get(letter + 1) : to;
            left[size] = x0 + i * each;
            right[size] = x0 + (i + 1) * each;
            rtl[size++] = backwards;
        }
    }

    /** The first offset this line holds. */
    public int start() {
        return first;
    }

    /** One past the last. */
    public int end() {
        return last;
    }

    /** How far the line's runs reach. */
    public float width() {
        return width;
    }

    /** The caret offset nearest {@code x}: before a letter on its near half, after it on its far one. */
    public int caretAt(float x) {
        if (size == 0) return first;
        for (int i = 0; i < size; i++) {
            if (x < (left[i] + right[i]) / 2f) return rtl[i] ? ends[i] : starts[i];
        }
        return rtl[size - 1] ? starts[size - 1] : ends[size - 1];
    }

    /** The offset of the letter at {@code x}, or -1 where there is none. */
    public int letterAt(float x) {
        for (int i = 0; i < size; i++) {
            if (x >= left[i] && x < right[i]) return starts[i];
        }
        return -1;
    }

    /** Where the letters of {@code from} to {@code to} are, neighbouring ones joined. */
    public void spans(int from, int to, Spans out) {
        float open = 0f, close = 0f;
        boolean running = false;
        for (int i = 0; i < size; i++) {
            if (starts[i] >= from && starts[i] < to) {
                if (running && left[i] - close > 0.01f) {
                    out.span(open, close);
                    running = false;
                }
                if (!running) open = left[i];
                close = right[i];
                running = true;
            } else if (running) {
                out.span(open, close);
                running = false;
            }
        }
        if (running) out.span(open, close);
    }

    /** The left and right edges of the letter at {@code offset}, or null where this line has none. */
    public float[] edges(int offset) {
        for (int i = 0; i < size; i++) {
            if (offset >= starts[i] && offset < ends[i]) return new float[] {left[i], right[i]};
        }
        return null;
    }
}
