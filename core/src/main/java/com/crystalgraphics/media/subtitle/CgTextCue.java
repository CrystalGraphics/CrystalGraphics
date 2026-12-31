package com.crystalgraphics.media.subtitle;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * One subtitle, shown from {@code start} up to {@code end}.
 *
 * <pre>{@code
 * for (CgTextCue cue : player.activeCues()) draw(cue.plain());
 * }</pre>
 *
 * @param start    seconds
 * @param markup   the cue as written: WebVTT's and SubRip's tags ({@code <i>}, {@code <b>}, {@code <v Name>})
 * @param line     where it sits, as WebVTT's {@code line}: NaN is automatic (the bottom)
 * @param percent  whether {@code line} is a percentage of the picture's height, else a line number, negative from the
 *                 bottom
 * @param position across the picture in percent, NaN where {@code align} decides it
 * @param size     the box's width in percent
 * @param lineAlign which edge of the box sits at {@code line}: its top, middle or bottom
 */
public record CgTextCue(double start, double end, String markup, float line, boolean percent, float position,
                        float size, Align align, Align lineAlign) {

    public enum Align { START, CENTER, END, LEFT, RIGHT }

    /** A cue with no placement of its own. */
    public static CgTextCue of(double start, double end, String markup) {
        return new CgTextCue(start, end, markup, Float.NaN, false, Float.NaN, 100, Align.CENTER, Align.START);
    }

    /**
     * The words as runs that look alike: WebVTT's {@code <i> <b> <u>}, {@code <ruby>word<rt>reading</rt></ruby>}, and a
     * colour class, {@code <c.colorFF8800>} or one of WebVTT's names ({@code <c.yellow>}).
     */
    public List<CgCueSpan> spans() {
        List<CgCueSpan> out = new ArrayList<>();
        Deque<Integer> colors = new ArrayDeque<>();
        int italic = 0, bold = 0, underline = 0, color = 0, baseColor = 0, rubyColor = 0;
        boolean ruby = false, reading = false;
        StringBuilder words = new StringBuilder(), over = new StringBuilder();
        for (int i = 0; i <= markup.length(); i++) {
            char c = i < markup.length() ? markup.charAt(i) : 0;
            int close = c == '<' ? markup.indexOf('>', i) : -1;
            if (c != 0 && close < 0) {
                int semi = c == '&' ? markup.indexOf(';', i) : -1;
                String read = semi < 0 || semi - i > 6 ? null : reference(markup.substring(i + 1, semi));
                StringBuilder into = reading ? over : words;
                if (read != null) i = semi;
                into.append(read != null ? read : String.valueOf(c));
                if (reading) rubyColor = color;
                else baseColor = color;
                continue;
            }
            // A tag, or the end: what has gathered is a run, save inside ruby, whose word waits for its reading
            if (!ruby && words.length() > 0) {
                out.add(new CgCueSpan(words.toString(), null, baseColor, 0, italic > 0, bold > 0, underline > 0));
                words.setLength(0);
            }
            if (c == 0) break;
            String tag = markup.substring(i + 1, close);
            i = close;
            boolean ends = tag.startsWith("/");
            if (ends) tag = tag.substring(1);
            int space = tag.indexOf(' ');
            if (space >= 0) tag = tag.substring(0, space);
            String[] named = tag.split("\\.");
            switch (named[0]) {
                case "i" -> italic += ends ? -1 : 1;
                case "b" -> bold += ends ? -1 : 1;
                case "u" -> underline += ends ? -1 : 1;
                case "ruby" -> {
                    if (ends && words.length() > 0) {
                        out.add(new CgCueSpan(words.toString(), null, baseColor, 0, italic > 0, bold > 0, underline > 0));
                        words.setLength(0);
                    }
                    ruby = !ends;
                }
                case "rt" -> {
                    if (ends && over.length() > 0) {
                        out.add(new CgCueSpan(words.toString(), over.toString(), baseColor, rubyColor,
                                italic > 0, bold > 0, underline > 0));
                        words.setLength(0);
                        over.setLength(0);
                    }
                    reading = !ends;
                }
                case "c" -> {
                    if (ends) color = colors.isEmpty() ? 0 : colors.pop();
                    else {
                        colors.push(color);
                        for (int k = 1; k < named.length; k++) color = color(named[k], color);
                    }
                }
                default -> {
                }
            }
        }
        return out;
    }

    /** The classes of its {@code <c>} tags that are not colours, such as {@code nobg}. */
    public Set<String> classes() {
        Set<String> out = new LinkedHashSet<>();
        for (int at = markup.indexOf("<c."); at >= 0; at = markup.indexOf("<c.", at + 3)) {
            int close = markup.indexOf('>', at);
            if (close < 0) break;
            for (String name : markup.substring(at + 3, close).split("\\.")) {
                if (color(name, 0) == 0) out.add(name);
            }
        }
        return out;
    }

    private static int color(String name, int otherwise) {
        if (name.length() == 11 && name.startsWith("color")) {
            try {
                return 0xFF000000 | Integer.parseInt(name.substring(5), 16);
            } catch (NumberFormatException e) {
                return otherwise;
            }
        }
        return switch (name) {
            case "white" -> 0xFFFFFFFF;
            case "lime" -> 0xFF00FF00;
            case "cyan" -> 0xFF00FFFF;
            case "red" -> 0xFFFF0000;
            case "yellow" -> 0xFFFFFF00;
            case "magenta" -> 0xFFFF00FF;
            case "blue" -> 0xFF0000FF;
            case "black" -> 0xFF000000;
            default -> otherwise;
        };
    }

    /** The words alone: tags removed and character references read. */
    public String plain() {
        StringBuilder out = new StringBuilder(markup.length());
        for (int i = 0; i < markup.length(); i++) {
            char c = markup.charAt(i);
            if (c == '<') {
                int close = markup.indexOf('>', i);
                if (close > 0) {
                    i = close;
                    continue;
                }
            } else if (c == '&') {
                int semi = markup.indexOf(';', i);
                String read = semi < 0 || semi - i > 6 ? null : reference(markup.substring(i + 1, semi));
                if (read != null) {
                    out.append(read);
                    i = semi;
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    private static String reference(String name) {
        return switch (name) {
            case "amp" -> "&";
            case "lt" -> "<";
            case "gt" -> ">";
            case "nbsp" -> "\u00a0";
            case "lrm" -> "\u200e";
            case "rlm" -> "\u200f";
            default -> null;
        };
    }
}
