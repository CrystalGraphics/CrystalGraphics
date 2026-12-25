package com.crystalgraphics.svg.render;

import static org.junit.Assert.assertEquals;

import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.element.SvgShape;
import com.crystalgraphics.svg.style.SvgBasicStyleSource;
import org.junit.Test;

/** Which shapes take their {@code opacity} in their paint, and which still need a layer. */
public class SvgPainterOpacityTest {

    @Test
    public void onlyAShapePaintedOnceTakesItsOpacityInItsPaint() {
        assertPaintsOnce(true, "fill='#ff0000'");
        assertPaintsOnce(true, "fill='none' stroke='#ff0000'");
        assertPaintsOnce(true, "fill='url(#g)'");
        assertPaintsOnce(false, "fill='#ff0000' stroke='#00ff00'");
        assertPaintsOnce(false, "fill='#ff0000' marker-start='url(#m)'");
        assertPaintsOnce(false, "fill='#ff0000' filter='url(#f)'");
    }

    private static void assertPaintsOnce(boolean once, String attributes) {
        SvgDocument svg = SvgDocument.parse("<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 10 10'><path id='s' d='M0 0 H9 V9 Z' opacity='0.5' "
                + attributes + "/></svg>", new SvgBasicStyleSource());
        SvgShape shape = (SvgShape) svg.find("s");
        assertEquals(attributes, once, SvgPainter.paintsOnce(shape, shape.svgStyle()));
    }
}
