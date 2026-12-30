package com.crystalgraphics.svg.render;

import com.crystalgraphics.api.font.CgFontMetrics;
import com.crystalgraphics.api.text.CgTextOrientation;
import com.crystalgraphics.api.font.CgFontFamily;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import javax.annotation.Nullable;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import com.crystalgraphics.api.text.CgShapedRun;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.api.vector.CgVectorPath;
import com.crystalgraphics.svg.SvgGeometry;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.element.SvgShape;
import com.crystalgraphics.svg.element.SvgText;
import com.crystalgraphics.svg.parse.SvgPathData;
import com.crystalgraphics.svg.parse.SvgReader;
import com.crystalgraphics.svg.style.SvgStyle;

/**
 * Where the characters of a {@code text} go: per-character lists, {@code textLength}, anchoring,
 * {@code textPath} and vertical writing. The painter draws from its {@link #runs}; {@code SvgGeometry} and a selection ask
 * {@link #of} for the characters one by one.
 *
 * <pre>{@code
 * for (SvgTextLayout.Glyph g : SvgTextLayout.of(text, SvgNode::svgStyle, vw, vh)) {
 *     // the character g.text() starts at (g.x(), g.y()), turned by g.rotate() radians
 * }
 * }</pre>
 *
 * <ul>
 *   <li>A stretch of characters with no position of their own is shaped as one string, kerned, ligated and in bidi
 *       order: one entry of {@link #runs}, and in {@link #of} each character takes its share of that width.</li>
 *   <li>A vertical line ({@code writing-mode: tb}) stands CJK upright and turns other scripts on their side.</li>
 *   <li>A character past either end of a {@code textPath}'s path is left out.</li>
 * </ul>
 */
public final class SvgTextLayout {

    /**
     * A character, or in {@link #runs} a stretch of them: its point on the baseline, its turn, its advance, and where the line's box starts from that point
     * in the character's own turned space ({@code left}, {@code top}, {@code height}).
     */
    public record Glyph(SvgText owner, String text, int index, float x, float y, float rotate, float advance,
                        float scale, float left, float top, float width, float height) {

        /** Whether {@code (px, py)}, in the text's units, is in the character's box: its advance by its line's height. */
        public boolean contains(float px, float py) {
            float cos = (float) Math.cos(rotate), sin = (float) Math.sin(rotate);
            float dx = px - x, dy = py - y;
            float lx = dx * cos + dy * sin, ly = dy * cos - dx * sin;
            return lx >= left * scale && lx <= (left + width) * scale && ly >= top && ly <= top + height;
        }

        /** {@code x, y, width, height} of the character's box in the text's units, whichever way it is turned. */
        public float[] extent() {
            float cos = (float) Math.cos(rotate), sin = (float) Math.sin(rotate);
            float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
            for (int c = 0; c < 4; c++) {
                float lx = (left + ((c & 1) == 0 ? 0f : width)) * scale, ly = top + ((c & 2) == 0 ? 0f : height);
                float cx = x + cos * lx - sin * ly, cy = y + sin * lx + cos * ly;
                minX = Math.min(minX, cx);
                minY = Math.min(minY, cy);
                maxX = Math.max(maxX, cx);
                maxY = Math.max(maxY, cy);
            }
            return new float[] {minX, minY, maxX - minX, maxY - minY};
        }

        private Glyph moved(float dx, float dy) {
            return new Glyph(owner, text, index, x + dx, y + dy, rotate, advance, scale, left, top, width, height);
        }

        private Glyph squeezed(float to, float by) {
            return new Glyph(owner, text, index, to, y, rotate, advance * by, by, left, top, width, height);
        }
    }

    private static final float QUARTER = (float) (Math.PI / 2d);

    private final Function<SvgNode, SvgStyle> styles;
    private final float vw, vh;
    private final boolean vertical;
    private final List<Glyph> glyphs = new ArrayList<>();
    private final List<Integer> chunks = new ArrayList<>();
    private final List<SvgText> open = new ArrayList<>();
    private final List<Integer> bases = new ArrayList<>();
    private float penX, penY;
    /** The letter and word spacing owed after the last character set. */
    private float gap;
    private int index;
    /** Whether every character gets a glyph of its own; else a stretch is one. */
    private boolean characters;

    private SvgTextLayout(Function<SvgNode, SvgStyle> styles, float vw, float vh, boolean vertical) {
        this.styles = styles;
        this.vw = vw;
        this.vh = vh;
        this.vertical = vertical;
    }

    /** The characters of {@code text} and the runs in it, in the text's own coordinates, anchored. */
    public static List<Glyph> of(SvgText text, Function<SvgNode, SvgStyle> styles, float vw, float vh) {
        return lay(text, styles, vw, vh, true);
    }

    /**
     * As {@link #of}, with each stretch that shapes as one string left whole: what is drawn, at a fraction of the cost.
     *
     * <pre>{@code
     * for (SvgTextLayout.Glyph run : SvgTextLayout.runs(text, SvgNode::svgStyle, vw, vh)) draw(run.text(), run.x(), run.y());
     * }</pre>
     */
    public static List<Glyph> runs(SvgText text, Function<SvgNode, SvgStyle> styles, float vw, float vh) {
        return lay(text, styles, vw, vh, false);
    }

    private static List<Glyph> lay(SvgText text, Function<SvgNode, SvgStyle> styles, float vw, float vh, boolean characters) {
        SvgTextLayout layout = new SvgTextLayout(styles, vw, vh, vertical(text));
        // Fitting to a length moves characters apart, so they are needed one by one
        layout.characters = characters || fitted(text);
        layout.collect(text);
        layout.anchor();
        return layout.glyphs;
    }

    /** The box round all of {@code glyphs}: a text's {@code objectBoundingBox}. */
    static CgVectorPath bounds(List<Glyph> glyphs) {
        float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
        for (Glyph g : glyphs) {
            float[] at = g.extent();
            x0 = Math.min(x0, at[0]);
            y0 = Math.min(y0, at[1]);
            x1 = Math.max(x1, at[0] + at[2]);
            y1 = Math.max(y1, at[1] + at[3]);
        }
        return CgVectorPath.builder().addRect(x0, y0, x1 - x0, y1 - y0).build();
    }

    /** {@code g}'s box grown by {@code reach}: room for ink that leaves it, an italic's lean or a stroke. */
    static CgVectorPath cover(Glyph g, float reach) {
        float[] at = g.extent();
        return CgVectorPath.builder().addRect(at[0] - reach, at[1] - reach, at[2] + 2f * reach, at[3] + 2f * reach).build();
    }

    private static boolean fitted(SvgText text) {
        if (!Float.isNaN(text.textLength()) || !Float.isNaN(text.widest())) return true;
        for (SvgText run : text.runs()) if (fitted(run)) return true;
        return false;
    }

    /** {@code writing-mode} of the text, read where written. */
    public static boolean vertical(SvgNode text) {
        String mode = text.written("writing-mode");
        return mode != null && (mode.startsWith("tb") || mode.startsWith("vertical") || mode.startsWith("sideways"));
    }

    /** Whether any run in {@code text} is set along a path. */
    public static boolean onPath(SvgText text) {
        if (text.pathId() != null || text.pathData() != null) return true;
        for (SvgText run : text.runs()) if (onPath(run)) return true;
        return false;
    }

    private void collect(SvgText text) {
        SvgStyle style = styles.apply(text);
        if (style.hidden()) return;
        open.add(text);
        bases.add(index);
        int from = glyphs.size();
        if (text.pathId() != null || text.pathData() != null) {
            alongPath(text, style);
        } else {
            place(text, style);
            for (SvgText child : text.runs()) collect(child);
            stretch(text, from);
        }
        open.remove(open.size() - 1);
        bases.remove(bases.size() - 1);
    }

    private void place(SvgText text, SvgStyle style) {
        var face = style.font();
        String content = style.preservesSpace() && text.preserved() != null ? text.preserved() : text.content();
        // The stretch being set: its first glyph, or -1, and its text where it is kept whole
        int stretch = -1;
        StringBuilder whole = new StringBuilder();
        for (int at = 0; at < content.length(); ) {
            int cp = content.codePointAt(at);
            at += Character.charCount(cp);
            int i = index++;
            float x = listed(i, t -> inUnits(t, "x", vw), false), y = listed(i, t -> inUnits(t, "y", vh), false);
            float shiftX = listed(i, t -> inUnits(t, "dx", vw), false), shiftY = listed(i, t -> inUnits(t, "dy", vh), false);
            float turned = listed(i, SvgText::rotates, true);
            boolean placed = gap != 0f || !Float.isNaN(x) || !Float.isNaN(y) || !Float.isNaN(shiftX) && shiftX != 0f
                    || !Float.isNaN(shiftY) && shiftY != 0f || !Float.isNaN(turned) && turned != 0f;
            if (stretch >= 0 && !placed) {
                if (!characters) {
                    whole.appendCodePoint(cp);
                    gap = spacing(style, cp);
                    continue;
                }
            } else if (stretch >= 0) {
                close(stretch, whole, style, face);
                stretch = -1;
            }
            String glyph = new String(Character.toChars(cp));
            // letter-spacing and word-spacing follow the character before, whichever element it was in
            if (vertical) penY += gap;
            else penX += gap;
            gap = spacing(style, cp);
            if (!Float.isNaN(x) || !Float.isNaN(y) || glyphs.isEmpty()) chunks.add(glyphs.size());
            if (!Float.isNaN(x)) penX = x;
            if (!Float.isNaN(y)) penY = y;
            if (!Float.isNaN(shiftX)) penX += shiftX;
            if (!Float.isNaN(shiftY)) penY += shiftY;
            float turn = Float.isNaN(turned) ? 0f : (float) Math.toRadians(turned);
            CgTextLayout measured = CgTextLayout.of(glyph, face).build();
            float w = measured.totalWidth(), height = measured.totalHeight();
            if (!vertical) {
                float top = baselineTop(style, text, measured);
                if (stretch < 0 && turn == 0f) {
                    stretch = glyphs.size();
                    whole.setLength(0);
                    whole.append(glyph);
                } else if (stretch >= 0) {
                    whole.append(glyph);
                }
                glyphs.add(new Glyph(text, glyph, i, penX, penY, turn, w, 1f, 0f, top, w, height));
                penX += w;
            } else if (upright(text, cp)) {
                // Shaped down the page, then turned with its line, its central baseline on the line's x
                CgTextLayout stood = standing(glyph, face);
                float advance = stood.totalWidth(), across = stood.totalHeight();
                // The line's baseline is where the first font's central one is on x, as Blink has a fallback's glyph
                CgFontMetrics own = face.getLayoutMetrics();
                float top = (own.getAscender() - own.getDescender()) / 2f - ascent(stood);
                glyphs.add(new Glyph(text, glyph, i, penX + baselineShift(style, text, height), penY, turn + QUARTER, advance, 1f, 0f, top, advance, across));
                penY += advance;
            } else {
                // On its side: its middle on the line, or all sideways its baseline, as CSS Writing Modes has each
                float top = sideways(text) ? baselineTop(style, text, measured) : -height / 2f;
                glyphs.add(new Glyph(text, glyph, i, penX + (sideways(text) ? 0f : baselineShift(style, text, height)), penY, turn + QUARTER, w, 1f, 0f, top, w, height));
                penY += w;
            }
        }
        if (stretch >= 0) close(stretch, whole, style, face);
    }

    private static float spacing(SvgStyle style, int cp) {
        return style.letterSpacing() + (cp == ' ' ? style.wordSpacing() : 0f);
    }

    /**
     * Gives a finished stretch the width it has shaped as one string: to its single glyph, or shared out among the
     * characters' own.
     */
    private void close(int from, StringBuilder joined, SvgStyle style, CgFontFamily face) {
        if (joined.length() == 0 || characters && glyphs.size() - from < 2) return;
        CgTextLayout whole = CgTextLayout.of(ordered(style, joined.toString()), face).build();
        float shaped = whole.totalWidth();
        if (!(shaped > 0f)) return;
        float x = glyphs.get(from).x();
        if (!characters) {
            Glyph g = glyphs.get(from);
            // A later character may bring a taller face, which lowers the whole line's baseline
            float top = g.top() + ascent(CgTextLayout.of(g.text(), face).build()) - ascent(whole);
            glyphs.set(from, new Glyph(g.owner(), joined.toString(), g.index(), x, g.y(), g.rotate(), shaped, g.scale(), g.left(),
                    top, shaped, g.height()));
        } else {
            float apart = 0f;
            for (int k = from; k < glyphs.size(); k++) apart += glyphs.get(k).advance();
            if (!(apart > 0f)) return;
            for (int k = from; k < glyphs.size(); k++) {
                Glyph g = glyphs.get(k);
                float advance = g.advance() * shaped / apart;
                glyphs.set(k, new Glyph(g.owner(), g.text(), g.index(), x, g.y(), g.rotate(), advance, g.scale(), g.left(), g.top(),
                        advance, g.height()));
                x += advance;
            }
        }
        penX = glyphs.get(from).x() + shaped;
    }

    /** {@code text} as {@code direction} and {@code unicode-bidi} order it: the marks Unicode's algorithm reads. */
    public static String ordered(SvgStyle style, String text) {
        // LRO and RLO override, RLE embeds a right-to-left run; PDF closes each
        if (style.bidiOverride()) return (style.rtl() ? '\u202E' : '\u202D') + text + '\u202C';
        return style.rtl() ? '\u202B' + text + '\u202C' : text;
    }

    /** {@code text} as a vertical line's upright characters are shaped. */
    private static CgTextLayout standing(String text, CgFontFamily face) {
        return CgTextLayout.of(text, face).orientation(CgTextOrientation.UPRIGHT).build();
    }

    /** {@code g}'s shaping if it stands upright in a vertical line, or null. */
    @Nullable
    static CgTextLayout standing(Glyph g, CgFontFamily face) {
        SvgNode text = g.owner();
        while (text.tag().equals(SvgText.SPAN) && text.parent() != null) text = text.parent();
        return vertical(text) && upright(g.owner(), g.text().codePointAt(0)) ? standing(g.text(), face) : null;
    }

    private static boolean sideways(SvgText text) {
        String orientation = text.written("text-orientation");
        return orientation != null && orientation.startsWith("sideways");
    }

    private static boolean upright(SvgText text, int cp) {
        String orientation = text.written("text-orientation");
        if (orientation != null && !orientation.equals("mixed")) return orientation.equals("upright");
        // Unicode's vertical orientation, near enough: CJK and the full-width forms stand
        return cp >= 0x2E80 && cp <= 0x9FFF || cp >= 0xAC00 && cp <= 0xD7AF || cp >= 0xF900 && cp <= 0xFAFF
                || cp >= 0xFF00 && cp <= 0xFF60 || cp >= 0x20000;
    }

    /** {@code textLength}: the gaps grow, or the characters stretch ({@code lengthAdjust}). {@code fitWithin} only squeezes. */
    private void stretch(SvgText text, int from) {
        float length = text.textLength();
        int count = glyphs.size() - from;
        boolean squeeze = Float.isNaN(length) && !Float.isNaN(text.widest());
        if (Float.isNaN(length) && !squeeze || count == 0) return;
        // From the first character, which its x and dx have moved from where the pen was
        float startX = glyphs.get(from).x(), startY = glyphs.get(from).y();
        float natural = vertical ? penY - startY : penX - startX;
        if (squeeze) {
            if (natural <= text.widest()) return;
            length = text.widest();
        }
        if ((squeeze || text.lengthGlyphs()) && natural > 0f && !vertical) {
            float by = length / natural;
            for (int k = from; k < glyphs.size(); k++) {
                Glyph g = glyphs.get(k);
                glyphs.set(k, g.squeezed(startX + (g.x() - startX) * by, by));
            }
        } else if (count > 1) {
            float gap = (length - natural) / (count - 1);
            for (int k = from; k < glyphs.size(); k++) {
                float shift = (k - from) * gap;
                glyphs.set(k, glyphs.get(k).moved(vertical ? 0f : shift, vertical ? shift : 0f));
            }
        }
        if (vertical) penY = startY + length;
        else penX = startX + length;
    }

    /** The characters of a run along its path: each centred on the point its middle falls at, turned with the path. */
    private void alongPath(SvgText text, SvgStyle style) {
        CgVectorPath path = pathOf(text);
        if (path == null) return;
        var contours = SvgPaths.flatten(path);
        moved(text, path, contours);
        if (text.rightSide()) contours = backwards(contours);
        float total = SvgPaths.length(contours);
        if (!(total > 0f)) return;
        List<Char> chars = new ArrayList<>();
        chars(text, style, chars);
        float[] widths = new float[chars.size()];
        float[] kerns = new float[chars.size()];
        float run = 0f;
        for (int k = 0; k < chars.size(); k++) {
            Char c = chars.get(k);
            widths[k] = width(c.text(), c.style());
            // A pair's kerning, which a letter measured alone loses
            if (k > 0 && chars.get(k - 1).style() == c.style()) {
                kerns[k] = width(chars.get(k - 1).text() + c.text(), c.style()) - widths[k - 1] - widths[k];
            }
            run += kerns[k] + widths[k] + spacing(c.style(), c.cp()) + c.dx();
        }
        float distance = text.startPercent() ? text.startOffset() * total : alongDeclared(text, total);
        distance -= anchorShare(style) * run;
        float off = 0f;
        for (int k = 0; k < chars.size(); k++) {
            Char c = chars.get(k);
            distance += c.dx() + kerns[k];
            off += c.dy();
            float w = widths[k], mid = distance + w / 2f;
            distance += w + spacing(c.style(), c.cp());
            if (mid < 0f || mid > total) continue;
            CgTextLayout measured = CgTextLayout.of(c.text(), c.style().font()).build();
            float[] p = SvgPaths.along(contours, mid / total);
            float cos = (float) Math.cos(p[2]), sin = (float) Math.sin(p[2]);
            float x = p[0] - cos * w / 2f - sin * off, y = p[1] - sin * w / 2f + cos * off;
            glyphs.add(new Glyph(c.owner(), c.text(), c.index(), x, y, p[2], w, 1f, 0f, baselineTop(c.style(), c.owner(), measured),
                    w, measured.totalHeight()));
            penX = p[0];
            penY = p[1];
        }
    }

    private static float width(String text, SvgStyle style) {
        return CgTextLayout.of(text, style.font()).build().totalWidth();
    }

    /** A character set along a path: whose it is, and how far its own {@code dx} and {@code dy} move it along and off. */
    private record Char(SvgText owner, SvgStyle style, int cp, int index, float dx, float dy) {
        String text() {
            return new String(Character.toChars(cp));
        }
    }

    private void chars(SvgText text, SvgStyle style, List<Char> into) {
        String content = text.content();
        for (int at = 0; at < content.length(); ) {
            int cp = content.codePointAt(at);
            at += Character.charCount(cp);
            int i = index++;
            float dx = listed(i, SvgText::dxs, false), dy = listed(i, SvgText::dys, false);
            into.add(new Char(text, style, cp, i, Float.isNaN(dx) ? 0f : dx, Float.isNaN(dy) ? 0f : dy));
        }
        for (SvgText child : text.runs()) {
            SvgStyle its = styles.apply(child);
            if (its.hidden()) continue;
            open.add(child);
            bases.add(index);
            chars(child, its, into);
            open.remove(open.size() - 1);
            bases.remove(bases.size() - 1);
        }
    }

    @Nullable
    private CgVectorPath pathOf(SvgText text) {
        if (text.pathData() != null) return SvgPathData.parse(text.pathData());
        if (text.document() == null || !(text.document().find(text.pathId()) instanceof SvgShape shape)) return null;
        return shape.geometry(shape.svgStyle(), vw, vh);
    }

    /** Takes the path element's own {@code transform}: the text follows the path where it is drawn, not where written. */
    private void moved(SvgText text, CgVectorPath path, List<float[][]> contours) {
        if (text.pathData() != null || text.document() == null
                || !(text.document().find(text.pathId()) instanceof SvgShape shape)) return;
        Matrix4f m = SvgGeometry.transform(shape, shape.svgStyle(), path, vw, vh);
        if (m == null) return;
        Vector3f p = new Vector3f();
        for (float[][] contour : contours) {
            for (float[] point : contour) {
                m.transformPosition(point[0], point[1], 0f, p);
                point[0] = p.x;
                point[1] = p.y;
            }
        }
    }

    /** A {@code startOffset} that is no percentage is in the path's {@code pathLength} units, where it declares any. */
    private float alongDeclared(SvgText text, float total) {
        float offset = text.startOffset();
        // Its own path attribute wins over the one it names
        if (offset == 0f || text.pathData() != null || text.document() == null
                || !(text.document().find(text.pathId()) instanceof SvgShape shape)) {
            return offset;
        }
        float declared = shape.svgStyle().pathLength();
        return declared >= 0f ? offset * (total / declared) : offset;
    }

    /** The other side of a path is the same path walked backwards. */
    private static List<float[][]> backwards(List<float[][]> contours) {
        List<float[][]> back = new ArrayList<>();
        for (int c = contours.size() - 1; c >= 0; c--) {
            float[][] contour = contours.get(c).clone();
            for (int a = 0, b = contour.length - 1; a < b; a++, b--) {
                float[] swap = contour[a];
                contour[a] = contour[b];
                contour[b] = swap;
            }
            back.add(contour);
        }
        return back;
    }

    private static float anchorShare(SvgStyle style) {
        float share = switch (style.textAnchor()) {
            case MIDDLE -> 0.5f;
            case END -> 1f;
            default -> 0f;
        };
        // Right to left, a line starts at its right edge
        return style.rtl() ? 1f - share : share;
    }

    /** {@code text-anchor}, a chunk at a time: a chunk starts wherever a position is written. */
    private void anchor() {
        for (int c = 0; c < chunks.size(); c++) {
            int from = chunks.get(c), to = c + 1 < chunks.size() ? chunks.get(c + 1) : glyphs.size();
            if (from >= to) continue;
            Glyph first = glyphs.get(from), last = glyphs.get(to - 1);
            float span = vertical ? last.y() + last.advance() - first.y() : last.x() + last.advance() - first.x();
            span += spacing(styles.apply(last.owner()), last.text().codePointBefore(last.text().length()));
            float shift = -anchorShare(styles.apply(first.owner())) * span;
            if (shift == 0f) continue;
            for (int k = from; k < to; k++) glyphs.set(k, glyphs.get(k).moved(vertical ? 0f : shift, vertical ? shift : 0f));
        }
    }

    private float[] inUnits(SvgText text, String name, float whole) {
        CgFontFamily font = styles.apply(text).font();
        return text.list(name, whole, font.getTargetPx(), font.getLayoutMetrics().getXHeight());
    }

    /** The value of a per-character list for the character at {@code at}: the innermost element's that has one. */
    private float listed(int at, Function<SvgText, float[]> list, boolean carryOn) {
        for (int k = open.size() - 1; k >= 0; k--) {
            float[] values = list.apply(open.get(k));
            int i = at - bases.get(k);
            if (i < 0 || values.length == 0) continue;
            if (i < values.length) return values[i];
            if (carryOn) return values[values.length - 1];
        }
        return Float.NaN;
    }

    /**
     * Where the top of a line sits relative to its baseline: {@code dominant-baseline}, {@code alignment-baseline},
     * {@code baseline-shift}.
     */
    static float baselineTop(SvgStyle style, SvgText owner, CgTextLayout layout) {
        float ascender = ascent(layout), height = layout.totalHeight();
        SvgStyle.Baseline base = style.dominantBaseline();
        String align = style.alignmentBaseline();
        if (align != null) {
            SvgStyle.Baseline named = switch (align.toLowerCase(Locale.ROOT)) {
                case "hanging" -> SvgStyle.Baseline.HANGING;
                case "middle" -> SvgStyle.Baseline.MIDDLE;
                case "central" -> SvgStyle.Baseline.CENTRAL;
                case "mathematical" -> SvgStyle.Baseline.MATHEMATICAL;
                case "text-top", "text-before-edge" -> SvgStyle.Baseline.TEXT_TOP;
                case "text-bottom", "text-after-edge" -> SvgStyle.Baseline.TEXT_BOTTOM;
                case "alphabetic" -> SvgStyle.Baseline.ALPHABETIC;
                default -> null;
            };
            if (named != null) base = named;
        }
        float top = switch (base) {
            // The hanging line is 8/10 of the ascent above the letters' own, as in Blink
            case HANGING -> -ascender * 0.2f;
            case MIDDLE -> -ascender + layout.metrics().getXHeight() / 2f;
            case CENTRAL, MATHEMATICAL -> -height / 2f;
            case TEXT_TOP -> 0f;
            case TEXT_BOTTOM -> -height;
            default -> -ascender;
        };
        return top - baselineShift(style, owner, height);
    }

    /** How far below its top a line's baseline is: the tallest of the family's face and the fallbacks it drew with. */
    private static float ascent(CgTextLayout layout) {
        float ascent = layout.metrics().getAscender();
        if (layout.lines().isEmpty()) return ascent;
        for (CgShapedRun run : layout.lines().get(0)) {
            if (run.resolvedFont() != null) ascent = Math.max(ascent, run.resolvedFont().getMetrics().getAscender());
        }
        return ascent;
    }

    /** {@code baseline-shift}: up by a length, a percentage of the font size, or {@code sub} and {@code super}. */
    private static float baselineShift(SvgStyle style, SvgText owner, float lineHeight) {
        String written = style.baselineShift();
        if (written == null) return 0f;
        String v = written.trim().toLowerCase(Locale.ROOT);
        if (v.equals("sub")) return -lineHeight / 2f;
        if (v.equals("super")) return lineHeight / 2f;
        float[] n = SvgReader.numbersOf(v);
        if (n.length == 0) return 0f;
        return v.endsWith("%") ? n[0] / 100f * style.font().getTargetPx() : n[0];
    }
}
