package com.crystalgraphics.text.layout;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontFamilyGroup;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.font.CgFontVariation;
import com.crystalgraphics.api.text.CgStyleSpan;
import com.crystalgraphics.api.text.CgStyledText;
import com.crystalgraphics.api.text.CgTextLayout;
import org.junit.After;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * A CSS weight and slant reach the face that can draw them, as Blink's font selection does: a variable face's
 * {@code wght} axis takes the weight, and whatever no face can draw is synthesised, a slant at its own angle.
 */
public class CgFontWeightAndSlantTest {

    private final List<CgFont> created = new ArrayList<>();

    @After
    public void dispose() {
        created.forEach(CgFont::dispose);
        created.clear();
    }

    @Test
    public void aStaticFaceSynthesisesWhatItLacks() {
        CgFontFamilyGroup group = CgFontFamilyGroup.ofRegular(family("/fonts/IBMPlexSans-Regular.ttf"));
        CgFontFamilyGroup.Resolved normal = group.resolve(400f, false, 0f);
        assertFalse(normal.syntheticBold());
        assertEquals(0f, normal.syntheticSkew(), 0f);
        assertFalse("below CSS's bold threshold", group.resolve(599f, false, 0f).syntheticBold());
        assertTrue(group.resolve(600f, false, 0f).syntheticBold());
        assertEquals("Chromium's fake italic", 0.25f, group.resolve(400f, true, 0f).syntheticSkew(), 0f);
        assertEquals("an oblique leans at its own angle", (float) Math.tan(Math.toRadians(30)),
                group.resolve(400f, false, 30f).syntheticSkew(), 1e-6f);
        assertEquals((float) Math.tan(Math.toRadians(-10)), group.resolve(400f, false, -10f).syntheticSkew(), 1e-6f);
    }

    @Test
    public void aVariableFaceTakesTheWeightOnItsAxis() {
        CgFontFamilyGroup group = CgFontFamilyGroup.ofRegular(family("/fonts/IBMPlexSans-Variable.ttf"));
        CgFontFamilyGroup.Resolved semibold = group.resolve(550.4f, false, 0f);
        assertEquals(List.of(new CgFontVariation("wght", 550f)), semibold.family().getPrimaryFont().getVariations());
        assertFalse("its axis reaches 700: nothing to fake", group.resolve(900f, false, 0f).syntheticBold());
        assertEquals("clamped to the axis", List.of(new CgFontVariation("wght", 700f)),
                group.resolve(900f, false, 0f).family().getPrimaryFont().getVariations());
        assertEquals("one instance per weight", semibold.family(), group.resolve(550f, false, 0f).family());

        float regular = width(group, 400f), bold = width(group, 700f);
        assertTrue("the bold instance shapes wider: " + bold + " against " + regular, bold > regular * 1.03f);
    }

    @Test
    public void anObliqueSpanBakesItsSkewOntoItsGlyphs() {
        CgFontFamilyGroup group = CgFontFamilyGroup.ofRegular(family("/fonts/IBMPlexSans-Regular.ttf"));
        CgStyledText text = new CgStyledText("Wolves", List.of(
                CgStyleSpan.builder().start(0).end(3).oblique(20f).build()));
        float[] skew = CgTextLayout.of(text, group).build().baked().syntheticSkew();
        assertEquals((float) Math.tan(Math.toRadians(20)), skew[0], 1e-6f);
        assertEquals("the unspanned rest stands up", 0f, skew[5], 0f);
    }

    private float width(CgFontFamilyGroup group, float weight) {
        CgStyledText text = new CgStyledText("Feed the wolves", List.of(
                CgStyleSpan.builder().start(0).end(15).weight(weight).build()));
        return CgTextLayout.of(text, group).build().totalWidth();
    }

    private CgFontFamily family(String resource) {
        try (InputStream in = CgFontWeightAndSlantTest.class.getResourceAsStream(resource)) {
            CgFont font = CgFont.load(in.readAllBytes(), resource, CgFontStyle.REGULAR, 32);
            created.add(font);
            return CgFontFamily.of(font);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
