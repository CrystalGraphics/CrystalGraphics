package com.crystalgraphics.storage.web;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Random;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** {@code data:} URLs as the Fetch Standard's processor reads them. */
public class CgDataUrlTest {

    private static CgDataUrl read(String url) throws IOException {
        return CgDataUrl.parse(url, 1024);
    }

    private static String text(String url) throws IOException {
        return new String(read(url).body(), StandardCharsets.UTF_8);
    }

    @Test
    public void base64WithOrWithoutPaddingAndSpaces() throws IOException {
        byte[] hello = "hello".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(hello, read("data:text/plain;base64,aGVsbG8=").body());
        assertArrayEquals(hello, read("data:text/plain;base64,aGVsbG8").body());
        assertArrayEquals(hello, read("data:text/plain; base64,aGVs%20bG8=").body());
        assertArrayEquals(hello, read("data:text/plain;BASE64, aGVs\nbG8= ").body());
        assertEquals("image/gif", read("data:image/GIF;base64,R0lG").mimeType());
    }

    @Test
    public void percentEncodedAndLiteral() throws IOException {
        assertEquals("a{color:red}", text("data:text/css,a%7Bcolor:red%7D"));
        assertEquals("100% %zz", text("data:,100%25 %zz"));
        // Not a marker: no ';' before it
        assertEquals("aGVsbG8=", text("data:text/base64,aGVsbG8="));
        assertEquals("a", text("data:,a#b"));
        assertEquals("a,b", text("data:,a,b"));
    }

    @Test
    public void theMimeTypeDefaults() throws IOException {
        assertEquals("text/plain;charset=us-ascii", read("data:,x").mimeType());
        assertEquals("text/plain;charset=utf-8", read("data:;charset=UTF-8,x").mimeType());
        assertEquals("text/plain;charset=us-ascii", read("data:nonsense,x").mimeType());
        assertEquals("image/png", read("DATA: image/png ,x").mimeType());
    }

    @Test
    public void badOnesAreRefused() {
        for (String url : new String[] {"data:text/plain", "data:;base64,a", "data:;base64,ab!=", "data:;base64,a===",
                "http://x/y"}) {
            try {
                read(url);
                fail(url);
            } catch (IOException expected) {
                // refused
            }
        }
    }

    @Test
    public void theCapIsOfTheBody() throws IOException {
        assertEquals(4, CgDataUrl.parse("data:,%41%41%41%41", 4).body().length);
        try {
            CgDataUrl.parse("data:,AAAAA", 4);
            fail("5 bytes taken for 4");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("4 bytes"));
        }
    }

    @Test
    public void anyInputIsABodyWithinTheCapOrRefused() {
        String[] pieces = {"data:", ",", ";", "base64", "%", "%4", "=", " ", "\n", "#", "/", "text", "A", "f", "+",
                String.valueOf((char) 0xE9), String.valueOf((char) 0xD800), String.valueOf((char) 0)};
        Random random = new Random(20261204);
        int read = 0;
        for (int i = 0; i < 200_000; i++) {
            StringBuilder url = new StringBuilder(random.nextInt(4) == 0 ? "" : "data:");
            for (int n = random.nextInt(24); n > 0; n--) url.append(pieces[random.nextInt(pieces.length)]);
            try {
                CgDataUrl parsed = CgDataUrl.parse(url.toString(), 16);
                assertTrue(url.toString(), parsed.body().length <= 16);
                assertTrue(url.toString(), parsed.mimeType().indexOf('/') > 0);
                read++;
            } catch (IOException expected) {
                // refused
            } catch (RuntimeException e) {
                throw new AssertionError(url.toString(), e);
            }
        }
        assertTrue("read " + read, read > 5_000);
    }

    @Test
    public void longOnesAreShortened() {
        String url = "data:image/png;base64," + "A".repeat(100);
        assertTrue(CgDataUrl.describe(url).length() < 70);
        assertEquals("data:,x", CgDataUrl.describe("data:,x"));
    }
}
