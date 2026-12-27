package com.crystalgraphics.text.unicode;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CgVerticalOrientationTest {

    @Test
    public void cjkAndEmojiStandUprightAndLatinTurns() {
        assertTrue(CgVerticalOrientation.upright('\u6f22'));     // a Han ideograph
        assertTrue(CgVerticalOrientation.upright(0x1F600));      // an emoji
        assertTrue(CgVerticalOrientation.upright('\u3002'));     // the ideographic full stop, Tu
        assertTrue(CgVerticalOrientation.upright('\u30fc'));     // the long-sound mark, Tr
        assertFalse(CgVerticalOrientation.upright('a'));
        assertFalse(CgVerticalOrientation.upright('\u05d0'));    // Hebrew alef
    }

    @Test
    public void aRunEndsWhereTheFacingChanges_andAMarkStaysWithItsLetter() {
        String text = "ab\u6f22\u3099c\u0301d";
        assertEquals(2, CgVerticalOrientation.runEnd(text, 0));
        assertEquals(4, CgVerticalOrientation.runEnd(text, 2));
        assertEquals(text.length(), CgVerticalOrientation.runEnd(text, 4));
    }
}
