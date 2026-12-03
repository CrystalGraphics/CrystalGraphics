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

    /** Discord's picker: its eight categories in order, every listed emoji in exactly one, tone variants in none. */
    @Test
    public void categoriesAreDiscordsPicker() {
        List<CgEmojiShortcodes.Category> categories = CgEmojiShortcodes.categories();
        assertEquals(List.of("people", "nature", "food", "activity", "travel", "objects", "symbols", "flags"),
                categories.stream().map(CgEmojiShortcodes.Category::name).toList());
        assertEquals("grinning", categories.get(0).emoji().get(0).name());
        assertEquals("by its main name", "sob", categories.get(0).emoji().stream()
                .filter(m -> m.emoji().equals(of(0x1F62D))).findFirst().orElseThrow().name());
        int total = categories.stream().mapToInt(c -> c.emoji().size()).sum();
        assertEquals("every emoji once", total, categories.stream().flatMap(c -> c.emoji().stream())
                .map(CgEmojiShortcodes.Match::emoji).distinct().count());
        assertEquals("all of Discord's 1,940", 1940, total);
        assertFalse("no skin-tone variant (headstone is fine)", categories.stream().flatMap(c -> c.emoji().stream())
                .anyMatch(m -> m.name().matches(".*_tone[1-5].*|skin-tone-[1-5]")));
    }

    private static List<String> names(String typed) {
        return CgEmojiShortcodes.matching(typed, 0).stream().map(CgEmojiShortcodes.Match::name).toList();
    }

    /** Discord's autocomplete, as it lists :preg and :so on an account that has used no emoji. */
    @Test
    public void matchesComeInDiscordsOrder() {
        assertEquals("alphabetical where they score alike", List.of("pregnant_man", "pregnant_person", "pregnant_woman"),
                names("preg"));

        List<String> so = names("so");
        assertEquals("a whole word and a start (sos), a whole word (flag_so), then starts, alphabetically",
                List.of("sos", "flag_so", "soap", "sob", "soccer", "socks"), so.subList(0, 6));
        assertTrue("found by another name, shown by its main one: " + so, so.contains("older_adult"));
        assertTrue("underscores ignored: glass_of_milk is milk", so.contains("milk"));
        assertTrue("found inside a name", so.indexOf("bison") > so.indexOf("sound"));
        assertFalse("no skin-tone variant, of one person or two", so.stream().anyMatch(name -> name.contains("tone")));
        assertEquals("each emoji once", so.size(),
                CgEmojiShortcodes.matching("so", 0).stream().map(CgEmojiShortcodes.Match::emoji).distinct().count());

        assertEquals("an exact name comes first", "v", names("v").get(0));
        assertEquals(3, CgEmojiShortcodes.matching("heart", 3).size());
        assertTrue(CgEmojiShortcodes.matching("", 0).isEmpty());
        assertTrue(CgEmojiShortcodes.matching("_", 0).isEmpty());
    }
}
