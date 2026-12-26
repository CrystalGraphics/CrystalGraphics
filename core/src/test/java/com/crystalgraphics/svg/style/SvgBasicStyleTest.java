package com.crystalgraphics.svg.style;

import com.crystalgraphics.svg.SvgDocument;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** The basic style source: precedence, inheritance, and the one warning for what needs a cascade. */
public class SvgBasicStyleTest {

    private final List<String> warnings = new ArrayList<>();
    private final Handler handler = new Handler() {
        @Override
        public void publish(LogRecord record) {
            warnings.add(record.getMessage());
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };
    private final Logger log = Logger.getLogger("crystalgraphics.svg");

    @Before
    public void listen() {
        log.addHandler(handler);
    }

    @After
    public void stop() {
        log.removeHandler(handler);
    }

    private static SvgDocument load(String body) {
        SvgDocument svg = SvgDocument.parse("<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 100 50'>" + body + "</svg>",
                new SvgBasicStyleSource());
        assertNotNull(svg);
        return svg;
    }

    @Test
    public void anInlineStyleBeatsARuleWhichBeatsAnAttribute() {
        SvgDocument svg = load("<style>.a { fill: blue } #x { stroke: green }</style>"
                + "<circle id='x' class='a' fill='red' stroke='gold' style='stroke: #00f' r='5'/>");
        SvgStyle style = svg.find("x").svgStyle();
        assertEquals("the rule beats the attribute", 0xFF0000FF, style.fill().argb());
        assertEquals("the style attribute beats the rule", 0xFF0000FF, style.stroke().argb());
        assertEquals(5f, style.r(100f), 0f);
    }

    @Test
    public void aMoreSpecificRuleWinsWhateverItsPlace() {
        SvgDocument svg = load("<style>circle.a { fill: red } circle { fill: blue }</style><circle id='x' class='a'/>");
        assertEquals(0xFFFF0000, svg.find("x").svgStyle().fill().argb());
    }

    @Test
    public void descendantAndChildSelectorsMatch() {
        SvgDocument svg = load("<style>g circle { fill: red } svg > rect { fill: blue }</style>"
                + "<g><g><circle id='c'/></g></g><rect id='r'/><g><rect id='no'/></g>");
        assertEquals(0xFFFF0000, svg.find("c").svgStyle().fill().argb());
        assertEquals(0xFF0000FF, svg.find("r").svgStyle().fill().argb());
        assertEquals("a rect inside a group is not a child of the svg", 0xFF000000, svg.find("no").svgStyle().fill().argb());
    }

    @Test
    public void fillStrokeAndWidthInheritAndOpacityDoesNot() {
        SvgDocument svg = load("<g id='g' fill='red' stroke='#00f' stroke-width='3' opacity='0.5'><rect id='r'/></g>");
        SvgStyle style = svg.find("r").svgStyle();
        assertEquals(0xFFFF0000, style.fill().argb());
        assertEquals(0xFF0000FF, style.stroke().argb());
        assertEquals(3f, style.strokeWidth(100f), 0f);
        assertEquals(1f, style.opacity(), 0f);
        assertEquals(0.5f, svg.find("g").svgStyle().opacity(), 0f);
    }

    @Test
    public void initialValuesAreTheSvgOnes() {
        SvgStyle style = load("<rect id='r'/>").find("r").svgStyle();
        assertEquals(0xFF000000, style.fill().argb());
        assertEquals(0, style.stroke().argb());
        assertEquals(1f, style.strokeWidth(100f), 0f);
        assertEquals(4f, style.miterLimit(), 0f);
        assertFalse(style.evenOdd());
        assertTrue(style.visible());
    }

    @Test
    public void aPaintServerIsNamedByItsId() {
        SvgStyle style = load("<rect id='r' fill='url(#g)' stroke='url(#h) red'/>").find("r").svgStyle();
        assertEquals("g", style.fill().server());
        assertEquals("h", style.stroke().server());
        assertEquals(0xFFFF0000, style.stroke().argb());
    }

    @Test
    public void aTransformListAndItsOriginAreRead() {
        SvgStyle style = load("<rect id='r' transform='translate(10,20) scale(2)'/>").find("r").svgStyle();
        var m = style.transform(null, 100f, 50f);
        assertNotNull(m);
        assertEquals(10f, m.m30(), 1e-4f);
        assertEquals(20f, m.m31(), 1e-4f);
        assertEquals(2f, m.m00(), 1e-4f);
    }

    @Test
    public void dashesRepeatWhenOdd() {
        SvgStyle style = load("<rect id='r' stroke-dasharray='4 2 1'/>").find("r").svgStyle();
        assertEquals(6, style.dashes(100f).length);
    }

    @Test
    public void aDocumentWithNothingOnlyACascadeReadsLoadsWithNoWarning() {
        load("<style>.a { fill: red }</style><circle class='a' r='4'/>");
        assertTrue(warnings.toString(), warnings.isEmpty());
    }

    @Test
    public void varCalcAndTheRestAreOneWarningAndAreSkipped() {
        SvgDocument svg = load("<style>@media print { circle { fill: red } } circle:hover { fill: blue } :root { --c: red }</style>"
                + "<circle id='x' fill='var(--c)' stroke-width='calc(2px + 1px)' r='4'/>"
                + "<foreignObject x='1' y='1' width='5' height='5'/>"
                + "<rect id='y' style='filter: blur(2px)'/>");
        assertEquals("exactly one line: " + warnings, 1, warnings.size());
        String line = warnings.get(0);
        for (String named : new String[] {"var()", "calc()", "foreignObject", "@media", "CSS filter functions"}) {
            assertTrue(named + " in " + line, line.contains(named));
        }
        SvgStyle style = svg.find("x").svgStyle();
        assertEquals("var() is skipped: the initial fill stays", 0xFF000000, style.fill().argb());
        assertEquals("calc() is skipped: the initial width stays", 1f, style.strokeWidth(100f), 0f);
        assertEquals(4f, style.r(100f), 0f);
        svg.find("x").svgStyle();
        assertEquals("a later read does not warn again", 1, warnings.size());
    }

    @Test
    public void whatAUseHandsDownReachesACopyThatSaysNothingItself() {
        SvgDocument svg = load("<defs><g id='g'><rect id='bare' width='4' height='4'/><rect id='own' fill='red'/></g></defs>"
                + "<use id='u' href='#g' fill='gold' stroke-width='3'/>");
        SvgStyle from = svg.find("u").svgStyle();
        SvgStyle bare = new SvgUsedStyle(svg.find("bare"), svg.find("g"), from);
        assertEquals(from.fill(), bare.fill());
        assertEquals(3f, bare.strokeWidth(10f), 0f);
        SvgStyle own = new SvgUsedStyle(svg.find("own"), svg.find("g"), from);
        assertEquals(svg.find("own").svgStyle().fill(), own.fill());
    }

    @Test
    public void aTextHasItsOwnLinesAndThoseRoundIt() {
        SvgDocument svg = load("<g text-decoration='underline'><text id='t' text-decoration='line-through'>a</text><text id='u'>b</text></g>");
        assertEquals(SvgStyle.UNDERLINE | SvgStyle.LINE_THROUGH, svg.find("t").svgStyle().decorations());
        assertEquals(SvgStyle.UNDERLINE, svg.find("u").svgStyle().decorations());
    }

    @Test
    public void aColourTakesAwayAnInheritedGradientAndInheritKeepsIt() {
        SvgDocument svg = load("<g fill='url(#lit)'><rect id='colour' style='fill: red'/><rect id='kept' style='fill: inherit'/>"
                + "<rect id='attribute' fill='inherit'/></g>");
        assertNull(svg.find("colour").svgStyle().fill().server());
        assertEquals("lit", svg.find("kept").svgStyle().fill().server());
        assertEquals("lit", svg.find("attribute").svgStyle().fill().server());
    }
}
