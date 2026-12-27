package com.crystalgraphics.svg;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.crystalgraphics.svg.paint.SvgGradient;
import com.crystalgraphics.svg.paint.SvgPattern;
import com.crystalgraphics.svg.render.SvgHit;

/** A file's views, and ids in the files beside it. */
public class SvgExternalTest {

    private static final String MAIN = "cgtest:svg/main.svg";

    @Test
    public void anIdInAFileBesideIsFound() {
        SvgDocument document = SvgPicture.load(MAIN).document();
        assertNotNull(document.find("lib/shapes.svg#box"));
        assertNull(document.find("lib/shapes.svg#nothing"));
        assertEquals("u", SvgHit.shapeAt(document, 15f, 15f, 100f, 50f).id());
    }

    @Test
    public void anHrefThroughAnotherFileIsLookedUpThere() {
        SvgDocument here = SvgPicture.parse("<svg xmlns='http://www.w3.org/2000/svg'><linearGradient id='g'/>"
                + "<pattern id='p'/></svg>").document();
        here.base(MAIN);
        SvgGradient gradient = (SvgGradient) here.find("g");
        gradient.href("lib/chain.svg#borrowed");
        assertEquals("repeat", gradient.spreadMethod());
        SvgPattern pattern = (SvgPattern) here.find("p");
        pattern.href("lib/chain.svg#tiled");
        assertEquals(4f, pattern.resolve(here).width(), 0f);
    }

    @Test
    public void textHasNoFilesBesideIt() {
        SvgDocument document = SvgPicture.parse("<svg xmlns='http://www.w3.org/2000/svg'/>").document();
        assertNull(document.find("lib/shapes.svg#box"));
    }

    @Test
    public void aViewShowsItsPartAndTheFragmentNamesIt() {
        assertEquals(50f, SvgPicture.of(MAIN + "#left").width(), 0f);
        assertEquals(20f, SvgPicture.of(MAIN + "#svgView(viewBox(0,0,20,20))").width(), 0f);
        SvgDocument document = SvgPicture.load(MAIN).document();
        assertTrue(document.showView("left"));
        assertEquals(50f, document.viewBox()[2], 0f);
        assertTrue(document.showView(null));
        assertEquals(100f, document.viewBox()[2], 0f);
    }
}
