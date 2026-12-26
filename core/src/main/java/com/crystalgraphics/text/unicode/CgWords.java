package com.crystalgraphics.text.unicode;

import java.util.Arrays;

/**
 * Where words begin and end (UAX #29), as ICU divides them for a web page. The same answer on every Java.
 *
 * <pre>{@code
 * CgWords.boundaries("can't stop 3.14");   // 5, 6, 10, 11: can't| |stop| |3.14
 * }</pre>
 *
 * <ul>
 *   <li>A run of spaces and each punctuation mark are segments of their own: skipping them is the caller's.</li>
 *   <li>Chinese, Japanese and Thai words take a dictionary, which this has not: an ideograph is a segment.</li>
 * </ul>
 */
public final class CgWords {

    private static final int OTHER = 0, CR = 1, LF = 2, NEWLINE = 3, EXTEND = 4, ZWJ = 5, FORMAT = 6, REGIONAL = 7,
            KATAKANA = 8, HEBREW = 9, LETTER = 10, SINGLE_QUOTE = 11, DOUBLE_QUOTE = 12, MID_NUM_LET = 13,
            MID_LETTER = 14, MID_NUM = 15, NUMERIC = 16, EXTEND_NUM_LET = 17, SPACE = 18;
    private static final int PICTOGRAPHIC = 0x80;
    /** A unit's flags beside its class: characters rule WB4 ignores follow it, and the last of them is a joiner. */
    private static final int TRAILED = 0x100, JOINED = 0x200, CLASS = 0x7F;
    private static final CgUnicode CLASSES = new CgUnicode(CgWordData.CLASSES);

    private CgWords() {
    }

    /** Every offset between two segments, ascending: without 0 and the text's length. */
    public static int[] boundaries(CharSequence text) {
        int length = text.length();
        // The units rule WB4 leaves: a character with what it ignores
        int[] start = new int[length];
        int[] unit = new int[length];
        int count = 0;
        for (int i = 0; i < length; ) {
            int cp = Character.codePointAt(text, i);
            int of = CLASSES.get(cp) & 0xFF;
            int type = of & CLASS;
            if ((type == EXTEND || type == FORMAT || type == ZWJ) && count > 0 && !newline(unit[count - 1] & CLASS)) {
                // A pictograph that is itself ignored still joins after a joiner (WB3c)
                unit[count - 1] = unit[count - 1] & ~JOINED | TRAILED | (type == ZWJ ? JOINED : 0);
            } else {
                start[count] = i;
                unit[count++] = of | (type == ZWJ ? JOINED : 0);
            }
            i += Character.charCount(cp);
        }
        int[] result = new int[count];
        int found = 0, indicators = 0;
        for (int i = 1; i < count; i++) {
            indicators = (unit[i - 1] & CLASS) == REGIONAL ? indicators + 1 : 0;
            if (breaks(unit, count, i, indicators)) result[found++] = start[i];
        }
        return Arrays.copyOf(result, found);
    }

    /** Rules WB3 to WB999 between unit {@code i - 1} and unit {@code i}. */
    private static boolean breaks(int[] unit, int count, int i, int indicators) {
        int a = unit[i - 1] & CLASS, b = unit[i] & CLASS;
        if (a == CR && b == LF) return false;
        if (newline(a) || newline(b)) return true;
        if ((unit[i - 1] & JOINED) != 0 && (unit[i] & PICTOGRAPHIC) != 0) return false;
        if (a == SPACE && b == SPACE && (unit[i - 1] & TRAILED) == 0) return false;
        int before = i >= 2 ? unit[i - 2] & CLASS : OTHER;
        int after = i + 1 < count ? unit[i + 1] & CLASS : OTHER;
        if (letter(a) && letter(b)) return false;
        if (letter(a) && midLetter(b) && letter(after)) return false;
        if (letter(before) && midLetter(a) && letter(b)) return false;
        if (a == HEBREW && b == SINGLE_QUOTE) return false;
        if (a == HEBREW && b == DOUBLE_QUOTE && after == HEBREW) return false;
        if (before == HEBREW && a == DOUBLE_QUOTE && b == HEBREW) return false;
        if ((a == NUMERIC || letter(a)) && b == NUMERIC || a == NUMERIC && letter(b)) return false;
        if (before == NUMERIC && midNumber(a) && b == NUMERIC) return false;
        if (a == NUMERIC && midNumber(b) && after == NUMERIC) return false;
        if (a == KATAKANA && b == KATAKANA) return false;
        if (b == EXTEND_NUM_LET && (letter(a) || a == NUMERIC || a == KATAKANA || a == EXTEND_NUM_LET)) return false;
        if (a == EXTEND_NUM_LET && (letter(b) || b == NUMERIC || b == KATAKANA)) return false;
        return !(a == REGIONAL && b == REGIONAL && indicators % 2 == 1);
    }

    private static boolean newline(int type) {
        return type == CR || type == LF || type == NEWLINE;
    }

    private static boolean letter(int type) {
        return type == LETTER || type == HEBREW;
    }

    private static boolean midLetter(int type) {
        return type == MID_LETTER || type == MID_NUM_LET || type == SINGLE_QUOTE;
    }

    private static boolean midNumber(int type) {
        return type == MID_NUM || type == MID_NUM_LET || type == SINGLE_QUOTE;
    }
}
