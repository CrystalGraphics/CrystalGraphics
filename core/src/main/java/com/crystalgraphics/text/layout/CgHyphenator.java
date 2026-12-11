package com.crystalgraphics.text.layout;

import com.crystalgraphics.util.io.CgIO;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Where a word divides, by Liang's patterns: each pattern found in the word raises the numbers between its letters,
 * and an odd number is a break. The matching is Minikin's ({@code Hyphenator.cpp}, Apache 2.0), which Chromium uses;
 * the patterns are TeX's hyph-utf8.
 */
final class CgHyphenator {

    private static final Map<String, Optional<CgHyphenator>> BY_LANGUAGE = new ConcurrentHashMap<>();
    private static final String ASSETS = "crystalgraphics:text/hyphen/";

    private final Map<String, byte[]> patterns = new HashMap<>();
    private final Map<String, byte[]> exceptions = new HashMap<>();
    private final Map<String, byte[]> words = new ConcurrentHashMap<>();
    private int longest;

    /** The hyphenator of a BCP 47 tag, its own or its language's; null where there are no patterns. */
    @Nullable
    static CgHyphenator of(@Nullable String language) {
        if (language == null || language.isEmpty()) return null;
        return BY_LANGUAGE.computeIfAbsent(language.toLowerCase(Locale.ROOT), tag -> {
            int dash = tag.indexOf('-');
            String primary = dash < 0 ? tag : tag.substring(0, dash);
            CgHyphenator found = load(tag);
            if (found == null && !primary.equals(tag)) found = load(primary);
            if (found == null && primary.equals("en")) found = load("en-us");
            return Optional.ofNullable(found);
        }).orElse(null);
    }

    @Nullable
    private static CgHyphenator load(String tag) {
        if (!tag.matches("[a-z0-9-]+")) return null;
        String source = CgIO.loadSource(ASSETS + tag + ".pat.txt");
        if (source == null) return null;
        CgHyphenator made = new CgHyphenator();
        for (String line : source.split("\n")) {
            if (!line.startsWith("%")) for (String pattern : line.trim().split("\\s+")) made.add(pattern);
        }
        String listed = CgIO.loadSource(ASSETS + tag + ".hyp.txt");
        if (listed != null) {
            for (String line : listed.split("\n")) {
                if (line.startsWith("%")) continue;
                for (String word : line.trim().split("\\s+")) made.except(word);
            }
        }
        return made;
    }

    /** {@code a1bc2}: the letters, and a number for each gap round them. */
    private void add(String pattern) {
        if (pattern.isEmpty()) return;
        StringBuilder letters = new StringBuilder();
        byte[] values = new byte[pattern.length() + 1];
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c >= '0' && c <= '9') values[letters.length()] = (byte) (c - '0');
            else letters.append(c);
        }
        byte[] kept = new byte[letters.length() + 1];
        System.arraycopy(values, 0, kept, 0, kept.length);
        patterns.put(letters.toString(), kept);
        longest = Math.max(longest, letters.length());
    }

    private void except(String word) {
        if (word.isEmpty()) return;
        String plain = word.replace("-", "");
        byte[] breaks = new byte[plain.length() + 1];
        for (int i = 0, at = 0; i < word.length(); i++) {
            if (word.charAt(i) == '-') breaks[at] = 1;
            else at++;
        }
        exceptions.put(plain, breaks);
    }

    /**
     * An odd number at {@code i} says {@code word} may divide before its character {@code i}. The caller keeps the
     * ends it wants whole; the answer is shared and not to be changed.
     */
    byte[] breaks(String word) {
        if (words.size() > 4096) words.clear();
        return words.computeIfAbsent(word, this::find);
    }

    private byte[] find(String word) {
        String lower = word.toLowerCase(Locale.ROOT);
        if (lower.length() != word.length()) return new byte[word.length() + 1];
        byte[] listed = exceptions.get(lower);
        if (listed != null) return listed;
        String bounded = "." + lower + ".";
        byte[] gaps = new byte[bounded.length() + 1];
        for (int i = 0; i < bounded.length(); i++) {
            for (int j = i + 1; j <= Math.min(bounded.length(), i + longest); j++) {
                byte[] values = patterns.get(bounded.substring(i, j));
                if (values == null) continue;
                for (int k = 0; k < values.length; k++) gaps[i + k] = (byte) Math.max(gaps[i + k], values[k]);
            }
        }
        byte[] out = new byte[word.length() + 1];
        // The gap before word's character i is the one before bounded's i + 1
        System.arraycopy(gaps, 1, out, 0, out.length);
        return out;
    }
}
