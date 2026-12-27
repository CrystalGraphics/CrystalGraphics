package com.crystalgraphics.text.layout;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontFamilyGroup;
import com.crystalgraphics.api.font.CgFontMetrics;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.text.CgInlineBox;
import com.crystalgraphics.api.text.CgLineShape;
import com.crystalgraphics.api.text.CgShapedParagraph;
import com.crystalgraphics.api.text.CgShapedRun;
import com.crystalgraphics.api.text.CgStyleSpan;
import com.crystalgraphics.api.text.CgTextAlign;
import com.crystalgraphics.api.text.CgTextDirection;
import com.crystalgraphics.api.text.CgStyledText;
import com.crystalgraphics.api.text.CgTextLayout;
import org.junit.After;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Phase 9 tests: BiDi ∩ style-span splitting and real per-line metrics —
 * {@link CgTextLayoutEngine#shapeStyled(CgStyledText, CgFontFamilyGroup, com.crystalgraphics.api.text.CgParagraphKnobs)}
 * via {@link CgTextLayout.Request}.
 *
 * <p>Uses real loaded fonts (native FreeType/HarfBuzz), same pattern as
 * {@link com.crystalgraphics.api.font.CgFontFamilyGroupTest} — every created
 * {@link CgFont} is tracked and disposed in {@link #disposeCreatedFonts}.</p>
 */
public class CgTextLayoutEngineStyledTest {

    private final List<CgFont> createdFonts = new ArrayList<>();

    @After
    public void disposeCreatedFonts() {
        for (CgFont font : createdFonts) {
            font.dispose();
        }
        createdFonts.clear();
    }

    @Test
    public void aRightToLeftParagraphFillsItsLinesAndEndsOnTheRight() {
        CgFontFamilyGroup group = CgFontFamilyGroup.ofRegular(familyAt(CgFontStyle.REGULAR, 20));
        float box = CgTextLayout.of(CgStyledText.plain("TES TES TES TES"), group).build().totalWidth() + 30f;
        // The right-to-left mark stands after the words, as a run of its own
        CgTextLayout layout = CgTextLayout.of(CgStyledText.plain("\u200FTES TES TES TES TES TES"), group).maxWidth(box)
                .direction(CgTextDirection.RTL).align(CgTextAlign.JUSTIFY).build();
        float space = CgTextLayout.of(CgStyledText.plain(" "), group).build().totalWidth();
        // The line's own trailing space hangs, so its words reach both edges
        assertEquals(box + space, layout.lines().get(0).get(0).totalAdvance(), 0.5f);
        float[] pens = layout.baked().penX();
        float last = layout.lines().get(1).get(0).totalAdvance();
        assertEquals(box - last, pens[layout.baked().lineStart()[1]], 0.5f);
    }

    @Test
    public void aSpanOfItsOwnFamilyRaisesItsLine() {
        CgFontFamily regular = familyAt(CgFontStyle.REGULAR, 16), big = familyAt(CgFontStyle.REGULAR, 32);
        CgFontFamilyGroup group = CgFontFamilyGroup.ofRegular(regular);
        CgTextLayout layout = CgTextLayout.of(new CgStyledText("small BIG", List.of(CgStyleSpan.builder()
                .start(6).end(9).family(CgFontFamilyGroup.ofRegular(big)).build())), group).build();
        assertEquals(1, layout.lines().size());
        assertEquals(big.getLayoutMetrics().getLineHeight(), layout.baked().lineHeight()[0], 0.01f);
        assertTrue(layout.totalWidth() > CgTextLayout.of(CgStyledText.plain("small BIG"), group).build().totalWidth());
    }

    @Test
    public void wholePixelLinesRoundAscentDescentAndGap() {
        CgFontFamilyGroup group = CgFontFamilyGroup.ofRegular(familyAt(CgFontStyle.REGULAR, 17));
        CgFontMetrics font = group.resolve(CgFontStyle.REGULAR).getLayoutMetrics();
        CgTextLayout layout = CgTextLayout.of(CgStyledText.plain("two\nlines"), group).wholePixelLines(1f).build();
        float line = Math.round(font.getAscender()) + Math.round(font.getDescender()) + Math.round(font.getLineGap());
        assertEquals(line, layout.baked().lineHeight()[1], 0f);
        assertEquals(2 * line, layout.totalHeight(), 0f);
    }

    @Test
    public void anInlineBoxTakesRoomAndWrapsAsAWord() {
        CgFontFamilyGroup group = CgFontFamilyGroup.ofRegular(familyAt(CgFontStyle.REGULAR, 16));
        CgStyledText text = new CgStyledText("press \uFFFC now",
                List.of(CgStyleSpan.builder().start(6).end(7).box(new CgInlineBox(100f, 40f, 4f)).build()));
        CgTextLayout wide = CgTextLayout.of(text, group).build();
        float words = CgTextLayout.of(CgStyledText.plain("press  now"), group).build().totalWidth();
        assertEquals(1, wide.lines().size());
        assertEquals(words + 100f, wide.totalWidth(), 0.5f);
        // 40 above the baseline from the box, and the font's own descent below it
        assertEquals(40f + group.resolve(CgFontStyle.REGULAR).getLayoutMetrics().getDescender(), wide.baked().lineHeight()[0], 0.01f);
        // Too narrow for both: the box moves down, and only its line is tall
        CgTextLayout narrow = CgTextLayout.of(text, group).maxWidth(120f).build();
        assertTrue(narrow.lines().size() >= 2);
        assertTrue(narrow.baked().lineHeight()[0] < 30f);
    }

    @Test
    public void aBoxReachesOverTheTextBesideItAndNoFurtherThanItsLine() {
        CgFontFamilyGroup group = CgFontFamilyGroup.ofRegular(familyAt(CgFontStyle.REGULAR, 16));
        CgInlineBox box = new CgInlineBox(100f, 12f, 4f).overhanging(3f, 3f);
        assertEquals(boxed(group, "ab \uFFFC cd", 3, new CgInlineBox(100f, 12f, 4f)) - 6f,
                boxed(group, "ab \uFFFC cd", 3, box), 0.01f);
        // Nothing before it on its line, so it reaches over what is after it alone
        assertEquals(boxed(group, "\uFFFC cd", 0, new CgInlineBox(100f, 12f, 4f)) - 3f,
                boxed(group, "\uFFFC cd", 0, box), 0.01f);
    }

    private static float boxed(CgFontFamilyGroup group, String text, int at, CgInlineBox box) {
        return CgTextLayout.of(new CgStyledText(text, List.of(CgStyleSpan.builder().start(at).end(at + 1).box(box).build())),
                group).build().totalWidth();
    }

    @Test
    public void aPieceFittingOnlyByItsHangingSpaceStaysOnItsLine() {
        CgFontFamilyGroup group = CgFontFamilyGroup.ofRegular(familyAt(CgFontStyle.REGULAR, 16));
        CgStyledText text = new CgStyledText("one two three four",
                List.of(CgStyleSpan.builder().start(0).end(3).weight(CgStyleSpan.BOLD_WEIGHT).build()));
        // As wide as "one two three" and no wider: the space after "three" hangs
        float width = CgTextLayout.of(new CgStyledText("one two three", text.spans()), group).build().totalWidth();
        CgTextLayout layout = CgTextLayout.of(text, group).maxWidth(width + 0.5f).build();
        assertEquals(2, layout.lines().size());
        int reached = 0;
        for (CgShapedRun run : layout.lines().get(0)) reached = Math.max(reached, run.sourceEnd());
        assertEquals("one two three ".length(), reached);
    }

    @Test
    public void aSpansEdgeInsideAWordIsNoPlaceToBreak() {
        CgFontFamilyGroup group = CgFontFamilyGroup.ofRegular(familyAt(CgFontStyle.REGULAR, 16));
        float width = CgTextLayout.of(CgStyledText.plain("aaaa bbbb"), group).build().totalWidth();
        for (int edge : new int[] { 7, 9 }) {
            CgStyledText text = new CgStyledText("aaaa bbbbcccc", List.of(CgStyleSpan.builder().start(edge).end(13).build()));
            CgTextLayout layout = CgTextLayout.of(text, group).maxWidth(width + 1f).build();
            assertEquals(2, layout.lines().size());
            assertEquals(5, layout.lines().get(1).get(0).sourceStart());
        }
    }

    @Test
    public void linesFlowRoundWhatTheShapeTakes() {
        CgFontFamilyGroup group = CgFontFamilyGroup.ofRegular(familyAt(CgFontStyle.REGULAR, 16));
        CgShapedParagraph paragraph = CgTextLayout.of(CgStyledText.plain("one two three four five six seven eight nine ten"),
                group).shape();
        CgTextLayout plain = paragraph.layout(200f, 0f);
        float line = plain.baked().lineHeight()[0];
        CgTextLayout round = paragraph.layout(200f, 0f,
                new CgLineShape(List.of(new CgLineShape.Cut(0f, line, 100f, false))));
        assertTrue(round.lines().get(0).get(0).sourceEnd() < plain.lines().get(0).get(0).sourceEnd());
        // The first line starts past the cut; the second has the whole width
        assertTrue(round.baked().penX()[0] >= 100f);
        float second = Float.MAX_VALUE;
        for (int g = 0; g < round.baked().glyphCount(); g++) {
            if (round.baked().penY()[g] > round.baked().penY()[0]) second = Math.min(second, round.baked().penX()[g]);
        }
        assertEquals(0f, second, 1f);
    }

    @Test
    public void roomAtASpansEndsWidensTheText() {
        CgFontFamilyGroup group = CgFontFamilyGroup.ofRegular(familyAt(CgFontStyle.REGULAR, 16));
        float plain = CgTextLayout.of(CgStyledText.plain("a padded word"), group).build().totalWidth();
        CgTextLayout padded = CgTextLayout.of(new CgStyledText("a padded word", List.of(
                CgStyleSpan.builder().start(2).end(8).startSpace(10f).endSpace(6f).build())), group).build();
        assertEquals(plain + 16f, padded.totalWidth(), 0.5f);
    }

    @Test
    public void testMixedBoldRegular_lineHeightIsMaxOfBothFaces() {
        // Same font file loaded at two different pixel sizes so "bold" genuinely has
        // taller real metrics than "regular" — exercises the max-over-metrics reduction
        // without needing two distinct font files.
        CgFontFamily regular = familyAt(CgFontStyle.REGULAR, 16);
        CgFontFamily bold = familyAt(CgFontStyle.BOLD, 32);
        CgFontFamilyGroup group = CgFontFamilyGroup.of(Map.of(
                CgFontStyle.REGULAR, regular,
                CgFontStyle.BOLD, bold));

        CgStyledText text = new CgStyledText("plain BOLD", List.of(
                CgStyleSpan.builder().start(6).end(10).weight(CgStyleSpan.BOLD_WEIGHT).build()));

        CgTextLayout layout = CgTextLayout.of(text, group).build();

        assertEquals(1, layout.lines().size());
        float expected = CgFontFamily.combineMetrics(
                List.of(regular.getLayoutMetrics(), bold.getLayoutMetrics())).getLineHeight();
        assertEquals(expected, layout.baked().lineHeight()[0], 0.01f);
        assertTrue("Mixed-line height should exceed the regular-only face's own height",
                layout.baked().lineHeight()[0] > regular.getLayoutMetrics().getLineHeight() + 0.01f);
    }

    @Test
    public void testPlainOnlyLine_lineHeightMatchesRegularFace() {
        CgFontFamily regular = familyAt(CgFontStyle.REGULAR, 16);
        CgFontFamily bold = familyAt(CgFontStyle.BOLD, 32);
        CgFontFamilyGroup group = CgFontFamilyGroup.of(Map.of(
                CgFontStyle.REGULAR, regular,
                CgFontStyle.BOLD, bold));

        CgStyledText text = CgStyledText.plain("no styling here");
        CgTextLayout layout = CgTextLayout.of(text, group).build();

        assertEquals(regular.getLayoutMetrics().getLineHeight(), layout.baked().lineHeight()[0], 0.01f);
    }

    @Test
    public void testBoldSpan_resolvesAgainstBoldFamily() {
        CgFontFamily regular = familyAt(CgFontStyle.REGULAR, 16);
        CgFontFamily bold = familyAt(CgFontStyle.BOLD, 16);
        CgFontFamilyGroup group = CgFontFamilyGroup.of(Map.of(
                CgFontStyle.REGULAR, regular,
                CgFontStyle.BOLD, bold));

        CgStyledText text = new CgStyledText("ab", List.of(
                CgStyleSpan.builder().start(1).end(2).weight(CgStyleSpan.BOLD_WEIGHT).build()));

        CgTextLayout layout = CgTextLayout.of(text, group).build();
        List<CgShapedRun> runs = layout.lines().get(0);

        assertEquals(2, runs.size());
        assertEquals("'a' should resolve against the regular family",
                regular.getPrimarySource().getKey(), runs.get(0).fontKey());
        assertEquals("'b' should resolve against the bold family",
                bold.getPrimarySource().getKey(), runs.get(1).fontKey());
        assertTrue(runs.get(1).decorations() != null); // rich fields present, not null
    }

    @Test
    public void testBoldSpan_carriesRichFieldsOntoShapedRun() {
        CgFontFamily regular = familyAt(CgFontStyle.REGULAR, 16);
        CgFontFamilyGroup group = CgFontFamilyGroup.ofRegular(regular);

        CgStyledText text = new CgStyledText("ab", List.of(
                CgStyleSpan.builder().start(1).end(2).weight(CgStyleSpan.BOLD_WEIGHT).argbColor(0xFFFF0000).build()));

        CgTextLayout layout = CgTextLayout.of(text, group).build();
        List<CgShapedRun> runs = layout.lines().get(0);

        assertEquals(0, runs.get(0).argbColor());
        assertEquals(0xFFFF0000, runs.get(1).argbColor());
    }

    @Test
    public void testBoldSpan_colorReachesBakedGlyphs() {
        // Phase 11: the color must also survive the bake step, one entry per glyph.
        CgFontFamily regular = familyAt(CgFontStyle.REGULAR, 16);
        CgFontFamilyGroup group = CgFontFamilyGroup.ofRegular(regular);

        CgStyledText text = new CgStyledText("ab", List.of(
                CgStyleSpan.builder().start(1).end(2).weight(CgStyleSpan.BOLD_WEIGHT).argbColor(0xFFFF0000).build()));

        CgTextLayout layout = CgTextLayout.of(text, group).build();
        int[] bakedColors = layout.baked().argbColor();

        assertEquals(2, bakedColors.length);
        assertEquals("'a' has no span override, should inherit (0)", 0, bakedColors[0]);
        assertEquals("'b' should carry its span's override color", 0xFFFF0000, bakedColors[1]);
    }

    @Test
    public void testBoldSpanContainingRtlSubrun_resolvesRtlRunAgainstBoldFamily() {
        CgFontFamily regular = familyAt(CgFontStyle.REGULAR, 16);
        CgFontFamily bold = familyAt(CgFontStyle.BOLD, 16);
        CgFontFamilyGroup group = CgFontFamilyGroup.of(Map.of(
                CgFontStyle.REGULAR, regular,
                CgFontStyle.BOLD, bold));

        // "a " (regular, LTR) + bold span covering "b" + an Arabic (RTL) word + "c"
        String rtlWord = "مرحبا";
        String fullText = "a b" + rtlWord + "c";
        CgStyledText text = new CgStyledText(fullText, List.of(
                CgStyleSpan.builder().start(2).end(fullText.length()).weight(CgStyleSpan.BOLD_WEIGHT).build()));

        CgTextLayout layout = CgTextLayout.of(text, group).build();
        List<CgShapedRun> runs = layout.lines().get(0);

        boolean foundRegularLtr = false;
        boolean foundBoldRtl = false;
        for (CgShapedRun run : runs) {
            if (!run.rtl() && run.fontKey().equals(regular.getPrimarySource().getKey())) {
                foundRegularLtr = true;
            }
            if (run.rtl()) {
                assertEquals("RTL sub-run inside the bold span should resolve to the bold family",
                        bold.getPrimarySource().getKey(), run.fontKey());
                foundBoldRtl = true;
            }
        }
        assertTrue("Should have an unstyled regular-family LTR run before the bold span", foundRegularLtr);
        assertTrue("Should have found the bold-resolved RTL run", foundBoldRtl);
    }

    // ---------------------------------------------------------------
    //  Phase 10: reshaper resolves against the run's own face, not always regular
    // ---------------------------------------------------------------

    @Test
    public void testForcedWrapInsideBoldRun_reshapesAgainstBoldFace_notRegular() {
        // Before phase 10, this threw IllegalArgumentException("Font key is not part of
        // this family") — the reshaper was always built against the regular family, which
        // doesn't contain the bold font's key at all.
        CgFontFamily regular = familyAt(CgFontStyle.REGULAR, 16);
        CgFontFamily bold = familyAt(CgFontStyle.BOLD, 64); // much larger so wrap is forced
        CgFontFamilyGroup group = CgFontFamilyGroup.of(Map.of(
                CgFontStyle.REGULAR, regular,
                CgFontStyle.BOLD, bold));

        // One long unbroken "word" (no spaces) — forces grapheme-level intra-run splitting.
        String longWord = "abcdefghijklmnopqrstuvwxyz";
        CgStyledText text = new CgStyledText(longWord, List.of(
                CgStyleSpan.builder().start(0).end(longWord.length()).weight(CgStyleSpan.BOLD_WEIGHT).build()));

        CgTextLayout layout = CgTextLayout.of(text, group).maxWidth(40.0f).build();

        assertTrue("Bold text at 64px should need more than one line at maxWidth=40",
                layout.lines().size() > 1);
        for (List<CgShapedRun> line : layout.lines()) {
            for (CgShapedRun run : line) {
                assertEquals("Every wrapped fragment of the bold run should still resolve "
                                + "to the bold family's font key",
                        bold.getPrimarySource().getKey(), run.fontKey());
            }
        }
    }

    // ---------------------------------------------------------------
    //  Helpers
    // ---------------------------------------------------------------

    private CgFontFamily familyAt(CgFontStyle style, int targetPx) {
        byte[] bytes = loadTestFontBytes();
        CgFont font = CgFont.load(bytes, "test-font-" + style + "-" + targetPx, style, targetPx);
        createdFonts.add(font);
        return CgFontFamily.of(font);
    }

    private static byte[] loadTestFontBytes() {
        InputStream in = CgTextLayoutEngineStyledTest.class
                .getResourceAsStream("/fonts/test-font.ttf");
        assertNotNull("test font resource must exist", in);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                bos.write(buffer, 0, read);
            }
            return bos.toByteArray();
        } catch (IOException e) {
            throw new AssertionError("Failed to read test font resource", e);
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }
}
