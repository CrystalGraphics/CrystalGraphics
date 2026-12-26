package com.crystalgraphics.text.layout;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

/** Chrome's line breaks where they differ from Unicode's. */
public class CgWebLineBreaksTest {

    @Test
    public void everyAsciiPairAsChromesTable() throws IOException {
        StringBuilder wrong = new StringBuilder();
        char before = '!';
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                CgWebLineBreaksTest.class.getResourceAsStream("/chrome-line-breaks.txt"), StandardCharsets.UTF_8))) {
            for (String row; (row = in.readLine()) != null; ) {
                if (row.startsWith("#")) continue;
                for (int i = 0; i < row.length(); i++) {
                    char after = (char) ('!' + i);
                    boolean breaks = CgWebLineBreaks.opportunities("" + before + after).length > 0;
                    // A digit after a hyphen asks what is before the hyphen, which a pair has not
                    if (breaks != (row.charAt(i) == '1')) wrong.append(' ').append(before).append(after);
                }
                before++;
            }
        }
        assertEquals(0x80, before);
        assertEquals("", wrong.toString());
    }

    @Test
    public void aHyphenBeforeADigitIsAMinusSignUnlessALetterOrDigitIsBeforeIt() {
        assertArrayEquals(new int[] {5}, CgWebLineBreaks.opportunities("ABCD-1234"));
        assertArrayEquals(new int[] {2}, CgWebLineBreaks.opportunities("x -1234"));
    }

    @Test
    public void noLineBreaksBesideAnApostrophe() {
        assertArrayEquals(new int[0], CgWebLineBreaks.opportunities("it’s"));
    }

    @Test
    public void spacesAndTheRestStayUnicodes() {
        assertArrayEquals(new int[] {4, 10}, CgWebLineBreaks.opportunities("see src/a ok"));
        assertArrayEquals(new int[] {1, 2}, CgWebLineBreaks.opportunities("一二三"));
    }
}
