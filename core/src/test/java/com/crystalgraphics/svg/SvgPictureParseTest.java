package com.crystalgraphics.svg;

import com.crystalgraphics.svg.paint.SvgGradient;
import com.crystalgraphics.svg.parse.SvgReader;
import com.crystalgraphics.svg.style.SvgBasicStyleSource;

import com.crystalgraphics.svg.render.SvgHit;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** What a file reads as, and a sprite sheet's symbols. */
public class SvgPictureParseTest {

    private static final String SHEET = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 64 64\">"
            + "<defs><symbol id=\"dot\" viewBox=\"0 0 8 8\"><circle cx=\"4\" cy=\"4\" r=\"3\"/></symbol></defs>"
            + "<rect width=\"64\" height=\"64\" fill=\"currentColor\"/></svg>";

    @Test
    public void aStyleBlockAndAClassAreRead() {
        SvgPicture picture = SvgPicture.parse("<svg viewBox=\"0 0 16 16\"><style>.a{fill:red}</style>"
                + "<rect id=\"r\" class=\"a\" width=\"8\" height=\"8\"/></svg>");
        assertEquals(0xFFFF0000, picture.document().find("r").svgStyle().fill().argb());
    }

    @Test
    public void aGradientTakesWhatItDoesNotWriteFromTheOneItRefersTo() {
        SvgPicture picture = SvgPicture.parse("<svg><linearGradient id=\"a\" x1=\"25%\" spreadMethod=\"reflect\" "
                + "gradientTransform=\"rotate(45)\"/><linearGradient id=\"b\" href=\"#a\" gradientTransform=\"\"/>"
                + "<radialGradient id=\"c\" href=\"#a\"/></svg>");
        SvgGradient b = (SvgGradient) picture.document().find("b");
        assertEquals("rotate(45)", b.gradientTransform());
        assertEquals("reflect", b.spreadMethod());
        assertEquals(0.25f, b.coordinate("x1")[1], 0f);
        // A radial takes what both kinds have, and no linear coordinate
        SvgGradient c = (SvgGradient) picture.document().find("c");
        assertEquals("reflect", c.spreadMethod());
        assertEquals(0.5f, c.coordinate("cx")[1], 0f);
    }

    @Test
    public void textThatIsNotSvgIsNullNotAThrow() {
        assertNull(SvgPicture.parse("<html/>"));
        assertNull(SvgPicture.parse("<svg"));
    }

    @Test
    public void aMistakeIsLoggedWithItsFileAndLine() {
        List<String> said = new ArrayList<>();
        Handler ear = new Handler() {
            @Override
            public void publish(LogRecord record) {
                said.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger log = Logger.getLogger("crystalgraphics.svg");
        log.addHandler(ear);
        try {
            assertNull(SvgReader.parse("<svg>\n  <circle r=\"4\">\n</svg>", new SvgBasicStyleSource(), "mymod:gem.svg"));
        } finally {
            log.removeHandler(ear);
        }
        assertEquals(said.toString(), 1, said.size());
        assertTrue(said.get(0), said.get(0).startsWith("svg is not well formed: mymod:gem.svg: line 3: "));
    }

    @Test
    public void aSymbolDrawsAloneInItsOwnBox() {
        SvgPicture sheet = SvgPicture.parse(SHEET);
        assertTrue("the sheet's own picture is the rect", sheet.usesCurrentColor());
        SvgPicture dot = sheet.symbol("dot");
        assertEquals(8f, dot.width(), 0f);
        assertEquals(8f, dot.height(), 0f);
        assertFalse("the symbol draws", dot.isEmpty());
        // Its ink (1 to 7) inside its own box, so the bounds are the box
        assertEquals(0f, dot.minX(), 0f);
        assertEquals(8f, dot.maxX(), 0f);
    }

    @Test
    public void aMissingSymbolFailsByName() {
        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> SvgPicture.parse(SHEET).symbol("nope"));
        assertTrue(thrown.getMessage(), thrown.getMessage().contains("id=\"nope\""));
    }

    /** Only then does a brush clip it, so an icon that keeps to its paper costs nothing. */
    @Test
    public void aPictureKnowsWhetherItDrawsPastItsFrame() {
        String land = "<svg viewBox=\"0 0 100 100\"><view id=\"near\" viewBox=\"40 40 10 10\"/><rect x=\"2\" y=\"2\" width=\"96\" height=\"96\"%s/></svg>";
        SvgPicture whole = SvgPicture.parse(String.format(land, ""));
        assertFalse(whole.outgrows());
        assertTrue("a view shows a part of it", whole.symbol("near").outgrows());
        assertTrue("its line reaches past", SvgPicture.parse(String.format(land, " stroke=\"red\" stroke-width=\"6\"")).outgrows());
        assertFalse(SvgPicture.parse(SHEET).symbol("dot").outgrows());
    }

    @Test
    public void aCopiedSymbolIsHitAndMeasuredAsItIsDrawn() {
        SvgDocument svg = SvgPicture.parse("<svg viewBox=\"0 0 100 100\"><symbol id=\"half\" viewBox=\"0 0 40 40\">"
                + "<rect width=\"50%\" height=\"50%\"/></symbol><symbol id=\"gone\" style=\"display:none\">"
                + "<rect width=\"10\" height=\"10\"/></symbol><use id=\"a\" href=\"#half\" width=\"80\" height=\"80\"/>"
                + "<use id=\"b\" href=\"#gone\" x=\"90\" y=\"90\"/></svg>").document();
        assertArrayEquals(new float[] {0f, 0f, 40f, 40f}, SvgGeometry.bounds(svg.find("a"), 100f, 100f), 0.01f);
        assertEquals("a", SvgHit.shapeAt(svg, 39f, 39f).id());
        assertNull(SvgHit.shapeAt(svg, 41f, 41f));
        assertNull(SvgHit.shapeAt(svg, 95f, 95f));
    }
}
