package com.crystalgraphics.storage.web;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

/**
 * A {@code data:} URL's bytes and MIME type, as the Fetch Standard's <i>data: URL processor</i> reads it.
 *
 * <pre>{@code
 * CgDataUrl url = CgDataUrl.parse("data:image/gif;base64,R0lGODlhAQABAAAAACw=", 8 << 20);
 * byte[] file = url.body();
 * url.mimeType();                                       // "image/gif"
 *
 * CgDataUrl.parse("data:text/css,a%7Bcolor:red%7D", 1024).body();   // percent-encoded
 * }</pre>
 *
 * <ul>
 *   <li>{@code #} starts a fragment and is dropped, as a browser drops it: encode it as {@code %23}.</li>
 *   <li>A bad URL or a body over the cap throws, saying which.</li>
 * </ul>
 */
public final class CgDataUrl {

    private final String mimeType;
    private final byte[] body;

    private CgDataUrl(String mimeType, byte[] body) {
        this.mimeType = mimeType;
        this.body = body;
    }

    /** Whether {@code url} has the {@code data:} scheme, marked as a server's ({@link CgWeb#ofServer}) or not. */
    public static boolean is(String url) {
        return url.regionMatches(true, CgWeb.isOfServer(url) ? CgWeb.SERVER.length() : 0, "data:", 0, 5);
    }

    /** The URL shortened for a log or an error: its start and its length. */
    public static String describe(String url) {
        if (url.length() <= 48) return url;
        return url.substring(0, 40) + "... (" + url.length() + " characters)";
    }

    /**
     * Reads {@code url}.
     *
     * @param maxBytes the largest body taken
     * @throws IOException for a URL that is not a {@code data:} one, has no comma, has bad base64, or is over the cap
     */
    public static CgDataUrl parse(String url, int maxBytes) throws IOException {
        if (!is(url)) throw new IOException("not a data: URL");
        url = CgWeb.address(url);
        int fragment = url.indexOf('#');
        String input = url.substring(5, fragment < 0 ? url.length() : fragment);
        int comma = input.indexOf(',');
        if (comma < 0) throw new IOException("a data: URL with no comma");
        String mime = trim(input.substring(0, comma));
        // Every byte of the body took at least one character, so this refuses before decoding
        if ((long) input.length() - comma - 1 > 3L * maxBytes + 4) throw new IOException("over " + maxBytes + " bytes");
        byte[] body = percentDecode(input.substring(comma + 1));
        int marker = base64Marker(mime);
        if (marker >= 0) {
            body = forgivingBase64(body);
            mime = mime.substring(0, marker);
        }
        if (body.length > maxBytes) throw new IOException("over " + maxBytes + " bytes");
        if (mime.startsWith(";")) mime = "text/plain" + mime;
        if (mime.indexOf('/') <= 0) mime = "text/plain;charset=US-ASCII";
        return new CgDataUrl(mime.toLowerCase(Locale.ROOT), body);
    }

    /** The MIME type and its parameters, lower-cased. */
    public String mimeType() {
        return mimeType;
    }

    /** The bytes: not a copy. */
    public byte[] body() {
        return body;
    }

    private static String trim(String s) {
        int from = 0, to = s.length();
        while (from < to && isSpace(s.charAt(from))) from++;
        while (to > from && isSpace(s.charAt(to - 1))) to--;
        return s.substring(from, to);
    }

    private static boolean isSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f';
    }

    /** Where {@code ;base64} (spaces allowed after the {@code ;}) ends the type, or -1. */
    private static int base64Marker(String mime) {
        int at = mime.length() - 6;
        if (at < 0 || !mime.regionMatches(true, at, "base64", 0, 6)) return -1;
        while (at > 0 && mime.charAt(at - 1) == ' ') at--;
        return at > 0 && mime.charAt(at - 1) == ';' ? at - 1 : -1;
    }

    private static byte[] percentDecode(String body) {
        byte[] in = body.getBytes(StandardCharsets.UTF_8);
        // Base64 has none, and a picture's is megabytes
        if (body.indexOf('%') < 0) return in;
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length);
        for (int i = 0; i < in.length; i++) {
            if (in[i] == '%' && i + 2 < in.length) {
                int high = Character.digit(in[i + 1], 16), low = Character.digit(in[i + 2], 16);
                if (high >= 0 && low >= 0) {
                    out.write(high << 4 | low);
                    i += 2;
                    continue;
                }
            }
            out.write(in[i]);
        }
        return out.toByteArray();
    }

    /** The Infra Standard's forgiving-base64: whitespace ignored, padding optional. */
    private static byte[] forgivingBase64(byte[] in) throws IOException {
        byte[] packed = new byte[in.length];
        int length = 0;
        for (byte b : in) {
            if (!isSpace((char) (b & 0xFF))) packed[length++] = b;
        }
        if (length % 4 == 0) {
            for (int i = 0; i < 2 && length > 0 && packed[length - 1] == '='; i++) length--;
        }
        if (length % 4 == 1) throw new IOException("bad base64: its length");
        for (int i = 0; i < length; i++) {
            byte b = packed[i];
            boolean ok = b >= 'A' && b <= 'Z' || b >= 'a' && b <= 'z' || b >= '0' && b <= '9' || b == '+' || b == '/';
            if (!ok) throw new IOException("bad base64: a character");
        }
        byte[] exact = new byte[length];
        System.arraycopy(packed, 0, exact, 0, length);
        return Base64.getDecoder().decode(exact);
    }
}
