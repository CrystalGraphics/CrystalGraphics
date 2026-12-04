package com.crystalgraphics.api.text;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * The ids picture glyphs are cached under, unique across every source of them.
 *
 * <pre>{@code
 * int serial = CgGlyphSerials.take(1);               // a still picture's
 * int first = CgGlyphSerials.take(frames);           // an animated one's: first .. first + frames - 1
 * }</pre>
 */
public final class CgGlyphSerials {

    private static final AtomicInteger NEXT = new AtomicInteger(1);

    private CgGlyphSerials() {
    }

    /** The first of {@code count} ids nothing else has taken. Any thread. */
    public static int take(int count) {
        if (count < 1) throw new IllegalArgumentException("count " + count);
        return NEXT.getAndAdd(count);
    }
}
