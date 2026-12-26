package com.crystalgraphics.text.layout;

import java.util.Arrays;

import com.crystalgraphics.text.unicode.CgLineBreaks;

/**
 * Where a web page wraps: {@link CgLineBreaks} (UAX #14) with Chrome's own answer between printable ASCII characters.
 * What layout goes by.
 *
 * <pre>{@code
 * CgWebLineBreaks.opportunities("run src/main?q=1");   // 4, 13: a path stays whole, and ? lets go
 * }</pre>
 *
 * <ul>
 *   <li>Chrome breaks after {@code -} and {@code ?} and before {@code ( < [ &#123;}, and not after {@code / ! |}.</li>
 *   <li>A path or address longer than its line is {@code overflow-wrap}'s to split.</li>
 * </ul>
 *
 * <p>The pair table is Chromium's, ported from {@code LineBreakData::FillAscii} (BSD-3-Clause, © The Chromium
 * Authors).</p>
 */
public final class CgWebLineBreaks {

    private static final char FIRST = '!', LAST = 0x7F;
    /** The longest text whose working array a thread keeps. */
    private static final int KEPT = 1 << 14;
    private static final ThreadLocal<int[]> SCRATCH = ThreadLocal.withInitial(() -> new int[256]);
    /** {@code TABLE[before][after]}: whether a line may break between the two. */
    private static final boolean[][] TABLE = new boolean[LAST + 1][LAST + 1];

    static {
        // Later lines override earlier ones, as Chrome's do
        any('(', true);
        any('<', true);
        any('[', true);
        any('{', true);
        set('-', '-', FIRST, LAST, true);
        set('?', '?', FIRST, LAST, true);
        set('-', '-', '$', '$', false);
        any('!', false);
        set('?', '?', '"', '"', false);
        set('?', '?', '\'', '\'', false);
        for (char after : "),./:;?]}".toCharArray()) any(after, false);
        for (char before : "$'(/<@[{".toCharArray()) all(before, before);
        all('0', '9');
        all('A', 'Z');
        all('^', '`');
        all('a', 'z');
        all(LAST, LAST);
    }

    private static void set(char from, char to, char afterFrom, char afterTo, boolean breaks) {
        for (char a = from; a <= to; a++) Arrays.fill(TABLE[a], afterFrom, afterTo + 1, breaks);
    }

    private static void any(char after, boolean breaks) {
        set(FIRST, LAST, after, after, breaks);
    }

    private static void all(char from, char to) {
        set(from, to, FIRST, LAST, false);
    }

    private CgWebLineBreaks() {
    }

    /** The offsets the text may break before, ascending, without 0 and its length. */
    public static int[] opportunities(CharSequence text) {
        int[] unicode = CgLineBreaks.opportunities(text);
        int[] result = scratch(text.length());
        int count = 0, next = 0;
        for (int at = 1; at < text.length(); at++) {
            boolean breaks = next < unicode.length && unicode[next] == at;
            if (breaks) next++;
            char before = text.charAt(at - 1), after = text.charAt(at);
            if (before == '-' && after >= '0' && after <= '9') {
                // A minus sign, unless a letter or digit is before it
                breaks = at >= 2 && asciiLetterOrDigit(text.charAt(at - 2));
            } else if (printable(before) && printable(after)) {
                breaks = TABLE[before][after];
            } else if (after == '’' && latin1(before) || before == '’' && latin1(after)) {
                breaks = false;
            }
            if (breaks) result[count++] = at;
        }
        return Arrays.copyOf(result, count);
    }

    private static int[] scratch(int length) {
        if (length > KEPT) return new int[length];
        int[] kept = SCRATCH.get();
        if (kept.length < length) SCRATCH.set(kept = new int[Integer.highestOneBit(length - 1) << 1]);
        return kept;
    }

    private static boolean printable(char c) {
        return c >= FIRST && c <= LAST;
    }

    /** A Latin-1 character that is no space, control or next-line. */
    private static boolean latin1(char c) {
        return c >= FIRST && c <= 0xFF && c != 0x85;
    }

    private static boolean asciiLetterOrDigit(char c) {
        return c >= '0' && c <= '9' || c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z';
    }
}
