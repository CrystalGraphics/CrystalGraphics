package com.crystalgraphics.api.font;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

/** Discord's emoji names, as its client spells them. */
public class CgEmojiShortcodesTest {

    private static String of(int... codePoints) {
        return new String(codePoints, 0, codePoints.length);
    }

    @Test
    public void discordsNamesGiveItsEmoji() {
        assertEquals(of(0x1F62D), CgEmojiShortcodes.emoji("sob"));
        assertEquals(of(0x1F602), CgEmojiShortcodes.emoji("joy"));
        assertEquals("Discord's :v: asks for the emoji presentation", of(0x270C, 0xFE0F), CgEmojiShortcodes.emoji("v"));
        assertEquals(of(0x1F494), CgEmojiShortcodes.emoji("broken_heart"));
        assertEquals(of(0x1FAC3), CgEmojiShortcodes.emoji("pregnant_man"));
        assertEquals("an alternative name", of(0x1F44D), CgEmojiShortcodes.emoji("+1"));
        assertEquals("a tone's own name", of(0x1F44D, 0x1F3FD), CgEmojiShortcodes.emoji("thumbsup_tone3"));
        assertEquals("the tone alone", of(0x1F3FD), CgEmojiShortcodes.emoji("skin-tone-3"));
        assertEquals("case is ignored", of(0x1F62D), CgEmojiShortcodes.emoji("SOB"));
        assertNull(CgEmojiShortcodes.emoji("not_an_emoji"));
    }

    @Test
    public void matchingListsEachEmojiOnceAndNoTones() {
        List<CgEmojiShortcodes.Match> so = CgEmojiShortcodes.matching("so", 50);
        int sob = -1;
        int soccer = -1;
        for (int i = 0; i < so.size(); i++) {
            CgEmojiShortcodes.Match match = so.get(i);
            assertTrue(match.name() + " starts with or contains so", match.name().contains("so"));
            assertFalse("no skin-tone variant: " + match.name(), match.name().contains("tone"));
            if (match.name().equals("sob")) sob = i;
            if (match.name().equals("soccer")) soccer = i;
        }
        assertTrue("sob is offered: " + so, sob >= 0);
        assertTrue("soccer is offered", soccer >= 0);
        assertEquals("each emoji once", so.size(), so.stream().map(CgEmojiShortcodes.Match::emoji).distinct().count());
        assertEquals("an exact name comes first", "v", CgEmojiShortcodes.matching("v", 5).get(0).name());
        assertEquals(3, CgEmojiShortcodes.matching("heart", 3).size());
        assertTrue(CgEmojiShortcodes.matching("", 5).isEmpty());
    }
}
