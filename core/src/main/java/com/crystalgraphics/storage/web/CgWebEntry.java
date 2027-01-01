package com.crystalgraphics.storage.web;

import javax.annotation.Nullable;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * What {@link CgWebCache} holds about one URL, and whether it is still good by RFC 9111 and 5861, as Chromium's private
 * cache decides it ({@code HttpResponseHeaders::RequiresValidation}).
 *
 * <pre>{@code
 * CgWebEntry entry = cache.get(url);
 * if (entry == null) fetch();
 * else switch (entry.use(System.currentTimeMillis())) {
 *     case FRESH -> show(cache.body(entry));
 *     case STALE_SERVE_AND_CHECK -> { show(cache.body(entry)); revalidate(entry); }
 *     case STALE_CHECK_FIRST -> revalidate(entry);
 * }
 * }</pre>
 *
 * Immutable: a change makes a new entry.
 *
 * @param url          the URL asked for, the cache's key
 * @param answeredBy   the URL that answered after redirects, which a sheet's relative links resolve against
 * @param hash         the body's SHA-256, in hex
 * @param size         the body's bytes
 * @param status       the status it was answered with
 * @param headers      the kept headers, by lower-case name
 * @param requestMillis  when the request that last answered for it was sent
 * @param responseMillis when that answer's headers arrived
 * @param usedMillis   when it was last asked for
 * @param width        a picture's intrinsic width, 0 until known
 * @param height       its height, 0 until known
 * @param frames       its frame count, 0 until known
 */
public record CgWebEntry(String url, String answeredBy, String hash, long size, int status,
                         Map<String, String> headers, long requestMillis, long responseMillis, long usedMillis,
                         int width, int height, int frames) {

    /** The longest a lifetime guessed from {@code Last-Modified} lasts. */
    static final long MOST_HEURISTIC_MILLIS = 24L * 60 * 60 * 1000;

    /** What may be done with a held body. */
    public enum Use {
        /** Show it; ask nothing. */
        FRESH,
        /** Show it at once, and revalidate behind it. */
        STALE_SERVE_AND_CHECK,
        /** Revalidate before handing it over. */
        STALE_CHECK_FIRST
    }

    /**
     * What a request for this URL does with the held body now. An image checked first still shows its old pixels
     * meanwhile: that is the caller's part, and a sheet or font never does.
     */
    public Use use(long now) {
        Map<String, String> control = cacheControl();
        if (control.containsKey("no-cache")) return Use.STALE_CHECK_FIRST;
        long age = age(now), lifetime = lifetime();
        if (age < lifetime) return Use.FRESH;
        if (control.containsKey("must-revalidate")) return Use.STALE_CHECK_FIRST;
        // Stale is shown unchecked only for as long as the answer says it may be
        String window = control.get("stale-while-revalidate");
        return window != null && age < lifetime + seconds(window) * 1000
                ? Use.STALE_SERVE_AND_CHECK : Use.STALE_CHECK_FIRST;
    }

    /** Whether the stale body may stand in when the network fails ({@code stale-if-error}). */
    public boolean usableOnError() {
        Map<String, String> control = cacheControl();
        return !control.containsKey("must-revalidate") && !control.containsKey("no-cache");
    }

    /**
     * Whether the answer may be kept on disk: not {@code no-store}, nor {@code Vary: *}. A URL's requests all send the
     * same headers, so an answer varying on named ones matches the next request too.
     */
    static boolean storable(Map<String, String> headers) {
        if (directives(headers.get("cache-control")).containsKey("no-store")) return false;
        String vary = headers.get("vary");
        return vary == null || !vary.contains("*");
    }

    /** {@code ETag}, for the next conditional request. */
    @Nullable
    public String etag() {
        return headers.get("etag");
    }

    @Nullable
    public String lastModified() {
        return headers.get("last-modified");
    }

    /** How long the answer was good for when it was made, in milliseconds (RFC 9111 section 4.2.1 and 4.2.2). */
    long lifetime() {
        String maxAge = cacheControl().get("max-age");
        if (maxAge != null) return seconds(maxAge) * 1000;
        long date = httpDate(headers.get("date"), responseMillis);
        String expires = headers.get("expires");
        // An Expires that is no date, such as 0, means already expired
        if (expires != null) return Math.max(0, httpDate(expires, date) - date);
        long modified = httpDate(headers.get("last-modified"), date);
        return Math.min(MOST_HEURISTIC_MILLIS, Math.max(0, (date - modified) / 10));
    }

    /** The answer's age now (RFC 9111 section 4.2.3). */
    long age(long now) {
        long date = httpDate(headers.get("date"), responseMillis);
        long apparent = Math.max(0, responseMillis - date);
        String age = headers.get("age");
        long corrected = (age == null ? 0 : seconds(age) * 1000) + Math.max(0, responseMillis - requestMillis);
        return Math.max(apparent, corrected) + Math.max(0, now - responseMillis);
    }

    private Map<String, String> cacheControl() {
        return directives(headers.get("cache-control"));
    }

    /** A {@code Cache-Control} header's directives, lower-cased; the first of a repeated one counts. */
    static Map<String, String> directives(@Nullable String header) {
        Map<String, String> out = new LinkedHashMap<>();
        if (header == null) return out;
        int i = 0, n = header.length();
        while (i < n) {
            int start = i;
            while (i < n && header.charAt(i) != ',' && header.charAt(i) != '=') i++;
            String name = header.substring(start, i).trim().toLowerCase(Locale.ROOT);
            String value = "";
            if (i < n && header.charAt(i) == '=') {
                start = ++i;
                // A quoted value may hold commas
                for (boolean quoted = false; i < n && (quoted || header.charAt(i) != ','); i++) {
                    if (header.charAt(i) == '"') quoted = !quoted;
                }
                value = header.substring(start, i).trim().replace("\"", "");
            }
            if (!name.isEmpty()) out.putIfAbsent(name, value);
            i++;
        }
        return out;
    }

    /** A delta-seconds value; 0, which is stale, for anything else, and no more than 2^31 as the RFC says. */
    private static long seconds(String text) {
        if (text.isEmpty()) return 0;
        long value = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') return 0;
            value = Math.min(1L << 31, value * 10 + c - '0');
        }
        return value;
    }

    /** The three forms RFC 9110 section 5.6.7 reads, or {@code otherwise}. */
    static long httpDate(@Nullable String text, long otherwise) {
        if (text == null) return otherwise;
        for (String form : new String[] {"EEE, dd MMM yyyy HH:mm:ss zzz", "EEEE, dd-MMM-yy HH:mm:ss zzz",
                "EEE MMM d HH:mm:ss yyyy"}) {
            SimpleDateFormat format = new SimpleDateFormat(form, Locale.US);
            format.setTimeZone(TimeZone.getTimeZone("GMT"));
            ParsePosition at = new ParsePosition(0);
            // asctime pads a one-digit day with a space
            Date date = format.parse(text.trim().replace("  ", " "), at);
            if (date != null) return date.getTime();
        }
        return otherwise;
    }

    CgWebEntry used(long now) {
        return new CgWebEntry(url, answeredBy, hash, size, status, headers, requestMillis, responseMillis, now,
                width, height, frames);
    }

    CgWebEntry picture(int width, int height, int frames) {
        return new CgWebEntry(url, answeredBy, hash, size, status, headers, requestMillis, responseMillis,
                usedMillis, width, height, frames);
    }
}
