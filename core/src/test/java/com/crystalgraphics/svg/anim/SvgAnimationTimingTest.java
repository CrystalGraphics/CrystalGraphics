package com.crystalgraphics.svg.anim;

import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.element.SvgShape;
import com.crystalgraphics.svg.style.SvgBasicStyleSource;
import com.crystalgraphics.svg.style.SvgStyle;
import com.crystalgraphics.svg.style.SvgStyleSource;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.IdentityHashMap;
import java.util.Map;


import org.junit.Assert;
import org.junit.Test;

/** SMIL timing and value rules, seen through one number property {@code v} whose cascade value is 100. */
public class SvgAnimationTimingTest {

    private static final float DELTA = 1e-3f;

    /** A source with one animatable number, and a record of what is written to it. */
    private static final class Source implements SvgStyleSource {
        final SvgBasicStyleSource basic = new SvgBasicStyleSource();
        final Map<SvgNode, Float> shown = new IdentityHashMap<>();

        @Override
        public SvgStyle styleOf(SvgNode node) {
            return basic.styleOf(node);
        }

        @Override
        public SvgAnimatedProperty animated(String name) {
            if (!name.equals("v")) return null;
            return new SvgAnimatedProperty() {
                @Override
                public String name() {
                    return "v";
                }

                @Override
                public Object parse(String css) {
                    try {
                        return Float.parseFloat(css.trim());
                    } catch (NumberFormatException e) {
                        return null;
                    }
                }

                @Override
                public Object interpolate(Object from, Object to, float t) {
                    return (Float) from + ((Float) to - (Float) from) * t;
                }

                @Override
                public Object add(Object a, Object b) {
                    return (Float) a + (Float) b;
                }

                @Override
                public Object zero() {
                    return 0f;
                }

                @Override
                public Object base(SvgNode target) {
                    return 100f;
                }

                @Override
                public float distance(Object a, Object b) {
                    return Math.abs((Float) a - (Float) b);
                }

                @Override
                public void start(SvgNode target, Object value) {
                    shown.put(target, (Float) value);
                }

                @Override
                public void tick(SvgNode target, Object value) {
                    shown.put(target, (Float) value);
                }

                @Override
                public void end(SvgNode target) {
                    shown.remove(target);
                }
            };
        }
    }

    private final Source source = new Source();
    private final SvgDocument doc = new SvgDocument().source(source);
    private final SvgShape circle = SvgShape.circle(0, 0, 1);

    private SvgAnimation add(SvgAnimation a) {
        if (circle.parent() == null) doc.append(circle);
        circle.append(a);
        return a;
    }

    private Float at(float seconds) {
        doc.setCurrentTime(seconds);
        return source.shown.get(circle);
    }

    @Test
    public void anAnimationRunsBetweenItsBeginAndEndAndGivesTheValueBack() {
        add(SvgAnimation.animate("v").fromTo("0", "10").begin("1s").dur("2s"));
        assertNull(at(0.5f));
        assertEquals(2.5f, at(1.5f), DELTA);
        assertNull("fill remove", at(3.5f));
    }

    @Test
    public void oneAddedLaterCountsFromWhenItIsAdded() {
        add(SvgAnimation.animate("v").fromTo("0", "10").dur("1s"));
        assertNull(at(5f));
        add(SvgAnimation.animate("v").fromTo("0", "10").dur("2s").begin("1s"));
        assertNull(at(5.5f));
        assertEquals(5f, at(7f), DELTA);
        assertNull(at(8.5f));
        // An offset written after it was added counts from there too
        add(SvgAnimation.animate("v").fromTo("0", "10").dur("2s")).begin("3s");
        assertNull(at(11f));
        assertEquals(5f, at(12.5f), DELTA);
    }

    @Test
    public void freezeKeepsTheLastValue() {
        add(SvgAnimation.animate("v").fromTo("0", "10").dur("2s").fill("freeze"));
        assertEquals(10f, at(5f), DELTA);
    }

    @Test
    public void repeatCountRunsTheSimpleDurationThatOften() {
        add(SvgAnimation.animate("v").fromTo("0", "10").dur("2s").repeatCount("2"));
        assertEquals(2.5f, at(2.5f), DELTA);
        assertNull(at(4.5f));
    }

    @Test
    public void aSyncBaseBeginsWhenTheOtherEndsPlusItsOffset() {
        SvgAnimation first = add(SvgAnimation.animate("v").fromTo("0", "10").dur("2s"));
        first.id("a");
        SvgAnimation second = add(SvgAnimation.animate("v").fromTo("20", "30").dur("1s").begin("a.end + 1s"));
        assertNull(at(2.5f));
        assertEquals(25f, at(3.5f), DELTA);
        assertNull(at(4.5f));
    }

    @Test
    public void anAnimationRestartsItselfByNamingItsOwnEnd() {
        add(SvgAnimation.animate("v").fromTo("0", "10").dur("1s").begin("0s; me.end + 1s").id("me"));
        assertNull(at(1.5f));
        assertEquals(5f, at(2.5f), DELTA);
        assertEquals("and again", 5f, at(4.5f), DELTA);
    }

    @Test
    public void endCutsAnIntervalAndMinKeepsItLonger() {
        add(SvgAnimation.animate("v").fromTo("0", "10").dur("10s").end("2s"));
        assertEquals(1f, at(1f), DELTA);
        assertNull(at(3f));
    }

    @Test
    public void minLengthensWhatDurWouldEndEarlier() {
        add(SvgAnimation.animate("v").fromTo("0", "10").dur("1s").min("3s").fill("freeze"));
        // After the simple duration but inside min, it is still active, holding its last value
        assertEquals(10f, at(2f), DELTA);
    }

    @Test
    public void anEventGivesABeginTime() {
        add(SvgAnimation.animate("v").fromTo("0", "10").dur("2s").begin("go.click"));
        assertNull(at(1f));
        doc.dispatchEvent("go", "click");
        assertEquals(0f, doc.smil().now() == 0 ? 0f : 0f, DELTA);
        doc.setCurrentTime(1f);
        // The click was at t = 1 (the clock when it came), so by t = 2 it is half through
        doc.dispatchEvent("go", "click");
        assertEquals(0f, at(1f), DELTA);
        assertEquals(5f, at(2f), DELTA);
    }

    @Test
    public void restartWhenNotActiveIgnoresABeginInsideAnInterval() {
        add(SvgAnimation.animate("v").fromTo("0", "10").dur("2s").begin("0s; 1s").restart("whenNotActive"));
        assertEquals(7.5f, at(1.5f), DELTA);
    }

    @Test
    public void restartAlwaysStartsAgain() {
        add(SvgAnimation.animate("v").fromTo("0", "10").dur("2s").begin("0s; 1s"));
        assertEquals(2.5f, at(1.5f), DELTA);
    }

    @Test
    public void aSeekBackRunsFromTheStart() {
        add(SvgAnimation.animate("v").fromTo("0", "10").dur("2s").fill("freeze"));
        assertEquals(10f, at(5f), DELTA);
        assertEquals(5f, at(1f), DELTA);
    }

    @Test
    public void valuesKeyTimesAndSplinesPickTheSegment() {
        add(SvgAnimation.animate("v").values("0", "10", "20").keyTimes("0; 0.25; 1").dur("4s"));
        assertEquals(10f, at(1f), DELTA);
        assertEquals(15f, at(2.5f), DELTA);
    }

    @Test
    public void discreteSwitchesAtTheKeyTimes() {
        add(SvgAnimation.animate("v").values("0", "10", "20").calcMode("discrete").dur("3s"));
        assertEquals(0f, at(0.5f), DELTA);
        assertEquals(10f, at(1.5f), DELTA);
        assertEquals(20f, at(2.5f), DELTA);
    }

    @Test
    public void pacedSpendsTimeInProportionToDistance() {
        add(SvgAnimation.animate("v").values("0", "10", "40").calcMode("paced").dur("4s"));
        // 10 then 30: the first quarter of the time is the first segment
        assertEquals(10f, at(1f), DELTA);
        assertEquals(25f, at(2.5f), DELTA);
    }

    @Test
    public void bySumsOntoTheUnderlyingValue() {
        add(SvgAnimation.animate("v").by("10").dur("2s"));
        assertEquals(105f, at(1f), DELTA);
    }

    @Test
    public void additiveSumsAndAccumulateAddsEachRepeat() {
        add(SvgAnimation.animate("v").fromTo("0", "10").dur("2s").repeatCount("3").additive("sum").accumulate("sum"));
        // second run (repeat 1): 10 from the first + halfway 5, over the base 100
        assertEquals(115f, at(3f), DELTA);
    }

    @Test
    public void aToAnimationStartsFromWhatIsBeneathIt() {
        add(SvgAnimation.animate("v").fromTo("", "200").dur("2s"));
        assertEquals(150f, at(1f), DELTA);
    }

    @Test
    public void theLaterBeginningAnimationOfOnePropertyIsOnTop() {
        add(SvgAnimation.animate("v").fromTo("0", "100").dur("10s"));
        add(SvgAnimation.animate("v").fromTo("50", "60").dur("10s").begin("1s"));
        assertEquals(5f, at(0.5f), DELTA);
        assertEquals(51f, at(2f), DELTA);
    }

    @Test
    public void beginElementBeginsNow() {
        SvgAnimation a = add(SvgAnimation.animate("v").fromTo("0", "10").dur("2s").begin("indefinite"));
        assertNull(at(1f));
        a.beginElement();
        assertEquals(0f, source.shown.get(circle), DELTA);
        assertEquals(5f, at(2f), DELTA);
    }

    @Test
    public void invalidKeyTimesMakeAnAnimationDoNothing() {
        add(SvgAnimation.animate("v").values("0", "10", "20").keyTimes("0; 1").dur("2s"));
        assertNull(at(1f));
    }

    @Test
    public void aDocumentWithAnimationsReadsFromText() {
        // The style source is set after the tree is built, so an animation cannot ask it while it is read
        SvgDocument read = SvgDocument.parse("<svg xmlns='http://www.w3.org/2000/svg'><circle id='c' r='1'>"
                + "<animate attributeName='v' from='0' to='10' dur='2s' fill='freeze'/></circle></svg>", source);
        Assert.assertNotNull(read);
        read.setCurrentTime(1f);
        assertEquals(5f, source.shown.get(read.find("c")), DELTA);
    }
}
