package com.crystalgraphics.text.unicode;

/**
 * Which way a character faces in a vertical line under CSS {@code text-orientation: mixed} (UAX #50): upright, as CJK
 * characters and emoji do, or turned on its side with the line, as Latin does. The same answer on every Java.
 *
 * <pre>{@code
 * for (int from = 0; from < text.length(); from = CgVerticalOrientation.runEnd(text, from)) {
 *     boolean upright = CgVerticalOrientation.upright(Character.codePointAt(text, from));
 *     // [from, runEnd) faces one way
 * }
 * }</pre>
 *
 * <p>A grapheme cluster faces as its first character does, so ask about that one and never a mark after it.</p>
 */
public final class CgVerticalOrientation {

    private static final CgUnicode CLASSES = new CgUnicode(CgVerticalData.CLASSES);

    private CgVerticalOrientation() {
    }

    /** True where a cluster starting with {@code codePoint} stands upright. */
    public static boolean upright(int codePoint) {
        return CLASSES.get(codePoint) != 0;
    }

    /** The end of the run of clusters from {@code from} that face the same way; the text's length at the end. */
    public static int runEnd(CharSequence text, int from) {
        int length = text.length();
        if (from >= length) return length;
        boolean upright = upright(Character.codePointAt(text, from));
        int at = CgGraphemes.next(text, from);
        while (at < length && upright(Character.codePointAt(text, at)) == upright) at = CgGraphemes.next(text, at);
        return at;
    }
}
