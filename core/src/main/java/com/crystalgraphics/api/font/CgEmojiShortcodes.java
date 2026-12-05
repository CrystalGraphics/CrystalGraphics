package com.crystalgraphics.api.font;

import com.crystalgraphics.util.io.CgIO;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToDoubleFunction;

/**
 * Emoji by the names Discord gives them: {@code sob} is 😭, {@code +1} and {@code thumbsup} are 👍. Every emoji
 * Discord's picker has, with every name it accepts, each one drawn by the Twemoji this jar ships.
 *
 * <pre>{@code
 * String crying = CgEmojiShortcodes.emoji("sob");                 // "😭"; null for a name Discord doesn't have
 * String brown = CgEmojiShortcodes.emoji("thumbsup_tone3");       // a skin tone's own name
 * String name = CgEmojiShortcodes.name(crying);                   // "sob", and back
 *
 * // Discord's picker: its eight categories, each emoji once, in its order
 * for (CgEmojiShortcodes.Category category : CgEmojiShortcodes.categories()) {
 *     heading(category.name());                                    // "people", "nature" ... "flags"
 *     for (CgEmojiShortcodes.Match emoji : category.emoji()) cell(emoji.emoji(), emoji.name());
 * }
 *
 * // what to offer while a player types ":so", in Discord's order
 * for (CgEmojiShortcodes.Match match : CgEmojiShortcodes.matching("so", 0)) {
 *     show(match.emoji(), ":" + match.name() + ":");               // 🆘 :sos:, 🧼 :soap:, 😭 :sob: ...
 * }
 * }</pre>
 *
 * <ul>
 *   <li>Names are without colons, and lowercase as Discord's are; a lookup ignores case.</li>
 *   <li>{@link #matching} lists each emoji once and leaves skin-tone variants out, one person's or two's, as Discord's does;
 *       {@link #emoji} still answers their names ({@code thumbsup_tone3}, {@code skin-tone-3}).</li>
 *   <li>{@code skin-tone-1} to {@code 5} are the tones alone: written after an emoji, as Discord's
 *       {@code :thumbsup::skin-tone-3:}, they draw as one.</li>
 *   <li>The names come from Discord's web client ({@code tools/fonts/discord_shortcodes.py}), in its picker's order.</li>
 * </ul>
 */
public final class CgEmojiShortcodes {

    /** The table: one emoji a line, its names, whether it is a skin-tone variant and its picker category, tab-separated. */
    public static final String TABLE = "crystalgraphics:ui/fonts/emoji/shortcodes.tsv";

    /** One emoji offered for what was typed: the name that matched it, without colons, and the emoji. */
    public record Match(String name, String emoji) {
    }

    /**
     * One of Discord's picker categories: its id ({@code people}, {@code nature}, {@code food}, {@code activity},
     * {@code travel}, {@code objects}, {@code symbols}, {@code flags}) and its emoji in picker order, each by its main name.
     */
    public record Category(String name, List<Match> emoji) {
    }

    /** Discord's picker, category by category in its order; each emoji once, skin-tone variants left out. Unmodifiable. */
    public static List<Category> categories() {
        return Table.CATEGORIES;
    }

    private CgEmojiShortcodes() {
    }

    /** The emoji named {@code name} ({@code "sob"}, not {@code ":sob:"}), or {@code null} when Discord has none. */
    @Nullable
    public static String emoji(String name) {
        return name == null ? null : Table.BY_NAME.get(name.toLowerCase(Locale.ROOT));
    }

    /** The main name of {@code emoji}, as it is written ({@code "sob"} for 😭), or {@code null} when Discord has none. */
    @Nullable
    public static String name(String emoji) {
        return emoji == null ? null : Table.NAMES.get(emoji);
    }

    /**
     * The emoji Discord's autocomplete offers for {@code typed}, in its order, up to {@code limit} ({@code 0} or less:
     * all of them, as Discord lists them). Empty for nothing typed.
     *
     * <p>As Discord's client does it: an emoji matches when any of its names contains what was typed, underscores and
     * spaces ignored ({@code :so} finds {@code glass_of_milk}). Its main name, the first, then ranks it: 1, plus 4 when
     * it is exactly what was typed, plus 2 when that is a whole word of it, a plural {@code s} allowed ({@code sos}),
     * plus 1 when it starts with it. Higher first, then alphabetical by main name. Discord also weighs how often each
     * player used an emoji: {@link #sort} takes that.</p>
     *
     * <p>{@link Match#name} is the main name, as Discord shows: {@code :so} lists {@code older_adult}, found by its
     * other name {@code older_person}.</p>
     */
    public static List<Match> matching(String typed, int limit) {
        if (typed == null) return Collections.emptyList();
        String query = typed.toLowerCase(Locale.ROOT);
        String bare = query.replace(" ", "").replace("_", "");
        if (bare.isEmpty()) return Collections.emptyList();
        List<Entry> found = new ArrayList<>();
        for (Entry entry : Table.LISTED) {
            for (String name : entry.bareNames) {
                if (name.contains(bare)) {
                    found.add(entry);
                    break;
                }
            }
        }
        found.sort((a, b) -> {
            int byScore = Integer.compare(score(b.names[0], query), score(a.names[0], query));
            return byScore != 0 ? byScore : a.names[0].compareTo(b.names[0]);
        });
        int count = limit > 0 ? Math.min(limit, found.size()) : found.size();
        List<Match> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) out.add(new Match(found.get(i).names[0], found.get(i).emoji));
        return out;
    }

    /**
     * Puts {@code matches} in the order {@link #matching} lists, each one's rank for {@code typed} multiplied by
     * {@code weight}: for a list with a player's own emoji in it, or one that favours what they use.
     *
     * <pre>{@code
     * List<CgEmojiShortcodes.Match> found = new ArrayList<>(CgEmojiShortcodes.matching("so", 0));
     * found.addAll(myEmoji("so"));
     * CgEmojiShortcodes.sort(found, "so", match -> timesUsed(match) > 1 ? timesUsed(match) : 1);
     * }</pre>
     *
     * <p>Equal ranks go alphabetically by {@link Match#name}, and equal names stay in the order given.</p>
     */
    public static void sort(List<Match> matches, String typed, ToDoubleFunction<Match> weight) {
        String query = typed.toLowerCase(Locale.ROOT);
        Map<Match, Double> ranks = new IdentityHashMap<>();
        for (Match match : matches) ranks.put(match, score(match.name(), query) * weight.applyAsDouble(match));
        matches.sort((a, b) -> {
            int byRank = Double.compare(ranks.get(b), ranks.get(a));
            return byRank != 0 ? byRank : a.name().compareTo(b.name());
        });
    }

    private static int score(String name, String query) {
        String lower = name.toLowerCase(Locale.ROOT);
        // A word of the name as written too, where capitals part them: pogChamp has pog
        return 1 + (lower.equals(query) ? 4 : 0) + (isWord(lower, query) || isWord(name, query) ? 2 : 0)
                + (lower.startsWith(query) ? 1 : 0);
    }

    /**
     * Whether {@code query} is a whole word of {@code name}, or that word with an {@code s} after it. A word is parted
     * by {@code _} or a capital.
     */
    private static boolean isWord(String name, String query) {
        if (query.isEmpty()) return false;
        for (int at = name.indexOf(query); at >= 0; at = name.indexOf(query, at + 1)) {
            if (at > 0 && !parts(name.charAt(at - 1))) continue;
            int end = at + query.length();
            if (end == name.length() || parts(name.charAt(end))) return true;
            if (name.charAt(end) == 's' && (end + 1 == name.length() || parts(name.charAt(end + 1)))) return true;
        }
        return false;
    }

    private static boolean parts(char c) {
        return c == '_' || Character.isUpperCase(c);
    }

    private record Entry(String emoji, String[] names, String[] bareNames) {
    }

    /** Read on first use. A missing table answers nothing rather than failing a text box. */
    private static final class Table {
        static final Map<String, String> BY_NAME = new HashMap<>();
        static final List<Entry> LISTED = new ArrayList<>();
        static final Map<String, String> NAMES = new HashMap<>();
        static final List<Category> CATEGORIES;

        static {
            Map<String, List<Match>> byCategory = new java.util.LinkedHashMap<>();
            String text = CgIO.loadSource(TABLE);
            if (text != null) {
                for (String line : text.split("\n")) {
                    String[] columns = line.split("\t");
                    if (columns.length < 3) continue;
                    String[] names = columns[1].split(" ");
                    for (String name : names) BY_NAME.put(name, columns[0]);
                    NAMES.putIfAbsent(columns[0], names[0]);
                    if ("1".equals(columns[2])) continue;
                    String[] bare = new String[names.length];
                    for (int i = 0; i < names.length; i++) bare[i] = names[i].replace("_", "");
                    LISTED.add(new Entry(columns[0], names, bare));
                    if (columns.length > 3) byCategory.computeIfAbsent(columns[3], c -> new ArrayList<>()).add(new Match(names[0], columns[0]));
                }
            }
            List<Category> categories = new ArrayList<>(byCategory.size());
            byCategory.forEach((name, emoji) -> categories.add(new Category(name, List.copyOf(emoji))));
            CATEGORIES = List.copyOf(categories);
        }

        private Table() {
        }
    }
}
