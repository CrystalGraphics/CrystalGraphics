package com.crystalgraphics.svg.anim;

import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.SvgListener;
import com.crystalgraphics.svg.element.SvgText;
import com.crystalgraphics.svg.element.SvgUse;
import com.crystalgraphics.svg.paint.SvgFilter;
import com.crystalgraphics.svg.paint.SvgFilterPrimitive;
import com.crystalgraphics.svg.paint.SvgGradient;
import com.crystalgraphics.svg.paint.SvgPattern;
import com.crystalgraphics.svg.paint.SvgStop;
import com.crystalgraphics.svg.style.SvgBasicStyleSource;
import org.junit.Test;

import java.lang.management.ManagementFactory;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** SMIL on attributes that are not style: each kind of value, how animations stack, and what comes back after. */
public class SvgAttributeAnimationTest {

    private static final float DELTA = 1e-3f;

    private static SvgDocument parse(String body) {
        return SvgDocument.parse("<svg viewBox='0 0 100 100'>" + body + "</svg>", new SvgBasicStyleSource());
    }

    private static void at(SvgDocument document, float seconds) {
        document.setCurrentTime(seconds);
    }

    private static <T> T find(SvgDocument document, String id, Class<T> type) {
        return type.cast(document.find(id));
    }

    @Test
    public void aGradientsLengthsKeepPercentagesAndComeBack() {
        SvgDocument d = parse("<linearGradient id='g' x2='50%'><animate attributeName='x2' from='0%' to='100%' dur='2s'/>"
                + "<stop offset='0'/></linearGradient>"
                + "<radialGradient id='r'><animate attributeName='fx' from='0' to='1' dur='2s' fill='freeze'/></radialGradient>"
                + "<rect fill='url(#g)' width='10' height='10'/><rect fill='url(#g)' y='20' width='10' height='10'/>");
        SvgGradient g = find(d, "g", SvgGradient.class);
        at(d, 0.5f);
        assertArrayEquals(new float[] {0f, 0.25f}, g.coordinate("x2"), DELTA);
        at(d, 3f);
        assertArrayEquals("removed: what was written", new float[] {0f, 0.5f}, g.coordinate("x2"), DELTA);
        assertArrayEquals(new float[] {1f, 0f}, find(d, "r", SvgGradient.class).coordinate("fx"), DELTA);
    }

    /** Halfway from units to a percentage is some of each, and a radius's percentage is of the diagonal. */
    @Test
    public void aRadiusMixesUnitsWithAPercentageOfTheDiagonal() {
        SvgDocument d = SvgDocument.parse("<svg viewBox='0 0 200 100'><radialGradient id='g' gradientUnits='userSpaceOnUse'>"
                + "<animate attributeName='r' from='10' to='50%' dur='2s'/></radialGradient></svg>", new SvgBasicStyleSource());
        at(d, 1f);
        float diagonal = (float) Math.sqrt((200 * 200 + 100 * 100) / 2d);
        assertArrayEquals(new float[] {5f + 0.25f * diagonal, 0f}, find(d, "g", SvgGradient.class).coordinate("r"), 0.01f);
    }

    /** The one repaint is the picture's, so every shape that takes the gradient is drawn again. */
    @Test
    public void aSharedGradientAsksForTheWholePictureAgain() {
        SvgDocument d = parse("<linearGradient id='g'><stop offset='0'><animate attributeName='offset' from='0' to='1' dur='2s'/>"
                + "</stop></linearGradient><rect fill='url(#g)' width='10' height='10'/><circle fill='url(#g)' r='5'/>");
        int[] repaints = new int[1];
        d.listener(new SvgListener() {
            @Override
            public void repaint() {
                repaints[0]++;
            }
        });
        at(d, 1f);
        assertTrue(repaints[0] > 0);
    }

    @Test
    public void aGradientsWordsAndTransform() {
        SvgDocument d = parse("<linearGradient id='g'>"
                + "<set attributeName='spreadMethod' to='reflect' begin='1s' dur='1s'/>"
                + "<set attributeName='gradientUnits' to='userSpaceOnUse' begin='1s' dur='1s'/>"
                + "<animateTransform attributeName='gradientTransform' type='rotate' from='0' to='90' dur='2s' fill='freeze'/>"
                + "</linearGradient>");
        SvgGradient g = find(d, "g", SvgGradient.class);
        at(d, 1f);
        assertEquals("reflect", g.spreadMethod());
        assertTrue(g.userSpace());
        assertEquals("rotate(45.0 0.0 0.0)", g.gradientTransform());
        at(d, 3f);
        assertEquals("pad", g.spreadMethod());
        assertTrue(!g.userSpace());
        assertEquals("rotate(90.0 0.0 0.0)", g.gradientTransform());
    }

    @Test
    public void numbersAddUpAndAccumulate() {
        SvgDocument d = parse("<filter><feGaussianBlur id='b' stdDeviation='1'>"
                + "<animate attributeName='stdDeviation' from='0' to='2' dur='1s' additive='sum' accumulate='sum' repeatCount='3' fill='freeze'/>"
                + "<animate attributeName='stdDeviation' by='1 3' dur='1s' additive='sum' fill='freeze'/>"
                + "</feGaussianBlur></filter>");
        SvgFilterPrimitive blur = find(d, "b", SvgFilterPrimitive.class);
        at(d, 2.5f);
        // 1 written, 2 runs of 2 behind and half of a third, and the whole of by
        assertArrayEquals(new float[] {1 + 4 + 1 + 1, 1 + 4 + 1 + 3}, blur.numbers("stdDeviation"), DELTA);
        assertEquals("the attribute as written", "1", blur.attribute("stdDeviation"));
    }

    @Test
    public void aFiltersListsWordsAndSides() {
        SvgDocument d = parse("<filter id='f'><animate attributeName='width' from='1' to='2' dur='2s'/>"
                + "<feColorMatrix id='m' type='saturate' values='1'>"
                + "<animate attributeName='values' from='0' to='1' dur='2s'/>"
                + "<set attributeName='type' to='hueRotate' dur='2s'/></feColorMatrix>"
                + "<feDiffuseLighting><fePointLight id='l'><animate attributeName='x' from='0' to='10' dur='2s'/>"
                + "</fePointLight></feDiffuseLighting>"
                + "<feTurbulence id='t'><animate attributeName='numOctaves' from='1' to='4' dur='2s'/></feTurbulence></filter>");
        at(d, 1f);
        SvgFilterPrimitive matrix = find(d, "m", SvgFilterPrimitive.class);
        assertArrayEquals(new float[] {0.5f}, matrix.numbers("values"), DELTA);
        assertEquals("hueRotate", matrix.attribute("type"));
        assertEquals(5f, find(d, "l", SvgFilterPrimitive.class).number("x", -1f), DELTA);
        assertEquals(3f, find(d, "t", SvgFilterPrimitive.class).number("numOctaves", -1f), DELTA);
        assertEquals(1.5f, find(d, "f", SvgFilter.class).region()[2], DELTA);
        at(d, 3f);
        assertArrayEquals(new float[] {1f}, matrix.numbers("values"), DELTA);
        assertEquals("saturate", matrix.attribute("type"));
        assertEquals(-1f, find(d, "l", SvgFilterPrimitive.class).number("x", -1f), DELTA);
    }

    @Test
    public void stopsPatternsTextUsesAndTheViewBox() {
        SvgDocument d = parse("<animate attributeName='viewBox' from='0 0 100 100' to='0 0 200 200' dur='2s'/>"
                + "<linearGradient><stop id='s' offset='0.2'><animate attributeName='offset' values='0;1' dur='2s'/></stop></linearGradient>"
                + "<pattern id='p' width='4' height='4'><animate attributeName='width' from='4' to='8' dur='2s'/></pattern>"
                + "<pattern id='q' href='#p'/>"
                + "<text id='t' x='0 10'><animate attributeName='x' from='0 10' to='10 30' dur='2s'/>ab</text>"
                + "<use id='u' href='#p'><set attributeName='xlink:href' to='#q' dur='2s'/>"
                + "<animate attributeName='width' from='10' to='20' dur='2s'/></use>");
        at(d, 1f);
        assertArrayEquals(new float[] {0, 0, 150, 150}, d.viewBox(), DELTA);
        assertEquals(0.5f, find(d, "s", SvgStop.class).offset(), DELTA);
        assertEquals(6f, find(d, "p", SvgPattern.class).tileAttributes()[2], DELTA);
        assertArrayEquals(new float[] {5, 20}, find(d, "t", SvgText.class).list("x"), DELTA);
        assertEquals("q", find(d, "u", SvgUse.class).href());
        assertEquals(15f, find(d, "u", SvgUse.class).width(), DELTA);
        at(d, 3f);
        assertArrayEquals(new float[] {0, 0, 100, 100}, d.viewBox(), DELTA);
        assertEquals(0.2f, find(d, "s", SvgStop.class).offset(), DELTA);
        assertEquals("p", find(d, "u", SvgUse.class).href());
        assertTrue(Float.isNaN(find(d, "u", SvgUse.class).width()));
    }

    @Test
    public void accessKeyIsIgnoredAsInBrowsers() {
        SvgDocument d = parse("<linearGradient id='g'>"
                + "<set attributeName='spreadMethod' to='reflect' begin='accessKey(a)'/>"
                + "<set id='later' attributeName='spreadMethod' to='repeat' begin='accessKey(a); 2s' dur='1s'/></linearGradient>");
        SvgGradient g = find(d, "g", SvgGradient.class);
        at(d, 1f);
        assertEquals("pad", g.spreadMethod());
        at(d, 2.5f);
        assertEquals("repeat", g.spreadMethod());
    }

    @Test
    public void simpleDuration() {
        assertEquals(2f, SvgAnimation.animate("offset").dur("2s").repeatIndefinitely().getSimpleDuration(), DELTA);
        assertTrue(Float.isNaN(SvgAnimation.animate("offset").getSimpleDuration()));
        assertTrue(Float.isNaN(SvgAnimation.animate("offset").dur("indefinite").getSimpleDuration()));
    }

    /** What a frame of playing numbers costs; the bound is loose, to catch a copy or a parse coming back. */
    @Test
    public void playingMakesLittleEachFrame() {
        SvgDocument d = parse("<linearGradient><animate attributeName='x2' from='0' to='1' dur='1s' repeatCount='indefinite'/>"
                + "<stop offset='0'><animate attributeName='offset' from='0' to='1' dur='1s' repeatCount='indefinite'/></stop>"
                + "</linearGradient><filter><feGaussianBlur>"
                + "<animate attributeName='stdDeviation' from='0' to='2' dur='1s' additive='sum' repeatCount='indefinite'/>"
                + "</feGaussianBlur></filter>");
        for (int i = 0; i < 20_000; i++) d.advance(0.016f);
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long thread = Thread.currentThread().getId();
        long before = threads.getThreadAllocatedBytes(thread);
        for (int i = 0; i < 1000; i++) d.advance(0.016f);
        long perFrame = (threads.getThreadAllocatedBytes(thread) - before) / 1000;
        System.out.println("bytes a frame, three animations: " + perFrame);
        assertTrue("bytes a frame: " + perFrame, perFrame < 512);
        assertNull(d.find("nothing"));
    }
}
