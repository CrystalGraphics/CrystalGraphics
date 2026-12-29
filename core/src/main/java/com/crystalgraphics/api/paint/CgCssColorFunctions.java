package com.crystalgraphics.api.paint;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * CSS Color 4 and 5's colour functions that {@link CgColor#css} reads beyond hex, {@code rgb()}, {@code hsl()},
 * {@code oklab()} and {@code oklch()}: {@code hwb()}, {@code lab()}, {@code lch()}, {@code color()},
 * {@code color-mix()}, and relative colours ({@code oklch(from gold l c 200)}) with {@code calc()} in their channels.
 *
 * <pre>{@code
 * CgCssColorFunctions.parse("hwb(40 20% 10%)");                         // a gold
 * CgCssColorFunctions.parse("color-mix(in oklch, gold 40%, blue)");     // 40% gold, 60% blue, mixed in OKLCH
 * CgCssColorFunctions.parse("oklch(from gold calc(l - 0.1) c h)");      // gold, a little darker
 * CgCssColorFunctions.parse("color(display-p3 1 0.5 0 / 80%)");         // an orange past sRGB's gamut
 * CgCssColorFunctions.parse("color(from gold srgb-linear r g b)");      // x y z in the xyz spaces
 * CgCssColorFunctions.parse("rgb(1 2 3)");                              // null: CgColor's own forms
 * }</pre>
 *
 * <ul>
 *   <li>Answers a linear colour, unclamped: a colour outside sRGB is kept until it is packed.</li>
 *   <li>A channel may be {@code none}, which counts as 0, except that {@code color-mix()} takes the other colour's. It
 *       stays missing through a conversion, in the channel that means the same: a hue, a lightness, a red.</li>
 *   <li>{@code calc()} takes {@code infinity} and {@code NaN}. In a relative colour a channel name is a number, so
 *       {@code calc(r + 10%)} is refused, as in CSS.</li>
 *   <li>{@code color()}'s spaces: {@code srgb}, {@code srgb-linear}, {@code display-p3}, {@code display-p3-linear}, {@code a98-rgb},
 *       {@code prophoto-rgb}, {@code rec2020}, {@code xyz}, {@code xyz-d50}, {@code xyz-d65}; no commas.</li>
 * </ul>
 *
 * <p>The colour-space conversions are ported from the CSS Color 4 specification's sample code
 * ({@code conversions.js} and {@code hwbToRgb.js}, W3C Software and Document License). Mixing follows CSS Color 5's
 * {@code color-mix()}: premultiplied, the hue the shorter way round unless told otherwise.</p>
 */
final class CgCssColorFunctions {

    private CgCssColorFunctions() {
    }

    private enum Space {
        RGB(false, -1, 255, 255, 255), HSL(true, 0, 0, 100, 100), HWB(true, 0, 0, 100, 100),
        LAB(false, -1, 100, 125, 125), LCH(true, 2, 100, 150, 0), OKLAB(false, -1, 1, 0.4, 0.4),
        OKLCH(true, 2, 1, 0.4, 0), SRGB(false, -1, 1, 1, 1), SRGB_LINEAR(false, -1, 1, 1, 1),
        DISPLAY_P3(false, -1, 1, 1, 1), DISPLAY_P3_LINEAR(false, -1, 1, 1, 1), A98_RGB(false, -1, 1, 1, 1), PROPHOTO_RGB(false, -1, 1, 1, 1),
        REC2020(false, -1, 1, 1, 1), XYZ_D65(false, -1, 1, 1, 1), XYZ_D50(false, -1, 1, 1, 1);

        final boolean polar;
        final int hue;
        /** What {@code 100%} is in each channel. */
        final double[] percent;

        Space(boolean polar, int hue, double p0, double p1, double p2) {
            this.polar = polar;
            this.hue = hue;
            this.percent = new double[]{p0, p1, p2};
        }

        /** The names a relative colour's channels are read by. */
        String[] channels() {
            return switch (this) {
                case RGB, SRGB, SRGB_LINEAR, DISPLAY_P3, DISPLAY_P3_LINEAR, A98_RGB, PROPHOTO_RGB, REC2020 -> new String[]{"r", "g", "b"};
                case HSL -> new String[]{"h", "s", "l"};
                case HWB -> new String[]{"h", "w", "b"};
                case LAB, OKLAB -> new String[]{"l", "a", "b"};
                case LCH, OKLCH -> new String[]{"l", "c", "h"};
                default -> new String[]{"x", "y", "z"};
            };
        }
    }

    /** Set while a colour is read to be packed, its parts too: there is no lightness past white to keep. */
    private static final ThreadLocal<Boolean> PACKING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /** {@link #parse} for a packed colour. */
    static CgColor packing(String value) {
        boolean was = PACKING.get();
        PACKING.set(Boolean.TRUE);
        try {
            return parse(value);
        } finally {
            PACKING.set(was);
        }
    }

    /** The colour, linear and unclamped, or null when {@code value} is none of these functions. */
    static CgColor parse(String value) {
        String v = value.trim().toLowerCase(Locale.ROOT);
        int open = v.indexOf('(');
        if (open <= 0 || !v.endsWith(")")) return null;
        String name = v.substring(0, open).trim();
        String inside = v.substring(open + 1, v.length() - 1).trim();
        if (name.equals("color-mix")) return mix(inside);
        if (name.equals("contrast-color")) return contrasting(inside);
        if (name.equals("color")) return color(inside);
        if (name.equals("alpha")) return faded(inside);
        Space space = functionSpace(name);
        if (space == null) return null;
        boolean relative = inside.startsWith("from ");
        boolean own = space == Space.HWB || space == Space.LAB || space == Space.LCH || space == Space.OKLAB || space == Space.OKLCH;
        // CgColor reads the other functions itself, but not with a missing channel
        if (!relative && !own && !split(inside).contains("none") && inside.indexOf('(') < 0) return null;
        if (!relative) {
            List<String> written = split(inside);
            // The comma syntax writes its alpha with no slash
            if (written.size() == 4 && !written.contains("/")) written.add(3, "/");
            return absolute(space, written);
        }
        List<String> parts = split(inside.substring(5));
        if (parts.isEmpty()) throw new IllegalArgumentException("not a CSS colour: " + value);
        return relative(space, parts.get(0), parts.subList(1, parts.size()));
    }

    /** {@code alpha(from <colour> / <alpha>)}: that colour, with another alpha. */
    private static CgColor faded(String inside) {
        List<String> parts = split(inside);
        if (topLevelCommas(inside).size() > 1 || parts.size() != 4 || !parts.get(2).equals("/")
                || !parts.get(0).equals("from")) {
            throw new IllegalArgumentException("alpha() is 'from <colour> / <alpha>': " + inside);
        }
        CgColor origin = CgColor.css(parts.get(1));
        double a = alpha(parts.get(3), Map.of("alpha", (double) origin.a()));
        return new CgColor(origin.r(), origin.g(), origin.b(), Double.isNaN(a) ? 0 : (float) a);
    }

    /** {@code contrast-color(<colour>)}: black or white, whichever reads better on it, white where they tie. */
    private static CgColor contrasting(String inside) {
        CgColor on = CgColor.css(inside);
        return on.contrast(CgColor.WHITE) >= on.contrast(CgColor.BLACK) ? CgColor.WHITE : CgColor.BLACK;
    }

    /** {@code color([from <colour>] <space> c c c [/ alpha])}. */
    private static CgColor color(String inside) {
        // split() reads a comma as a gap, and color() has none
        if (topLevelCommas(inside).size() > 1) throw new IllegalArgumentException("color() takes no commas: " + inside);
        List<String> parts = split(inside);
        boolean relative = !parts.isEmpty() && parts.get(0).equals("from");
        int at = relative ? 2 : 0;
        Space space = parts.size() > at ? predefined(parts.get(at)) : null;
        if (space == null) throw new IllegalArgumentException("color() needs a colour space: " + inside);
        List<String> channels = parts.subList(at + 1, parts.size());
        return relative ? relative(space, parts.get(1), channels) : absolute(space, channels);
    }

    /** The space {@code color()} names, or null. */
    private static Space predefined(String name) {
        return switch (name) {
            case "srgb" -> Space.SRGB;
            case "srgb-linear" -> Space.SRGB_LINEAR;
            case "display-p3" -> Space.DISPLAY_P3;
            case "display-p3-linear" -> Space.DISPLAY_P3_LINEAR;
            case "a98-rgb" -> Space.A98_RGB;
            case "prophoto-rgb" -> Space.PROPHOTO_RGB;
            case "rec2020" -> Space.REC2020;
            case "xyz", "xyz-d65" -> Space.XYZ_D65;
            case "xyz-d50" -> Space.XYZ_D50;
            default -> null;
        };
    }

    private static Space functionSpace(String name) {
        return switch (name) {
            case "rgb", "rgba" -> Space.RGB;
            case "hsl", "hsla" -> Space.HSL;
            case "hwb" -> Space.HWB;
            case "lab" -> Space.LAB;
            case "lch" -> Space.LCH;
            case "oklab" -> Space.OKLAB;
            case "oklch" -> Space.OKLCH;
            default -> null;
        };
    }

    // ── Reading ─────────────────────────────────────────────────────────────

    /** {@code hwb(h w b / alpha)}, {@code lab(...)}, {@code lch(...)} or a {@code color()}'s channels, written out. */
    private static CgColor absolute(Space space, List<String> parts) {
        double[] c = channels(space, parts);
        return toColor(space, c, c[3]);
    }

    /** {@code absolute}'s channels and alpha, a missing one {@code NaN}. */
    private static double[] channels(Space space, List<String> parts) {
        int slash = parts.indexOf("/");
        List<String> channels = slash < 0 ? parts : parts.subList(0, slash);
        if (channels.size() != 3 || slash >= 0 && parts.size() != slash + 2) {
            throw new IllegalArgumentException("not a CSS colour's channels: " + parts);
        }
        double[] c = new double[4];
        for (int i = 0; i < 3; i++) c[i] = channel(space, i, channels.get(i), null);
        c[3] = slash < 0 ? 1 : alpha(parts.get(slash + 1), null);
        return c;
    }

    /** {@code oklch(from <colour> l c h / alpha)}: the colour's own channels, named, changed by what is written. */
    private static CgColor relative(Space space, String from, List<String> after) {
        double[] c = relativeChannels(space, from, after);
        return toColor(space, c, c[3]);
    }

    /** {@code relative}'s channels and alpha, a missing one {@code NaN}: a name keeps what it names missing. */
    private static double[] relativeChannels(Space space, String from, List<String> after) {
        double[] own = components(space, from);
        String[] names = space.channels();
        Map<String, Double> named = new HashMap<>();
        for (int i = 0; i < 3; i++) named.put(names[i], own[i]);
        named.put("alpha", own[3]);

        int slash = after.indexOf("/");
        List<String> channels = slash < 0 ? after : after.subList(0, slash);
        if (channels.size() != 3 || slash >= 0 && after.size() != slash + 2) {
            throw new IllegalArgumentException("not a CSS colour: from " + from + " " + after);
        }
        double[] c = new double[4];
        for (int i = 0; i < 3; i++) c[i] = channel(space, i, channels.get(i), named);
        c[3] = slash < 0 ? own[3] : alpha(after.get(slash + 1), named);
        return c;
    }

    /** One channel: a number, a percentage of its reference, a hue's angle, {@code none}, a name or {@code calc()}. */
    private static double channel(Space space, int index, String token, Map<String, Double> named) {
        if (token.equals("none")) return Double.NaN;
        double value;
        if (named != null && named.containsKey(token)) {
            value = named.get(token);
        } else if (token.endsWith(")")) {
            value = new Calc(token, present(named), space.percent[index]).read();
            // CSS reads NaN as 0, and holds an infinite channel to its range
            if (Double.isNaN(value) || space.hue == index && Double.isInfinite(value)) return 0;
            if (Double.isInfinite(value)) value = Math.signum(value) * space.percent[index];
        } else if (space.hue == index) {
            return angle(token);
        } else {
            value = token.endsWith("%") ? number(token.substring(0, token.length() - 1)) / 100 * space.percent[index]
                    : number(token);
        }
        // Lightness and chroma are held to their range as they are read, save that OKLab may pass white unless it is
        // to be packed: it is how an HDR colour is written
        boolean labLike = space == Space.LAB || space == Space.OKLAB, lchLike = space == Space.LCH || space == Space.OKLCH;
        if (index == 0 && (labLike || lchLike)) {
            double white = space == Space.LAB || space == Space.LCH ? 100 : PACKING.get() ? 1 : Double.MAX_VALUE;
            return Math.max(0, Math.min(white, value));
        }
        return index == 1 && lchLike ? Math.max(0, value) : value;
    }

    /** The names as {@code calc()} reads them, where a missing channel is 0. */
    private static Map<String, Double> present(Map<String, Double> named) {
        if (named == null) return Map.of();
        Map<String, Double> out = new HashMap<>(named);
        out.replaceAll((name, value) -> Double.isNaN(value) ? 0 : value);
        return out;
    }

    private static double alpha(String token, Map<String, Double> named) {
        if (token.equals("none")) return Double.NaN;
        if (named != null && named.containsKey(token)) return named.get(token);
        if (token.endsWith(")")) {
            double value = new Calc(token, present(named), 1).read();
            return Double.isNaN(value) ? 0 : clamp01(value);
        }
        double a = token.endsWith("%") ? number(token.substring(0, token.length() - 1)) / 100 : number(token);
        return clamp01(a);
    }

    private static double angle(String t) {
        if (t.endsWith("deg")) return number(t.substring(0, t.length() - 3));
        if (t.endsWith("grad")) return number(t.substring(0, t.length() - 4)) * 0.9;
        if (t.endsWith("rad")) return Math.toDegrees(number(t.substring(0, t.length() - 3)));
        if (t.endsWith("turn")) return number(t.substring(0, t.length() - 4)) * 360;
        return number(t);
    }

    private static double number(String t) {
        return Double.parseDouble(t);
    }

    /** Words, bracketed groups and slashes, at the top level: {@code calc(l - 0.1)} stays one. */
    static List<String> split(String text) {
        List<String> out = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '(') depth++;
            if (ch == ')') depth--;
            boolean gap = depth == 0 && (Character.isWhitespace(ch) || ch == ',');
            if (depth == 0 && ch == '/') {
                if (word.length() > 0) out.add(word.toString());
                word.setLength(0);
                out.add("/");
            } else if (gap) {
                if (word.length() > 0) out.add(word.toString());
                word.setLength(0);
            } else {
                word.append(ch);
            }
        }
        if (word.length() > 0) out.add(word.toString());
        if (depth != 0) throw new IllegalArgumentException("unbalanced brackets: " + text);
        return out;
    }

    // ── color-mix() ─────────────────────────────────────────────────────────

    private static final Pattern NO_ALPHA = Pattern.compile("/\\s*none\\s*\\)\\s*$");

    /**
     * {@code [in <space> [<method> hue],] <colour> [<p>], ...}: one colour or more, each mixed into what the ones before
     * it came to, by their shares. Colours with no share split what the others leave.
     */
    private static CgColor mix(String inside) {
        List<String> args = topLevelCommas(inside);
        // The space may be left out, for oklab
        if (!args.get(0).trim().startsWith("in ")) args.add(0, "in oklab");
        if (args.size() < 2) throw new IllegalArgumentException("color-mix() takes a colour or more");
        String[] how = args.get(0).trim().split("\\s+");
        if (how.length < 2 || !how[0].equals("in")) throw new IllegalArgumentException("color-mix() starts with 'in'");
        Space space = mixSpace(how[1]);
        String method = "shorter";
        if (how.length == 4 && how[3].equals("hue") && space.polar) method = how[2];
        else if (how.length != 2) throw new IllegalArgumentException("color-mix(): " + args.get(0));

        List<Object[]> colours = new ArrayList<>(args.size() - 1);
        double written = 0;
        int unshared = 0;
        for (int i = 1; i < args.size(); i++) {
            Object[] each = colourAndShare(args.get(i));
            colours.add(each);
            if (each[1] == null) unshared++;
            else written += (Double) each[1];
        }
        double left = unshared == 0 ? 0 : Math.max(0, 1 - written) / unshared;

        double[] mixed = components(space, (String) colours.get(0)[2]);
        double sum = share(colours.get(0), left), t = 0;
        for (int i = 1; i < colours.size(); i++) {
            double next = share(colours.get(i), left);
            sum += next;
            // Two shares of nothing keep the even mix's colour, unseen
            t = sum <= 0 ? 0.5 : next / sum;
            mixed = mixTwo(space, method, mixed, components(space, (String) colours.get(i)[2]), t);
        }
        for (int i = 0; i < 3; i++) {
            // Missing from every colour, it is 0 on both sides, which `longer hue` still goes all the way round
            if (Double.isNaN(mixed[i])) mixed[i] = i == space.hue && colours.size() > 1 ? hue(0, 0, t, method) : 0;
        }
        double alpha = Double.isNaN(mixed[3]) ? 0 : mixed[3] * Math.min(1, sum);
        return toColor(space, mixed, alpha);
    }

    private static double share(Object[] colour, double otherwise) {
        return colour[1] == null ? otherwise : (Double) colour[1];
    }

    /** {@code x} towards {@code y} by {@code t}, premultiplied: channels and alpha, a missing one {@code NaN}. */
    private static double[] mixTwo(Space space, String method, double[] x, double[] y, double t) {
        // A missing channel takes the other colour's
        for (int i = 0; i < 3; i++) {
            if (Double.isNaN(x[i])) x[i] = y[i];
            if (Double.isNaN(y[i])) y[i] = x[i];
        }
        // A missing alpha takes the other colour's, as a missing channel does; with both missing nothing is premultiplied
        boolean unseen = Double.isNaN(x[3]) && Double.isNaN(y[3]);
        double alphaA = unseen ? 1 : Double.isNaN(x[3]) ? y[3] : x[3], alphaB = unseen ? 1 : Double.isNaN(y[3]) ? alphaA : y[3];
        double alpha = alphaA + (alphaB - alphaA) * t;
        double[] out = new double[4];
        for (int i = 0; i < 3; i++) {
            if (i == space.hue) {
                out[i] = hue(x[i], y[i], t, method);
            } else {
                double px = x[i] * alphaA, py = y[i] * alphaB;
                double mixed = px + (py - px) * t;
                out[i] = alpha == 0 ? mixed : mixed / alpha;
            }
        }
        out[3] = unseen ? Double.NaN : alpha;
        return out;
    }

    private static Space mixSpace(String name) {
        Space predefined = predefined(name);
        if (predefined != null) return predefined;
        return switch (name) {
            case "hsl" -> Space.HSL;
            case "hwb" -> Space.HWB;
            case "lab" -> Space.LAB;
            case "lch" -> Space.LCH;
            case "oklab" -> Space.OKLAB;
            case "oklch" -> Space.OKLCH;
            default -> throw new IllegalArgumentException("color-mix() can't mix in '" + name + "'");
        };
    }

    /** {@code gold 40%} or {@code 40% gold}: the colour and its share, 0 to 1, or a null share. */
    private static Object[] colourAndShare(String arg) {
        List<String> parts = split(arg.trim());
        if (parts.size() == 1) return new Object[]{CgColor.css(parts.get(0)), null, parts.get(0)};
        if (parts.size() != 2) throw new IllegalArgumentException("color-mix(): " + arg);
        boolean shareFirst = parts.get(0).endsWith("%");
        String share = shareFirst ? parts.get(0) : parts.get(1);
        if (!share.endsWith("%")) throw new IllegalArgumentException("color-mix(): " + arg);
        double p = number(share.substring(0, share.length() - 1)) / 100;
        if (p < 0 || p > 1) throw new IllegalArgumentException("color-mix(): a share is 0% to 100%: " + arg);
        String colour = shareFirst ? parts.get(1) : parts.get(0);
        return new Object[]{CgColor.css(colour), p, colour};
    }

    // ── Missing channels ────────────────────────────────────────────────────

    /** A colour function's own space, and its channels and alpha with a missing one {@code NaN}. */
    private record Written(Space space, double[] c) {
    }

    /**
     * {@code css}'s channels and alpha in {@code space}, a missing one {@code NaN}: as written where it is written in
     * that space, else converted, the missing carried to the channel that means the same (CSS Color 4 §12.2).
     */
    private static double[] components(Space space, String css) {
        Written written = written(css.trim().toLowerCase(Locale.ROOT));
        CgColor colour = CgColor.css(css);
        double[] out;
        if (written != null && written.space == space) {
            out = written.c.clone();
        } else {
            double[] own = fromLinear(space, colour);
            out = new double[]{own[0], own[1], own[2], colour.a()};
            if (written != null) carry(unhued(written), space, out);
        }
        // alpha() has no channels of its own to carry
        if (NO_ALPHA.matcher(css).find()) out[3] = Double.NaN;
        return out;
    }

    /** {@code written} with the hue of a colourless one missing, which it is once converted (CSS Color 4 §4.4.1). */
    private static Written unhued(Written written) {
        double colourless = written.space == Space.LCH ? 0.0015 : written.space == Space.OKLCH ? 0.000004 : -1;
        if (!(written.c[1] <= colourless)) return written;
        double[] c = written.c.clone();
        c[2] = Double.NaN;
        return new Written(written.space, c);
    }

    /** Null for a hex, a name, or a function that only answers with a colour, as {@code color-mix()} does. */
    private static Written written(String v) {
        int open = v.indexOf('(');
        if (open <= 0 || !v.endsWith(")")) return null;
        String name = v.substring(0, open).trim();
        List<String> parts = split(v.substring(open + 1, v.length() - 1).trim());
        boolean relative = !parts.isEmpty() && parts.get(0).equals("from");
        if (name.equals("color")) {
            int at = relative ? 2 : 0;
            Space space = parts.size() > at ? predefined(parts.get(at)) : null;
            if (space == null) return null;
            List<String> after = parts.subList(at + 1, parts.size());
            return new Written(space, relative ? relativeChannels(space, parts.get(1), after) : channels(space, after));
        }
        Space space = functionSpace(name);
        if (space == null) return null;
        if (relative) {
            return parts.size() < 2 ? null : new Written(space, relativeChannels(space, parts.get(1), parts.subList(2, parts.size())));
        }
        // The comma syntax writes its alpha with no slash
        if (parts.size() == 4 && !parts.contains("/")) parts.add(3, "/");
        double[] c = channels(space, parts);
        for (int i = 0; space == Space.RGB && i < 3; i++) {
            if (!Double.isNaN(c[i])) c[i] = Math.max(0, Math.min(255, c[i]));
        }
        return new Written(space, c);
    }

    private static final int RED = 1, GREEN = 2, BLUE = 4, LIGHTNESS = 8, COLOURFULNESS = 16, HUE = 32, GREEN_RED = 64,
            BLUE_YELLOW = 128, WHITENESS = 256, BLACKNESS = 512;

    /** What each channel of {@code space} measures: the same measure in another space is the analogous channel. */
    private static int[] measures(Space space) {
        return switch (space) {
            case HSL -> new int[]{HUE, COLOURFULNESS, LIGHTNESS};
            case HWB -> new int[]{HUE, WHITENESS, BLACKNESS};
            case LAB, OKLAB -> new int[]{LIGHTNESS, GREEN_RED, BLUE_YELLOW};
            case LCH, OKLCH -> new int[]{LIGHTNESS, COLOURFULNESS, HUE};
            default -> new int[]{RED, GREEN, BLUE};
        };
    }

    private static void carry(Written from, Space to, double[] out) {
        int[] theirs = measures(from.space), mine = measures(to);
        int missing = 0;
        for (int i = 0; i < 3; i++) {
            if (Double.isNaN(from.c[i])) missing |= theirs[i];
        }
        // Two channels that only make sense together carry to the two that say the same
        if ((missing & (GREEN_RED | BLUE_YELLOW)) == (GREEN_RED | BLUE_YELLOW)) missing |= COLOURFULNESS | HUE;
        if ((missing & (COLOURFULNESS | HUE)) == (COLOURFULNESS | HUE)) missing |= GREEN_RED | BLUE_YELLOW;
        if ((missing & (WHITENESS | BLACKNESS)) == (WHITENESS | BLACKNESS)) missing |= COLOURFULNESS | LIGHTNESS;
        if ((missing & (COLOURFULNESS | LIGHTNESS)) == (COLOURFULNESS | LIGHTNESS)) {
            missing |= WHITENESS | BLACKNESS;
        }
        if (Double.isNaN(from.c[0]) && Double.isNaN(from.c[1]) && Double.isNaN(from.c[2])) missing = ~0;
        for (int i = 0; i < 3; i++) {
            if ((missing & mine[i]) != 0) out[i] = Double.NaN;
        }
        if (Double.isNaN(from.c[3])) out[3] = Double.NaN;
    }

    private static List<String> topLevelCommas(String text) {
        List<String> out = new ArrayList<>();
        int depth = 0, from = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '(') depth++;
            else if (ch == ')') depth--;
            else if (ch == ',' && depth == 0) {
                out.add(text.substring(from, i));
                from = i + 1;
            }
        }
        out.add(text.substring(from));
        return out;
    }

    /** CSS Color 4's hue interpolation methods. */
    private static double hue(double from, double to, double t, String method) {
        from = ((from % 360) + 360) % 360;
        to = ((to % 360) + 360) % 360;
        double d = to - from;
        switch (method) {
            case "shorter" -> { if (d > 180) from += 360; else if (d < -180) to += 360; }
            case "longer" -> { if (d > 0 && d < 180) from += 360; else if (d > -180 && d <= 0) to += 360; }
            case "increasing" -> { if (d < 0) to += 360; }
            case "decreasing" -> { if (d > 0) from += 360; }
            default -> throw new IllegalArgumentException("color-mix(): no '" + method + " hue'");
        }
        return from + (to - from) * t;
    }

    // ── Spaces ──────────────────────────────────────────────────────────────

    private static CgColor toColor(Space space, double[] c, double alpha) {
        double[] z = new double[3];
        for (int i = 0; i < 3; i++) z[i] = Double.isNaN(c[i]) ? 0 : c[i];
        double[] lin = toLinear(space, z);
        return new CgColor((float) lin[0], (float) lin[1], (float) lin[2], Double.isNaN(alpha) ? 0 : (float) clamp01(alpha));
    }

    /** Linear sRGB, unclamped. */
    private static double[] toLinear(Space space, double[] c) {
        return switch (space) {
            case RGB -> linear(new double[]{c[0] / 255, c[1] / 255, c[2] / 255});
            case SRGB -> linear(c);
            case SRGB_LINEAR -> c;
            case DISPLAY_P3 -> xyzD65ToLinear(times(P3_TO_XYZ, linear(c)));
            case DISPLAY_P3_LINEAR -> xyzD65ToLinear(times(P3_TO_XYZ, c));
            case A98_RGB -> xyzD65ToLinear(times(A98_TO_XYZ, power(c, 563.0 / 256)));
            case PROPHOTO_RGB -> xyzD65ToLinear(d50ToD65(times(PROPHOTO_TO_XYZ_D50, prophotoLinear(c))));
            case REC2020 -> xyzD65ToLinear(times(REC2020_TO_XYZ, power(c, 2.4)));
            case HSL -> linear(hslToRgb(c[0], c[1] / 100, c[2] / 100));
            case HWB -> linear(hwbToRgb(c[0], c[1] / 100, c[2] / 100));
            case LAB -> xyzD65ToLinear(d50ToD65(labToXyzD50(c)));
            case LCH -> xyzD65ToLinear(d50ToD65(labToXyzD50(polarToRect(c))));
            case OKLAB -> oklabToLinear(c);
            case OKLCH -> oklabToLinear(polarToRect(c));
            case XYZ_D65 -> xyzD65ToLinear(c);
            case XYZ_D50 -> xyzD65ToLinear(d50ToD65(c));
        };
    }

    /** The colour's channels in {@code space}; a hue that doesn't matter, as in a grey, is {@code NaN}. */
    private static double[] fromLinear(Space space, CgColor colour) {
        double[] lin = {colour.r(), colour.g(), colour.b()};
        return switch (space) {
            case RGB -> { double[] s = gamma(lin); yield new double[]{s[0] * 255, s[1] * 255, s[2] * 255}; }
            case SRGB -> gamma(lin);
            case SRGB_LINEAR -> lin;
            case DISPLAY_P3 -> gamma(times(XYZ_TO_P3, linearToXyzD65(lin)));
            case DISPLAY_P3_LINEAR -> times(XYZ_TO_P3, linearToXyzD65(lin));
            case A98_RGB -> power(times(XYZ_TO_A98, linearToXyzD65(lin)), 256.0 / 563);
            case PROPHOTO_RGB -> prophotoGamma(times(XYZ_D50_TO_PROPHOTO, d65ToD50(linearToXyzD65(lin))));
            case REC2020 -> power(times(XYZ_TO_REC2020, linearToXyzD65(lin)), 1 / 2.4);
            case HSL -> rgbToHsl(gamma(lin));
            case HWB -> rgbToHwb(gamma(lin));
            case LAB -> xyzD50ToLab(d65ToD50(linearToXyzD65(lin)));
            case LCH -> rectToPolar(xyzD50ToLab(d65ToD50(linearToXyzD65(lin))), 0.0015);
            case OKLAB -> linearToOklab(lin);
            case OKLCH -> rectToPolar(linearToOklab(lin), 0.000004);
            case XYZ_D65 -> linearToXyzD65(lin);
            case XYZ_D50 -> d65ToD50(linearToXyzD65(lin));
        };
    }

    private static double[] linear(double[] rgb) {
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            double v = rgb[i], abs = Math.abs(v);
            out[i] = abs <= 0.04045 ? v / 12.92 : Math.signum(v) * Math.pow((abs + 0.055) / 1.055, 2.4);
        }
        return out;
    }

    private static double[] gamma(double[] lin) {
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            double v = lin[i], abs = Math.abs(v);
            out[i] = abs > 0.0031308 ? Math.signum(v) * (1.055 * Math.pow(abs, 1 / 2.4) - 0.055) : 12.92 * v;
        }
        return out;
    }

    private static double[] hslToRgb(double h, double s, double l) {
        h = ((h % 360) + 360) % 360;
        double[] out = new double[3];
        int[] n = {0, 8, 4};
        for (int i = 0; i < 3; i++) {
            double k = (n[i] + h / 30) % 12;
            double a = s * Math.min(l, 1 - l);
            out[i] = l - a * Math.max(-1, Math.min(Math.min(k - 3, 9 - k), 1));
        }
        return out;
    }

    private static double[] hwbToRgb(double h, double w, double b) {
        if (w + b >= 1) {
            double gray = w / (w + b);
            return new double[]{gray, gray, gray};
        }
        double[] rgb = hslToRgb(h, 1, 0.5);
        for (int i = 0; i < 3; i++) rgb[i] = rgb[i] * (1 - w - b) + w;
        return rgb;
    }

    private static double[] rgbToHsl(double[] rgb) {
        double max = Math.max(rgb[0], Math.max(rgb[1], rgb[2])), min = Math.min(rgb[0], Math.min(rgb[1], rgb[2]));
        double l = (max + min) / 2, d = max - min;
        double s = d == 0 || l == 0 || l == 1 ? 0 : (max - l) / Math.min(l, 1 - l);
        double h = d == 0 ? Double.NaN : hueOf(rgb, max, d);
        // Far outside sRGB the saturation comes out negative: the same colour is the opposite hue's, positive
        if (s < 0) {
            s = -s;
            h = (h + 180) % 360;
        }
        return new double[]{h, s * 100, l * 100};
    }

    private static double[] rgbToHwb(double[] rgb) {
        double max = Math.max(rgb[0], Math.max(rgb[1], rgb[2])), min = Math.min(rgb[0], Math.min(rgb[1], rgb[2]));
        double d = max - min;
        return new double[]{d == 0 ? Double.NaN : hueOf(rgb, max, d), min * 100, (1 - max) * 100};
    }

    private static double hueOf(double[] rgb, double max, double d) {
        double h;
        if (max == rgb[0]) h = (rgb[1] - rgb[2]) / d + (rgb[1] < rgb[2] ? 6 : 0);
        else if (max == rgb[1]) h = (rgb[2] - rgb[0]) / d + 2;
        else h = (rgb[0] - rgb[1]) / d + 4;
        return h * 60;
    }

    private static double[] polarToRect(double[] lch) {
        double rad = Math.toRadians(lch[2]);
        return new double[]{lch[0], lch[1] * Math.cos(rad), lch[1] * Math.sin(rad)};
    }

    private static double[] rectToPolar(double[] lab, double powerless) {
        double c = Math.hypot(lab[1], lab[2]);
        double h = Math.toDegrees(Math.atan2(lab[2], lab[1]));
        if (h < 0) h += 360;
        return new double[]{lab[0], c, c <= powerless ? Double.NaN : h};
    }

    // From conversions.js: sRGB's own white, D65; Lab's, D50; Bradford between them

    private static final double[] D50 = {0.3457 / 0.3585, 1.0, (1.0 - 0.3457 - 0.3585) / 0.3585};

    private static double[] linearToXyzD65(double[] rgb) {
        return times(new double[][]{
                {506752.0 / 1228815, 87881.0 / 245763, 12673.0 / 70218},
                {87098.0 / 409605, 175762.0 / 245763, 12673.0 / 175545},
                {7918.0 / 409605, 87881.0 / 737289, 1001167.0 / 1053270}}, rgb);
    }

    private static double[] xyzD65ToLinear(double[] xyz) {
        return times(new double[][]{
                {12831.0 / 3959, -329.0 / 214, -1974.0 / 3959},
                {-851781.0 / 878810, 1648619.0 / 878810, 36519.0 / 878810},
                {705.0 / 12673, -2585.0 / 12673, 705.0 / 667}}, xyz);
    }

    private static double[] d65ToD50(double[] xyz) {
        return times(new double[][]{
                {1.0479297925449969, 0.022946870601609652, -0.05019226628920524},
                {0.02962780877005599, 0.9904344267538799, -0.017073799063418826},
                {-0.009243040646204504, 0.015055191490298152, 0.7518742814281371}}, xyz);
    }

    private static double[] d50ToD65(double[] xyz) {
        return times(new double[][]{
                {0.955473421488075, -0.02309845494876471, 0.06325924320057072},
                {-0.0283697093338637, 1.0099953980813041, 0.021041441191917323},
                {0.012314014864481998, -0.020507649298898964, 1.330365926242124}}, xyz);
    }

    private static double[] xyzD50ToLab(double[] xyz) {
        double e = 216.0 / 24389, k = 24389.0 / 27;
        double[] f = new double[3];
        for (int i = 0; i < 3; i++) {
            double v = xyz[i] / D50[i];
            f[i] = v > e ? Math.cbrt(v) : (k * v + 16) / 116;
        }
        return new double[]{116 * f[1] - 16, 500 * (f[0] - f[1]), 200 * (f[1] - f[2])};
    }

    private static double[] labToXyzD50(double[] lab) {
        double k = 24389.0 / 27, e = 216.0 / 24389;
        double l116 = lab[0] / 116, a500 = lab[1] / 500, b200 = lab[2] / 200;
        double f1 = l116 + 16.0 / 116, f0 = f1 + a500, f2 = f1 - b200;
        double[] xyz = {
                Math.pow(f0, 3) > e ? Math.pow(f0, 3) : (l116 + a500) * (116 / k),
                lab[0] > k * e ? Math.pow((lab[0] + 16) / 116, 3) : lab[0] / k,
                Math.pow(f2, 3) > e ? Math.pow(f2, 3) : (l116 - b200) * (116 / k)};
        for (int i = 0; i < 3; i++) xyz[i] *= D50[i];
        return xyz;
    }

    // The wider spaces color() names, from conversions.js

    /** A power curve, mirrored for negative values. */
    private static double[] power(double[] rgb, double exponent) {
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) out[i] = Math.signum(rgb[i]) * Math.pow(Math.abs(rgb[i]), exponent);
        return out;
    }

    private static double[] prophotoLinear(double[] rgb) {
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            double v = rgb[i], abs = Math.abs(v);
            out[i] = abs <= 16.0 / 512 ? v / 16 : Math.signum(v) * Math.pow(abs, 1.8);
        }
        return out;
    }

    private static double[] prophotoGamma(double[] lin) {
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            double v = lin[i], abs = Math.abs(v);
            out[i] = abs >= 1.0 / 512 ? Math.signum(v) * Math.pow(abs, 1 / 1.8) : 16 * v;
        }
        return out;
    }

    private static final double[][] P3_TO_XYZ = {
            {608311.0 / 1250200, 189793.0 / 714400, 198249.0 / 1000160},
            {35783.0 / 156275, 247089.0 / 357200, 198249.0 / 2500400},
            {0, 32229.0 / 714400, 5220557.0 / 5000800}};
    private static final double[][] XYZ_TO_P3 = {
            {446124.0 / 178915, -333277.0 / 357830, -72051.0 / 178915},
            {-14852.0 / 17905, 63121.0 / 35810, 423.0 / 17905},
            {11844.0 / 330415, -50337.0 / 660830, 316169.0 / 330415}};
    private static final double[][] A98_TO_XYZ = {
            {573536.0 / 994567, 263643.0 / 1420810, 187206.0 / 994567},
            {591459.0 / 1989134, 6239551.0 / 9945670, 374412.0 / 4972835},
            {53769.0 / 1989134, 351524.0 / 4972835, 4929758.0 / 4972835}};
    private static final double[][] XYZ_TO_A98 = {
            {1829569.0 / 896150, -506331.0 / 896150, -308931.0 / 896150},
            {-851781.0 / 878810, 1648619.0 / 878810, 36519.0 / 878810},
            {16779.0 / 1248040, -147721.0 / 1248040, 1266979.0 / 1248040}};
    private static final double[][] PROPHOTO_TO_XYZ_D50 = {
            {0.79776664490064230, 0.13518129740053308, 0.03134773412839220},
            {0.28807482881940130, 0.71183523424187300, 0.00008993693872564},
            {0, 0, 0.82510460251046020}};
    private static final double[][] XYZ_D50_TO_PROPHOTO = {
            {1.34578688164715830, -0.25557208737979464, -0.05110186497554526},
            {-0.54463070512490190, 1.50824774284514680, 0.02052744743642139},
            {0, 0, 1.21196754563894520}};
    private static final double[][] REC2020_TO_XYZ = {
            {63426534.0 / 99577255, 20160776.0 / 139408157, 47086771.0 / 278816314},
            {26158966.0 / 99577255, 472592308.0 / 697040785, 8267143.0 / 139408157},
            {0, 19567812.0 / 697040785, 295819943.0 / 278816314}};
    private static final double[][] XYZ_TO_REC2020 = {
            {30757411.0 / 17917100, -6372589.0 / 17917100, -4539589.0 / 17917100},
            {-19765991.0 / 29648200, 47925759.0 / 29648200, 467509.0 / 29648200},
            {792561.0 / 44930125, -1921689.0 / 44930125, 42328811.0 / 44930125}};

    // OKLab through linear sRGB, with the same coefficients as CgColor.oklab and toOklab, so the two agree

    private static double[] oklabToLinear(double[] lab) {
        double l_ = lab[0] + 0.3963377774 * lab[1] + 0.2158037573 * lab[2];
        double m_ = lab[0] - 0.1055613458 * lab[1] - 0.0638541728 * lab[2];
        double s_ = lab[0] - 0.0894841775 * lab[1] - 1.2914855480 * lab[2];
        double l = l_ * l_ * l_, m = m_ * m_ * m_, s = s_ * s_ * s_;
        return new double[]{4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
                -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
                -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s};
    }

    private static double[] linearToOklab(double[] rgb) {
        double l = Math.cbrt(0.4122214708 * rgb[0] + 0.5363325363 * rgb[1] + 0.0514459929 * rgb[2]);
        double m = Math.cbrt(0.2119034982 * rgb[0] + 0.6806995451 * rgb[1] + 0.1073969566 * rgb[2]);
        double s = Math.cbrt(0.0883024619 * rgb[0] + 0.2817188376 * rgb[1] + 0.6299787005 * rgb[2]);
        return new double[]{0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
                1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
                0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s};
    }

    private static double[] times(double[][] m, double[] v) {
        return new double[]{m[0][0] * v[0] + m[0][1] * v[1] + m[0][2] * v[2],
                m[1][0] * v[0] + m[1][1] * v[1] + m[1][2] * v[2],
                m[2][0] * v[0] + m[2][1] * v[1] + m[2][2] * v[2]};
    }

    private static double clamp01(double v) {
        return Math.max(0, Math.min(1, v));
    }

    /** {@code calc()} in a relative colour's channel: numbers, percentages of the channel, its names, + - * / and (). */
    private static final class Calc {
        private final String text;
        private final Map<String, Double> named;
        private final double percent;
        private int at;
        /** What the value last read is. CSS adds only like to like, and scales only by a number. */
        private Type type = Type.NUMBER;

        private enum Type { NUMBER, PERCENT, ANGLE }

        Calc(String text, Map<String, Double> named, double percent) {
            this.text = text;
            this.named = named;
            this.percent = percent;
        }

        double read() {
            double value = sum();
            skip();
            if (at != text.length()) throw new IllegalArgumentException("calc(): '" + text + "'");
            return value;
        }

        private double sum() {
            double value = product();
            while (true) {
                skip();
                boolean add = take('+');
                if (!add && !take('-')) return value;
                Type left = type;
                double right = product();
                if (type != left) throw new IllegalArgumentException("calc(): '" + text + "' mixes types");
                value = add ? value + right : value - right;
            }
        }

        private double product() {
            double value = unit();
            while (true) {
                skip();
                boolean times = take('*');
                if (!times && !take('/')) return value;
                Type left = type;
                double right = unit();
                // One angle over another is a number
                if (!times && left == type && type != Type.NUMBER) {
                    type = Type.NUMBER;
                } else if (type != Type.NUMBER && (!times || left != Type.NUMBER)) {
                    throw new IllegalArgumentException("calc(): '" + text + "' scales by a value with a unit");
                } else if (type == Type.NUMBER) {
                    type = left;
                }
                value = times ? value * right : value / right;
            }
        }

        private double unit() {
            skip();
            if (take('(')) {
                double value = sum();
                skip();
                if (!take(')')) throw new IllegalArgumentException("calc(): '" + text + "'");
                return value;
            }
            if (take('-')) return -unit();
            int start = at;
            while (at < text.length() && (Character.isLetterOrDigit(text.charAt(at)) || text.charAt(at) == '.'
                    || text.charAt(at) == '%' || text.charAt(at) == '_')) {
                at++;
            }
            String word = text.substring(start, at);
            if (word.isEmpty()) throw new IllegalArgumentException("calc(): '" + text + "'");
            if (take('(')) return function(word);
            Double name = named.get(word);
            boolean turned = name == null && word.length() > 3 && Character.isDigit(word.charAt(0))
                    && (word.endsWith("deg") || word.endsWith("rad") || word.endsWith("turn"));
            type = name == null && word.endsWith("%") ? Type.PERCENT : turned ? Type.ANGLE : Type.NUMBER;
            if (name != null) return name;
            switch (word) {
                case "infinity" -> { return Double.POSITIVE_INFINITY; }
                case "nan" -> { return Double.NaN; }
                case "pi" -> { return Math.PI; }
                case "e" -> { return Math.E; }
                default -> { }
            }
            if (type == Type.PERCENT) return number(word.substring(0, word.length() - 1)) / 100 * percent;
            if (type == Type.ANGLE) return angle(word);
            return number(word);
        }

        /** {@code word(…)}, the bracket already taken. An angle is in degrees, and a plain number is radians. */
        private double function(String word) {
            List<Double> args = new ArrayList<>(3);
            boolean angle = false;
            do {
                skip();
                // `clamp()`'s bounds may each be `none`
                if (word.equals("clamp") && args.size() != 1 && text.startsWith("none", at)) {
                    at += 4;
                    args.add(args.isEmpty() ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY);
                } else {
                    args.add(sum());
                }
                angle |= type == Type.ANGLE;
                skip();
            } while (take(','));
            if (!take(')')) throw new IllegalArgumentException("calc(): '" + text + "'");
            int count = args.size();
            double a = args.get(0), b = count > 1 ? args.get(1) : 0;
            type = Type.NUMBER;
            if (count == 1) {
                double radians = angle ? Math.toRadians(a) : a;
                switch (word) {
                    case "calc" -> { return a; }
                    case "sin" -> { return Math.sin(radians); }
                    case "cos" -> { return Math.cos(radians); }
                    case "tan" -> { return Math.tan(radians); }
                    case "asin", "acos", "atan" -> {
                        type = Type.ANGLE;
                        return Math.toDegrees(word.equals("asin") ? Math.asin(a) : word.equals("acos") ? Math.acos(a) : Math.atan(a));
                    }
                    case "sqrt" -> { return Math.sqrt(a); }
                    case "exp" -> { return Math.exp(a); }
                    case "log" -> { return Math.log(a); }
                    case "abs" -> { return Math.abs(a); }
                    case "sign" -> { return Math.signum(a); }
                    default -> { }
                }
            }
            switch (word) {
                case "min" -> { return args.stream().mapToDouble(Double::doubleValue).min().getAsDouble(); }
                case "max" -> { return args.stream().mapToDouble(Double::doubleValue).max().getAsDouble(); }
                case "clamp" -> { if (count == 3) return Math.max(a, Math.min(b, args.get(2))); }
                case "pow" -> { if (count == 2) return Math.pow(a, b); }
                case "log" -> { if (count == 2) return Math.log(a) / Math.log(b); }
                case "mod" -> { if (count == 2) return a - b * Math.floor(a / b); }
                case "rem" -> { if (count == 2) return a % b; }
                case "hypot" -> { return Math.sqrt(args.stream().mapToDouble(v -> v * v).sum()); }
                case "atan2" -> {
                    if (count == 2) {
                        type = Type.ANGLE;
                        return Math.toDegrees(Math.atan2(a, b));
                    }
                }
                default -> { }
            }
            throw new IllegalArgumentException("calc(): no " + word + "() of " + count + " in '" + text + "'");
        }

        private void skip() {
            while (at < text.length() && Character.isWhitespace(text.charAt(at))) at++;
        }

        private boolean take(char ch) {
            if (at < text.length() && text.charAt(at) == ch) {
                at++;
                return true;
            }
            return false;
        }
    }
}
