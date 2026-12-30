package com.crystalgraphics.media.subtitle;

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
 */
public record CgTextCue(double start, double end, String markup, float line, boolean percent, float position,
                        float size, Align align) {

    public enum Align { START, CENTER, END, LEFT, RIGHT }

    /** A cue with no placement of its own. */
    public static CgTextCue of(double start, double end, String markup) {
        return new CgTextCue(start, end, markup, Float.NaN, false, Float.NaN, 100, Align.CENTER);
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
