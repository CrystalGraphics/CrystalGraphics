package com.crystalgraphics.svg.paint;

import static org.junit.Assert.assertEquals;

import com.crystalgraphics.api.paint.gradient.CgGradient;
import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.style.SvgBasicStyleSource;
import org.junit.Test;

/** A picture's tint multiplies its gradients' colours, as it does its flat ones. */
public class SvgGradientTintTest {

    @Test
    public void aTintMultipliesEachStop() {
        SvgDocument svg = SvgDocument.parse("<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 10 10'><linearGradient id='g'>"
                + "<stop offset='0' stop-color='#ffffff'/><stop offset='1' stop-color='#ff8000'/></linearGradient></svg>",
                new SvgBasicStyleSource());
        SvgGradient gradient = (SvgGradient) svg.find("g");
        CgGradient plain = (CgGradient) gradient.paint(svg, 0f, 0f, 10f, 10f, null, 10f, 10f, 0xFFFFFFFF, 1f, false);
        assertEquals(0xFFFFFFFF, plain.color(0));
        CgGradient tinted = (CgGradient) gradient.paint(svg, 0f, 0f, 10f, 10f, null, 10f, 10f, 0xFF80FF40, 1f, false);
        assertEquals(0xFF80FF40, tinted.color(0));
        assertEquals(0xFF808000, tinted.color(1));
    }
}
