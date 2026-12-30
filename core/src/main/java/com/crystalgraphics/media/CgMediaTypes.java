package com.crystalgraphics.media;

import javax.annotation.Nullable;

import java.nio.charset.StandardCharsets;

/**
 * Which container a file is, from its first bytes: for a link or a paste whose name does not say.
 *
 * <pre>{@code
 * String extension = CgMediaTypes.extension(head);      // "mp4", "webm", ..., or null
 * if (extension != null) save("pasted." + extension, bytes);
 * }</pre>
 *
 * <ul>
 *   <li>Only containers {@code CgMedia} opens are answered. {@link #HEAD} bytes are enough to tell them apart.</li>
 *   <li>It says nothing of the codecs inside, so the file may still fail to open.</li>
 * </ul>
 *
 * <p>Signatures follow the MIME Sniffing standard and Chrome's {@code net/base/mime_sniffer.cc}.</p>
 */
public final class CgMediaTypes {

    public static final int HEAD = 64;

    private CgMediaTypes() {
    }

    /** {@code mp4}, {@code m4a}, {@code mov}, {@code webm}, {@code mkv}, {@code ogg}, {@code mp3}, {@code wav},
     * {@code flac} or {@code vtt}; null for anything else. */
    @Nullable
    public static String extension(byte[] head) {
        if (at(head, 4, "ftyp")) {
            if (at(head, 8, "M4A ") || at(head, 8, "M4B ")) return "m4a";
            if (at(head, 8, "qt  ")) return "mov";
            // The same box starts a still picture
            for (String still : new String[] {"avif", "avis", "heic", "heix", "mif1", "msf1"}) {
                if (at(head, 8, still)) return null;
            }
            return "mp4";
        }
        if (at(head, 0, "\u001a\u0045\u00df\u00a3")) {
            return new String(head, 0, Math.min(HEAD, head.length), StandardCharsets.ISO_8859_1).contains("webm")
                    ? "webm" : "mkv";
        }
        if (at(head, 0, "OggS")) return "ogg";
        if (at(head, 0, "RIFF") && at(head, 8, "WAVE")) return "wav";
        if (at(head, 0, "fLaC")) return "flac";
        if (at(head, 0, "ID3") || mpegAudio(head)) return "mp3";
        if (at(head, 0, "WEBVTT") || at(head, 0, "\u00ef\u00bb\u00bfWEBVTT")) return "vtt";
        return null;
    }

    private static boolean at(byte[] head, int from, String bytes) {
        if (head.length < from + bytes.length()) return false;
        for (int i = 0; i < bytes.length(); i++) {
            if ((head[from + i] & 0xFF) != bytes.charAt(i)) return false;
        }
        return true;
    }

    /** A frame header of MPEG audio layer III: sync, a version, a bit rate and a sample rate that exist. */
    private static boolean mpegAudio(byte[] head) {
        if (head.length < 4 || (head[0] & 0xFF) != 0xFF) return false;
        int second = head[1] & 0xFF, third = head[2] & 0xFF;
        return (second & 0xE0) == 0xE0 && (second & 0x18) != 0x08 && (second & 0x06) == 0x02
                && (third & 0xF0) != 0xF0 && (third & 0xF0) != 0 && (third & 0x0C) != 0x0C;
    }
}
