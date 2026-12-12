package com.crystalgraphics.svg.parse;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * CSS from a file from outside the game, made unable to reach anything: it may style what the file holds and name no
 * resource, as a browser holds an {@code svg} shown as an image.
 *
 * <pre>{@code
 * SvgOutsideCss.clean("fill: material(mymod:x); stroke: url(#g)");   // "fill: refused(mymod:x); stroke: url(#g)"
 * }</pre>
 *
 * A function that is not on the list, a {@code url()} of anything but {@code #id} and an at-rule other than
 * {@code @media}, {@code @supports} and {@code @keyframes} are renamed, so the parser drops what holds them.
 */
public final class SvgOutsideCss {

    private static final Set<String> FUNCTIONS = Set.of(
            "rgb", "rgba", "hsl", "hsla", "hwb", "lab", "lch", "oklab", "oklch", "color", "color-mix",
            "calc", "min", "max", "clamp", "var",
            "linear-gradient", "radial-gradient", "conic-gradient", "repeating-linear-gradient", "repeating-radial-gradient",
            "repeating-conic-gradient",
            "translate", "translatex", "translatey", "scale", "scalex", "scaley", "rotate", "skew", "skewx", "skewy", "matrix",
            "blur", "brightness", "contrast", "drop-shadow", "grayscale", "hue-rotate", "invert", "opacity", "saturate", "sepia",
            "cubic-bezier", "steps", "linear", "path", "polygon", "circle", "ellipse", "inset", "rect", "xywh",
            "not", "is", "where", "has", "host", "lang", "nth-child", "nth-last-child", "nth-of-type", "nth-last-of-type",
            "selector");

    private static final Pattern CALL = Pattern.compile("([A-Za-z_-][A-Za-z0-9_-]*)\\(");
    private static final Pattern AT = Pattern.compile("@(?!(?:media|supports|keyframes|-webkit-keyframes)(?![\\w-]))");

    private SvgOutsideCss() {
    }

    /** {@code css}, or one attribute's value, with everything that could load something renamed. */
    public static String clean(String css) {
        // A comment can split a name and an escape can spell one
        String text = css.indexOf('/') < 0 ? css : css.replaceAll("(?s)/\\*.*?(\\*/|$)", " ");
        if (text.indexOf('\\') >= 0) text = text.replace("\\", "");
        if (text.indexOf('@') >= 0) text = AT.matcher(text).replaceAll("@refused-");
        if (text.indexOf('(') < 0) return text;
        Matcher call = CALL.matcher(text);
        StringBuilder out = new StringBuilder(text.length());
        while (call.find()) {
            String name = call.group(1).toLowerCase(Locale.ROOT);
            boolean allowed = name.equals("url") ? inFile(text, call.end()) : FUNCTIONS.contains(name);
            call.appendReplacement(out, allowed ? call.group() : "refused(");
        }
        return call.appendTail(out).toString();
    }

    /** Whether the {@code url(} ending at {@code from} names an element of this file. */
    private static boolean inFile(String text, int from) {
        int at = from;
        while (at < text.length() && Character.isWhitespace(text.charAt(at))) at++;
        if (at < text.length() && (text.charAt(at) == '"' || text.charAt(at) == '\'')) at++;
        return at < text.length() && text.charAt(at) == '#';
    }
}
