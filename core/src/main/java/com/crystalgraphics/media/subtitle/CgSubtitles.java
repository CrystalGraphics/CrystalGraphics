package com.crystalgraphics.media.subtitle;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * WebVTT and SubRip files to cues.
 *
 * <pre>{@code
 * List<CgTextCue> cues = CgSubtitles.parse(Files.readAllBytes(path));    // either format, told apart by its text
 * }</pre>
 *
 * <ul>
 *   <li>UTF-8, with or without a mark. Cues come sorted by their start.</li>
 *   <li>What is not a cue is skipped, so a damaged file gives what it can; WebVTT's {@code STYLE} and
 *       {@code REGION} blocks are ignored.</li>
 *   <li>At most {@link #MOST} cues are read.</li>
 * </ul>
 */
public final class CgSubtitles {

    public static final int MOST = 50_000;

    private CgSubtitles() {
    }

    public static List<CgTextCue> parse(byte[] file) {
        String text = new String(file, StandardCharsets.UTF_8);
        if (text.startsWith("\ufeff")) text = text.substring(1);
        String[] lines = text.split("\r\n|\n|\r", -1);
        List<CgTextCue> cues = new ArrayList<>();
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < lines.length && cues.size() < MOST; i++) {
            int arrow = lines[i].indexOf("-->");
            if (arrow < 0) continue;
            double start = seconds(lines[i].substring(0, arrow).trim());
            String rest = lines[i].substring(arrow + 3).trim();
            int space = 0;
            while (space < rest.length() && !Character.isWhitespace(rest.charAt(space))) space++;
            double end = seconds(rest.substring(0, space));
            body.setLength(0);
            // A cue's text ends at a blank line
            while (i + 1 < lines.length && !lines[i + 1].isEmpty() && !lines[i + 1].contains("-->")) {
                if (body.length() > 0) body.append('\n');
                body.append(lines[++i]);
            }
            if (start >= 0 && end > start && body.length() > 0) {
                cues.add(cue(start, end, body.toString(), rest.substring(space)));
            }
        }
        cues.sort(Comparator.comparingDouble(CgTextCue::start));
        return cues;
    }

    /** {@code [hh:]mm:ss.ttt}, SubRip's comma too; -1 where it is not a time. */
    private static double seconds(String time) {
        String[] parts = time.replace(',', '.').split(":");
        if (parts.length < 2 || parts.length > 3) return -1;
        double total = 0;
        for (String part : parts) {
            double value;
            try {
                value = Double.parseDouble(part);
            } catch (NumberFormatException e) {
                return -1;
            }
            if (!(value >= 0)) return -1;
            total = total * 60 + value;
        }
        return total;
    }

    /** A cue with its WebVTT settings, and SubStation's {@code {\anN}} that SubRip files carry. */
    public static CgTextCue cue(double start, double end, String markup, String settings) {
        float line = Float.NaN, position = Float.NaN, size = 100;
        boolean percent = false;
        CgTextCue.Align align = CgTextCue.Align.CENTER, lineAlign = CgTextCue.Align.START;
        for (String setting : settings.trim().split("\\s+")) {
            int colon = setting.indexOf(':');
            if (colon < 0) continue;
            String value = setting.substring(colon + 1);
            int comma = value.indexOf(',');
            if (comma >= 0) {
                if (setting.startsWith("line:")) lineAlign = align(value.substring(comma + 1), lineAlign);
                value = value.substring(0, comma);
            }
            switch (setting.substring(0, colon)) {
                case "line" -> {
                    percent = value.endsWith("%");
                    line = number(value, line);
                }
                case "position" -> position = number(value, position);
                case "size" -> size = number(value, size);
                case "align" -> align = align(value, align);
                default -> {
                }
            }
        }
        if (markup.startsWith("{\\an") && markup.length() > 5 && markup.charAt(5) == '}') {
            int at = markup.charAt(4) - '1';
            // The number pad: 7 8 9 are the top row
            if (at >= 6) {
                line = 0;
                percent = false;
            } else if (at >= 3) {
                line = 50;
                percent = true;
            }
            if (at >= 0 && at % 3 != 1) align = at % 3 == 0 ? CgTextCue.Align.START : CgTextCue.Align.END;
            markup = markup.substring(6);
        }
        return new CgTextCue(start, end, markup, line, percent, position, size, align, lineAlign);
    }

    private static CgTextCue.Align align(String value, CgTextCue.Align otherwise) {
        for (CgTextCue.Align each : CgTextCue.Align.values()) {
            if (each.name().equalsIgnoreCase(value)) return each;
        }
        return otherwise;
    }

    private static float number(String value, float otherwise) {
        try {
            return Float.parseFloat(value.endsWith("%") ? value.substring(0, value.length() - 1) : value);
        } catch (NumberFormatException e) {
            return otherwise;
        }
    }
}
