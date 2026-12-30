package com.crystalgraphics.svg.element;

import java.util.Map;
import java.util.HashMap;
import com.crystalgraphics.svg.SvgTypedNode;
import javax.annotation.Nullable;
import com.crystalgraphics.svg.SvgNode;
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
 *       {@code text-anchor} moves all the text from one {@code x} or {@code y} to the next, runs together.</li>
 *   <li>{@link #lists} give a place to each character, and {@link #textLength} fits an element's characters to a length.
 *       A character with a place of its own starts a new stretch, so it is not kerned with the one before. Fill and stroke are the CSS text
 *       style's: a colour or a CSS gradient (not {@code url(#id)}), an outline, shadows.</li>
 *   <li>{@link #onPath} sets a run's characters one by one along a path, turned with it; {@code side} is read;
 *       {@code method="stretch"} and {@code spacing} are not.</li>
 *   <li>Where nothing sets {@code font-size}, an {@code svg}'s text is the built-in default CSS rules' size.</li>
 * </ul>
 */
public final class SvgText extends SvgTypedNode<SvgText> {

    /** The tag of a text. */
    public static final String TEXT = "text";
    /** The tag of a run inside one. */
    public static final String SPAN = "tspan";

    private String content;
    private static final float[] NONE = new float[0];
    private float[] xs = NONE, ys = NONE, dxs = NONE, dys = NONE, rotates = NONE;
    private float textLength = Float.NaN, widest = Float.NaN;
    private boolean lengthGlyphs;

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
        xs = Float.isNaN(x) ? NONE : new float[] {x};
        ys = Float.isNaN(y) ? NONE : new float[] {y};
        repaint();
        return this;
    }

    /**
     * Lists of positions, one per character from this element's first: {@code x} and {@code y} start a new chunk of text
     * where they are given, {@code dx} and {@code dy} move from where the pen is, {@code rotate} turns a character about
     * its own point (its last value carries on to the characters after it). Null leaves a list empty.
     *
     * <pre>{@code
     * SvgText.text("WAVE").lists(new float[] {10, 30, 50, 70}, null, null, new float[] {0, 4, 0, -4}, new float[] {0, 10, 20, 30});
     * }</pre>
     */
    public SvgText lists(float[] x, float[] y, float[] dx, float[] dy, float[] rotate) {
        xs = x == null ? NONE : x.clone();
        ys = y == null ? NONE : y.clone();
        dxs = dx == null ? NONE : dx.clone();
        dys = dy == null ? NONE : dy.clone();
        rotates = rotate == null ? NONE : rotate.clone();
        units.clear();
        repaint();
        return this;
    }

    /** One of {@code x y dx dy rotate}; empty where it is not written. */
    public float[] list(String name) {
        return switch (name) {
            case "x" -> xs;
            case "y" -> ys;
            case "dx" -> dxs;
            case "dy" -> dys;
            case "rotate" -> rotates;
            default -> NONE;
        };
    }

    /**
     * The unit each entry of the {@code x}, {@code y}, {@code dx} or {@code dy} list is in, where it is not the user
     * unit: {@code %} of the viewport, as {@code x="50%"} is, {@code e} for {@code em} and {@code x} for {@code ex}.
     * Setting the list again takes its entries for user units.
     *
     * <pre>{@code
     * text.lists(new float[] {50}, new float[] {3}, null, null, null).units("x", "%").units("y", "e");
     * }</pre>
     */
    public SvgText units(String name, String each) {
        units.put(name, each);
        repaint();
        return this;
    }

    /** {@link #list} in user units: {@code whole} is the viewport's width or height, {@code em} and {@code ex} the font's. */
    public float[] list(String name, float whole, float em, float ex) {
        float[] values = list(name);
        String each = units.isEmpty() ? null : units.get(name);
        if (each == null) return values;
        float[] out = values.clone();
        for (int i = 0; i < out.length && i < each.length(); i++) {
            char unit = each.charAt(i);
            if (unit == '%') out[i] *= whole / 100f;
            else if (unit == 'e') out[i] *= em;
            else if (unit == 'x') out[i] *= ex;
        }
        return out;
    }

    private final Map<String, String> units = new HashMap<>(0);

    /** Sets one of {@code x y dx dy rotate}, copying into the array it has where the count is the same. */
    public SvgText list(String name, float[] values) {
        float[] had = list(name);
        float[] now = values.length == 0 ? NONE : had.length == values.length && had != NONE ? had : new float[values.length];
        System.arraycopy(values, 0, now, 0, values.length);
        units.remove(name);
        switch (name) {
            case "x" -> xs = now;
            case "y" -> ys = now;
            case "dx" -> dxs = now;
            case "dy" -> dys = now;
            case "rotate" -> rotates = now;
            default -> {
            }
        }
        repaint();
        return this;
    }

    /** The id of the path the run follows, with or without the {@code #}; null for none. */
    public SvgText href(String id) {
        pathId = id == null || id.isEmpty() ? null : id.startsWith("#") ? id.substring(1) : id;
        repaint();
        return this;
    }

    /** {@code textLength}: the length the element's characters are fitted to; {@code glyphs} stretches them, else the gaps grow. */
    public SvgText textLength(float length, boolean glyphs) {
        textLength = length;
        lengthGlyphs = glyphs;
        repaint();
        return this;
    }

    /** {@code textLength}: exactly {@code length} units wide, by the gaps between its letters. */
    public SvgText textLength(float length) {
        return textLength(length, false);
    }

    /**
     * Squeezes the letters where the words would be wider than {@code width} units, and leaves shorter words alone. The
     * words are measured as they are drawn, so it holds for whatever they say next.
     *
     * <pre>{@code
     * SvgText name = badge.text("name").fitWithin(140);
     * name.content("Bartholomew Fitzgerald-Jones");           // 140 wide
     * name.content("Mira");                                   // as wide as it is
     * }</pre>
     *
     * A {@link #textLength} wins over it, and words along a path ignore both. {@code NaN} takes it off.
     */
    public SvgText fitWithin(float width) {
        widest = width;
        repaint();
        return this;
    }

    /** What {@link #fitWithin} was given, or NaN. */
    public float widest() {
        return widest;
    }

    /** The {@code textLength}, or NaN. */
    public float textLength() {
        return textLength;
    }

    /** Whether fitting a length stretches the characters. */
    public boolean lengthGlyphs() {
        return lengthGlyphs;
    }

    /** The x of each character. */
    public float[] xs() {
        return xs;
    }

    /** The y of each character. */
    public float[] ys() {
        return ys;
    }

    /** The shift in x of each. */
    public float[] dxs() {
        return dxs;
    }

    /** The shift in y of each. */
    public float[] dys() {
        return dys;
    }

    /** The turn of each, in degrees. */
    public float[] rotates() {
        return rotates;
    }

    @Nullable
    private String preserved;

    /** The content with its spaces as written, line ends and tabs as spaces; null where that is {@link #content()}. */
    @Nullable
    public String preserved() {
        return preserved;
    }

    /** Sets what {@code white-space: pre} draws in place of the collapsed {@link #content()}. */
    public SvgText preserved(String written) {
        preserved = written;
        repaint();
        return this;
    }

    /** {@code dx} and {@code dy}: moved from where the pen is. */
    public SvgText shift(float dx, float dy) {
        dxs = dx == 0f ? NONE : new float[] {dx};
        dys = dy == 0f ? NONE : new float[] {dy};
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

    /** As the attribute writes it: {@code "50%"} is halfway along the path, {@code "20"} is 20 units. */
    public SvgText startOffset(String offset) {
        String t = offset.trim();
        return t.endsWith("%") ? startOffset(Float.parseFloat(t.substring(0, t.length() - 1)) / 100f, true)
                : startOffset(Float.parseFloat(t), false);
    }

    private String pathData;

    /** {@code <textPath path="...">}: path data the run is set along, ahead of any path it names by id. */
    public SvgText pathData(String d) {
        pathData = d == null || d.isBlank() ? null : d;
        repaint();
        return this;
    }

    /** The run's own path data, or null. */
    public String pathData() {
        return pathData;
    }

    private boolean rightSide;

    /** {@code side="right"}: the text runs along the path the other way round, on its other side. */
    public SvgText rightSide(boolean on) {
        rightSide = on;
        repaint();
        return this;
    }

    /** Whether it runs along the other side of its path. */
    public boolean rightSide() {
        return rightSide;
    }

    /** The id of the path it is set along, or null. */
    public String pathId() {
        return pathId;
    }

    /** How far along the path it starts. */
    public float startOffset() {
        return startOffset;
    }

    /** Whether that is a fraction of the path. */
    public boolean startPercent() {
        return startPercent;
    }

    /** The characters drawn before any run appended to it. */
    public String content() {
        return content;
    }

    /** Sets the characters before any run. */
    public SvgText content(String content) {
        this.content = content == null ? "" : content;
        repaint();
        return this;
    }

    /** The first x, or NaN. */
    public float x() {
        return xs.length > 0 ? xs[0] : Float.NaN;
    }

    /** The first y, or NaN. */
    public float y() {
        return ys.length > 0 ? ys[0] : Float.NaN;
    }

    /** The first shift in x, or 0. */
    public float dx() {
        return dxs.length > 0 ? dxs[0] : 0f;
    }

    /** The first shift in y, or 0. */
    public float dy() {
        return dys.length > 0 ? dys[0] : 0f;
    }

    /** Its content, then each run's, as one string: what a reader of the document would see. */
    public String plainText() {
        StringBuilder out = new StringBuilder(content);
        for (SvgText run : runs()) out.append(run.plainText());
        return out.toString();
    }

    /** The runs directly inside it, those of an {@code <a>} among them included. */
    public List<SvgText> runs() {
        List<SvgText> out = new ArrayList<>();
        addRuns(this, out);
        return out;
    }

    private static void addRuns(SvgNode from, List<SvgText> out) {
        for (SvgNode child : from.children()) {
            if (child instanceof SvgText run) out.add(run);
            else if (child.tag().equals("a")) addRuns(child, out);
        }
    }
}
