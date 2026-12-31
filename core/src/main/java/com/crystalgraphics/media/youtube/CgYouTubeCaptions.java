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
import java.util.TreeSet;

/**
 * YouTube's own styled captions ({@code json3}) as WebVTT. What WebVTT has a tag for uses it ({@code <i> <b> <u>},
 * {@code <ruby>}); the rest is classes on {@code <c>}:
 *
 * <ul>
 *   <li>{@code colorRRGGBB[AA]}, {@code bg-RRGGBBAA}</li>
 *   <li>{@code edge-soft|shadow|bevel|glow}, {@code edgecolor-RRGGBB}, {@code font-1} to {@code font-7},
 *       {@code size-N} (a percentage), {@code sup}, {@code sub}, {@code upright} (digits set across vertical text),
 *       {@code under} (a reading below its word), {@code hidden} (not yet sung, holding its place)</li>
 *   <li>on the whole cue: {@code yt}, {@code nobg}, {@code justify-start|end}, {@code rtl},
 *       {@code vertical-rl|lr}, {@code sideways-lr|rl}</li>
 * </ul>
 *
 * <p>The fields' meanings are read from YTSubConverter (MIT), {@code YttDocument.cs}.</p>
 */
final class CgYouTubeCaptions {

    private static final String[] EDGES = {null, "edge-shadow", "edge-bevel", "edge-glow", "edge-soft"};
    /** A pen's {@code rbRuby}: the word, the brackets shown where ruby cannot be, its reading over or under. */
    private static final int BASE = 1, BRACKET = 2, OVER = 4, UNDER = 5;
    /** What YouTube draws where a pen says nothing: its box behind a line, and an edge's colour. */
    private static final long BOX_COLOR = 0x080808, BOX_ALPHA = 192, EDGE_COLOR = 0x222222;

    private static final class Run {
        String text;
        /** Colour and alpha, italic, bold and underline, ruby: what makes two copies of a line the same words. */
        String color = "", tags = "";
        int ruby;
        long back, backAlpha;
        final Set<String> looks = new LinkedHashSet<>();

        String key() {
            return text + '\u0001' + color + tags + ruby + looks.contains("hidden") + '\u0001' + back + '/' + backAlpha;
        }
    }

    private static final class Cue {
        final String head;
        final Set<String> whole;
        final List<Run> runs;

        Cue(String head, Set<String> whole, List<Run> runs) {
            this.head = head;
            this.whole = whole;
            this.runs = runs;
        }
    }

    private CgYouTubeCaptions() {
    }

    static String vtt(String json3) {
        JsonObject file = new JsonParser().parse(json3).getAsJsonObject();
        JsonArray pens = array(file, "pens"), places = array(file, "wpWinPositions"), windows = array(file, "wsWinStyles");
        // An edge of its own is a copy of the line, all at once: one cue with every edge
        Map<String, Cue> cues = new LinkedHashMap<>();
        for (JsonElement each : array(file, "events")) {
            JsonObject event = each.getAsJsonObject();
            if (!event.has("segs") || !event.has("dDurationMs")) continue;
            long start = number(event, "tStartMs", 0), length = number(event, "dDurationMs", 0);
            String settings = settings(entry(places, number(event, "wpWinPosId", 0)));
            Set<String> window = window(entry(windows, number(event, "wsWinStyleId", 0)));
            // Words timed within a line: a cue a step, with what is still to come holding its place unseen
            TreeSet<Long> steps = new TreeSet<>();
            steps.add(0L);
            for (JsonElement seg : array(event, "segs")) {
                long at = number(seg.getAsJsonObject(), "tOffsetMs", 0);
                if (at > 0 && at < length) steps.add(at);
            }
            for (long from : steps) {
                Long next = steps.higher(from);
                List<Run> runs = runs(event, pens, from);
                if (runs.isEmpty()) continue;
                String head = time(start + from) + " --> " + time(start + (next == null ? length : next)) + settings;
                StringBuilder key = new StringBuilder(head).append(window);
                for (Run run : runs) key.append('\u0002').append(run.key());
                Cue kept = cues.get(key.toString());
                if (kept == null) cues.put(key.toString(), new Cue(head, window, runs));
                else for (int i = 0; i < runs.size(); i++) kept.runs.get(i).looks.addAll(runs.get(i).looks);
            }
        }
        StringBuilder out = new StringBuilder("WEBVTT\n");
        for (Cue cue : cues.values()) write(out.append('\n').append(cue.head).append('\n'), cue);
        return out.toString();
    }

    /** The event's runs as they stand {@code at} milliseconds into it. */
    private static List<Run> runs(JsonObject event, JsonArray pens, long at) {
        List<Run> runs = new ArrayList<>();
        for (JsonElement each : array(event, "segs")) {
            JsonObject seg = each.getAsJsonObject();
            JsonObject pen = entry(pens, number(seg, "pPenId", number(event, "pPenId", 0)));
            String text = seg.has("utf8") ? seg.get("utf8").getAsString().replace("\u200B", "") : "";
            long alpha = number(pen, "foForeAlpha", 254);
            int ruby = (int) number(pen, "rbRuby", 0);
            // Unseen spaces are an uploader's padding; unseen words hold the place of what comes later
            if (text.isEmpty() || ruby == BRACKET || alpha == 0 && text.trim().isEmpty()) continue;

            Run run = new Run();
            run.text = text;
            run.ruby = ruby;
            if (alpha == 0 || number(seg, "tOffsetMs", 0) > at) run.looks.add("hidden");
            run.back = number(pen, "bcBackColor", BOX_COLOR) & 0xFFFFFF;
            run.backAlpha = alpha == 0 ? 0 : number(pen, "boBackAlpha", BOX_ALPHA);
            boolean solid = alpha >= 254 || alpha == 0;
            if (pen.has("fcForeColor") || !solid) {
                run.color = String.format(Locale.ROOT, "color%06X", number(pen, "fcForeColor", 0xFFFFFF) & 0xFFFFFF)
                        + (solid ? "" : String.format(Locale.ROOT, "%02X", alpha));
            }
            run.tags = (number(pen, "iAttr", 0) > 0 ? "i" : "") + (number(pen, "bAttr", 0) > 0 ? "b" : "")
                    + (number(pen, "uAttr", 0) > 0 ? "u" : "");
            looks(pen, run);
            runs.add(run);
        }
        // The padding either side of a line, and lines of nothing, which would end the cue
        while (!runs.isEmpty() && runs.get(0).text.trim().isEmpty()) runs.remove(0);
        while (!runs.isEmpty() && runs.get(runs.size() - 1).text.trim().isEmpty()) runs.remove(runs.size() - 1);
        if (runs.isEmpty()) return runs;
        runs.get(0).text = runs.get(0).text.replaceAll("^\\s+", "");
        Run last = runs.get(runs.size() - 1);
        last.text = last.text.replaceAll("\\s+$", "");
        return runs;
    }

    private static void looks(JsonObject pen, Run run) {
        int edge = (int) number(pen, "etEdgeType", 0);
        if (edge > 0 && edge < EDGES.length) {
            run.looks.add(EDGES[edge]);
            long shade = number(pen, "ecEdgeColor", EDGE_COLOR) & 0xFFFFFF;
            run.looks.add(String.format(Locale.ROOT, "edgecolor-%06X", shade));
        }
        int face = (int) number(pen, "fsFontStyle", 0);
        if (face > 0 && face <= 7) run.looks.add("font-" + face);
        // YouTube draws a pen's size at a quarter of its distance from 100
        long size = 100 + (number(pen, "szPenSize", 100) - 100) / 4;
        if (size != 100) run.looks.add("size-" + size);
        long offset = number(pen, "ofOffset", 1);
        if (offset != 1) run.looks.add(offset == 0 ? "sub" : "sup");
        if (number(pen, "hgHorizGroup", 0) > 0) run.looks.add("upright");
        if (run.ruby == UNDER) run.looks.add("under");
    }

    /** What a window style says of the cue: which way its lines are set, and against which side. */
    private static Set<String> window(JsonObject style) {
        Set<String> out = new LinkedHashSet<>();
        int justify = (int) number(style, "juJustifCode", 2);
        if (justify == 0) out.add("justify-start");
        if (justify == 1) out.add("justify-end");
        int print = (int) number(style, "pdPrintDir", 0);
        boolean first = number(style, "sdScrollDir", 0) == 0;
        if (print == 1) out.add("rtl");
        if (print == 2) out.add(first ? "vertical-rl" : "vertical-lr");
        if (print == 3) out.add(first ? "sideways-lr" : "sideways-rl");
        return out;
    }

    /** One cue's words: what every run shares on a tag round them all, the rest on each run. */
    private static void write(StringBuilder out, Cue cue) {
        Set<String> shared = null;
        boolean boxless = true, uneven = false;
        for (Run run : cue.runs) {
            if (shared == null) shared = new LinkedHashSet<>(run.looks);
            else shared.retainAll(run.looks);
            if (run.backAlpha > 0) boxless = false;
        }
        // A box a run has of its own is drawn behind that run, and none behind the line
        for (Run run : cue.runs) {
            boolean usual = run.backAlpha == BOX_ALPHA && run.back == BOX_COLOR;
            if (!boxless && !usual && !run.looks.contains("hidden")) uneven = true;
        }
        // These are a run's own even where every run has them
        shared.removeIf(look -> look.equals("hidden") || look.equals("under") || look.equals("upright")
                || look.equals("sup") || look.equals("sub"));
        Set<String> whole = new LinkedHashSet<>(cue.whole);
        whole.add("yt");
        if (boxless || uneven) whole.add("nobg");
        whole.addAll(shared);

        out.append("<c.").append(String.join(".", whole)).append('>');
        List<Run> runs = cue.runs;
        for (int i = 0; i < runs.size(); i++) {
            Run run = runs.get(i);
            boolean reading = run.ruby == OVER || run.ruby == UNDER;
            if (run.ruby == BASE && i + 1 < runs.size() && (runs.get(i + 1).ruby == OVER || runs.get(i + 1).ruby == UNDER)) {
                out.append("<ruby>");
            }
            if (reading) out.append("<rt>");
            for (char tag : run.tags.toCharArray()) out.append('<').append(tag).append('>');
            List<String> classes = new ArrayList<>(run.looks);
            classes.removeAll(shared);
            if (!run.color.isEmpty()) classes.add(0, run.color);
            if (uneven && run.backAlpha > 0) {
                classes.add(String.format(Locale.ROOT, "bg-%06X%02X", run.back, Math.min(255, run.backAlpha)));
            }
            if (!classes.isEmpty()) out.append("<c.").append(String.join(".", classes)).append('>');
            out.append(run.text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replaceAll("\n\\s*\n", "\n"));
            if (!classes.isEmpty()) out.append("</c>");
            for (int t = run.tags.length() - 1; t >= 0; t--) out.append("</").append(run.tags.charAt(t)).append('>');
            if (reading) out.append("</rt>");
            if (reading && i > 0 && runs.get(i - 1).ruby == BASE) out.append("</ruby>");
        }
        out.append("</c>\n");
    }

    /*
     * apPoint is the corner of the text that is placed, in rows of three from the top left. YouTube lifts a line
     * held by its bottom clear of the controls and leaves one held elsewhere where it is, so only a low line held by
     * its bottom centre is left to stack, as the view lifts those.
     */
    private static String settings(JsonObject place) {
        if (!place.has("avVerPos")) return "";
        int anchor = (int) number(place, "apPoint", 7), row = anchor / 3, column = anchor % 3;
        long down = number(place, "avVerPos", 100), across = number(place, "ahHorPos", 50);
        if (down >= 80 && across == 50 && anchor == 7) return "";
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
