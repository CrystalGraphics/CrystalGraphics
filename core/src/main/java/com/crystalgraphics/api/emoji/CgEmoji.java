package com.crystalgraphics.api.emoji;

import com.crystalgraphics.util.io.CgTextureIO.CgImageData;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * One picture emoji of a {@link CgEmojiPack}.
 *
 * <pre>{@code
 * CgEmoji kek = CgEmojiPacks.find("pakacord", "kek");
 * String written = kek.token();                 // "<:kek:pakacord>", what goes into a string
 * CgImageData pixels = kek.image();             // RGBA, at most 256 a side
 * }</pre>
 */
public final class CgEmoji {

    private static final AtomicInteger SERIALS = new AtomicInteger();

    private final int serial = SERIALS.incrementAndGet();
    private final String namespace, name;
    private final CgImageData image;
    private final int frames;

    CgEmoji(String namespace, String name, CgImageData image, int frames) {
        this.namespace = namespace;
        this.name = name;
        this.image = image;
        this.frames = frames;
    }

    /** Distinct for every emoji read, so a pack read again is not the old one: what is cached from the picture keys on it. */
    public int serial() {
        return serial;
    }

    /** Its pack's namespace. */
    public String namespace() {
        return namespace;
    }

    /** What a player types between colons. */
    public String name() {
        return name;
    }

    /** {@code <:name:namespace>}, the form it takes in a string. */
    public String token() {
        return "<:" + name + ":" + namespace + ">";
    }

    /**
     * The picture's pixels: 4 channels, straight alpha, rows top first, its first frame where it moves. Shared and
     * read-only; read it by index, never by moving its position.
     */
    public CgImageData image() {
        return image;
    }

    /** The picture's width in pixels, as kept ({@link CgEmojiPack#KEPT_SIDE}). */
    public int width() {
        return image.width();
    }

    /** The picture's height in pixels, as kept. */
    public int height() {
        return image.height();
    }

    /** How many frames the picture's file holds: 1 for a still. */
    public int frames() {
        return frames;
    }

    @Override
    public String toString() {
        return token();
    }
}
