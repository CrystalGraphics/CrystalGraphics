package com.crystalgraphics.media.youtube;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * YouTube's own styled captions ({@code json3}) as WebVTT: colours as {@code <c.colorRRGGBB>}, readings over words as
 * {@code <ruby>}, and on each cue the classes {@code yt}, {@code nobg}, {@code edge-soft}, {@code edge-shadow},
 * {@code edge-bevel}, {@code edge-glow}, {@code edgecolor-RRGGBB} where the edge is not black, {@code font-1} to
 * {@code font-7} where the author chose a face, and {@code size-N}, a percentage, where not the player's own.
 */
final class CgYouTubeCaptions {

    private static final String[] EDGES = {null, "edge-shadow", "edge-bevel", "edge-glow", "edge-soft"};
    /** A pen's {@code rbRuby}: the word, the brackets shown where ruby cannot be, its reading over or under. */
    private static final int BASE = 1, BRACKET = 2, OVER = 4, UNDER = 5;

    private CgYouTubeCaptions() {
    }

    static String vtt(String json3) {
        JsonObject file = new JsonParser().parse(json3).getAsJsonObject();
        JsonArray pens = array(file, "pens"), places = array(file, "wpWinPositions");
        // An edge of its own is a copy of the line, all at once: one cue with every edge
        Map<String, Set<String>> cues = new LinkedHashMap<>();
        for (JsonElement each : array(file, "events")) {
            JsonObject event = each.getAsJsonObject();
            if (!event.has("segs") || !event.has("dDurationMs")) continue;
            Set<String> classes = new LinkedHashSet<>();
            String words = words(event, pens, classes);
            if (words.isEmpty()) continue;
            long start = number(event, "tStartMs", 0);
            String head = time(start) + " --> " + time(start + number(event, "dDurationMs", 0))
                    + settings(entry(places, number(event, "wpWinPosId", 0)));
            cues.computeIfAbsent(head + '\n' + words, key -> new LinkedHashSet<>()).addAll(classes);
        }
        StringBuilder out = new StringBuilder("WEBVTT\n");
        for (Map.Entry<String, Set<String>> cue : cues.entrySet()) {
            int split = cue.getKey().indexOf('\n');
            String words = cue.getKey().substring(split + 1);
            out.append('\n').append(cue.getKey(), 0, split + 1);
            if (cue.getValue().isEmpty()) out.append(words);
            else out.append("<c.").append(String.join(".", cue.getValue())).append('>').append(words).append("</c>");
            out.append('\n');
        }
        return out.toString();
    }

    /** The event's words as markup, and what its pens say of the whole cue. */
    private static String words(JsonObject event, JsonArray pens, Set<String> classes) {
        List<String[]> runs = new ArrayList<>(); // text, colour, i/b/u, ruby
        boolean boxed = false;
        for (JsonElement each : array(event, "segs")) {
            JsonObject seg = each.getAsJsonObject();
            JsonObject pen = entry(pens, number(seg, "pPenId", number(event, "pPenId", 0)));
            if (number(pen, "foForeAlpha", 254) == 0) continue;
            String text = seg.has("utf8") ? seg.get("utf8").getAsString().replace("\u200B", "") : "";
            int ruby = (int) number(pen, "rbRuby", 0);
            if (text.isEmpty() || ruby == BRACKET) continue;
            if (!text.trim().isEmpty()) {
                boxed |= number(pen, "boBackAlpha", 192) > 0;
                int edge = (int) number(pen, "etEdgeType", 0);
                if (edge > 0 && edge < EDGES.length) {
                    classes.add(EDGES[edge]);
                    long shade = number(pen, "ecEdgeColor", 0) & 0xFFFFFF;
                    if (shade != 0) classes.add(String.format(Locale.ROOT, "edgecolor-%06X", shade));
                }
                int face = (int) number(pen, "fsFontStyle", 0);
                if (face > 0 && face <= 7) classes.add("font-" + face);
                // YouTube draws a pen's size at a quarter of its distance from 100
                long size = 100 + (number(pen, "szPenSize", 100) - 100) / 4;
                if (size != 100) classes.add("size-" + size);
            }
            String colour = pen.has("fcForeColor")
                    ? String.format(Locale.ROOT, "color%06X", number(pen, "fcForeColor", 0) & 0xFFFFFF) : "";
            String look = (number(pen, "iAttr", 0) > 0 ? "i" : "") + (number(pen, "bAttr", 0) > 0 ? "b" : "")
                    + (number(pen, "uAttr", 0) > 0 ? "u" : "");
            runs.add(new String[] {text, colour, look, ruby == OVER || ruby == UNDER ? "rt" : ruby == BASE ? "rb" : ""});
        }
        // The padding either side of a line, and lines of nothing, which would end the cue
        while (!runs.isEmpty() && runs.get(0)[0].trim().isEmpty()) runs.remove(0);
        while (!runs.isEmpty() && runs.get(runs.size() - 1)[0].trim().isEmpty()) runs.remove(runs.size() - 1);
        if (runs.isEmpty()) return "";
        runs.get(0)[0] = runs.get(0)[0].replaceAll("^\\s+", "");
        runs.get(runs.size() - 1)[0] = runs.get(runs.size() - 1)[0].replaceAll("\\s+$", "");
        classes.add("yt");
        if (!boxed) classes.add("nobg");

        StringBuilder out = new StringBuilder();
        for (int i = 0; i < runs.size(); i++) {
            String[] run = runs.get(i);
            boolean base = run[3].equals("rb") && i + 1 < runs.size() && runs.get(i + 1)[3].equals("rt");
            if (base) out.append("<ruby>");
            if (run[3].equals("rt")) out.append("<rt>");
            for (char tag : run[2].toCharArray()) out.append('<').append(tag).append('>');
            if (!run[1].isEmpty()) out.append("<c.").append(run[1]).append('>');
            out.append(run[0].replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replaceAll("\n\\s*\n", "\n"));
            if (!run[1].isEmpty()) out.append("</c>");
            for (int t = run[2].length() - 1; t >= 0; t--) out.append("</").append(run[2].charAt(t)).append('>');
            if (run[3].equals("rt")) out.append("</rt>");
            if (run[3].equals("rt") && i > 0 && runs.get(i - 1)[3].equals("rb")) out.append("</ruby>");
        }
        return out.toString();
    }

    /*
     * apPoint is the corner of the text that is placed, in rows of three from the top left. A line centred near the
     * bottom is left to stack there, clear of the player's controls.
     */
    private static String settings(JsonObject place) {
        if (!place.has("avVerPos")) return "";
        int anchor = (int) number(place, "apPoint", 7), row = anchor / 3, column = anchor % 3;
        long down = number(place, "avVerPos", 100), across = number(place, "ahHorPos", 50);
        if (down >= 80 && across == 50 && column == 1) return "";
        String[] ends = {"start", "center", "end"};
        String out = " line:" + percent(down) + "%," + ends[row];
        if (across != 50 || column != 1) out += " position:" + percent(across) + "% align:" + ends[column];
        return out;
    }

    /* YouTube's own: its 0 to 100 leaves a margin of 2% at each side */
    private static long percent(long given) {
        return Math.round(2 + given * 0.96);
    }

    private static String time(long millis) {
        return String.format(Locale.ROOT, "%02d:%02d:%02d.%03d", millis / 3_600_000, millis / 60_000 % 60,
                millis / 1000 % 60, millis % 1000);
    }

    private static JsonArray array(JsonObject object, String name) {
        JsonElement value = object.get(name);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    private static JsonObject entry(JsonArray list, long at) {
        return at >= 0 && at < list.size() && list.get((int) at).isJsonObject()
                ? list.get((int) at).getAsJsonObject() : new JsonObject();
    }

    private static long number(JsonObject object, String name, long otherwise) {
        JsonElement value = object.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsLong() : otherwise;
    }
}
