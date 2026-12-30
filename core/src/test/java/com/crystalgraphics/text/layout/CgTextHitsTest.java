package com.crystalgraphics.text.layout;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.text.CgTextLayout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/** A line's letters, over a paragraph each: offsets count from the whole string. */
public class CgTextHitsTest {

    private static CgFont font;

    @BeforeClass
    public static void load() throws IOException {
        try (InputStream in = CgTextHitsTest.class.getResourceAsStream("/fonts/test-font.ttf")) {
            assertNotNull(in);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int read; (read = in.read(buffer)) != -1; ) bytes.write(buffer, 0, read);
            font = CgFont.load(bytes.toByteArray(), "text-hits", CgFontStyle.REGULAR, 16);
        }
    }

    @AfterClass
    public static void dispose() {
        font.dispose();
    }

    @Test
    public void letters_of_a_second_paragraph_count_from_the_whole_string() {
        CgTextLayout layout = layout("one\ntwo\n\nthree");
        assertEquals(4, CgTextHits.of(layout, 1, "one\ntwo\n\nthree").start());
        assertEquals(8, CgTextHits.of(layout, 2, "one\ntwo\n\nthree").start());
        assertEquals(9, CgTextHits.of(layout, 3, "one\ntwo\n\nthree").start());
        assertEquals(14, CgTextHits.of(layout, 3, "one\ntwo\n\nthree").end());
    }

    @Test
    public void a_press_lands_on_the_nearer_side_of_a_letter() {
        String text = "wide";
        CgTextHits line = CgTextHits.of(layout(text), 0, text);
        float[] second = line.edges(1);
        assertEquals(1, line.caretAt(second[0] + 0.1f));
        assertEquals(2, line.caretAt(second[1] - 0.1f));
        assertEquals(0, line.caretAt(-50f));
        assertEquals(4, line.caretAt(5000f));
        assertEquals(1, line.letterAt((second[0] + second[1]) / 2f));
    }

    @Test
    public void spans_cover_what_is_selected_and_no_more() {
        String text = "one two";
        CgTextHits line = CgTextHits.of(layout(text), 0, text);
        float[] got = new float[2];
        line.spans(4, 7, (from, to) -> {
            got[0] = from;
            got[1] = to;
        });
        assertEquals(line.edges(4)[0], got[0], 0.001f);
        assertEquals(line.edges(6)[1], got[1], 0.001f);
    }

    private static CgTextLayout layout(String text) {
        return CgTextLayout.of(text, CgFontFamily.of(font)).build();
    }
}
