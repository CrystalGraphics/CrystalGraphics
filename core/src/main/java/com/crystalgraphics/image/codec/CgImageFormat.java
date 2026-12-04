package com.crystalgraphics.image.codec;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;

/**
 * A picture file's format, told from its first bytes and never from its name.
 *
 * <pre>{@code
 * CgImageFormat format = CgImageFormat.sniff(bytes);   // null: not a picture we know
 * }</pre>
 *
 * <p>An animated PNG is {@link #PNG}: {@link CgImageInfo#animated()} says which it is.</p>
 */
public enum CgImageFormat {
    PNG("PNG"), JPEG("JPEG"), WEBP("WebP"), BMP("BMP"), GIF("GIF");

    private final String title;

    CgImageFormat(String title) {
        this.title = title;
    }

    /** As people write it. */
    public String title() {
        return title;
    }

    /** The format of the file starting at {@code head}'s position, which is left alone; the first 12 bytes decide. */
    @Nullable
    public static CgImageFormat sniff(ByteBuffer head) {
        if (matches(head, 0, 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n')) return PNG;
        if (matches(head, 0, 'G', 'I', 'F', '8', '7', 'a') || matches(head, 0, 'G', 'I', 'F', '8', '9', 'a')) return GIF;
        if (matches(head, 0, 'R', 'I', 'F', 'F') && matches(head, 8, 'W', 'E', 'B', 'P')) return WEBP;
        if (matches(head, 0, 0xFF, 0xD8, 0xFF)) return JPEG;
        if (matches(head, 0, 'B', 'M')) return BMP;
        return null;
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
