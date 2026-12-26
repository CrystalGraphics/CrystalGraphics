package com.crystalgraphics.text.layout;

import com.crystalgraphics.api.text.CgCjkRules;
import com.crystalgraphics.api.text.CgTextDirection;
import com.crystalgraphics.api.text.CgWordBreak;
import com.crystalgraphics.text.unicode.CgBidi;
import com.crystalgraphics.text.unicode.CgGraphemes;
import com.google.gson.GsonBuilder;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Right-to-left order, line breaks and characters, against Unicode's own test files. Run it on the Java it ships for:
 *
 * <pre>{@code
 * python -I tools/conformance/unicode.py          # once, from CrystalGUI: downloads the files
 * ./gradlew :core:unicode :core:unicodeOnJava8
 * }</pre>
 *
 * <p>Every case passes, so one that fails is a failed test. A case is one line of a file. Scores and failures are written to {@code build/conformance}, or to
 * {@code -PconformanceDir=<folder>}. Written in Java 8's syntax.</p>
 */
public class UnicodeConformanceTest {

    private static Path data, results;

    @BeforeClass
    public static void find() throws IOException {
        String at = System.getProperty("crystalgraphics.unicode");
        data = Paths.get(at);
        if (!Files.isRegularFile(data.resolve("LineBreakTest.txt"))) {
            throw new IOException("No Unicode test files in " + at + ": python -I tools/conformance/unicode.py");
        }
        results = Paths.get(System.getProperty("crystalgraphics.unicode.results"));
        Files.createDirectories(results);
    }

    // ── Order (UAX #9) ──────────────────────────────────────────────────────

    /** Levels and visual order of given characters. */
    @Test
    public void bidiCharacterTest() throws IOException {
        Score score = Score.of("text-bidi", "BidiCharacterTest.txt");
        try (BufferedReader in = open("BidiCharacterTest.txt")) {
            for (String line; (line = in.readLine()) != null; ) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] field = line.split(";", -1);
                StringBuilder text = new StringBuilder();
                List<Integer> at = new ArrayList<>();
                for (String hex : field[0].split(" ")) {
                    at.add(text.length());
                    text.appendCodePoint(Integer.parseInt(hex, 16));
                }
                int direction = Integer.parseInt(field[1]);
                CgTextDirection base = direction == 0 ? CgTextDirection.LTR : direction == 1 ? CgTextDirection.RTL
                        : CgTextDirection.AUTO;
                score.check(line, order(text.toString(), at, base, Integer.parseInt(field[2]),
                        field[3].split(" "), field[4]));
            }
        }
        score.requireAll();
    }

    /** The same for every pattern of character kinds, each kind stood for by one character. */
    @Test
    public void bidiTest() throws IOException {
        Map<String, Character> kinds = kinds();
        Score score = Score.of("text-bidi", "BidiTest.txt");
        try (BufferedReader in = open("BidiTest.txt")) {
            String[] levels = new String[0];
            String order = "";
            for (String line; (line = in.readLine()) != null; ) {
                if (line.startsWith("@Levels:")) levels = line.substring(8).trim().split("\\s+");
                else if (line.startsWith("@Reorder:")) order = line.substring(9).trim();
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("@")) continue;
                String[] field = line.split(";");
                StringBuilder text = new StringBuilder();
                List<Integer> at = new ArrayList<>();
                for (String kind : field[0].trim().split("\\s+")) {
                    at.add(text.length());
                    text.append(kinds.get(kind).charValue());
                }
                int directions = Integer.parseInt(field[1].trim(), 16);
                String wrong = null;
                if ((directions & 1) != 0) wrong = order(text.toString(), at, CgTextDirection.AUTO, -1, levels, order);
                if (wrong == null && (directions & 2) != 0) wrong = order(text.toString(), at, CgTextDirection.LTR, -1, levels, order);
                if (wrong == null && (directions & 4) != 0) wrong = order(text.toString(), at, CgTextDirection.RTL, -1, levels, order);
                score.check(line + "  (" + String.join(" ", levels) + ")", wrong);
            }
        }
        score.requireAll();
    }

    /**
     * What layout does: {@link CgBidi} over the paragraph, then its reorder by level. {@code levels} has an {@code x} for
     * a character that is never drawn, which neither comparison counts. Null when it is right.
     */
    private static String order(String text, List<Integer> at, CgTextDirection direction, int paragraph, String[] levels,
                                String expected) {
        byte[] bidi = CgBidi.levels(text, direction);
        int base = CgBidi.paragraphLevel(text, direction);
        String wrong = paragraph >= 0 && base != paragraph ? "paragraph level " + base : null;
        List<Integer> drawn = new ArrayList<>();
        for (int i = 0; i < at.size(); i++) {
            if (levels[i].equals("x")) continue;
            int level = bidi == null ? 0 : bidi[at.get(i)];
            if (wrong == null && level != Integer.parseInt(levels[i])) wrong = "level of " + i + " is " + level;
            drawn.add(i);
        }
        byte[] of = new byte[drawn.size()];
        Object[] indices = drawn.toArray();
        for (int i = 0; i < of.length; i++) of[i] = bidi == null ? 0 : bidi[at.get(drawn.get(i))];
        CgBidi.reorderVisually(of, indices);
        StringBuilder visual = new StringBuilder();
        for (Object index : indices) visual.append(visual.length() == 0 ? "" : " ").append(index);
        boolean order = visual.toString().equals(expected);
        // A wrong level that leaves every character in its place is still a failure, and is told apart
        if (wrong != null) return order ? wrong + ", order right" : wrong + ", order " + visual;
        return order ? null : "order " + visual;
    }

    private static Map<String, Character> kinds() {
        String[] names = {"L", "R", "AL", "EN", "ES", "ET", "AN", "CS", "NSM", "BN", "B", "S", "WS", "ON",
                "LRE", "LRO", "RLE", "RLO", "PDF", "LRI", "RLI", "FSI", "PDI"};
        // By number: a separator typed into the source is easily turned into a space
        int[] characters = {'a', 0x05D0, 0x0627, '0', '+', '$', 0x0660, ',', 0x0300, 0x00AD, 0x2029, 0x0009,
                ' ', '!', 0x202A, 0x202D, 0x202B, 0x202E, 0x202C, 0x2066, 0x2067, 0x2068, 0x2069};
        Map<String, Character> kinds = new HashMap<>();
        for (int i = 0; i < names.length; i++) kinds.put(names[i], (char) characters[i]);
        return kinds;
    }

    // ── Line breaks (UAX #14) and characters (UAX #29) ──────────────────────

    /** Where text may wrap under CSS's defaults: each paragraph's breaks, and one after each line ending. */
    @Test
    public void lineBreakTest() throws IOException {
        boundaries("text-lines", "LineBreakTest.txt", new Boundaries() {
            @Override
            public BitSet of(String text) {
                BitSet at = new BitSet();
                for (int[] paragraph : CgTextLayoutEngine.paragraphRanges(text)) {
                    at.set(paragraph[0]);
                    String segment = text.substring(paragraph[0], paragraph[1]);
                    for (int b : CgLineBreaker.breakOpportunities(segment, CgWordBreak.NORMAL, CgCjkRules.LineBreak.AUTO)) {
                        at.set(paragraph[0] + b);
                    }
                }
                return at;
            }
        });
    }

    /** The characters a forced break and an ellipsis keep whole. CrystalGUI's caret has its own, scored there. */
    @Test
    public void graphemeBreakTest() throws IOException {
        boundaries("text-characters-layout", "GraphemeBreakTest.txt", new Boundaries() {
            @Override
            public BitSet of(String text) {
                BitSet at = new BitSet();
                for (int b : CgGraphemes.boundaries(text)) at.set(b);
                return at;
            }
        });
    }

    private interface Boundaries {
        BitSet of(String text);
    }

    /** A file of {@code × 0061 ÷ 0062 ÷} lines: ÷ is a boundary. Only those between two characters are compared. */
    private static void boundaries(String suite, String file, Boundaries ours) throws IOException {
        Score score = Score.of(suite, file);
        try (BufferedReader in = open(file)) {
            for (String line; (line = in.readLine()) != null; ) {
                int hash = line.indexOf('#');
                String marks = (hash < 0 ? line : line.substring(0, hash)).trim();
                if (marks.isEmpty()) continue;
                StringBuilder text = new StringBuilder();
                BitSet expected = new BitSet();
                for (String token : marks.split("\\s+")) {
                    if (token.equals("÷")) expected.set(text.length());
                    else if (!token.equals("×")) text.appendCodePoint(Integer.parseInt(token, 16));
                }
                BitSet found = ours.of(text.toString());
                expected.clear(0);
                expected.clear(text.length());
                found.clear(0);
                found.clear(text.length(), Math.max(text.length(), found.length()) + 1);
                score.check(marks, found.equals(expected) ? null : "breaks at " + found + ", not " + expected);
            }
        }
        score.requireAll();
    }

    private static BufferedReader open(String name) throws IOException {
        return Files.newBufferedReader(data.resolve(name), StandardCharsets.UTF_8);
    }

    @AfterClass
    public static void report() throws IOException {
        Score.write();
    }

    /** One suite's count, written as CrystalGUI's {@code Score} writes its own, so one script reads both. */
    private static final class Score {
        private static final Map<String, Score> SUITES = new LinkedHashMap<>();

        private final Map<String, Map<String, String>> failing = new LinkedHashMap<>();
        private final Map<String, int[]> pages = new LinkedHashMap<>();
        private String page;

        static Score of(String suite, String page) {
            Score score = SUITES.get(suite);
            if (score == null) SUITES.put(suite, score = new Score());
            score.page = page;
            score.pages.put(page, new int[2]);
            return score;
        }

        /** {@code wrong} is null when the case came out right. */
        void check(String what, String wrong) {
            int[] count = pages.get(page);
            count[0]++;
            if (wrong == null) {
                count[1]++;
                return;
            }
            Map<String, String> failed = failing.get(page);
            if (failed == null) failing.put(page, failed = new LinkedHashMap<>());
            failed.put(what.replaceAll("\\s+", " "), wrong);
        }

        void requireAll() {
            Map<String, String> failed = failing.get(page);
            if (failed != null) Assert.fail(page + ": " + failed.size() + " cases fail, listed in the suite's json");
        }

        static void write() throws IOException {
            String java = System.getProperty("java.specification.version");
            for (Map.Entry<String, Score> each : SUITES.entrySet()) {
                String suite = each.getKey() + (java.equals("1.8") ? "-java8" : "");
                Score score = each.getValue();
                int run = 0, passed = 0;
                for (Map.Entry<String, int[]> page : score.pages.entrySet()) {
                    run += page.getValue()[0];
                    passed += page.getValue()[1];
                    print(page.getKey() + ", Java " + java, page.getValue()[1], page.getValue()[0]);
                }
                print(suite, passed, run);
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("suite", suite);
                result.put("passed", passed);
                result.put("run", run);
                result.put("leftOut", new LinkedHashMap<String, Integer>());
                result.put("failing", score.failing);
                try (Writer out = Files.newBufferedWriter(results.resolve(suite + ".json"), StandardCharsets.UTF_8)) {
                    new GsonBuilder().disableHtmlEscaping().create().toJson(result, out);
                }
            }
        }

        private static void print(String name, int passed, int run) {
            System.out.printf(Locale.ROOT, "CONFORMANCE %s: %d of %d (%.2f%%)%n", name, passed, run, 100.0 * passed / run);
        }
    }
}
