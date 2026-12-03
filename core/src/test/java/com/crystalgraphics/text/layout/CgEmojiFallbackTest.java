package com.crystalgraphics.text.layout;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.font.CgSystemFonts;
import com.crystalgraphics.api.text.CgBakedGlyphs;
import com.crystalgraphics.api.text.CgTextLayout;
import org.junit.After;
import org.junit.Test;

import java.io.InputStream;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;

/**
 * An emoji no font of a family has is drawn in the Twemoji this jar ships, before any installed font: the test's
 * "installed" fonts include a colour emoji font of their own, which must not be chosen.
 */
public class CgEmojiFallbackTest {

    private CgFont plex;

    @After
    public void dispose() {
        if (plex != null) plex.dispose();
    }

    private CgBakedGlyphs bake(String text) throws Exception {
        try (InputStream in = CgEmojiFallbackTest.class.getResourceAsStream("/fonts/IBMPlexSans-Regular.ttf")) {
            plex = CgFont.load(in.readAllBytes(), "/fonts/IBMPlexSans-Regular.ttf", CgFontStyle.REGULAR, 32);
        }
        CgSystemFonts installed = CgSystemFonts.of(List.of(Paths.get("src/test/resources/fonts")));
        CgFontFamily family = CgFontFamily.of(plex).withFallback(installed.fallback(Locale.ROOT));
        return CgTextLayout.of(text, family).build().baked();
    }

    @Test
    public void everyEmojiIsTwemojiInColour() throws Exception {
        // crying, a family joined by ZWJs, a victory hand asking for emoji presentation, a pregnant man
        CgBakedGlyphs baked = bake("a😭👨‍👩‍👧✌️🫃");
        assertTrue("the letter is Plex's", baked.fonts()[0] == plex || baked.fonts()[0].getKey().getFontPath().contains("Plex"));
        int colourLayers = 0;
        for (int i = 1; i < baked.glyphCount(); i++) {
            if (baked.colourLayer()[i] == 0) continue;
            colourLayers++;
            assertEquals(CgSystemFonts.EMOJI_FONT, baked.fonts()[i].getKey().getFontPath());
        }
        assertTrue("the emoji drew as colour layers", colourLayers > 4);
    }

    @Test
    public void aJoinedFamilyIsOneEmoji() throws Exception {
        float one = CgTextLayout.of("😭", familyOnly()).build().totalWidth();
        float family = CgTextLayout.of("👨‍👩‍👧", familyOnly()).build().totalWidth();
        assertEquals("the ZWJ sequence forms one glyph, one emoji wide", one, family, 0.01f);
    }

    /** A line of emoji alone sits on the family's baseline, as it does once a letter of the family joins it. */
    @Test
    public void aLineOfOnlyEmojiKeepsTheFamilysBaseline() throws Exception {
        CgFontFamily family = familyOnly();
        CgTextLayout alone = CgTextLayout.of("😭", family).build();
        CgTextLayout withLetter = CgTextLayout.of("😭s", family).build();
        assertEquals("the emoji's baseline", withLetter.baked().penY()[0], alone.baked().penY()[0], 0.01f);
        assertEquals("the line's height", withLetter.totalHeight(), alone.totalHeight(), 0.01f);
    }

    private CgFontFamily familyOnly() throws Exception {
        if (plex == null) {
            try (InputStream in = CgEmojiFallbackTest.class.getResourceAsStream("/fonts/IBMPlexSans-Regular.ttf")) {
                plex = CgFont.load(in.readAllBytes(), "/fonts/IBMPlexSans-Regular.ttf", CgFontStyle.REGULAR, 32);
            }
        }
        return CgFontFamily.of(plex).withFallback(CgSystemFonts.of(List.of(Paths.get("src/test/resources/fonts"))).fallback(Locale.ROOT));
    }
}
