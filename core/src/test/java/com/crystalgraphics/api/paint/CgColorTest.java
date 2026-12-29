package com.crystalgraphics.api.paint;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com.crystalgraphics.serialization.CgPlainOps;

/** {@link CgColor} against published values: CSS Color 4's, Ottosson's OKLab pairs and WCAG 2's ratios. */
public class CgColorTest {

    @Test
    public void everyByteSurvivesDecodeAndEncode() {
        for (int v = 0; v < 256; v++) {
            int argb = 0xFF000000 | v << 16 | (255 - v) << 8 | v;
            assertEquals("byte " + v, argb, CgColor.argb(argb).toArgb());
        }
        assertEquals("linear 0.5 is sRGB 0xBC", 0xFFBCBCBC, new CgColor(0.5f, 0.5f, 0.5f, 1f).toArgb());
    }

    @Test
    public void byteOrdersAndHex() {
        assertEquals(CgColor.argb(0x80FF8800), CgColor.rgba(0xFF880080));
        assertEquals(0xFF880080, CgColor.argb(0x80FF8800).toRgba());
        assertEquals(0xFFFF8800, CgColor.hex("#f80").toArgb());
        assertEquals("alpha last, as CSS writes it", 0x80FF8800, CgColor.hex("ff880080").toArgb());
        assertEquals("#ff880080", CgColor.argb(0x80FF8800).toHex());
        assertEquals("#336699", CgColor.argb(0xFF336699).toHex());
        assertThrows(IllegalArgumentException.class, () -> CgColor.hex("#12"));
    }

    @Test
    public void hslAndHsvMatchCss() {
        // CSS Color 4: hsl(210 50% 40%) is #336699
        assertEquals(0xFF336699, CgColor.css("hsl(210 50% 40%)").toArgb());
        assertEquals(0xFF336699, CgColor.css("hsla(210, 50%, 40%, 1)").toArgb());
        assertEquals(0xFF00FF00, CgColor.hsl(120f, 1f, 0.5f, 1f).toArgb());
        assertEquals(0xFFFF0000, CgColor.hsv(0f, 1f, 1f, 1f).toArgb());
        assertArrayEquals(new float[]{210f, 0.5f, 0.4f, 1f}, CgColor.argb(0xFF336699).toHsl(), 0.002f);
        assertArrayEquals(new float[]{210f, 2f / 3f, 0.6f, 1f}, CgColor.argb(0xFF336699).toHsv(), 0.002f);
    }

    @Test
    public void packedFactoriesMatchTheRecords() {
        for (int h = -30; h <= 390; h += 15) {
            for (float s = 0f; s <= 1f; s += 0.25f) {
                for (float x = 0f; x <= 1f; x += 0.125f) {
                    String at = h + " " + s + " " + x;
                    assertEquals("hsv " + at, CgColor.hsv(h, s, x, 0.5f).toArgb(), CgColor.hsvArgb(h, s, x, 0.5f));
                    assertEquals("hsl " + at, CgColor.hsl(h, s, x, 0.5f).toArgb(), CgColor.hslArgb(h, s, x, 0.5f));
                    assertEquals("oklch " + at, CgColor.oklch(x, s * 0.3f, h, 1f).toArgb(), CgColor.oklchArgb(x, s * 0.3f, h, 1f));
                }
            }
        }
        assertEquals(CgColor.srgb(0.2f, 0.4f, 0.6f, 1f).toArgb(), CgColor.srgbArgb(0.2f, 0.4f, 0.6f, 1f));
        assertEquals(0x80FF8800, CgColor.hexArgb("ff880080"));
        assertEquals(0xFF336699, CgColor.cssArgb("hsl(210 50% 40%)"));
        assertEquals(0xFF663399, CgColor.cssArgb("RebeccaPurple"));
        assertEquals(CgColor.css("oklch(62.8% 0.2577 29.23)").toArgb(), CgColor.cssArgb("oklch(62.8% 0.2577 29.23)"));
        assertThrows(IllegalArgumentException.class, () -> CgColor.cssArgb("hsl(1)"));
    }

    @Test
    public void oklabMatchesOttosson() {
        // Ottosson's reference pairs, linear sRGB in
        assertArrayEquals(new float[]{1f, 0f, 0f, 1f}, CgColor.WHITE.toOklab(), 1e-4f);
        assertArrayEquals(new float[]{0.627955f, 0.224863f, 0.125846f, 1f}, new CgColor(1f, 0f, 0f, 1f).toOklab(), 1e-4f);
        assertArrayEquals(new float[]{0.866440f, -0.233888f, 0.179498f, 1f}, new CgColor(0f, 1f, 0f, 1f).toOklab(), 1e-4f);
        assertArrayEquals(new float[]{0.452014f, -0.032457f, -0.311528f, 1f}, new CgColor(0f, 0f, 1f, 1f).toOklab(), 1e-4f);
        CgColor back = CgColor.oklab(0.627955f, 0.224863f, 0.125846f, 1f);
        assertEquals(1f, back.r(), 1e-4f);
        assertEquals(0f, back.g(), 1e-4f);
        assertEquals(0f, back.b(), 1e-4f);
    }

    @Test
    public void oklchReadsCssAndKeepsHdr() {
        // CSS Color 4's red, oklch(62.8% 0.2577 29.23)
        int red = CgColor.css("oklch(62.8% 0.2577 29.23)").toArgb();
        assertEquals(0xFF, red >>> 16 & 0xFF);
        assertTrue(Integer.toHexString(red), (red >>> 8 & 0xFF) <= 1 && (red & 0xFF) <= 1);
        float[] lch = new CgColor(1f, 0f, 0f, 1f).toOklch();
        assertEquals(29.23f, lch[2], 0.05f);
        CgColor hot = CgColor.css("oklab(1.4 0 0)");
        assertTrue("lightness past white stays past it: " + hot, hot.isHdr());
        assertTrue(hot.toCss(), hot.toCss().startsWith("color(srgb-linear "));
    }

    @Test
    public void wcagContrast() {
        assertEquals(21.0, CgColor.WHITE.contrast(CgColor.BLACK), 1e-6);
        assertEquals(21.0, CgColor.BLACK.contrast(CgColor.WHITE), 1e-6);
        // The commonly cited pair: #767676 on white is the lightest grey to pass AA, at 4.54
        assertEquals(4.54, CgColor.argb(0xFF767676).contrast(CgColor.WHITE), 0.01);
        assertEquals(1.0, CgColor.argb(0xFF336699).contrast(CgColor.argb(0xFF336699)), 1e-9);
    }

    @Test
    public void mixing() {
        assertEquals("half the light", 0xFFBCBCBC, CgColor.BLACK.lerp(CgColor.WHITE, 0.5f).toArgb());
        assertEquals("half the encoded value", 0xFF808080, CgColor.BLACK.lerpSrgb(CgColor.WHITE, 0.5f).toArgb());
        CgColor a = CgColor.argb(0xFFFF0000), b = CgColor.argb(0xFF0000FF);
        assertEquals(a.toArgb(), a.lerpOklab(b, 0f).toArgb());
        assertEquals(b.toArgb(), a.lerpOklab(b, 1f).toArgb());
        CgColor half = new CgColor(0.6f, 0.4f, 0.2f, 0.5f);
        assertEquals(new CgColor(0.3f, 0.2f, 0.1f, 0.5f), half.premultiply());
        assertEquals(half, half.premultiply().unpremultiply());
        assertEquals(CgColor.TRANSPARENT, new CgColor(1f, 1f, 1f, 0f).unpremultiply());
        assertEquals(new CgColor(2f, 1f, 0.5f, 0.5f), new CgColor(1f, 0.5f, 0.25f, 0.5f).intensity(2f));
        assertEquals(new CgColor(1f, 0f, 1f, 1f), new CgColor(3f, -1f, 1f, 2f).clamp());
    }

    @Test
    public void codecReadsEveryFormAndWritesLosslessly() {
        CgPlainOps ops = CgPlainOps.INSTANCE;
        CgColor gold = CgColor.argb(0xFFFFC040);
        assertEquals(gold, CgColor.CODEC.decode(ops, 0xFFFFC040L));
        assertEquals(gold, CgColor.CODEC.decode(ops, "#ffc040"));
        assertEquals(gold, CgColor.CODEC.decode(ops, CgColor.CODEC.encode(ops, gold)));
        assertEquals("8-bit when exact", 0xFFFFC040L, ((Number) CgColor.CODEC.encode(ops, gold)).longValue());
        CgColor glow = new CgColor(4f, 0.25f, 0.1f, 1f);
        Object written = CgColor.CODEC.encode(ops, glow);
        assertTrue("HDR is written linear: " + written, written instanceof List<?>);
        assertEquals(glow, CgColor.CODEC.decode(ops, written));
        assertEquals(new CgColor(0.5f, 0.1f, 0f, 1f), CgColor.CODEC.decode(ops, List.of(0.5, 0.1, 0.0)));
    }

    @Test
    public void cssNamesAndRefusals() {
        assertEquals(0xFF663399, CgColor.css("RebeccaPurple").toArgb());
        assertEquals(CgColor.TRANSPARENT, CgColor.css("transparent"));
        assertThrows(IllegalArgumentException.class, () -> CgColor.css("currentColor"));
        assertThrows(IllegalArgumentException.class, () -> CgColor.css("hsl(10)"));
        assertEquals("the style sheet's parser reads it too", Integer.valueOf(0xFF336699), CgCssColors.parse("hsl(210 50% 40%)"));
    }

    private static void near(String css, int argb) {
        int got = CgColor.cssArgb(css);
        for (int shift = 0; shift < 32; shift += 8) {
            int d = Math.abs((got >>> shift & 0xFF) - (argb >>> shift & 0xFF));
            assertTrue(css + " is " + CgColor.toHex(got) + ", not " + CgColor.toHex(argb), d <= 1);
        }
    }

    @Test
    public void hwbLabAndLchMatchCss() {
        near("hwb(0 0% 0%)", 0xFFFF0000);
        near("hwb(120 0% 50% / 50%)", 0x80008000);
        near("hwb(0 60% 60%)", 0xFF808080);             // whiteness and blackness past 100%: a grey
        near("lab(29.2345% 39.3825 20.0664)", 0xFF7D2329); // CSS Color 4's own example
        near("lch(29.2345% 44.2 27)", 0xFF7D2329);
        near("lab(100 0 0)", 0xFFFFFFFF);
        near("hsl(none 0% 50%)", 0xFF808080);          // a missing channel is 0
    }

    @Test
    public void colorMixFollowsCss() {
        near("color-mix(in srgb, red, blue)", 0xFF800080);
        near("color-mix(in srgb, red 50%, transparent)", 0x80FF0000);   // premultiplied: red, half covered
        near("color-mix(in srgb, red 30%, blue 30%)", 0x99800080);      // shares under 100% thin the alpha
        near("color-mix(in hsl, red, blue)", 0xFFFF00FF);               // the shorter way round, through magenta
        near("color-mix(in hsl longer hue, red, blue)", 0xFF00FF00);    // the longer way, through green
        near("color-mix(in oklab, white 25%, black)", CgColor.oklab(0.25f, 0f, 0f, 1f).toArgb());
        near("color-mix(in hsl, hsl(none 100% 50%), hsl(120 100% 50%))", 0xFF00FF00);  // none takes the other's
        assertThrows(IllegalArgumentException.class, () -> CgColor.css("color-mix(in nope, red, blue)"));
        near("color-mix(red 100%, blue 0%)", 0xFFFF0000);
        near("color-mix(in srgb, red, lime, blue)", 0xFF555555);          // any number of colours
        near("color-mix(in srgb, red)", 0xFFFF0000);
    }

    @Test
    public void relativeColoursReadTheirOrigin() {
        near("rgb(from #d9a93f r g b / 50%)", 0x80D9A93F);
        near("hsl(from #ff0000 calc(h + 120) s l)", 0xFF00FF00);
        near("hsl(from gold h s calc(l * 0.5))", 0xFF806C00);
        near("oklch(from gold l c h)", 0xFFFFD700);
        near("rgb(from red b g r)", 0xFF0000FF);
        near("rgb(calc(infinity) 0 0)", 0xFFFF0000);
    }

    private static void linear(String css, double r, double g, double b) {
        CgColor c = CgColor.css(css);
        assertEquals(css + " r", r, c.r(), 5e-4);
        assertEquals(css + " g", g, c.g(), 5e-4);
        assertEquals(css + " b", b, c.b(), 5e-4);
    }

    @Test
    public void colorFunctionReadsEveryPredefinedSpace() {
        near("color(srgb 0.64 0.28 0.82)", 0xFFA347D1);
        near("COLOR(sRGB 100% 0% 50% / 25%)", 0x40FF0080);
        near("color(srgb none 1 0)", 0xFF00FF00);
        linear("color(srgb-linear 0.5 2 -0.25)", 0.5, 2, -0.25);             // past the gamut, kept
        // Each space's red, in linear sRGB
        linear("color(display-p3 1 0 0)", 1.2249, -0.0421, -0.0196);
        linear("color(a98-rgb 1 0 0)", 1.3984, 0, 0);
        linear("color(rec2020 1 0 0)", 1.6605, -0.1246, -0.0182);
        linear("color(prophoto-rgb 1 0 0)", 2.0342, -0.2288, -0.0086);
        // Each transfer curve, on a grey
        linear("color(a98-rgb 0.5 0.5 0.5)", 0.2178, 0.2178, 0.2178);
        linear("color(rec2020 0.5 0.5 0.5)", 0.1895, 0.1895, 0.1895);
        linear("color(prophoto-rgb 0.5 0.5 0.5)", 0.2872, 0.2872, 0.2872);
        linear("color(display-p3 0.5 0.5 0.5)", 0.2140, 0.2140, 0.2140);
        linear("color(xyz 0.95046 1 1.08906)", 1, 1, 1);
        linear("color(xyz-d65 0.95046 1 1.08906)", 1, 1, 1);
        linear("color(xyz-d50 0.96430 1 0.82510)", 1, 1, 1);
    }

    @Test
    public void relativeColorConvertsItsOriginIntoTheSpace() {
        for (String space : new String[] {"srgb", "srgb-linear", "display-p3", "a98-rgb", "prophoto-rgb", "rec2020"}) {
            near("color(from gold " + space + " r g b)", 0xFFFFD700);
        }
        for (String space : new String[] {"xyz", "xyz-d50", "xyz-d65"}) near("color(from gold " + space + " x y z)", 0xFFFFD700);
        near("color(from red srgb b g r / 50%)", 0x800000FF);
        near("color(from rgb(255 0 0) srgb calc(r * 0.5) g calc(b + 1))", 0xFF8000FF);
    }

    @Test
    public void colorMixInTheWideSpaces() {
        for (String space : new String[] {"display-p3", "a98-rgb", "prophoto-rgb", "rec2020"}) {
            near("color-mix(in " + space + ", gold, gold)", 0xFFFFD700);
        }
        linear("color-mix(in rec2020, white, black)", 0.1895, 0.1895, 0.1895);
        near("color-mix(in hsl, hsla(0, 100%, 50%, 0.5), hsla(0, 100%, 50%, 0.5))", 0x80FF0000);   // comma syntax
        linear("color-mix(in display-p3, color(display-p3 none 0 0), color(display-p3 1 0 0))", 1.2249, -0.0421, -0.0196);
    }

    @Test
    public void colorRefusesWhatCssDoes() {
        for (String bad : new String[] {"color()", "color(srgb 1 0)", "color(srgb, 1, 0, 0)", "color(nope 1 0 0)",
                "color(1 0 0)", "color(srgb 1 0 0 0.5)", "color(from red)", "color(from red srgb x y z)"}) {
            assertThrows(bad, IllegalArgumentException.class, () -> CgColor.css(bad));
            assertNull(bad, CgCssColors.parse(bad));
        }
    }

    @Test
    public void toCssReadsBackAsTheSameColour() {
        for (CgColor c : new CgColor[] {new CgColor(4f, 1.5f, 0.2f, 1f), new CgColor(1.0e-6f, -0.5f, 12345.678f, 0.33f),
                CgColor.argb(0x80336699)}) {
            assertEquals(c.toCss(), c, CgColor.css(c.toCss()));
        }
    }

    @Test
    public void theArgbReaderTakesEveryColourFunction() {
        for (String css : new String[] {"color(srgb 1 0 0)", "hwb(0 0% 0%)", "color-mix(in srgb, red, red)",
                "rgb(from red r g b)", "rgb(255 none 0)", "rgb(255 0 0)"}) {
            assertEquals(css, Integer.valueOf(0xFFFF0000), CgCssColors.parse(css));
        }
        assertNull(CgCssColors.parse("rgb(nonex 1 2)"));
        assertNull(CgCssColors.parse("url(a.png)"));
    }
}
