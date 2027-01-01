package com.crystalgraphics.media.demux.hls;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A subtitle rendition's WebVTT segments as one file on the video's clock.
 *
 * <p>Each segment may say where its times fall among the video's timestamps ({@code X-TIMESTAMP-MAP}, RFC 8216 3.5),
 * and a cue running over a boundary is written in both segments.</p>
 */
final class CgHlsSubtitles {

    private static final Pattern MAP = Pattern.compile("X-TIMESTAMP-MAP=(\\S+)");
    private static final Pattern TIMING = Pattern.compile("([\\d:]+\\.\\d{3})\\s+-->\\s+([\\d:]+\\.\\d{3})(.*)");

    private CgHlsSubtitles() {
    }

    /** {@code start} is the video's first timestamp in microseconds, which its own clock counts from. */
    static String join(List<String> segments, long start) {
        Set<String> cues = new LinkedHashSet<>();
        for (String segment : segments) {
            String text = segment.replace("\r\n", "\n").replace('\r', '\n');
            long shift = shift(text, start);
            for (String block : text.split("\n\n+")) {
                Matcher timing = TIMING.matcher(block);
                if (!timing.find()) continue;
                long from = time(timing.group(1)) + shift, to = time(timing.group(2)) + shift;
                if (to <= 0) continue;
                cues.add((block.substring(0, timing.start()) + stamp(Math.max(0, from)) + " --> " + stamp(to)
                        + timing.group(3) + block.substring(timing.end())).trim());
            }
        }
        StringBuilder out = new StringBuilder("WEBVTT\n");
        for (String cue : cues) out.append('\n').append(cue).append('\n');
        return out.toString();
    }

    private static long shift(String segment, long start) {
        Matcher map = MAP.matcher(segment);
        if (!map.find()) return 0;
        long ticks = -1, local = 0;
        for (String part : map.group(1).split(",")) {
            if (part.startsWith("MPEGTS:")) ticks = Long.parseLong(part.substring(7).trim());
            else if (part.startsWith("LOCAL:")) local = time(part.substring(6).trim());
        }
        return ticks < 0 ? 0 : ticks * 100 / 9 - local - start;
    }

    /* Microseconds of [hh:]mm:ss.mmm */
    private static long time(String stamp) {
        double seconds = 0;
        for (String part : stamp.split(":")) seconds = seconds * 60 + Double.parseDouble(part);
        return Math.round(seconds * 1e6);
    }

    private static String stamp(long micros) {
        long millis = micros / 1000;
        return String.format(Locale.ROOT, "%02d:%02d:%02d.%03d", millis / 3_600_000, millis / 60_000 % 60,
                millis / 1000 % 60, millis % 1000);
    }
}
