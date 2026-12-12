package com.crystalgraphics.svg.render;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import javax.annotation.Nullable;

import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.api.vector.CgVectorPath;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.element.SvgShape;
import com.crystalgraphics.svg.element.SvgText;
import com.crystalgraphics.svg.parse.SvgPathData;
import com.crystalgraphics.svg.parse.SvgReader;
import com.crystalgraphics.svg.style.SvgStyle;

/**
 * Where each character of a {@code text} goes, one by one: per-character lists, {@code textLength}, anchoring,
 * {@code textPath} and vertical writing. The painter draws from it and {@code SvgGeometry} measures with it.
 *
 * <pre>{@code
 * for (SvgTextLayout.Glyph g : SvgTextLayout.of(text, SvgNode::svgStyle, vw, vh)) {
 *     // the character g.text() starts at (g.x(), g.y()), turned by g.rotate() radians
 * }
 * }</pre>
 *
 * <ul>
 *   <li>Characters are set apart, so kerning between them is not applied.</li>
 *   <li>A vertical line ({@code writing-mode: tb}) stands CJK upright and turns other scripts on their side.</li>
 *   <li>A character past either end of a {@code textPath}'s path is left out.</li>
 * </ul>
 */
public final class SvgTextLayout {

    /**
     * One character: its point on the baseline, its turn, its advance, and where the line's box starts from that point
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
    private int index;

    private SvgTextLayout(Function<SvgNode, SvgStyle> styles, float vw, float vh, boolean vertical) {
        this.styles = styles;
        this.vw = vw;
        this.vh = vh;
        this.vertical = vertical;
    }

    /** The characters of {@code text} and the runs in it, in the text's own coordinates, anchored. */
    public static List<Glyph> of(SvgText text, Function<SvgNode, SvgStyle> styles, float vw, float vh) {
        SvgTextLayout layout = new SvgTextLayout(styles, vw, vh, vertical(text));
        layout.collect(text);
        layout.anchor();
        return layout.glyphs;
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
        float startX = penX, startY = penY;
        if (text.pathId() != null || text.pathData() != null) {
            alongPath(text, style);
        } else {
            place(text, style);
            for (SvgText child : text.runs()) collect(child);
            stretch(text, from, startX, startY);
        }
        open.remove(open.size() - 1);
        bases.remove(bases.size() - 1);
    }

    private void place(SvgText text, SvgStyle style) {
        var face = style.font();
        String content = text.content();
        for (int at = 0; at < content.length(); ) {
            int cp = content.codePointAt(at);
            at += Character.charCount(cp);
            String glyph = new String(Character.toChars(cp));
            int i = index++;
            float x = listed(i, SvgText::xs, false), y = listed(i, SvgText::ys, false);
            if (!Float.isNaN(x) || !Float.isNaN(y) || glyphs.isEmpty()) chunks.add(glyphs.size());
            if (!Float.isNaN(x)) penX = x;
            if (!Float.isNaN(y)) penY = y;
            float dx = listed(i, SvgText::dxs, false), dy = listed(i, SvgText::dys, false);
            if (!Float.isNaN(dx)) penX += dx;
            if (!Float.isNaN(dy)) penY += dy;
            float turn = listed(i, SvgText::rotates, true);
            turn = Float.isNaN(turn) ? 0f : (float) Math.toRadians(turn);
            CgTextLayout measured = CgTextLayout.of(glyph, face).build();
            float w = measured.totalWidth(), height = measured.totalHeight();
            if (!vertical) {
                float top = baselineTop(style, text, measured);
                glyphs.add(new Glyph(text, glyph, i, penX, penY, turn, w, 1f, 0f, top, w, height));
                penX += w;
            } else if (upright(text, cp)) {
                glyphs.add(new Glyph(text, glyph, i, penX, penY, turn, height, 1f, -w / 2f, 0f, w, height));
                penY += height;
            } else {
                // On its side, its middle on the line
                glyphs.add(new Glyph(text, glyph, i, penX, penY, turn + QUARTER, w, 1f, 0f, -height / 2f, w, height));
                penY += w;
            }
        }
    }

    private static boolean upright(SvgText text, int cp) {
        String turned = text.written("glyph-orientation-vertical");
        if (turned != null && !turned.equals("auto")) return turned.startsWith("0");
        String orientation = text.written("text-orientation");
        if (orientation != null && !orientation.equals("mixed")) return orientation.equals("upright");
        // Unicode's vertical orientation, near enough: CJK and the full-width forms stand
        return cp >= 0x2E80 && cp <= 0x9FFF || cp >= 0xAC00 && cp <= 0xD7AF || cp >= 0xF900 && cp <= 0xFAFF
                || cp >= 0xFF00 && cp <= 0xFF60 || cp >= 0x20000;
    }

    /** {@code textLength}: the gaps grow, or the characters stretch ({@code lengthAdjust}). */
    private void stretch(SvgText text, int from, float startX, float startY) {
        float length = text.textLength();
        int count = glyphs.size() - from;
        if (Float.isNaN(length) || count == 0) return;
        float natural = vertical ? penY - startY : penX - startX;
        if (text.lengthGlyphs() && natural > 0f && !vertical) {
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
        if (text.rightSide()) contours = backwards(contours);
        float total = SvgPaths.length(contours);
        if (!(total > 0f)) return;
        var face = style.font();
        String content = text.plainText();
        float[] widths = new float[content.codePointCount(0, content.length())];
        float run = 0f;
        for (int at = 0, k = 0; at < content.length(); k++) {
            int cp = content.codePointAt(at);
            at += Character.charCount(cp);
            run += widths[k] = CgTextLayout.of(new String(Character.toChars(cp)), face).build().totalWidth();
        }
        float distance = text.startPercent() ? text.startOffset() * total : text.startOffset();
        distance -= anchorShare(style) * run;
        for (int at = 0, k = 0; at < content.length(); k++) {
            int cp = content.codePointAt(at);
            String glyph = new String(Character.toChars(cp));
            at += Character.charCount(cp);
            int i = index++;
            float w = widths[k], mid = distance + w / 2f;
            distance += w;
            if (mid < 0f || mid > total) continue;
            CgTextLayout measured = CgTextLayout.of(glyph, face).build();
            float[] p = SvgPaths.along(contours, mid / total);
            float x = p[0] - (float) Math.cos(p[2]) * w / 2f, y = p[1] - (float) Math.sin(p[2]) * w / 2f;
            glyphs.add(new Glyph(text, glyph, i, x, y, p[2], w, 1f, 0f, baselineTop(style, text, measured), w,
                    measured.totalHeight()));
            penX = p[0];
            penY = p[1];
        }
    }

    @Nullable
    private CgVectorPath pathOf(SvgText text) {
        if (text.pathData() != null) return SvgPathData.parse(text.pathData());
        if (text.document() == null || !(text.document().find(text.pathId()) instanceof SvgShape shape)) return null;
        return shape.geometry(shape.svgStyle(), vw, vh);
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
        return switch (style.textAnchor()) {
            case MIDDLE -> 0.5f;
            case END -> 1f;
            default -> 0f;
        };
    }

    /** {@code text-anchor}, a chunk at a time: a chunk starts wherever a position is written. */
    private void anchor() {
        for (int c = 0; c < chunks.size(); c++) {
            int from = chunks.get(c), to = c + 1 < chunks.size() ? chunks.get(c + 1) : glyphs.size();
            if (from >= to) continue;
            Glyph first = glyphs.get(from), last = glyphs.get(to - 1);
            float span = vertical ? last.y() + last.advance() - first.y() : last.x() + last.advance() - first.x();
            float shift = -anchorShare(styles.apply(first.owner())) * span;
            if (shift == 0f) continue;
            for (int k = from; k < to; k++) glyphs.set(k, glyphs.get(k).moved(vertical ? 0f : shift, vertical ? shift : 0f));
        }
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
        float ascender = layout.metrics().getAscender(), height = layout.totalHeight();
        SvgStyle.Baseline base = style.dominantBaseline();
        String align = owner.writtenOwn("alignment-baseline");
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
            case HANGING -> -ascender * 0.8f;
            case MIDDLE -> -ascender + layout.metrics().getXHeight() / 2f;
            case CENTRAL, MATHEMATICAL -> -height / 2f;
            case TEXT_TOP -> 0f;
            case TEXT_BOTTOM -> -height;
            default -> -ascender;
        };
        return top - baselineShift(owner, height);
    }

    /** {@code baseline-shift}: up by a length, a percentage of the font size, or {@code sub} and {@code super}. */
    private static float baselineShift(SvgText owner, float lineHeight) {
        String written = owner.writtenOwn("baseline-shift");
        if (written == null) return 0f;
        String v = written.trim().toLowerCase(Locale.ROOT);
        if (v.equals("sub")) return -lineHeight * 0.2f;
        if (v.equals("super")) return lineHeight * 0.33f;
        float[] n = SvgReader.numbersOf(v);
        if (n.length == 0) return 0f;
        return v.endsWith("%") ? n[0] / 100f * lineHeight : n[0];
    }
}
