package com.crystalgraphics.svg;

import com.crystalgraphics.svg.element.SvgShape;
import com.crystalgraphics.svg.element.SvgText;
import com.crystalgraphics.svg.render.SvgHit;
import com.crystalgraphics.svg.render.SvgTextLayout;
import com.crystalgraphics.svg.style.SvgBasicStyleSource;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The geometry questions and the pointer hit test, on the basic style source: no UI, no GL. */
public class SvgGeometryTest {

    private static SvgDocument parse(String body) {
        SvgDocument doc = SvgDocument.parse("<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 100 100'>" + body + "</svg>",
                new SvgBasicStyleSource());
        assertNotNull(doc);
        return doc;
    }

    @Test
    public void aLineHasALengthAndAPointAlongIt() {
        SvgDocument doc = parse("<line id='l' x1='0' y1='0' x2='30' y2='40' stroke='black' stroke-width='4'/>");
        SvgShape line = (SvgShape) doc.find("l");
        assertEquals(50f, SvgGeometry.totalLength(line), 0.01f);
        float[] mid = SvgGeometry.pointAtLength(line, 25f);
        assertEquals(15f, mid[0], 0.01f);
        assertEquals(20f, mid[1], 0.01f);
    }

    /** As in browsers: a progress ring copied from the web turns itself back by 90 degrees to start at the top. */
    @Test
    public void aCircleAndAnEllipseStartAtTheirRightAndGoClockwise() {
        SvgDocument doc = parse("<circle id='c' cx='50' cy='50' r='10'/><ellipse id='e' cx='50' cy='50' rx='20' ry='10'/>");
        SvgShape circle = (SvgShape) doc.find("c"), ellipse = (SvgShape) doc.find("e");
        float quarter = SvgGeometry.totalLength(circle) / 4f;
        SvgPoint first = SvgGeometry.pointAt(circle, 0f), next = SvgGeometry.pointAt(circle, quarter);
        assertEquals(60f, first.x(), 0.05f);
        assertEquals(50f, first.y(), 0.05f);
        assertEquals(50f, next.x(), 0.05f);
        assertEquals(60f, next.y(), 0.05f);
        assertEquals(70f, SvgGeometry.pointAt(ellipse, 0f).x(), 0.05f);
    }

    @Test
    public void fillAndStrokeAreTestedWithTheShapesOwnRuleAndPen() {
        SvgDocument doc = parse("<rect id='r' x='10' y='10' width='20' height='20' fill='red' stroke='black' stroke-width='4'/>"
                + "<polygon id='star' points='50,5 79,95 5,38 95,38 21,95' fill-rule='evenodd'/>");
        SvgShape rect = (SvgShape) doc.find("r");
        assertTrue(SvgGeometry.isPointInFill(rect, 20, 20));
        assertFalse(SvgGeometry.isPointInFill(rect, 5, 5));
        assertTrue("two units out is under a four-wide pen", SvgGeometry.isPointInStroke(rect, 9, 20));
        assertFalse(SvgGeometry.isPointInStroke(rect, 20, 20));
        assertFalse("the star's middle is a hole by the even-odd rule", SvgGeometry.isPointInFill((SvgShape) doc.find("star"), 50, 55));
    }

    @Test
    public void aGroupsBoundsCoverItsChildrenUnderTheirTransforms() {
        SvgDocument doc = parse("<g id='g'><rect width='10' height='10'/><rect width='10' height='10' transform='translate(30 20)'/></g>");
        float[] box = SvgGeometry.bounds(doc.find("g"));
        assertEquals(0f, box[0], 0.01f);
        assertEquals(40f, box[2], 0.01f);
        assertEquals(30f, box[3], 0.01f);
    }

    @Test
    public void copiesPicturesAndNestedDrawingsHaveBoundsToo() {
        SvgDocument doc = parse("<rect id='r' width='10' height='10'/>"
                + "<symbol id='s' viewBox='0 0 5 5'><rect width='5' height='5'/></symbol>"
                + "<g id='copies'><use href='#r' x='20' y='5' transform='scale(2)'/><use href='#s' x='60' y='0' width='10' height='10'/></g>"
                + "<g id='picture'><image href='a.png' x='3' y='4' width='20' height='10'/></g>"
                + "<g id='nested'><svg x='5' y='5' width='40' height='40' viewBox='0 0 10 10'><rect width='10' height='5'/></svg></g>");
        assertArrayEquals(new float[] {40f, 0f, 30f, 30f}, SvgGeometry.bounds(doc.find("copies")), 0.01f);
        assertArrayEquals(new float[] {3f, 4f, 20f, 10f}, SvgGeometry.bounds(doc.find("picture")), 0.01f);
        assertArrayEquals(new float[] {5f, 5f, 40f, 20f}, SvgGeometry.bounds(doc.find("nested")), 0.01f);
    }

    @Test
    public void aGroupTurnsAboutItsOwnMiddleWithFillBox() {
        SvgDocument doc = parse("<g id='g' transform='rotate(180)' style='transform-box: fill-box; transform-origin: center'>"
                + "<rect id='r' x='10' y='20' width='10' height='10'/><rect x='30' y='20' width='10' height='10'/></g>");
        float[] at = SvgGeometry.toDocument(doc.find("r"), 10, 20);
        assertArrayEquals(new float[] {40f, 30f}, at, 0.01f);
    }

    @Test
    public void aPointCrossesIntoTheDocumentThroughTransformsAndViewports() {
        SvgDocument doc = parse("<g transform='translate(10 20)'><svg id='in' x='5' y='5' width='40' height='40' viewBox='0 0 10 10'>"
                + "<circle id='c' r='1' cx='5' cy='5'/></svg></g>");
        SvgNode circle = doc.find("c");
        float[] at = SvgGeometry.toDocument(circle, 5, 5);
        assertEquals(10f + 5f + 20f, at[0], 0.01f);
        assertEquals(20f + 5f + 20f, at[1], 0.01f);
        float[] back = SvgGeometry.fromDocument(circle, at[0], at[1]);
        assertEquals(5f, back[0], 0.01f);
    }

    @Test
    public void aButtCapStopsFlatAndASquareOneRunsOn() {
        SvgDocument doc = parse("<line id='b' x1='20' y1='20' x2='60' y2='20' stroke='black' stroke-width='10' stroke-linecap='butt'/>"
                + "<line id='q' x1='20' y1='50' x2='60' y2='50' stroke='black' stroke-width='10' stroke-linecap='square'/>"
                + "<line id='r' x1='20' y1='80' x2='60' y2='80' stroke='black' stroke-width='10' stroke-linecap='round'/>");
        assertFalse(SvgGeometry.isPointInStroke((SvgShape) doc.find("b"), 17, 20));
        assertTrue(SvgGeometry.isPointInStroke((SvgShape) doc.find("q"), 17, 50));
        assertFalse("a square cap's corner is a corner", SvgGeometry.isPointInStroke((SvgShape) doc.find("r"), 16, 84));
        assertTrue(SvgGeometry.isPointInStroke((SvgShape) doc.find("r"), 17, 80));
    }

    @Test
    public void thePointerHitsThroughAViewportAUseAndAClip() {
        SvgDocument doc = parse("<defs><clipPath id='half'><rect width='10' height='20'/></clipPath><rect id='t' width='20' height='20' fill='red'/></defs>"
                + "<svg x='50' y='50' width='20' height='20'><rect width='100' height='100' fill='blue'/></svg>"
                + "<use id='u' href='#t' x='0' y='60'/>"
                + "<rect id='clipped' x='0' y='0' width='20' height='20' fill='green' clip-path='url(#half)'/>");
        assertNotNull("inside the viewport", SvgHit.shapeAt(doc, 60, 60, 100, 100));
        assertNull("the viewport clips what the rect covers outside it", SvgHit.shapeAt(doc, 80, 80, 100, 100));
        assertEquals("the use is the hit", doc.find("u"), SvgHit.shapeAt(doc, 10, 70, 100, 100));
        assertNotNull("the left half of the clipped rect", SvgHit.shapeAt(doc, 5, 10, 100, 100));
        assertNull("its right half is clipped away", SvgHit.shapeAt(doc, 15, 10, 100, 100));
    }

    @Test
    public void letterAndWordSpacingFollowEachCharacter() {
        SvgDocument doc = parse("<text id='plain' x='0' y='20'>ab cd</text>"
                + "<g letter-spacing='10'><text id='letters' x='0' y='40'>ab cd</text></g>"
                + "<text id='words' x='0' y='60' word-spacing='7'>ab cd</text>");
        SvgText plain = (SvgText) doc.find("plain"), letters = (SvgText) doc.find("letters"), words = (SvgText) doc.find("words");
        float at = SvgGeometry.startPositionOfChar(plain, 3)[0];
        assertEquals("three characters before it", at + 30f, SvgGeometry.startPositionOfChar(letters, 3)[0], 0.5f);
        assertEquals("one space before it", at + 7f, SvgGeometry.startPositionOfChar(words, 3)[0], 0.5f);
        assertEquals(SvgGeometry.computedTextLength(plain) + 50f, SvgGeometry.computedTextLength(letters), 0.01f);
    }

    /** What is drawn is laid out in whole stretches, not a character at a time: a space inside one still owes its spacing. */
    @Test
    public void wordSpacingMovesTheWordsThatAreDrawn() {
        SvgText words = (SvgText) parse("<text id='t' x='0' y='20' word-spacing='7'>ab cd ef</text>").find("t");
        var each = SvgTextLayout.of(words, SvgNode::svgStyle, 100f, 100f);
        var runs = SvgTextLayout.runs(words, SvgNode::svgStyle, 100f, 100f);
        assertEquals("a stretch for each word", 3, runs.size());
        for (SvgTextLayout.Glyph run : runs) assertEquals(run.text(), each.get(run.index()).x(), run.x(), 0.5f);
    }

    @Test
    public void aSwitchIsHitWhereItsFirstChildThatAppliesIsDrawn() {
        SvgDocument doc = parse("<switch><g systemLanguage='xx'><rect width='10' height='10'/></g>"
                + "<rect id='shown' width='10' height='10'/><rect width='90' height='90'/></switch>");
        assertEquals(doc.find("shown"), SvgHit.shapeAt(doc, 5, 5, 100, 100));
        assertNull("the third is not drawn", SvgHit.shapeAt(doc, 50, 50, 100, 100));
    }

    @Test
    public void aSwitchCoversOnlyTheChildItDraws() {
        SvgDocument doc = parse("<switch id='s'><rect width='10' height='10'/><rect width='90' height='90'/></switch>");
        assertArrayEquals(new float[] {0f, 0f, 10f, 10f}, SvgGeometry.bounds(doc.find("s"), 100, 100), 0.01f);
    }

    @Test
    public void aZeroViewBoxDrawsNothing() {
        SvgDocument doc = SvgDocument.parse("<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 0 100'>"
                + "<rect width='100' height='100'/></svg>", new SvgBasicStyleSource());
        assertNotNull(doc);
        assertNull(SvgHit.shapeAt(doc, 5, 5, 100, 100));
    }

    @Test
    public void aUseWithoutASizeTakesItsSymbols() {
        SvgDocument doc = parse("<defs><symbol id='s' width='10' height='10'><rect width='100' height='100'/></symbol>"
                + "</defs><use id='u' href='#s'/>");
        assertNotNull(SvgHit.shapeAt(doc, 5, 5, 100, 100));
        assertNull("clipped to the symbol's own size", SvgHit.shapeAt(doc, 50, 50, 100, 100));
    }

    @Test
    public void aSymbolWithAnAutoSizeFillsTheDrawing() {
        SvgDocument doc = parse("<defs><symbol id='s' width='auto' height='50%'><rect width='100' height='100'/></symbol>"
                + "</defs><use href='#s'/>");
        assertNotNull(SvgHit.shapeAt(doc, 50, 50, 100, 100));
    }

    /** A group's box is what its mask, clip and filter are fractions of, so it follows the size the drawing is shown at. */
    @Test
    public void aGroupsBoxFollowsTheViewOfADrawingWithNoViewBox() {
        SvgDocument doc = SvgDocument.parse("<svg xmlns='http://www.w3.org/2000/svg'><defs><clipPath id='c' "
                + "clipPathUnits='objectBoundingBox'><rect width='1' height='1'/></clipPath></defs>"
                + "<g id='g' clip-path='url(#c)'><rect id='r' width='100%' height='100%'/></g></svg>",
                new SvgBasicStyleSource());
        assertNotNull(doc);
        float[] box = SvgGeometry.bounds(doc.find("g"), 800, 150);
        assertEquals(800f, box[2], 0.01f);
        assertEquals(150f, box[3], 0.01f);
        assertEquals("the clip reaches the whole view", doc.find("r"), SvgHit.shapeAt(doc, 700, 140, 800, 150));
    }

    @Test
    public void anotherNamespacesElementIsNoPartOfTheDrawing() {
        SvgDocument doc = parse("<g xmlns='urn:other'><rect id='a' width='10' height='10'/></g><rect id='b' width='1' height='1'/>");
        assertNull(doc.find("a"));
        assertNotNull(doc.find("b"));
    }

    @Test
    public void spaceCollapsesAcrossRunsAndATextPathsRunsAreNotItsOwnWords() {
        SvgDocument doc = parse("<text id='t'>a <tspan> b </tspan> c</text>"
                + "<text><textPath id='p' href='#l'><tspan>d</tspan></textPath></text>");
        assertEquals("a b c", ((SvgText) doc.find("t")).plainText());
        assertEquals("d", ((SvgText) doc.find("p")).plainText());
        SvgDocument kept = parse("<text id='k'>a <tspan xml:space='preserve'> b</tspan></text>");
        assertEquals("a  b", ((SvgText) kept.find("k")).plainText());
    }
}
