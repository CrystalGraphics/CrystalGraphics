package com.crystalgraphics.text.layout;

import com.crystalgraphics.api.text.CgCjkRules;

import java.util.Arrays;
import java.util.BitSet;

/** The character classes {@link CgCjkRules} reads, after CSS Text 3 and UAX #14. */
final class CgCjk {

    private CgCjk() {
    }

    /** Small kana and the prolonged sound mark, UAX #14's CJ. */
    private static final String SMALL = "ぁぃぅぇぉっゃゅょゎゕゖ"
            + "ァィゥェォッャュョヮヵヶーｧｨｩｪ"
            + "ｫｬｭｮｯｰ";
    /** What {@code loose} also lets start a line: iteration marks, middle dots and leaders. */
    private static final String LOOSE = "々〻ゝゞヽヾ・：；‥…";
    private static final String STOPS = ",.、。，．﹐﹑﹒｡､";
    private static final String OPEN_FULL = "〈《「『【〔〖〘〚〝（［｛｟";
    private static final String CLOSE_FULL = "〉》」』】〕〗〙〛〞〟）］｝｠"
            + "、。，．";

    /** {@code boundaries}, offsets within {@code segment} to break before, as {@code rule} has them. */
    static int[] apply(String segment, int[] boundaries, CgCjkRules.LineBreak rule) {
        if (rule == CgCjkRules.LineBreak.AUTO || rule == CgCjkRules.LineBreak.ANYWHERE) return boundaries;
        BitSet at = new BitSet();
        for (int boundary : boundaries) at.set(boundary);
        for (int i = 1; i < segment.length(); i++) {
            char next = segment.charAt(i);
            if (SMALL.indexOf(next) >= 0) {
                // strict keeps them with what is before; the others let them start a line
                at.set(i, rule != CgCjkRules.LineBreak.STRICT && ideograph(segment.codePointBefore(i)));
            } else if (rule == CgCjkRules.LineBreak.LOOSE && LOOSE.indexOf(next) >= 0
                    && ideograph(segment.codePointBefore(i))) {
                at.set(i);
            }
        }
        return Arrays.stream(at.stream().toArray()).filter(i -> i < segment.length()).toArray();
    }

    static boolean ideograph(int c) {
        Character.UnicodeScript script = Character.UnicodeScript.of(c);
        return script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA;
    }

    /** Whether autospacing puts room between two characters side by side. */
    static boolean spaced(int a, int b, CgCjkRules rules) {
        int other = ideograph(a) ? b : ideograph(b) ? a : -1;
        if (other < 0 || ideograph(other) || fullwidth(other)) return false;
        return rules.autospaceNumeric() && Character.isDigit(other) || rules.autospaceAlpha() && Character.isLetter(other);
    }

    private static boolean fullwidth(int c) {
        return c >= 0xff00 && c <= 0xff60 || c >= 0x3000 && c <= 0x303f;
    }

    /** Whether the blank between two fullwidth punctuation marks is halved. */
    static boolean trims(int a, int b) {
        boolean first = CLOSE_FULL.indexOf(a) >= 0 || OPEN_FULL.indexOf(a) >= 0;
        boolean second = CLOSE_FULL.indexOf(b) >= 0 || OPEN_FULL.indexOf(b) >= 0;
        // A closing mark followed by any, or an opening one by another opening
        return first && second && !(OPEN_FULL.indexOf(a) >= 0 && CLOSE_FULL.indexOf(b) >= 0);
    }

    static boolean opensFullwidth(int c) {
        return OPEN_FULL.indexOf(c) >= 0;
    }

    static boolean stop(int c) {
        return STOPS.indexOf(c) >= 0;
    }

    static boolean opens(int c) {
        int type = Character.getType(c);
        return c == '"' || c == '\'' || type == Character.START_PUNCTUATION || type == Character.INITIAL_QUOTE_PUNCTUATION
                || type == Character.FINAL_QUOTE_PUNCTUATION;
    }

    static boolean closes(int c) {
        int type = Character.getType(c);
        return c == '"' || c == '\'' || type == Character.END_PUNCTUATION || type == Character.FINAL_QUOTE_PUNCTUATION
                || type == Character.INITIAL_QUOTE_PUNCTUATION;
    }
}
