package com.crystalgraphics.text.unicode;

import java.util.Arrays;

/**
 * The Unicode Line Breaking Algorithm (UAX #14): where text may wrap. The same answer on every Java.
 *
 * <pre>{@code
 * for (int at : CgLineBreaks.opportunities("see src/main/java")) {
 *     // the text may break before the char at `at`: 4, 8, 13
 * }
 * }</pre>
 *
 * <ul>
 *   <li>A forced break ({@code \n}, {@code U+2028}) is among them: splitting paragraphs is the caller's.</li>
 *   <li>Thai, Lao, Khmer and Burmese have no breaks between words, which takes a dictionary (rule LB1).</li>
 *   <li>CSS {@code line-break} and {@code word-break} change the answer afterwards.</li>
 * </ul>
 */
public final class CgLineBreaks {

    private static final int BK = 0, CR = 1, LF = 2, NL = 3, SP = 4, ZW = 5, WJ = 6, GL = 7, CM = 8, ZWJ = 9, BA = 10,
            BB = 11, B2 = 12, HY = 13, HH = 14, CB = 15, CL = 16, CP = 17, EX = 18, IN = 19, NS = 20, OP = 21, QU = 22,
            IS = 23, NU = 24, PO = 25, PR = 26, SY = 27, AL = 28, EB = 29, EM = 30, H2 = 31, H3 = 32, HL = 33, ID = 34,
            JL = 35, JV = 36, JT = 37, RI = 38, AK = 39, AP = 40, AS = 41, VF = 42, VI = 43, QU_PI = 44, QU_PF = 45,
            DOTTED = 46, PICTOGRAPHIC_ID = 47,
            PICTOGRAPHIC_AL = 48;
    /** A unit's flags beside its class: East Asian width, and that its last character is a joiner. */
    private static final int WIDE = 0x80, JOINED = 0x100, CLASS = 0x7F;
    private static final CgUnicode CLASSES = new CgUnicode(CgLineData.CLASSES);

    /** Working arrays a thread keeps, so a call allocates its answer alone; longer text makes its own. */
    private static final int KEPT = 1 << 14;
    private static final ThreadLocal<int[][]> SCRATCH = ThreadLocal.withInitial(() -> new int[3][256]);

    private CgLineBreaks() {
    }

    /** The offsets the text may break before, ascending, without 0 and its length. */
    public static int[] opportunities(CharSequence text) {
        int length = text.length();
        // The units rules LB9 and LB10 leave: a character with the marks on it
        int[][] scratch = scratch(length);
        int[] start = scratch[0], unit = scratch[1], breaks = scratch[2];
        int count = 0;
        for (int i = 0; i < length; ) {
            int cp = Character.codePointAt(text, i);
            int of = CLASSES.get(cp) & 0xFF;
            int type = of & CLASS;
            if (type == CM || type == ZWJ) {
                int joined = type == ZWJ ? JOINED : 0;
                if (count > 0 && takesMarks(unit[count - 1] & CLASS)) {
                    unit[count - 1] = unit[count - 1] & ~JOINED | joined;
                } else {
                    start[count] = i;
                    unit[count++] = AL | joined;
                }
            } else {
                start[count] = i;
                unit[count++] = of;
            }
            i += Character.charCount(cp);
        }
        int found = 0;
        // What the rules look back for: the last unit that is no space, a number still running, indicators counted
        int beforeSpaces = 0, indicators = 0;
        boolean number = false;
        for (int i = 1; i < count; i++) {
            int previous = unit[i - 1] & CLASS;
            if (previous != SP) beforeSpaces = i - 1;
            indicators = previous == RI ? indicators + 1 : 0;
            number = previous == NU || number && (previous == SY || previous == IS);
            // NU (SY | IS)* (CL | CP), one unit further back
            boolean closedNumber = (previous == CL || previous == CP) && endsNumber(unit, i - 2);
            if (breaks(unit, count, i, beforeSpaces, number, closedNumber, indicators)) breaks[found++] = start[i];
        }
        return Arrays.copyOf(breaks, found);
    }

    private static int[][] scratch(int length) {
        if (length > KEPT) return new int[3][length];
        int[][] kept = SCRATCH.get();
        if (kept[0].length < length) {
            int size = Integer.highestOneBit(length - 1) << 1;
            for (int i = 0; i < kept.length; i++) kept[i] = new int[size];
        }
        return kept;
    }

    private static boolean takesMarks(int type) {
        return type != BK && type != CR && type != LF && type != NL && type != SP && type != ZW;
    }

    private static boolean endsNumber(int[] unit, int at) {
        while (at >= 0 && ((unit[at] & CLASS) == SY || (unit[at] & CLASS) == IS)) at--;
        return at >= 0 && (unit[at] & CLASS) == NU;
    }

    /** Rules LB4 to LB31 between unit {@code i - 1} and unit {@code i}. */
    private static boolean breaks(int[] unit, int count, int i, int beforeSpaces, boolean number, boolean closedNumber,
                                  int indicators) {
        int a = unit[i - 1] & CLASS, b = unit[i] & CLASS;
        if (a == BK) return true;
        if (a == CR && b == LF) return false;
        if (a == CR || a == LF || a == NL) return true;
        if (b == BK || b == CR || b == LF || b == NL || b == SP || b == ZW) return false;
        // What is before any spaces
        int s = unit[beforeSpaces] & CLASS;
        if (s == ZW) return true;
        if ((unit[i - 1] & JOINED) != 0) return false;
        if (a == WJ || b == WJ || a == GL) return false;
        if (b == GL && a != SP && a != HY && a != HH) return false;
        if (b == CL || b == CP || b == EX || b == SY) return false;
        if (s == OP) return false;
        if (s == QU_PI && (beforeSpaces == 0 || startsQuote(unit[beforeSpaces - 1] & CLASS))) return false;
        if (b == QU_PF && (i + 1 == count || endsQuote(unit[i + 1] & CLASS))) return false;
        if (a == SP && b == IS && i + 1 < count && (unit[i + 1] & CLASS) == NU) return true;
        if (b == IS) return false;
        if (b == NS && (s == CL || s == CP)) return false;
        if (b == B2 && s == B2) return false;
        if (a == SP) return true;
        boolean aQuote = quote(a), bQuote = quote(b);
        if (bQuote && b != QU_PI || aQuote && a != QU_PF) return false;
        boolean aWide = (unit[i - 1] & WIDE) != 0, bWide = (unit[i] & WIDE) != 0;
        if (bQuote && (!aWide || i + 1 == count || (unit[i + 1] & WIDE) == 0)) return false;
        if (aQuote && (!bWide || i == 1 || (unit[i - 2] & WIDE) == 0)) return false;
        if (a == CB || b == CB) return true;
        boolean aLetter = letter(a), bLetter = letter(b);
        if ((a == HY || a == HH) && bLetter && (i == 1 || startsWord(unit[i - 2] & CLASS))) return false;
        if (b == BA || b == HH || b == HY || b == NS || a == BB) return false;
        if ((a == HY || a == HH) && b != HL && i >= 2 && (unit[i - 2] & CLASS) == HL) return false;
        if (a == SY && b == HL) return false;
        if (b == IN) return false;
        if (aLetter && b == NU || a == NU && bLetter) return false;
        boolean aIdeograph = a == ID || a == PICTOGRAPHIC_ID, bIdeograph = b == ID || b == PICTOGRAPHIC_ID;
        if (a == PR && (bIdeograph || b == EB || b == EM) || (aIdeograph || a == EB || a == EM) && b == PO) return false;
        if ((a == PR || a == PO) && bLetter || aLetter && (b == PR || b == PO)) return false;
        if ((b == PO || b == PR) && (number || closedNumber)) return false;
        if ((a == PO || a == PR) && b == OP && i + 1 < count) {
            int next = unit[i + 1] & CLASS;
            if (next == NU || next == IS && i + 2 < count && (unit[i + 2] & CLASS) == NU) return false;
        }
        if (b == NU && (a == PO || a == PR || a == HY || a == IS || number)) return false;
        if (a == JL && (b == JL || b == JV || b == H2 || b == H3)) return false;
        if ((a == JV || a == H2) && (b == JV || b == JT)) return false;
        if ((a == JT || a == H3) && b == JT) return false;
        if (hangul(a) && b == PO || a == PR && hangul(b)) return false;
        if (aLetter && bLetter) return false;
        if (a == AP && syllable(b)) return false;
        if (syllable(a) && (b == VF || b == VI)) return false;
        if (a == VI && (b == AK || b == DOTTED) && i >= 2 && syllable(unit[i - 2] & CLASS)) return false;
        if (syllable(a) && syllable(b) && i + 1 < count && (unit[i + 1] & CLASS) == VF) return false;
        if (a == IS && bLetter) return false;
        if ((aLetter || a == NU) && b == OP && !bWide) return false;
        if (a == CP && !aWide && (bLetter || b == NU)) return false;
        if (a == RI && b == RI && indicators % 2 == 1) return false;
        return !((a == EB || a == PICTOGRAPHIC_ID || a == PICTOGRAPHIC_AL) && b == EM);
    }

    private static boolean letter(int type) {
        return type == AL || type == HL || type == DOTTED || type == PICTOGRAPHIC_AL;
    }

    private static boolean quote(int type) {
        return type == QU || type == QU_PI || type == QU_PF;
    }

    private static boolean hangul(int type) {
        return type == JL || type == JV || type == JT || type == H2 || type == H3;
    }

    private static boolean syllable(int type) {
        return type == AK || type == DOTTED || type == AS;
    }

    /** What an initial quotation mark opens after (LB15a). */
    private static boolean startsQuote(int type) {
        return type == BK || type == CR || type == LF || type == NL || type == OP || quote(type) || type == GL
                || type == SP || type == ZW;
    }

    /** What a final quotation mark closes before (LB15b). */
    private static boolean endsQuote(int type) {
        return type == SP || type == GL || type == WJ || type == CL || quote(type) || type == CP || type == EX
                || type == IS || type == SY || type == BK || type == CR || type == LF || type == NL || type == ZW;
    }

    /** What a hyphen starts a word after (LB20a). */
    private static boolean startsWord(int type) {
        return type == BK || type == CR || type == LF || type == NL || type == SP || type == ZW || type == CB || type == GL;
    }
}
