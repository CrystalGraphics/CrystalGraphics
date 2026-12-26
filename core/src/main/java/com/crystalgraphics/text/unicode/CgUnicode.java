package com.crystalgraphics.text.unicode;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * A byte for every code point, from a generated table's {@code (length, value)} pairs. Held as pages of 256, equal ones
 * once: a lookup is two array reads, and a table takes tens of kilobytes rather than a megabyte.
 */
final class CgUnicode {

    private static final int LIMIT = 0x110000, SHIFT = 8, PAGE = 1 << SHIFT;

    private final char[] pageOf = new char[LIMIT >> SHIFT];
    private final byte[] pages;

    CgUnicode(String[] pieces) {
        byte[] all = new byte[LIMIT];
        int at = 0, length = -1;
        for (String piece : pieces) {
            for (int i = 0; i < piece.length(); i++) {
                char c = piece.charAt(i);
                if (length < 0) {
                    length = c;
                } else {
                    Arrays.fill(all, at, at += length, (byte) c);
                    length = -1;
                }
            }
        }
        byte[] kept = new byte[LIMIT];
        int count = 0;
        Map<String, Integer> seen = new HashMap<>();
        char[] key = new char[PAGE];
        for (int page = 0; page < pageOf.length; page++) {
            for (int i = 0; i < PAGE; i++) key[i] = (char) all[(page << SHIFT) + i];
            Integer before = seen.putIfAbsent(new String(key), count);
            if (before == null) System.arraycopy(all, page << SHIFT, kept, count++ << SHIFT, PAGE);
            pageOf[page] = (char) (before == null ? count - 1 : before);
        }
        pages = Arrays.copyOf(kept, count << SHIFT);
    }

    byte get(int codePoint) {
        return pages[(pageOf[codePoint >> SHIFT] << SHIFT) | (codePoint & PAGE - 1)];
    }
}
