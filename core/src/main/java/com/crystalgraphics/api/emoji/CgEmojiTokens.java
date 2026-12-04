package com.crystalgraphics.api.emoji;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The {@code <namespace:name>} tokens of a string that name a loaded emoji. Text layout draws these; what a field or a
 * picker needs to treat one as a single character.
 *
 * <pre>{@code
 * for (CgEmojiTokens.Token t : CgEmojiTokens.find("gg <pakacord:kek>")) {
 *     t.start();   // 3, its first char
 *     t.end();     // past its '>'
 *     t.emoji();   // the pack's kek
 * }
 * }</pre>
 *
 * <pre>{@code
 * // a text box keeping a token whole
 * CgEmojiTokens.Token inside = CgEmojiTokens.containing(text, index);   // index strictly inside one, else null
 * int cut = CgEmojiTokens.snap(text, index);                            // index, or that token's start
 * }</pre>
 *
 * <p>A token naming no loaded emoji is not one: it stays text.</p>
 */
public final class CgEmojiTokens {

    /** One token: {@code [start, end)} in the string, and what it names. */
    public record Token(int start, int end, CgEmoji emoji) {
    }

    private static final Pattern TOKEN = Pattern.compile("<([a-z0-9_.-]{2,64}):([A-Za-z0-9_]{2,32}|~icon)>");

    private CgEmojiTokens() {
    }

    /** The tokens of {@code text} naming loaded emoji, in order; empty where there are none. */
    public static List<Token> find(CharSequence text) {
        int from = open(text);
        if (from < 0) return List.of();
        Matcher m = TOKEN.matcher(text);
        List<Token> out = null;
        for (boolean found = m.find(from); found; found = m.find()) {
            CgEmoji emoji = CgEmojiPacks.find(m.group(1), m.group(2));
            if (emoji == null) continue;
            if (out == null) out = new ArrayList<>();
            out.add(new Token(m.start(), m.end(), emoji));
        }
        return out == null ? List.of() : out;
    }

    /** The token {@code index} is strictly inside, or null: between its first char and past its last. */
    @Nullable
    public static Token containing(CharSequence text, int index) {
        for (Token t : find(text)) {
            if (index > t.start() && index < t.end()) return t;
        }
        return null;
    }

    /** {@code index}, or the start of the token it is inside: where a string can be cut. */
    public static int snap(CharSequence text, int index) {
        Token t = containing(text, index);
        return t == null ? index : t.start();
    }

    /** Whether {@code text} could hold a token: whether what is made from it needs to watch {@code CgEmojiPacks.generation}. */
    public static boolean mayHold(CharSequence text) {
        return open(text) >= 0;
    }

    /** The token starting at {@code at}, or null. */
    @Nullable
    public static Token at(CharSequence text, int at) {
        Matcher m = TOKEN.matcher(text).region(at, text.length());
        if (!m.lookingAt()) return null;
        CgEmoji emoji = CgEmojiPacks.find(m.group(1), m.group(2));
        return emoji == null ? null : new Token(at, m.end(), emoji);
    }

    /**
     * What a cache of something shaped from {@code text} adds to its key: 0 for text that can hold no token, else the
     * packs' generation, or -1 where tokens are not drawn.
     */
    public static int cacheKey(CharSequence text, boolean drawn) {
        return open(text) < 0 ? 0 : drawn ? CgEmojiPacks.generation() : -1;
    }

    /** The first {@code "<namespace:"}, or -1: code is full of {@code <}, so one alone says nothing. */
    private static int open(CharSequence text) {
        for (int i = 0, n = text.length(); i < n; i++) {
            if (text.charAt(i) != '<') continue;
            int j = i + 1;
            while (j < n && namespaceChar(text.charAt(j))) j++;
            if (j - i > 2 && j < n && text.charAt(j) == ':') return i;
        }
        return -1;
    }

    private static boolean namespaceChar(char c) {
        return c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_' || c == '.' || c == '-';
    }
}
