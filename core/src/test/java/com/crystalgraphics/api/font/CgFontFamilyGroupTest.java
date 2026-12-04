package com.crystalgraphics.api.font;

import static org.junit.Assert.assertNotSame;
import org.junit.After;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Unit tests for {@link CgFontFamilyGroup} — style-keyed family resolution with
 * fallback-to-regular. Uses a real loaded font (native FreeType/HarfBuzz) rather than a
 * mock, matching {@link CgFontKeyTest}'s established pattern for this test module.
 *
 * <p>Every {@link CgFont} created via {@link #familyOf} is tracked and disposed in
 * {@link #disposeCreatedFonts}, so native memory is released here rather than left to finalizers.</p>
 */
public class CgFontFamilyGroupTest {

    private final List<CgFont> createdFonts = new ArrayList<>();

    @After
    public void disposeCreatedFonts() {
        for (CgFont font : createdFonts) {
            font.dispose();
        }
        createdFonts.clear();
    }

    @Test
    public void aSizeIsMadeOnceUntilItsFontGoes() {
        CgFontFamily family = familyOf(CgFontStyle.REGULAR);
        CgFontFamily larger = family.atSize(40);
        assertSame(larger, family.atSize(40));
        assertNotSame(larger, family.atSize(41));
        larger.getPrimaryFont().dispose();
        assertNotSame(larger, family.atSize(40));
    }

    @Test
    public void testResolve_exactMatch_returnsThatStyle() {
        CgFontFamily regular = familyOf(CgFontStyle.REGULAR);
        CgFontFamily bold = familyOf(CgFontStyle.BOLD);
        CgFontFamilyGroup group = CgFontFamilyGroup.of(Map.of(
                CgFontStyle.REGULAR, regular,
                CgFontStyle.BOLD, bold));

        assertSame(regular, group.resolve(CgFontStyle.REGULAR));
        assertSame(bold, group.resolve(CgFontStyle.BOLD));
    }

    @Test
    public void testResolve_noExactMatch_fallsBackToRegular() {
        CgFontFamily regular = familyOf(CgFontStyle.REGULAR);
        CgFontFamilyGroup group = CgFontFamilyGroup.of(Map.of(CgFontStyle.REGULAR, regular));

        assertSame("ITALIC has no entry, should fall back to REGULAR",
                regular, group.resolve(CgFontStyle.ITALIC));
        assertSame("BOLD_ITALIC has no entry, should fall back to REGULAR",
                regular, group.resolve(CgFontStyle.BOLD_ITALIC));
    }

    @Test
    public void testOfRegular_resolvesEveryStyleToTheSameFamily() {
        CgFontFamily regular = familyOf(CgFontStyle.REGULAR);
        CgFontFamilyGroup group = CgFontFamilyGroup.ofRegular(regular);

        for (CgFontStyle style : CgFontStyle.values()) {
            assertSame(regular, group.resolve(style));
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void testConstructor_rejectsMapWithoutRegular() {
        CgFontFamily bold = familyOf(CgFontStyle.BOLD);
        CgFontFamilyGroup.of(Map.of(CgFontStyle.BOLD, bold));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testConstructor_rejectsNullMap() {
        CgFontFamilyGroup.of((Map<CgFontStyle, CgFontFamily>) null);
    }

    @Test
    public void testConstructor_copiesMapDefensively() {
        CgFontFamily regular = familyOf(CgFontStyle.REGULAR);
        Map<CgFontStyle, CgFontFamily> mutable = new HashMap<>();
        mutable.put(CgFontStyle.REGULAR, regular);
        CgFontFamilyGroup group = CgFontFamilyGroup.of(mutable);

        mutable.put(CgFontStyle.BOLD, familyOf(CgFontStyle.BOLD));

        assertSame("Later mutation of the caller's map must not affect the group",
                regular, group.resolve(CgFontStyle.BOLD));
    }

    /** A lazy group loads a style's face only when a span asks for it, and asks once either way. */
    @Test
    public void testLazy_buildsEachStyleOnceOnFirstResolve() {
        CgFontFamily regular = familyOf(CgFontStyle.REGULAR);
        CgFontFamily bold = familyOf(CgFontStyle.BOLD);
        Map<CgFontStyle, Integer> asked = new EnumMap<>(CgFontStyle.class);
        CgFontFamilyGroup group = CgFontFamilyGroup.lazy(regular, style -> {
            asked.merge(style, 1, Integer::sum);
            return style == CgFontStyle.BOLD ? bold : null;
        });

        assertTrue("nothing is built up front", asked.isEmpty());
        assertSame(bold, group.resolve(CgFontStyle.BOLD));
        assertSame(bold, group.resolve(CgFontStyle.BOLD));
        assertSame("no italic face: regular answers", regular, group.resolve(CgFontStyle.ITALIC));
        assertSame(regular, group.resolve(CgFontStyle.ITALIC));
        assertEquals(Integer.valueOf(1), asked.get(CgFontStyle.BOLD));
        assertEquals("a missing face is remembered too", Integer.valueOf(1), asked.get(CgFontStyle.ITALIC));
    }

    /** Declared faces are matched by CSS's rules, and a lazy one that loads nothing hands over to the next best. */
    @Test
    public void testFaces_matchByCssRulesAndSkipAFaceThatDoesNotLoad() {
        CgFontFamily light = familyOf(CgFontStyle.REGULAR);
        CgFontFamily bold = familyOf(CgFontStyle.BOLD);
        CgFontFamilyGroup group = CgFontFamilyGroup.of(List.of(
                CgFontFamilyGroup.Face.of(CgFontCapabilities.of(300, 0), light),
                CgFontFamilyGroup.Face.of(CgFontCapabilities.of(700, 0), bold),
                CgFontFamilyGroup.Face.lazy(CgFontCapabilities.of(400, 14), () -> null)));

        assertSame("400 looks up to 500, then lighter", light, group.resolve(400f, false, 0f).family());
        assertSame("600 looks heavier", bold, group.resolve(600f, false, 0f).family());
        assertSame("the italic face is absent, so the nearest weight answers", light,
                group.resolve(400f, true, 0f).family());
        assertTrue("italic on an upright face leans", group.resolve(400f, true, 0f).syntheticSkew() > 0f);
    }

    /** Blink's synthesis: bold only on a face lighter than 600, italic only on a face that cannot lean 14 degrees. */
    @Test
    public void testFaces_synthesiseOnlyWhatTheChosenFaceCannotDraw() {
        CgFontFamily regular = familyOf(CgFontStyle.REGULAR);
        CgFontFamilyGroup group = CgFontFamilyGroup.of(List.of(
                CgFontFamilyGroup.Face.of(CgFontCapabilities.of(400, 0), regular),
                CgFontFamilyGroup.Face.of(CgFontCapabilities.of(600, 0), familyOf(CgFontStyle.BOLD)),
                CgFontFamilyGroup.Face.of(CgFontCapabilities.of(400, 14), true, familyOf(CgFontStyle.ITALIC))));

        assertTrue(group.resolve(500f, false, 0f).syntheticSkew() == 0f);
        assertTrue("a 600 face is bold enough", !group.resolve(800f, false, 0f).syntheticBold());
        assertTrue("an italic face leans by itself", group.resolve(400f, true, 0f).syntheticSkew() == 0f);
        CgFontFamilyGroup.Resolved oblique = group.resolve(400f, false, 20f);
        assertSame("an oblique leans the upright face, not the italic design", regular, oblique.family());
        assertEquals("at exactly its angle", (float) Math.tan(Math.toRadians(20)), oblique.syntheticSkew(), 1e-6f);

        CgFontFamily italicOnly = familyOf(CgFontStyle.ITALIC);
        CgFontFamilyGroup onlyItalic = CgFontFamilyGroup.of(List.of(
                CgFontFamilyGroup.Face.of(CgFontCapabilities.of(400, 14), true, italicOnly)));
        assertSame("with nothing else, the italic design answers", italicOnly, onlyItalic.resolve(400f, false, 30f).family());

        CgFontFamily obliqueFace = familyOf(CgFontStyle.ITALIC);
        CgFontFamilyGroup declaredOblique = CgFontFamilyGroup.of(List.of(
                CgFontFamilyGroup.Face.of(CgFontCapabilities.of(400, 0), false, regular),
                CgFontFamilyGroup.Face.of(new CgFontCapabilities(400, 400, 10, 30), false, obliqueFace)));
        CgFontFamilyGroup.Resolved real = declaredOblique.resolve(400f, false, 20f);
        assertSame("a face declared oblique answers an oblique", obliqueFace, real.family());
        assertEquals(0f, real.syntheticSkew(), 0f);

        CgFontFamilyGroup lone = CgFontFamilyGroup.ofRegular(regular);
        assertTrue(lone.resolve(600f, false, 0f).syntheticBold());
        assertTrue(!lone.resolve(599f, false, 0f).syntheticBold());
    }

    // ---------------------------------------------------------------
    //  Helpers
    // ---------------------------------------------------------------

    private CgFontFamily familyOf(CgFontStyle style) {
        byte[] bytes = loadTestFontBytes();
        CgFont font = CgFont.load(bytes, "test-font-" + style, style, 16);
        createdFonts.add(font);
        return CgFontFamily.of(font);
    }

    private static byte[] loadTestFontBytes() {
        InputStream in = CgFontFamilyGroupTest.class.getResourceAsStream("/fonts/test-font.ttf");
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
