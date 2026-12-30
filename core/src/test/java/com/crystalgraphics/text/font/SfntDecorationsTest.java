package com.crystalgraphics.text.font;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Paths;

import org.junit.Test;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontMetrics;
import com.crystalgraphics.api.font.CgFontStyle;

/** <b>A font's own underline and strikeout are read from its tables, and reach the metrics a layout positions by.</b> */
public class SfntDecorationsTest {

    @Test
    public void theFontsOwnLinesAreRead() throws Exception {
        byte[] data = Files.readAllBytes(Paths.get("src/test/resources/fonts/IBMPlexSans-Regular.ttf"));
        Sfnt.Decorations lines = Sfnt.decorations(data);
        assertTrue("an underline below the baseline: " + lines, lines.underlinePosition() < 0);
        assertTrue("with a thickness", lines.underlineThickness() > 0);
        assertTrue("a strikeout above it", lines.strikeoutPosition() > 0);
        assertTrue("with a size", lines.strikeoutSize() > 0);
    }

    @Test
    public void notAFontIsNoLines() {
        assertEquals(Sfnt.Decorations.NONE, Sfnt.decorations(new byte[] {1, 2, 3}));
        assertEquals(Sfnt.Decorations.NONE, Sfnt.decorations(null));
    }

    @Test
    public void theMetricsCarryThemInPixels() throws Exception {
        CgFont font = CgFont.load(Files.readAllBytes(Paths.get("src/test/resources/fonts/IBMPlexSans-Regular.ttf")),
                "IBMPlexSans-Regular.ttf", CgFontStyle.REGULAR, 40);
        try {
            CgFontMetrics metrics = font.getMetrics();
            assertTrue(metrics.hasUnderline() && metrics.hasStrikeout());
            assertTrue("the underline's centre is below the baseline: " + metrics, metrics.getUnderlineOffset() > 0f);
            assertTrue("the strikeout's is above it", metrics.getStrikeoutOffset() < 0f);
            assertTrue("and inside the ascent", -metrics.getStrikeoutOffset() < metrics.getAscender());
        } finally {
            font.dispose();
        }
    }

    /** A line is the font's Windows metrics, or its typographic ones where it asks for those. */
    @Test
    public void aLineIsWhatDirectWriteMakesOfTheFont() {
        // hhea: 750 up, 250 down, 200 between; OS/2: typo 700, 300, 50, win 920, 250
        assertEquals(new Sfnt.LineMetrics(920, 250, 30), Sfnt.lineMetrics(font(0)));
        assertEquals(new Sfnt.LineMetrics(700, 300, 50), Sfnt.lineMetrics(font(1 << 7)));
        assertEquals(null, Sfnt.lineMetrics(new byte[] {1, 2, 3}));
    }

    private static byte[] font(int selection) {
        ByteBuffer out = ByteBuffer.allocate(44 + 36 + 78);
        out.putInt(0x00010000).putShort((short) 2).position(12);
        out.putInt(Sfnt.tag("OS/2")).putInt(0).putInt(80).putInt(78);
        out.putInt(Sfnt.tag("hhea")).putInt(0).putInt(44).putInt(36);
        out.putShort(44 + 4, (short) 750).putShort(44 + 6, (short) -250).putShort(44 + 8, (short) 200);
        out.putShort(80 + 62, (short) selection).putShort(80 + 68, (short) 700).putShort(80 + 70, (short) -300).putShort(80 + 72, (short) 50);
        out.putShort(80 + 74, (short) 920).putShort(80 + 76, (short) 250);
        return out.array();
    }
}
