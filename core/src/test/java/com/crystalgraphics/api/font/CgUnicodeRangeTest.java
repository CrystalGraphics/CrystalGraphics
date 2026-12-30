package com.crystalgraphics.api.font;

import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.text.font.CodePointCoverage;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

/** CSS's {@code unicode-range} faces: limited and deferred sources in a family. */
public class CgUnicodeRangeTest {

    private static CgFont plex, mplus, rounded;

    @BeforeClass
    public static void load() {
        plex = font("IBMPlexSans-Regular.ttf", "plex");
        mplus = font("MPLUS1p-Regular.ttf", "mplus");
        rounded = font("MPLUSRounded1c-Regular.ttf", "rounded");
    }

    @AfterClass
    public static void dispose() {
        plex.dispose();
        mplus.dispose();
        rounded.dispose();
    }

    private static CgFont font(String file, String name) {
        try (InputStream in = CgUnicodeRangeTest.class.getResourceAsStream("/fonts/" + file)) {
            return CgFont.load(in.readAllBytes(), "range:" + name, CgFontStyle.REGULAR, 24);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static CodePointCoverage range(int from, int to) {
        return new CodePointCoverage.Builder().add(from, to).build();
    }

    private static CgFontSource deferred(CodePointCoverage range, CgFont font, AtomicInteger asked) {
        return CgFontSource.deferred(range, "deferred", px -> {
            asked.incrementAndGet();
            return font.atSize(px);
        });
    }

    /** Which font draws each character of {@code text}. */
    private static List<String> faces(CgFontFamily family, String text) {
        List<String> out = new ArrayList<>();
        for (CgFont font : CgTextLayout.of(text, family).build().baked().fonts()) {
            out.add(font.getKey().getFontPath().substring("range:".length()));
        }
        return out;
    }

    @Test
    public void aDeferredFaceLoadsForItsRangeOnly() {
        AtomicInteger asked = new AtomicInteger();
        CgFontFamily family = CgFontFamily.ordered(List.of(
                deferred(range(0x3040, 0x30FF), mplus, asked),
                new CgFontSource(plex).limitedTo(range(0, 0xFF)),
                new CgFontSource(rounded)));
        assertEquals(List.of("plex", "plex"), faces(family, "ab"));
        assertEquals(0, asked.get());
        assertEquals(List.of("plex", "mplus", "rounded"), faces(family, "aか日"));
        assertEquals("asked once, then kept", 1, asked.get());
        assertSame("the primary draws a space", plex, family.getPrimaryFont());
    }

    @Test
    public void theFirstSourceHavingACharacterInItsRangeWins() {
        CgFontFamily family = CgFontFamily.ordered(List.of(
                new CgFontSource(mplus).limitedTo(range('B', 'B')),
                new CgFontSource(plex)));
        assertSame("a limited face before it still leaves the primary to the one with a space", plex,
                family.getPrimaryFont());
        assertEquals(List.of("plex", "mplus", "plex"), faces(family, "ABC"));
    }

    @Test
    public void aFaceWithNothingYetFallsThroughAndIsAskedAgain() {
        AtomicInteger asked = new AtomicInteger();
        CgFont[] landed = {null};
        CgFontFamily family = CgFontFamily.ordered(List.of(
                CgFontSource.deferred(range(0x3040, 0x30FF), "pending", px -> {
                    asked.incrementAndGet();
                    return landed[0];
                }),
                new CgFontSource(rounded)));
        assertEquals(List.of("rounded"), faces(family, "か"));
        landed[0] = mplus;
        assertEquals(List.of("mplus"), faces(family, "き"));
        assertEquals(2, asked.get());
    }

    @Test
    public void anotherSizeKeepsTheRangesAndTheOrder() {
        AtomicInteger asked = new AtomicInteger();
        CgFontFamily family = CgFontFamily.ordered(List.of(
                deferred(range(0x3040, 0x30FF), mplus, asked),
                new CgFontSource(plex).limitedTo(range(0, 0xFF)),
                new CgFontSource(rounded))).atSize(40);
        assertEquals(40, family.getTargetPx(), 0f);
        assertEquals(List.of("plex", "mplus", "rounded"), faces(family, "aか日"));
        assertEquals(40, CgTextLayout.of("か", family).build().baked().fonts()[0].getKey().getTargetPx(), 0f);
    }
}
