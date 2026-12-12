package com.crystalgraphics.svg.anim;

import java.util.Locale;

/**
 * SMIL's time arithmetic: a time is a {@code long} of microseconds, with three values above every real time.
 *
 * <pre>{@code
 * SmilTime.parseClock("2.5s");        // 2_500_000
 * SmilTime.parseClock("00:01:30");    // 90_000_000
 * SmilTime.parseClock("indefinite");  // SmilTime.INDEFINITE
 * SmilTime.parseClock("click");       // SmilTime.UNRESOLVED: not a time, an event condition
 * SmilTime.add(SmilTime.INDEFINITE, 5);   // INDEFINITE: an unbounded time absorbs
 * }</pre>
 *
 * <ul>
 *   <li>{@link #UNRESOLVED} is a time not known yet, {@link #INDEFINITE} one that never comes, and both are above
 *       {@link #LATEST}, the largest a sum or product reaches. {@link #isFinite} is false for both.</li>
 *   <li>Sums and differences saturate at {@link #LATEST} and never wrap.</li>
 * </ul>
 *
 * <p>Ported from Blink's {@code SMILTime} ({@code smil_time.h}, {@code svg_smil_element.cc}'s clock parsing), Copyright
 * Apple Inc., BSD-2-Clause.</p>
 */
public final class SmilTime {

    /** A time that is not known yet. */
    public static final long UNRESOLVED = Long.MAX_VALUE;
    /** A time that never comes. */
    public static final long INDEFINITE = Long.MAX_VALUE - 1;
    /** The largest real time. */
    public static final long LATEST = Long.MAX_VALUE - 2;
    /** Before every time. */
    public static final long EARLIEST = Long.MIN_VALUE;
    /** The smallest step. */
    public static final long EPSILON = 1;

    private SmilTime() {
    }

    /** Whether {@code time} is a moment: neither unresolved nor indefinite. */
    public static boolean isFinite(long time) {
        return time < INDEFINITE;
    }

    /** Seconds as a time; a value too large to count is {@link #LATEST}. */
    public static long fromSeconds(double seconds) {
        double micros = seconds * 1_000_000d;
        if (micros >= (double) LATEST) return LATEST;
        if (micros <= (double) Long.MIN_VALUE) return Long.MIN_VALUE + 1;
        return Math.round(micros);
    }

    /** Microseconds as seconds. */
    public static double toSeconds(long time) {
        return time / 1_000_000d;
    }

    /** {@code a + b}; an unbounded side is the answer, and a sum past {@link #LATEST} is {@link #LATEST}. */
    public static long add(long a, long b) {
        if (!isFinite(a)) return a;
        if (!isFinite(b)) return b;
        long sum = a + b;
        // Past either end, not wrapped round it
        if (((a ^ sum) & (b ^ sum)) < 0) return a < 0 ? Long.MIN_VALUE + 1 : LATEST;
        return isFinite(sum) ? sum : LATEST;
    }

    /** {@code a - b}, with the same rules. */
    public static long sub(long a, long b) {
        if (!isFinite(a)) return a;
        if (!isFinite(b)) return b;
        long difference = a - b;
        if (((a ^ b) & (a ^ difference)) < 0) return a < 0 ? Long.MIN_VALUE + 1 : LATEST;
        return isFinite(difference) ? difference : LATEST;
    }

    /** {@code time} repeated {@code count} times; {@link #INDEFINITE} for an indefinite or unspecified count. */
    public static long repeat(long time, double count) {
        if (Double.isNaN(count) || Double.isInfinite(count)) return INDEFINITE;
        if (!isFinite(time)) return time;
        double product = time * count;
        return product >= (double) LATEST ? LATEST : Math.round(product);
    }

    /**
     * One clock value: {@code indefinite}, {@code 12.5s}, {@code 250ms}, {@code 2min}, {@code 1h}, a bare number of
     * seconds, or {@code [hh:]mm:ss[.fff]}. {@link #UNRESOLVED} where it is none of them.
     */
    public static long parseClock(String text) {
        if (text == null) return UNRESOLVED;
        String t = text.trim();
        if (t.equals("indefinite")) return INDEFINITE;
        int colon = t.indexOf(':');
        if (colon < 0) return parseOffset(t);
        String hours = null;
        String minutes = t.substring(0, colon);
        String seconds = t.substring(colon + 1);
        int second = seconds.indexOf(':');
        if (second == 2) {
            hours = minutes;
            minutes = seconds.substring(0, 2);
            seconds = seconds.substring(3);
        } else if (second >= 0) {
            return UNRESOLVED;
        }
        if (minutes.length() != 2) return UNRESOLVED;
        int dot = seconds.indexOf('.');
        if (dot == 2) {
            if (seconds.length() < 4) return UNRESOLVED;
        } else if (dot >= 0 || seconds.length() != 2) {
            return UNRESOLVED;
        }
        Double s = number(seconds);
        Long m = whole(minutes);
        if (s == null || s >= 60 || m == null || m >= 60) return UNRESOLVED;
        long micros = fromSeconds(s) + m * 60_000_000L;
        if (hours != null) {
            Long h = whole(hours);
            if (h == null) return UNRESOLVED;
            micros += h * 3_600_000_000L;
        }
        return Math.min(micros, LATEST);
    }

    /** An offset: a number with an optional {@code h}, {@code min}, {@code s} or {@code ms}; {@link #UNRESOLVED} for none. */
    public static long parseOffset(String text) {
        String t = text.trim();
        double scale = 1d;
        String number = t;
        if (t.endsWith("h")) {
            number = t.substring(0, t.length() - 1);
            scale = 3600d;
        } else if (t.endsWith("min")) {
            number = t.substring(0, t.length() - 3);
            scale = 60d;
        } else if (t.endsWith("ms")) {
            number = t.substring(0, t.length() - 2);
            scale = 0.001d;
        } else if (t.endsWith("s")) {
            number = t.substring(0, t.length() - 1);
        }
        Double value = number(number);
        return value == null ? UNRESOLVED : fromSeconds(value * scale);
    }

    private static Double number(String text) {
        String t = text.trim();
        if (t.isEmpty() || !t.matches("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?")) return null;
        return Double.valueOf(t);
    }

    private static Long whole(String text) {
        return text.matches("\\d+") ? Long.valueOf(text) : null;
    }

    /** For a message: {@code 2.5s}, or the unbounded name. */
    public static String describe(long time) {
        if (time == UNRESOLVED) return "unresolved";
        if (time == INDEFINITE) return "indefinite";
        return String.format(Locale.ROOT, "%.3fs", toSeconds(time));
    }
}
