package com.crystalgraphics.media.image.codec;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Locale;

/**
 * A picture file's format, told from its first bytes and never from its name.
 *
 * <pre>{@code
 * CgImageFormat format = CgImageFormat.sniff(bytes);   // null: not a picture we know
 * }</pre>
 *
 * <p>An animated PNG is {@link #PNG}: {@link CgImageInfo#animated()} says which it is.</p>
 *
 * <p>A format is declared here once, with its extensions and MIME types; code asking whether a name or a type is a
 * picture asks {@link com.crystalgraphics.media.image.codec.CgImageTypes}, which adds SVG, and keeps no list of its own.</p>
 */
public enum CgImageFormat {
    PNG("PNG", List.of("image/png", "image/apng"), "png", "apng"),
    JPEG("JPEG", List.of("image/jpeg", "image/jpg"), "jpg", "jpeg"),
    WEBP("WebP", List.of("image/webp"), "webp"),
    BMP("BMP", List.of("image/bmp"), "bmp"),
    GIF("GIF", List.of("image/gif"), "gif"),
    AVIF("AVIF", List.of("image/avif"), "avif"),
    /** Windows icons and cursors. */
    ICO("ICO", List.of("image/x-icon", "image/vnd.microsoft.icon"), "ico", "cur"),
    JXL("JPEG XL", List.of("image/jxl"), "jxl");

    private final String title;
    private final List<String> mimeTypes;
    private final List<String> extensions;

    CgImageFormat(String title, List<String> mimeTypes, String... extensions) {
        this.title = title;
        this.mimeTypes = mimeTypes;
        this.extensions = List.of(extensions);
    }

    /** Lower case and without the dot, the usual one first. */
    public List<String> extensions() {
        return extensions;
    }

    /** The registered one first, then other spellings read as it. */
    public List<String> mimeTypes() {
        return mimeTypes;
    }

    /** The format {@code extension} names, with no dot and in any case; null where none. The bytes may say otherwise. */
    @Nullable
    public static CgImageFormat ofExtension(String extension) {
        String lower = extension.toLowerCase(Locale.ROOT);
        for (CgImageFormat format : values()) if (format.extensions.contains(lower)) return format;
        return null;
    }

    /** As people write it. */
    public String title() {
        return title;
    }

    /**
     * The format of the file starting at {@code head}'s position, which is left alone. The first 12 bytes decide, or
     * for an AVIF that leads with another brand, its {@code ftyp} box.
     */
    @Nullable
    public static CgImageFormat sniff(ByteBuffer head) {
        if (matches(head, 0, 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n')) return PNG;
        if (matches(head, 0, 'G', 'I', 'F', '8', '7', 'a') || matches(head, 0, 'G', 'I', 'F', '8', '9', 'a')) return GIF;
        if (matches(head, 0, 'R', 'I', 'F', 'F') && matches(head, 8, 'W', 'E', 'B', 'P')) return WEBP;
        if (matches(head, 0, 0xFF, 0xD8, 0xFF)) return JPEG;
        if (matches(head, 0, 'B', 'M')) return BMP;
        // A bare codestream, or one in its box container
        if (matches(head, 0, 0xFF, 0x0A) || matches(head, 0, 0, 0, 0, 0x0C, 'J', 'X', 'L', ' ', '\r', '\n', 0x87, '\n')) return JXL;
        if (matches(head, 4, 'f', 't', 'y', 'p') && avifBrand(head)) return AVIF;
        // An icon or cursor: a type, at least one entry, and that entry's reserved byte
        if ((matches(head, 0, 0, 0, 1, 0) || matches(head, 0, 0, 0, 2, 0)) && head.remaining() > 9
                && (head.get(head.position() + 4) | head.get(head.position() + 5)) != 0
                && head.get(head.position() + 9) == 0) return ICO;
        return null;
    }

    /** {@code avif} or {@code avis} as the major brand or a compatible one, as libavif's peek reads it. */
    private static boolean avifBrand(ByteBuffer head) {
        int from = head.position();
        if (head.limit() - from < 12) return false;
        int size = 0;
        for (int i = 0; i < 4; i++) size = size << 8 | head.get(from + i) & 0xFF;
        // Offset 12 is the minor version, not a brand
        for (int at = 8; at + 4 <= size && at + 4 <= head.limit() - from; at += at == 8 ? 8 : 4) {
            if (matches(head, at, 'a', 'v', 'i', 'f') || matches(head, at, 'a', 'v', 'i', 's')) return true;
        }
        return false;
    }

    private static boolean matches(ByteBuffer head, int at, int... bytes) {
        int from = head.position() + at;
        if (head.limit() - from < bytes.length) return false;
        for (int i = 0; i < bytes.length; i++) {
            if ((head.get(from + i) & 0xFF) != bytes[i]) return false;
        }
        return true;
    }
}
