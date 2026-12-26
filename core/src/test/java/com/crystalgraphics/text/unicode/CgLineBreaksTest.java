package com.crystalgraphics.text.unicode;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;

/**
 * Where paths, calls and addresses wrap, written as the text a reader sees with {@code |} where a break may fall. The
 * standard's own cases are {@code :core:unicode}.
 */
public class CgLineBreaksTest {

    private static String marked(String text) {
        int[] breaks = CgLineBreaks.opportunities(text);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            if (Arrays.binarySearch(breaks, i) >= 0) out.append('|');
            out.append(text.charAt(i));
        }
        return out.toString();
    }

    @Test
    public void aPathBreaksAfterItsSlashes() {
        assertEquals("a/|b", marked("a/b"));
        assertEquals("src/|main/|java", marked("src/main/java"));
    }

    @Test
    public void aCallDoesNotBreakFromItsBracket() {
        assertEquals("tint(#000) |glow(0.1)", marked("tint(#000) glow(0.1)"));
    }

    @Test
    public void anInfixSeparatorDoesNotBreakFromWhatFollowsIt() {
        assertEquals("a.b", marked("a.b"));
        assertEquals("a:b", marked("a:b"));
        assertEquals("harness.scratch", marked("harness.scratch"));
    }

    @Test
    public void aSentenceBreaksAtItsSpaces() {
        assertEquals("It |ends. |Next |one", marked("It ends. Next one"));
    }

    @Test
    public void aLongPathAfterAName() {
        assertEquals("harness.scratch:src/|main/|java/|com/|example/|util/",
                marked("harness.scratch:src/main/java/com/example/util/"));
    }

    @Test
    public void aUrlBreaksAtItsSlashesAndNotAtItsScheme() {
        assertEquals("https://|example.com/|one/|two", marked("https://example.com/one/two"));
    }
}
