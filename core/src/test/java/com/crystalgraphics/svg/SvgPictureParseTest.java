package com.crystalgraphics.svg;

import com.crystalgraphics.svg.parse.SvgReader;
import com.crystalgraphics.svg.style.SvgBasicStyleSource;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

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
}
