package com.crystalgraphics.api.text;

/**
 * Per-line horizontal alignment within a paragraph's box (its {@code maxWidth} if bounded,
 * else the widest line).
 *
 * <p>{@code START} and {@code END} are {@code LEFT} and {@code RIGHT}, the other way round where the request's
 * direction is {@code RTL}. A direction left to be detected counts as left to right.</p>
 */
public enum CgTextAlign {
    LEFT,
    RIGHT,
    CENTER,
    START,
    END,
    /** Both edges, the spare room shared out. @see CgTextFlow */
    JUSTIFY
}
