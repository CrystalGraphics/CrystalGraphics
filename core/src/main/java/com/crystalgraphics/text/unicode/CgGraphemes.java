package com.crystalgraphics.text.unicode;

import java.util.Arrays;

/**
 * Where one character the reader sees begins and ends: a grapheme cluster (UAX #29), such as a letter and its accent,
 * a family emoji or a Hindi conjunct. The same answer on every Java.
 *
 * <pre>{@code
 * for (int i = 0; i < text.length(); i = CgGraphemes.next(text, i)) {
 *     // one cluster: [i, CgGraphemes.next(text, i))
 * }
 * int before = CgGraphemes.previous(text, caret);
 * }</pre>
 *
 * <p>Offsets are UTF-16 indices, as {@link String}'s are. {@link #next} takes the offset of a cluster's start.</p>
 */
public final class CgGraphemes {

    private static final int OTHER = 0, CR = 1, LF = 2, CONTROL = 3, EXTEND = 4, ZWJ = 5, REGIONAL = 6, PREPEND = 7,
            SPACING_MARK = 8, L = 9, V = 10, T = 11, LV = 12, LVT = 13;
    private static final int TYPE = 0x0F, PICTOGRAPHIC = 0x10, CONJUNCT = 0x60, CONSONANT = 0x20, JOINER = 0x40,
            LINKER = 0x60;
    private static final CgUnicode CLASSES = new CgUnicode(CgGraphemeData.CLASSES);

    private CgGraphemes() {
    }

    /** Every offset between two clusters, ascending: without 0 and the text's length. */
    public static int[] boundaries(CharSequence text) {
        int length = text.length();
        int[] result = new int[length];
        int count = 0;
        for (int at = next(text, 0); at < length; at = next(text, at)) result[count++] = at;
        return Arrays.copyOf(result, count);
    }

    /** The offset after the cluster that starts at {@code offset}; the text's length at the end. */
    public static int next(CharSequence text, int offset) {
        int length = text.length();
        if (offset >= length) return length;
        int cp = Character.codePointAt(text, offset);
        int a = CLASSES.get(cp);
        int at = offset + Character.charCount(cp);
        // What rules GB9c, GB11 and GB12 look back for, within this cluster
        boolean pictograph = (a & PICTOGRAPHIC) != 0, linked = (a & CONJUNCT) == LINKER;
        int indicators = (a & TYPE) == REGIONAL ? 1 : 0;
        while (at < length) {
            cp = Character.codePointAt(text, at);
            int b = CLASSES.get(cp);
            int ta = a & TYPE, tb = b & TYPE, conjunct = b & CONJUNCT;
            boolean joins;
            if (ta == CR && tb == LF) joins = true;
            else if (ta == CR || ta == LF || ta == CONTROL || tb == CR || tb == LF || tb == CONTROL) joins = false;
            else joins = ta == L && (tb == L || tb == V || tb == LV || tb == LVT)
                    || (ta == LV || ta == V) && (tb == V || tb == T)
                    || (ta == LVT || ta == T) && tb == T
                    || tb == EXTEND || tb == ZWJ || tb == SPACING_MARK || ta == PREPEND
                    || conjunct == CONSONANT && linked
                    || ta == ZWJ && pictograph && (b & PICTOGRAPHIC) != 0
                    || ta == REGIONAL && tb == REGIONAL && indicators % 2 == 1;
            if (!joins) break;
            if ((b & PICTOGRAPHIC) != 0) pictograph = true;
            else if (tb != EXTEND && tb != ZWJ) pictograph = false;
            linked = conjunct == LINKER || linked && conjunct == JOINER;
            if (tb == REGIONAL) indicators++;
            a = b;
            at += Character.charCount(cp);
        }
        return at;
    }

    /** The start of the cluster that ends at, or holds, the {@code char} before {@code offset}; 0 at the start. */
    public static int previous(CharSequence text, int offset) {
        if (offset <= 0) return 0;
        // Back to a boundary nothing earlier could undo, then forward
        int from = offset - Character.charCount(Character.codePointBefore(text, offset));
        while (from > 0 && !certain(Character.codePointBefore(text, from), Character.codePointAt(text, from))) {
            from -= Character.charCount(Character.codePointBefore(text, from));
        }
        for (int end = next(text, from); end < offset; end = next(text, from)) from = end;
        return from;
    }

    /** Whether there is a boundary between two characters whatever came before them. */
    private static boolean certain(int first, int second) {
        int a = CLASSES.get(first), b = CLASSES.get(second);
        if ((a & TYPE) == REGIONAL && (b & TYPE) == REGIONAL) return false;
        if ((a & TYPE) == ZWJ && (b & PICTOGRAPHIC) != 0) return false;
        if ((b & CONJUNCT) == CONSONANT && (a & CONJUNCT) != 0) return false;
        int ta = a & TYPE, tb = b & TYPE;
        if (ta == CR && tb == LF) return false;
        if (ta == CR || ta == LF || ta == CONTROL || tb == CR || tb == LF || tb == CONTROL) return true;
        return tb != EXTEND && tb != ZWJ && tb != SPACING_MARK && ta != PREPEND
                && !(ta == L && (tb == L || tb == V || tb == LV || tb == LVT))
                && !((ta == LV || ta == V) && (tb == V || tb == T))
                && !((ta == LVT || ta == T) && tb == T);
    }
}
