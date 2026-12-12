package com.crystalgraphics.svg;

import java.util.ArrayList;
import java.util.List;


/**
 * {@code <text>} and {@code <tspan>}: words drawn at a point in an {@code svg}, in the font, size and fill the element
 * has, with {@code text-anchor} and {@code dominant-baseline} deciding which point of them sits at it.
 *
 * <pre>{@code
 * SvgText label = SvgText.text("Hello").at(50, 20);
 * label.append(SvgText.span(" there").shift(0, 4));      // a run of its own, moved down 4
 * svg.append(label);
 * // .big { font-size: 12px; fill-color: gold; text-anchor: middle; }
 * }</pre>
 *
 * <ul>
 *   <li>The tags are {@code svg|text} and {@code svg|tspan}, since {@code text} alone is the UI's own text element.</li>
 *   <li>A run continues where the one before ended, unless it has its own {@link #at} or {@link #shift}. A
 *       {@code text-anchor} moves each run about the point it starts at, not a whole line of runs together.</li>
 *   <li>One {@code x} and {@code y} each: a list of them, {@code rotate} and {@code textLength} are not read. Fill and
 *       stroke are the CSS text style's: a colour or a CSS gradient (not {@code url(#id)}), an outline, shadows.</li>
 *   <li>{@link #onPath} sets a run's characters one by one along a path, turned with it; {@code method="stretch"},
 *       {@code spacing} and {@code side} are not read.</li>
 *   <li>Where nothing sets {@code font-size}, an {@code svg}'s text is the built-in default CSS rules' size.</li>
 * </ul>
 */
public final class SvgText extends SvgNode {

    public static final String TEXT = "text";
    public static final String SPAN = "tspan";

    private String content;
    private float x = Float.NaN, y = Float.NaN, dx, dy;

    private SvgText(String name, String content) {
        super(name);
        this.content = content == null ? "" : content;
    }

    /** A {@code <text>} with {@code content} before any runs appended to it. */
    public static SvgText text(String content) {
        return new SvgText(TEXT, content);
    }

    /** A {@code <tspan>}: a run of its own style inside a text. */
    public static SvgText span(String content) {
        return new SvgText(SPAN, content);
    }

    /** The point this run starts at, in the {@code svg}'s units; NaN for where the pen is. */
    public SvgText at(float x, float y) {
        this.x = x;
        this.y = y;
        repaint();
        return this;
    }

    /** {@code dx} and {@code dy}: moved from where the pen is. */
    public SvgText shift(float dx, float dy) {
        this.dx = dx;
        this.dy = dy;
        repaint();
        return this;
    }

    private String pathId;
    private float startOffset;
    private boolean startPercent;

    /** {@code <textPath>}: the characters of this run set along the path with that id, from {@code startOffset}. */
    public static SvgText onPath(String content, String pathId) {
        SvgText run = new SvgText(SPAN, content);
        run.pathId = pathId == null ? null : pathId.startsWith("#") ? pathId.substring(1) : pathId;
        return run;
    }

    /** How far along the path the first character is: user units, or a fraction of its length when {@code percent}. */
    public SvgText startOffset(float offset, boolean percent) {
        startOffset = offset;
        startPercent = percent;
        repaint();
        return this;
    }

    public String pathId() {
        return pathId;
    }

    public float startOffset() {
        return startOffset;
    }

    public boolean startPercent() {
        return startPercent;
    }

    /** The characters drawn before any run appended to it. */
    public String content() {
        return content;
    }

    public SvgText content(String content) {
        this.content = content == null ? "" : content;
        repaint();
        return this;
    }

    public float x() {
        return x;
    }

    public float y() {
        return y;
    }

    public float dx() {
        return dx;
    }

    public float dy() {
        return dy;
    }

    /** Its content, then each run's, as one string: what a reader of the document would see. */
    public String plainText() {
        StringBuilder out = new StringBuilder(content);
        for (SvgNode child : children()) if (child instanceof SvgText run) out.append(run.plainText());
        return out.toString();
    }

    public List<SvgText> runs() {
        List<SvgText> out = new ArrayList<>();
        for (SvgNode child : children()) if (child instanceof SvgText run) out.add(run);
        return out;
    }
}
