package com.crystalgraphics.media.demux.hls;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * An M3U8 playlist (RFC 8216) as written: a master lists {@link #variants}, a media playlist {@link #segments}.
 * Addresses are kept as written, relative to the playlist's own.
 *
 * <pre>{@code
 * CgHlsPlaylist list = CgHlsPlaylist.parse(text);
 * if (list.master()) pick(list.variants());
 * else for (CgHlsPlaylist.Segment s : list.segments()) fetch(s.uri());
 * }</pre>
 */
public record CgHlsPlaylist(List<Variant> variants, List<Rendition> audio, List<Rendition> subtitles,
                            List<Segment> segments, long sequence,
                            double targetDuration, boolean ended) {

    private static final int MOST_SEGMENTS = 100_000;

    public record Variant(String uri, long bandwidth, int width, int height, String codecs, String audioGroup) {
    }

    /**
     * An audio track with a playlist of its own.
     *
     * @param original whether it is the sound the video was made with, rather than a dub: said by its name or, on
     *                 YouTube, which marks no default, by a tag of its own
     */
    public record Rendition(String group, String uri, String language, String name, boolean isDefault,
                            boolean original) {
    }

    /** {@code bytes} of {@code length} from {@code offset}; a length of -1 is the whole address. */
    public record Range(String uri, long offset, long length) {
    }

    /**
     * @param map  what has to be read before this segment (fMP4's initialisation), or null
     * @param key  where its AES-128 key is, or null for a clear one
     * @param iv   the key's initialisation vector as written, or null for the sequence number
     */
    public record Segment(Range at, double duration, @Nullable Range map, @Nullable String key, @Nullable byte[] iv,
                          long sequence, long period) {
    }

    public boolean master() {
        return !variants.isEmpty();
    }

    public static boolean looksLike(byte[] head, int length) {
        int at = length >= 3 && (head[0] & 0xFF) == 0xEF && (head[1] & 0xFF) == 0xBB && (head[2] & 0xFF) == 0xBF ? 3 : 0;
        String tag = "#EXTM3U";
        if (length - at < tag.length()) return false;
        for (int i = 0; i < tag.length(); i++) {
            if (head[at + i] != tag.charAt(i)) return false;
        }
        return true;
    }

    public static CgHlsPlaylist parse(String text) throws IOException {
        if (text.startsWith("\ufeff")) text = text.substring(1);
        if (!text.startsWith("#EXTM3U")) throw new IOException("Not an HLS playlist");
        List<Variant> variants = new ArrayList<>();
        List<Rendition> audio = new ArrayList<>();
        List<Rendition> subtitles = new ArrayList<>();
        long period = 0;
        List<Segment> segments = new ArrayList<>();
        long sequence = 0, rangeEnd = 0;
        double target = 0, duration = -1;
        boolean ended = false;
        Range map = null;
        String key = null;
        byte[] iv = null;
        Map<String, String> stream = null;
        long rangeLength = -1, rangeOffset = 0;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.charAt(0) != '#') {
                if (stream != null) {
                    String[] size = stream.getOrDefault("RESOLUTION", "0x0").split("x");
                    variants.add(new Variant(line, number(stream.get("BANDWIDTH")), (int) number(size[0]),
                            size.length > 1 ? (int) number(size[1]) : 0, stream.getOrDefault("CODECS", ""),
                            stream.getOrDefault("AUDIO", "")));
                    stream = null;
                } else if (duration >= 0) {
                    if (segments.size() == MOST_SEGMENTS) throw new IOException("A playlist of over " + MOST_SEGMENTS);
                    segments.add(new Segment(new Range(line, rangeLength < 0 ? 0 : rangeOffset, rangeLength), duration,
                            map, key, iv, sequence + segments.size(), period));
                    rangeEnd = rangeLength < 0 ? 0 : rangeOffset + rangeLength;
                    duration = -1;
                    rangeLength = -1;
                }
                continue;
            }
            int colon = line.indexOf(':');
            String tag = colon < 0 ? line : line.substring(0, colon), value = colon < 0 ? "" : line.substring(colon + 1);
            switch (tag) {
                case "#EXT-X-STREAM-INF" -> stream = attributes(value);
                case "#EXT-X-MEDIA" -> {
                    Map<String, String> a = attributes(value);
                    if ("AUDIO".equals(a.get("TYPE")) && a.containsKey("URI")) {
                        audio.add(new Rendition(a.getOrDefault("GROUP-ID", ""), a.get("URI"),
                                a.getOrDefault("LANGUAGE", ""), a.getOrDefault("NAME", ""), "YES".equals(a.get("DEFAULT")),
                                original(a)));
                    } else if ("SUBTITLES".equals(a.get("TYPE")) && a.containsKey("URI")) {
                        subtitles.add(new Rendition(a.getOrDefault("GROUP-ID", ""), a.get("URI"),
                                a.getOrDefault("LANGUAGE", ""), a.getOrDefault("NAME", ""), "YES".equals(a.get("DEFAULT")),
                                false));
                    }
                }
                case "#EXTINF" -> duration = Math.max(0, decimal(value.split(",", 2)[0]));
                case "#EXT-X-TARGETDURATION" -> target = decimal(value);
                case "#EXT-X-MEDIA-SEQUENCE" -> sequence = number(value);
                case "#EXT-X-ENDLIST" -> ended = true;
                // Timestamps start over: numbered so a live window sliding past the tag keeps the count
                case "#EXT-X-DISCONTINUITY-SEQUENCE" -> period = number(value);
                case "#EXT-X-DISCONTINUITY" -> period++;
                case "#EXT-X-BYTERANGE" -> {
                    String[] part = value.split("@", 2);
                    rangeLength = number(part[0]);
                    rangeOffset = part.length > 1 ? number(part[1]) : rangeEnd;
                }
                case "#EXT-X-MAP" -> {
                    Map<String, String> a = attributes(value);
                    String[] part = a.getOrDefault("BYTERANGE", "").split("@", 2);
                    boolean ranged = !part[0].isEmpty();
                    map = new Range(a.getOrDefault("URI", ""), ranged && part.length > 1 ? number(part[1]) : 0,
                            ranged ? number(part[0]) : -1);
                }
                case "#EXT-X-KEY" -> {
                    Map<String, String> a = attributes(value);
                    String method = a.getOrDefault("METHOD", "NONE");
                    if (method.equals("NONE")) {
                        key = null;
                        iv = null;
                    } else if (method.equals("AES-128") && a.containsKey("URI")) {
                        key = a.get("URI");
                        iv = a.containsKey("IV") ? hex(a.get("IV")) : null;
                    } else {
                        throw new IOException("This stream is encrypted with " + method + ", which is not played");
                    }
                }
                default -> {
                }
            }
        }
        return new CgHlsPlaylist(variants, audio, subtitles, segments, sequence, target, ended);
    }

    private static boolean original(Map<String, String> media) {
        if (media.getOrDefault("NAME", "").toLowerCase(Locale.ROOT).contains("original")) return true;
        // Base64 of a protobuf holding "acont" = "original"
        try {
            byte[] tags = Base64.getDecoder().decode(media.getOrDefault("YT-EXT-XTAGS", ""));
            return new String(tags, StandardCharsets.ISO_8859_1).contains("original");
        } catch (IllegalArgumentException notBase64) {
            return false;
        }
    }

    /** {@code KEY=value,KEY="a, quoted one"}. */
    private static Map<String, String> attributes(String list) {
        Map<String, String> out = new HashMap<>();
        int at = 0;
        while (at < list.length()) {
            int equals = list.indexOf('=', at);
            if (equals < 0) break;
            String name = list.substring(at, equals).trim();
            int end;
            if (equals + 1 < list.length() && list.charAt(equals + 1) == '"') {
                end = list.indexOf('"', equals + 2);
                if (end < 0) end = list.length();
                out.put(name, list.substring(equals + 2, end));
                end = list.indexOf(',', end);
            } else {
                end = list.indexOf(',', equals + 1);
                out.put(name, list.substring(equals + 1, end < 0 ? list.length() : end).trim());
            }
            if (end < 0) break;
            at = end + 1;
        }
        return out;
    }

    private static long number(@Nullable String value) throws IOException {
        if (value == null) return 0;
        try {
            return Math.max(0, Long.parseLong(value.trim()));
        } catch (NumberFormatException e) {
            throw new IOException("A playlist number is not one: " + value);
        }
    }

    private static double decimal(String value) throws IOException {
        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            throw new IOException("A playlist number is not one: " + value);
        }
    }

    private static byte[] hex(String value) throws IOException {
        String digits = value.startsWith("0x") || value.startsWith("0X") ? value.substring(2) : value;
        byte[] out = new byte[16];
        if (digits.isEmpty() || digits.length() > 32) throw new IOException("A bad key vector: " + value);
        for (int i = 0; i < digits.length(); i++) {
            int digit = Character.digit(digits.charAt(digits.length() - 1 - i), 16);
            if (digit < 0) throw new IOException("A bad key vector: " + value);
            out[15 - i / 2] |= (byte) (digit << (i % 2 * 4));
        }
        return out;
    }
}
