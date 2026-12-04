package com.crystalgraphics.api.emoji;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import javax.annotation.Nullable;

/**
 * A namespace's emoji, as a Discord server's set: a heading, an icon and pictures in order. An asset of the kind
 * {@code emoji_pack}, one a namespace, whose files are one {@code ui/emoji/} folder:
 *
 * <pre>
 * pack.yaml      optional
 * icon.png       optional; else the first emoji
 * kek.png        the emoji :kek:
 * pepe_sad.png
 * </pre>
 * <pre>{@code
 * # pack.yaml, everything in it optional
 * _v: 1
 * name: Pakacord!
 * icon: art/badge.png
 * emoji: { kek: art/laugh_01.png }
 * }</pre>
 *
 * <p>A mod ships the folder as {@code assets/<namespace>/ui/emoji/}; a player drops a zip or folder of the same files
 * into the emoji folder. {@link CgEmojiPacks} has both.</p>
 *
 * <ul>
 *   <li>{@code emoji} in {@code pack.yaml} is the whole list, in order. Without it, every picture at the top of the
 *       folder but {@code icon.png}, alphabetically by file.</li>
 *   <li>A name is 2 to 32 letters, digits and {@code _}; spaces and {@code -} become {@code _}.</li>
 *   <li>A picture is PNG, APNG, JPEG, GIF or WebP, still or animated, within Discord's limits: at most 128 pixels a
 *       side and 256 KiB ({@code CgImageCaps.emoji()}). A moving GIF is kept as lossless WebP where that is smaller, and counts as what is kept. One that does
 *       not fit is left out and logged by name.</li>
 *   <li>The icon may be up to {@value #MAX_ICON_SIDE} a side and {@value #MAX_FILE_BYTES} bytes; one over 128 a side
 *       is shrunk.</li>
 *   <li>A pack holds at most {@value #MAX_EMOJI} emoji and {@value #MAX_PACK_BYTES} bytes of files.</li>
 * </ul>
 */
public final class CgEmojiPack {

    /** The largest width or height the icon's file may have, in pixels. */
    public static final int MAX_ICON_SIDE = 1024;
    /** The largest picture file read at all, the icon's and a GIF's before it is converted. */
    public static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
    /** The most emoji a pack holds. */
    public static final int MAX_EMOJI = 2000;
    /** The most a pack's pictures come to, as files. */
    public static final int MAX_PACK_BYTES = 64 * 1024 * 1024;
    /** The name a pack's own icon goes by, when it is a picture of its own. No emoji can take it. */
    public static final String ICON = "~icon";

    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_.-]{2,64}");

    private final String namespace, name;
    private final CgEmoji icon;
    private final List<CgEmoji> emoji;
    private final Map<String, CgEmoji> byName;

    CgEmojiPack(String namespace, String name, CgEmoji icon, List<CgEmoji> emoji) {
        this.namespace = namespace;
        this.name = name;
        this.icon = icon;
        this.emoji = Collections.unmodifiableList(emoji);
        this.byName = new LinkedHashMap<>(emoji.size() * 2);
        for (CgEmoji e : emoji) byName.put(e.name().toLowerCase(Locale.ROOT), e);
    }

    /**
     * The namespace a player's pack takes from its file or folder name: without {@code .zip}, lowercased, anything else
     * {@code _}. Null where that is not a namespace, as for a one-letter name.
     */
    @Nullable
    public static String namespaceFor(String fileName) {
        String base = fileName.toLowerCase(Locale.ROOT);
        if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        if (base.endsWith(".zip")) base = base.substring(0, base.length() - 4);
        String namespace = base.replaceAll("[^a-z0-9_.-]", "_");
        return NAMESPACE.matcher(namespace).matches() && !namespace.equals("..") ? namespace : null;
    }

    /** What its emoji are written under: {@code <namespace:name>}. */
    public String namespace() {
        return namespace;
    }

    /** Its heading: {@code pack.yaml}'s {@code name}, else the namespace. */
    public String name() {
        return name;
    }

    /** Its icon: a picture of its own, named {@link #ICON}, else its first emoji. */
    public CgEmoji icon() {
        return icon;
    }

    /** Its emoji in order, never empty. */
    public List<CgEmoji> emoji() {
        return emoji;
    }

    /** The emoji named {@code name}, case ignored, or {@link #icon} for {@link #ICON}; else null. */
    @Nullable
    public CgEmoji find(String name) {
        if (ICON.equals(name)) return icon;
        return byName.get(name.toLowerCase(Locale.ROOT));
    }

    @Override
    public String toString() {
        return namespace + " (" + emoji.size() + " emoji)";
    }
}
