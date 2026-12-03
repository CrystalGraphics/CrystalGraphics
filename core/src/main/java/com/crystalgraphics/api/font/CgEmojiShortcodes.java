package com.crystalgraphics.api.font;

import com.crystalgraphics.util.io.CgIO;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Emoji by the names Discord gives them: {@code sob} is 😭, {@code +1} and {@code thumbsup} are 👍. Every emoji
 * Discord's picker has, with every name it accepts, each one drawn by the Twemoji this jar ships.
 *
 * <pre>{@code
 * String crying = CgEmojiShortcodes.emoji("sob");                 // "😭"; null for a name Discord doesn't have
 * String brown = CgEmojiShortcodes.emoji("thumbsup_tone3");       // a skin tone's own name
 *
 * // what to offer while a player types ":so"
 * for (CgEmojiShortcodes.Match match : CgEmojiShortcodes.matching("so", 10)) {
 *     show(match.emoji(), ":" + match.name() + ":");               // 😭 :sob:, ⚽ :soccer: ...
 * }
 * }</pre>
 *
 * <ul>
 *   <li>Names are without colons, and lowercase as Discord's are; a lookup ignores case.</li>
 *   <li>{@link #matching} lists each emoji once and leaves skin-tone variants out, as Discord's list does;
 *       {@link #emoji} still answers their names ({@code thumbsup_tone3}, {@code skin-tone-3}).</li>
 *   <li>{@code skin-tone-1} to {@code 5} are the tones alone: written after an emoji, as Discord's
 *       {@code :thumbsup::skin-tone-3:}, they draw as one.</li>
 *   <li>The names come from Discord's web client ({@code tools/fonts/discord_shortcodes.py}), in its picker's order.</li>
 * </ul>
 */
public final class CgEmojiShortcodes {

    /** The table: one emoji a line, its names and whether it is a skin-tone variant, tab-separated. */
    public static final String TABLE = "crystalgraphics:ui/fonts/emoji/shortcodes.tsv";

    /** One emoji offered for what was typed: the name that matched it, without colons, and the emoji. */
    public record Match(String name, String emoji) {
    }

    private CgEmojiShortcodes() {
    }

    /** The emoji named {@code name} ({@code "sob"}, not {@code ":sob:"}), or {@code null} when Discord has none. */
    @Nullable
    public static String emoji(String name) {
        return name == null ? null : Table.BY_NAME.get(name.toLowerCase(Locale.ROOT));
    }

    /**
     * Up to {@code limit} emoji whose names match {@code typed}: a name equal to it first, then names starting with it,
     * then names containing it, each in Discord's order. Empty for nothing typed.
     */
    public static List<Match> matching(String typed, int limit) {
        if (typed == null || typed.isEmpty() || limit <= 0) return Collections.emptyList();
        String query = typed.toLowerCase(Locale.ROOT);
        List<Match> exact = new ArrayList<>();
        List<Match> prefix = new ArrayList<>();
        List<Match> contains = new ArrayList<>();
        for (Entry entry : Table.LISTED) {
            String starting = null;
            String containing = null;
            boolean equal = false;
            for (String name : entry.names) {
                if (name.equals(query)) {
                    exact.add(new Match(name, entry.emoji));
                    equal = true;
                    break;
                }
                if (starting == null && name.startsWith(query)) starting = name;
                else if (containing == null && name.contains(query)) containing = name;
            }
            if (equal) continue;
            if (starting != null) prefix.add(new Match(starting, entry.emoji));
            else if (containing != null) contains.add(new Match(containing, entry.emoji));
            if (exact.size() + prefix.size() >= limit) break;
        }
        List<Match> out = new ArrayList<>(Math.min(limit, exact.size() + prefix.size() + contains.size()));
        for (List<Match> bucket : List.of(exact, prefix, contains)) {
            for (Match match : bucket) {
                if (out.size() == limit) return out;
                out.add(match);
            }
        }
        return out;
    }

    private record Entry(String emoji, String[] names) {
    }

    /** Read on first use. A missing table answers nothing rather than failing a text box. */
    private static final class Table {
        static final Map<String, String> BY_NAME = new HashMap<>();
        static final List<Entry> LISTED = new ArrayList<>();

        static {
            String text = CgIO.loadSource(TABLE);
            if (text != null) {
                for (String line : text.split("\n")) {
                    String[] columns = line.split("\t");
                    if (columns.length < 3) continue;
                    String[] names = columns[1].split(" ");
                    for (String name : names) BY_NAME.put(name, columns[0]);
                    if (!"1".equals(columns[2])) LISTED.add(new Entry(columns[0], names));
                }
            }
        }

        private Table() {
        }
    }
}
