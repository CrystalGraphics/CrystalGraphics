package com.crystalgraphics.svg.parse;

import javax.annotation.Nullable;

import com.crystalgraphics.api.vector.CgVectorPath;

/**
 * Reads SVG's path data (the {@code d} of a {@code <path>}, and CSS's {@code path()}) into a {@link CgVectorPath} that
 * keeps its curves: {@code M L H V C S Q T A Z}, absolute and relative.
 *
 * <pre>{@code
 * CgVectorPath heart = SvgPathData.parse("M10 30 A20 20 0 0 1 50 30 A20 20 0 0 1 90 30 Q90 60 50 90 Q10 60 10 30 Z");
 * canvas.fill(heart, 0xFFFF4466);
 * }</pre>
 *
 * <ul>
 *   <li>Where the data goes wrong the path is what was read before that point, as SVG says; {@code M} alone, or nothing
 *       but whitespace, is an empty path.</li>
 *   <li>A {@code d} must start with a moveto: anything else is an empty path.</li>
 *   <li>It makes the path in the data's own coordinates; the caller transforms it.</li>
 * </ul>
 */
public final class SvgPathData {

    private static final String COMMANDS = "MmLlHhVvCcSsQqTtAaZz";

    private SvgPathData() {
    }

    /** The path {@code d} describes, never null. */
    public static CgVectorPath parse(String d) {
        CgVectorPath.Builder out = CgVectorPath.builder();
        if (d == null) return out.build();
        Reader in = new Reader(d);
        float x = 0f, y = 0f, startX = 0f, startY = 0f, lastCx = 0f, lastCy = 0f;
        char command = 0, previous = 0;
        boolean first = true, open = false;
        while (true) {
            in.skipSeparators();
            if (in.done()) break;
            char next = in.peek();
            if (Character.isLetter(next)) {
                if (COMMANDS.indexOf(next) < 0) break;
                command = next;
                in.advance();
                if (first && command != 'M' && command != 'm') break;
                if (command == 'Z' || command == 'z') {
                    if (open) out.close();
                    open = false;
                    x = startX;
                    y = startY;
                    previous = 'Z';
                    continue;
                }
            } else if (command == 0 || command == 'Z' || command == 'z') {
                break;
            }
            boolean relative = Character.isLowerCase(command);
            char upper = Character.toUpperCase(command);
            float[] v = new float[7];
            if (!in.numbers(upper, v)) break;
            // A command after a close starts a contour of its own, from the point the close left
            if (upper != 'M' && !open) {
                out.moveTo(startX, startY);
                open = true;
            }
            float ox = relative ? x : 0f, oy = relative ? y : 0f;
            switch (upper) {
                case 'M' -> {
                    x = ox + v[0];
                    y = oy + v[1];
                    out.moveTo(x, y);
                    startX = x;
                    startY = y;
                    open = true;
                    // More pairs after a moveto are linetos
                    command = relative ? 'l' : 'L';
                }
                case 'L' -> {
                    x = ox + v[0];
                    y = oy + v[1];
                    out.lineTo(x, y);
                }
                case 'H' -> {
                    x = (relative ? x : 0f) + v[0];
                    out.lineTo(x, y);
                }
                case 'V' -> {
                    y = (relative ? y : 0f) + v[0];
                    out.lineTo(x, y);
                }
                case 'C' -> {
                    lastCx = ox + v[2];
                    lastCy = oy + v[3];
                    out.cubicTo(ox + v[0], oy + v[1], lastCx, lastCy, ox + v[4], oy + v[5]);
                    x = ox + v[4];
                    y = oy + v[5];
                }
                case 'S' -> {
                    boolean smooth = previous == 'C' || previous == 'S';
                    float c1x = smooth ? 2 * x - lastCx : x, c1y = smooth ? 2 * y - lastCy : y;
                    lastCx = ox + v[0];
                    lastCy = oy + v[1];
                    out.cubicTo(c1x, c1y, lastCx, lastCy, ox + v[2], oy + v[3]);
                    x = ox + v[2];
                    y = oy + v[3];
                }
                case 'Q' -> {
                    lastCx = ox + v[0];
                    lastCy = oy + v[1];
                    out.quadTo(lastCx, lastCy, ox + v[2], oy + v[3]);
                    x = ox + v[2];
                    y = oy + v[3];
                }
                case 'T' -> {
                    boolean smooth = previous == 'Q' || previous == 'T';
                    lastCx = smooth ? 2 * x - lastCx : x;
                    lastCy = smooth ? 2 * y - lastCy : y;
                    out.quadTo(lastCx, lastCy, ox + v[0], oy + v[1]);
                    x = ox + v[0];
                    y = oy + v[1];
                }
                default -> {
                    float ex = ox + v[5], ey = oy + v[6];
                    if (v[0] == 0f || v[1] == 0f) out.lineTo(ex, ey);
                    else out.arcTo(Math.abs(v[0]), Math.abs(v[1]), v[2], v[3] != 0f, v[4] != 0f, ex, ey);
                    x = ex;
                    y = ey;
                }
            }
            previous = upper == 'M' ? 'M' : upper;
            first = false;
        }
        return out.build();
    }

    /**
     * The path data {@code t} of the way from one path to another, for animating a {@code d}. Null when their commands
     * differ, so nothing lies between them.
     *
     * <pre>{@code
     * SvgPathData.mix("M0 0 L10 0", "M0 0 L10 8", 0.5f);   // "M0.0 0.0L10.0 4.0"
     * SvgPathData.mix("M0 0 L10 0", "M0 0 H10", 0.5f);     // null
     * }</pre>
     *
     * An arc's two flags can't lie between {@code 0} and {@code 1}, so they switch halfway.
     */
    @Nullable
    public static String mix(String from, String to, float t) {
        Reader a = new Reader(from), b = new Reader(to);
        StringBuilder out = new StringBuilder();
        char command = 0, other = 0;
        while (true) {
            a.skipSeparators();
            b.skipSeparators();
            if (a.done() || b.done()) return a.done() && b.done() && out.length() > 0 ? out.toString() : null;
            command = a.command(command);
            other = b.command(other);
            if (command == 0 || command != other) return null;
            out.append(command);
            char upper = Character.toUpperCase(command);
            if (upper == 'Z') continue;
            float[] u = new float[7], v = new float[7];
            if (!a.numbers(upper, u) || !b.numbers(upper, v)) return null;
            for (int i = 0; i < count(upper); i++) {
                if (i > 0) out.append(' ');
                if (isFlag(upper, i)) out.append((t < 0.5f ? u[i] : v[i]) != 0f ? '1' : '0');
                else out.append(u[i] + (v[i] - u[i]) * t);
            }
        }
    }

    /** How many numbers follow a command each time. */
    private static int count(char upper) {
        return switch (upper) {
            case 'M', 'L', 'T' -> 2;
            case 'H', 'V' -> 1;
            case 'C' -> 6;
            case 'S', 'Q' -> 4;
            default -> 7;
        };
    }

    private static boolean isFlag(char upper, int index) {
        return upper == 'A' && (index == 3 || index == 4);
    }

    /** A cursor over the text: numbers and flags as SVG writes them, with no separator needed where it is clear. */
    private static final class Reader {
        private final String text;
        private int at;

        Reader(String text) {
            this.text = text;
        }

        boolean done() {
            return at >= text.length();
        }

        char peek() {
            return text.charAt(at);
        }

        void advance() {
            at++;
        }

        void skipSeparators() {
            while (at < text.length() && (Character.isWhitespace(text.charAt(at)) || text.charAt(at) == ',')) at++;
        }

        /** The command here, or the one that goes on where a number follows {@code last}'s; 0 for neither. */
        char command(char last) {
            char next = peek();
            if (Character.isLetter(next)) {
                at++;
                return COMMANDS.indexOf(next) < 0 ? 0 : next;
            }
            return switch (last) {
                case 'M' -> 'L';
                case 'm' -> 'l';
                case 'Z', 'z' -> 0;
                default -> last;
            };
        }

        /** Reads one command's numbers; false where they go wrong. */
        boolean numbers(char upper, float[] into) {
            for (int i = 0; i < count(upper); i++) {
                if (!(isFlag(upper, i) ? flag(into, i) : number(into, i))) return false;
            }
            return true;
        }

        boolean flag(float[] into, int index) {
            skipSeparators();
            if (done() || peek() != '0' && peek() != '1') return false;
            into[index] = peek() - '0';
            at++;
            return true;
        }

        boolean number(float[] into, int index) {
            skipSeparators();
            int from = at, i = at;
            if (i < text.length() && (text.charAt(i) == '+' || text.charAt(i) == '-')) i++;
            int digits = 0;
            while (i < text.length() && Character.isDigit(text.charAt(i))) {
                i++;
                digits++;
            }
            if (i < text.length() && text.charAt(i) == '.') {
                i++;
                while (i < text.length() && Character.isDigit(text.charAt(i))) {
                    i++;
                    digits++;
                }
            }
            if (digits == 0) return false;
            if (i < text.length() && (text.charAt(i) == 'e' || text.charAt(i) == 'E')) {
                int e = i + 1;
                if (e < text.length() && (text.charAt(e) == '+' || text.charAt(e) == '-')) e++;
                int expDigits = 0;
                while (e < text.length() && Character.isDigit(text.charAt(e))) {
                    e++;
                    expDigits++;
                }
                if (expDigits > 0) i = e;
            }
            try {
                into[index] = Float.parseFloat(text.substring(from, i));
            } catch (NumberFormatException wrong) {
                return false;
            }
            at = i;
            return true;
        }
    }
}
