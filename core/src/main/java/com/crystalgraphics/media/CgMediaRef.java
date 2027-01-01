package com.crystalgraphics.media;

import com.crystalgraphics.media.youtube.CgYouTube;
import com.crystalgraphics.serialization.CgCodec;
import com.crystalgraphics.serialization.CgCodecs;
import com.crystalgraphics.storage.web.CgWebException;
import com.crystalgraphics.storage.web.CgWebUrl;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What to play, and how it is meant to be fetched: a value that can travel, be saved and be shown to a player. Made by
 * a factory, or from what somebody typed.
 *
 * <pre>{@code
 * CgMediaRef.parse("https://youtu.be/dQw4w9WgXcQ");          // youtube:dQw4w9WgXcQ
 * CgMediaRef.parse("https://example.com/film.mp4");          // web: each player fetches it, once they agree
 * CgMediaRef.parse("hosted:movies/trailer.mp4");             // from the server's media folder, or its mirror
 * CgMediaRef.parse("relayed:https://example.com/film.mp4");  // the server fetches it and sends it on
 * CgMediaRef.parse("mymod:videos/intro.mp4");                // in a mod or a resource pack
 *
 * CgMediaRef.web(url);
 * CgMediaRef.custom("twitch", "somebody");                   // a kind CgMediaResolvers was told about
 * }</pre>
 *
 * <ul>
 *   <li>A factory throws {@link IllegalArgumentException} for what its kind cannot be, and {@link #parse} for text that
 *       is none of them.</li>
 *   <li>A file of this machine's own is not one: a reference is for something others can play too.</li>
 *   <li>{@link #toString} gives text {@link #parse} reads back.</li>
 * </ul>
 */
public record CgMediaRef(Kind kind, String scheme, String value) {

    public enum Kind {
        NONE,
        ASSET,
        WEB,
        YOUTUBE,
        RELAYED,
        HOSTED,
        CUSTOM
    }

    /** Nothing to play. */
    public static final CgMediaRef NONE = new CgMediaRef(Kind.NONE, "", "");

    /** The longest a value may be. */
    public static final int MAX_LENGTH = 2048;

    public static final CgCodec<CgMediaRef> CODEC = CgCodecs.record(
            CgCodecs.field("k", CgCodecs.STRING, ref -> ref.kind.name()),
            CgCodecs.field("s", CgCodecs.STRING, CgMediaRef::scheme),
            CgCodecs.field("v", CgCodecs.STRING, CgMediaRef::value),
            (kind, scheme, value) -> new CgMediaRef(Kind.valueOf(kind), scheme, value));

    private static final Pattern YOUTUBE_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Pattern SCHEME = Pattern.compile("[a-z][a-z0-9_-]{1,31}");
    private static final Pattern ASSET_ID = Pattern.compile("[a-z0-9_.-]{2,}:[a-z0-9_.-][a-z0-9_./-]*");

    public CgMediaRef {
        if (value.length() > MAX_LENGTH) throw new IllegalArgumentException("an address over " + MAX_LENGTH + " characters");
        boolean custom = kind == Kind.CUSTOM;
        if (custom ? !SCHEME.matcher(scheme).matches() : !scheme.isEmpty()) {
            throw new IllegalArgumentException("not a scheme: " + scheme);
        }
        boolean fits = switch (kind) {
            case NONE -> value.isEmpty();
            case ASSET -> ASSET_ID.matcher(value).matches() && !value.contains("..");
            case WEB, RELAYED -> webAddress(value);
            case YOUTUBE -> YOUTUBE_ID.matcher(value).matches();
            case HOSTED -> isInside(value);
            case CUSTOM -> !value.isEmpty() && value.chars().allMatch(c -> c >= ' ');
        };
        if (!fits) throw new IllegalArgumentException("not a " + kind.name().toLowerCase(Locale.ROOT) + " address: " + value);
    }

    public static CgMediaRef asset(String id) {
        return new CgMediaRef(Kind.ASSET, "", id);
    }

    public static CgMediaRef web(String url) {
        return new CgMediaRef(Kind.WEB, "", url.trim());
    }

    /** {@code video} is a page's link or the id itself. */
    public static CgMediaRef youtube(String video) {
        String id = CgYouTube.id(video.trim());
        return new CgMediaRef(Kind.YOUTUBE, "", id != null ? id : video.trim());
    }

    public static CgMediaRef relayed(String url) {
        return new CgMediaRef(Kind.RELAYED, "", url.trim());
    }

    /** {@code path} is relative to the server's media folder, with forward slashes. */
    public static CgMediaRef hosted(String path) {
        return new CgMediaRef(Kind.HOSTED, "", path.trim());
    }

    public static CgMediaRef custom(String scheme, String value) {
        return new CgMediaRef(Kind.CUSTOM, scheme, value);
    }

    /** What {@code text} names. */
    public static CgMediaRef parse(String text) {
        String at = text.trim();
        if (at.isEmpty()) return NONE;
        if (CgYouTube.id(at) != null) return youtube(at);
        if (CgWebUrl.is(at)) return web(at);
        int colon = at.indexOf(':');
        if (colon > 0) {
            String scheme = at.substring(0, colon).toLowerCase(Locale.ROOT), rest = at.substring(colon + 1);
            if (scheme.equals("youtube")) return youtube(rest);
            if (scheme.equals("hosted")) return hosted(rest);
            if (scheme.equals("relayed")) return relayed(rest);
            if (CgMediaResolvers.knows(scheme)) return custom(scheme, rest);
        }
        return asset(at);
    }

    public boolean isNone() {
        return kind == Kind.NONE;
    }

    @Override
    public String toString() {
        return switch (kind) {
            case NONE -> "";
            case ASSET, WEB -> value;
            case YOUTUBE -> "youtube:" + value;
            case RELAYED -> "relayed:" + value;
            case HOSTED -> "hosted:" + value;
            case CUSTOM -> scheme + ":" + value;
        };
    }

    private static boolean webAddress(String url) {
        if (!CgWebUrl.is(url)) return false;
        try {
            CgWebUrl parsed = CgWebUrl.parse(url);
            return parsed.username().isEmpty() && parsed.password().isEmpty();
        } catch (CgWebException bad) {
            return false;
        }
    }

    /** Whether {@code path} names a file inside a folder on every platform: relative, and with no way up or out. */
    public static boolean isInside(String path) {
        if (path.isEmpty() || path.indexOf('\\') >= 0 || path.indexOf(':') >= 0 || path.indexOf('\0') >= 0) return false;
        for (String part : path.split("/", -1)) {
            // Windows drops a name's trailing dots and spaces, which turns ".. " into ".."
            if (part.isEmpty() || part.endsWith(".") || part.endsWith(" ")) return false;
        }
        return true;
    }
}
