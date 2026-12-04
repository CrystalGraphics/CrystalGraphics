package com.crystalgraphics.storage.web;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * URLs as web-platform-tests' {@code url/resources/urltestdata.json} (BSD-3) says browsers read them: every case whose
 * URL is http or https, by itself or by the base it is relative to.
 */
public class CgWebUrlTest {

    private static final Pattern SCHEME = Pattern.compile("^[\\x00-\\x20]*([a-zA-Z][a-zA-Z0-9+.\\-\\t\\n\\r]*):");

    /** The scheme {@code input} would have, from itself or its base; null where neither says. */
    private static String schemeOf(String input, String base) {
        Matcher m = SCHEME.matcher(input);
        if (m.find()) return m.group(1).replaceAll("[\\t\\n\\r]", "").toLowerCase();
        return base == null ? null : schemeOf(base, null);
    }

    @Test
    public void webPlatformTests() throws IOException {
        JsonArray cases;
        try (InputStream in = CgWebUrlTest.class.getResourceAsStream("/web/urltestdata.json");
             Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            cases = JsonParser.parseReader(reader).getAsJsonArray();
        }
        List<String> faults = new ArrayList<>();
        int run = 0;
        for (JsonElement element : cases) {
            if (!element.isJsonObject()) continue;
            JsonObject each = element.getAsJsonObject();
            String input = each.get("input").getAsString();
            String base = each.has("base") && !each.get("base").isJsonNull() ? each.get("base").getAsString() : null;
            String scheme = schemeOf(input, base);
            boolean failure = each.has("failure");
            if (scheme != null && !scheme.equals("http") && !scheme.equals("https")) continue;
            if (scheme == null && !failure) continue;
            // A relative reference against a base of another scheme is that scheme's business
            if (base != null && schemeOf(input, null) == null && !"http".equals(schemeOf(base, null))
                    && !"https".equals(schemeOf(base, null))) {
                continue;
            }
            run++;
            String got;
            try {
                CgWebUrl url = base == null ? CgWebUrl.parse(input) : CgWebUrl.parse(base).resolve(input);
                got = url.href();
            } catch (CgWebException e) {
                got = null;
            }
            String expected = failure ? null : each.get("href").getAsString();
            // WPT keeps a bare "#": the fragment is there, empty
            if (expected == null ? got != null : !expected.equals(got)) {
                faults.add("'" + input + "' on " + base + ": expected " + expected + ", got " + got);
            }
        }
        assertTrue("only " + run + " cases ran", run > 300);
        assertTrue(faults.size() + " of " + run + " differ:\n" + String.join("\n", faults), faults.isEmpty());
    }

    @Test
    public void theKeyLeavesOutTheFragment() throws CgWebException {
        CgWebUrl url = CgWebUrl.parse("https://Example.com:443/a/../b.png?x#y");
        assertEquals("https://example.com/b.png?x", url.toString());
        assertEquals("https://example.com/b.png?x#y", url.href());
        assertEquals(443, url.effectivePort());
        assertEquals(-1, url.port());
        assertEquals("/b.png", url.path());
        assertEquals("https://cdn.example.org/c", url.resolve("//cdn.example.org/c").toString());
        assertEquals("https://example.com/a", url.resolve("a").toString());
    }

    /** UTS #46's deviation characters, as browsers keep them. */
    @Test
    public void deviationCharactersStay() throws CgWebException {
        assertEquals("xn--fa-hia.de", CgWebUrl.parse("http://fa\u00df.de/").host());
        assertEquals("xn--nxasmm1c.com", CgWebUrl.parse("http://\u03b2\u03cc\u03bb\u03bf\u03c2.com/").host());
        assertEquals("xn--ab-j1t", CgWebUrl.parse("http://a\u200cb/").host());
        // The rest still maps as it did
        assertEquals("xn--bcher-kva.example", CgWebUrl.parse("http://B\u00dccher.example/").host());
    }

    @Test
    public void anythingIsAUrlOrRefused() {
        String[] pieces = {"http://", "https:", "//", "/", "\\", "..", ".", "%2e", "[", "]", ":", "::", "@", "?", "#",
                "a", "9", "0x", "%", "%41", " ", "\t", "-", "xn--", String.valueOf((char) 0x3002),
                String.valueOf((char) 0xD800), String.valueOf((char) 0), "ftp:", "65536"};
        Random random = new Random(20261204);
        int read = 0;
        for (int i = 0; i < 200_000; i++) {
            StringBuilder text = new StringBuilder(random.nextBoolean() ? "http://" : "");
            for (int n = random.nextInt(12); n > 0; n--) text.append(pieces[random.nextInt(pieces.length)]);
            try {
                CgWebUrl url = CgWebUrl.parse(text.toString());
                // Parsing what was written answers the same URL
                assertEquals(text.toString(), url.href(), CgWebUrl.parse(url.href()).href());
                url.resolve(text.substring(0, random.nextInt(text.length() + 1)));
                read++;
            } catch (CgWebException expected) {
                // refused
            } catch (RuntimeException e) {
                throw new AssertionError(text.toString(), e);
            }
        }
        assertTrue("read " + read, read > 5_000);
    }
}
