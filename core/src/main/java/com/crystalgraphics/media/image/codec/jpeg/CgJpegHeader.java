package com.crystalgraphics.media.image.codec.jpeg;

/** What {@code ImageIO} does not say of a JPEG: its component count and its EXIF orientation. */
final class CgJpegHeader {

    private CgJpegHeader() {
    }

    /** The frame header's component count, or 0 where there is none. */
    static int components(byte[] file) {
        for (int at = 2; at + 4 <= file.length; ) {
            int marker = marker(file, at);
            if (marker < 0 || marker == 0xDA) return 0;
            int length = big(file, at + 2);
            boolean frame = marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC;
            if (frame) return at + 9 < file.length ? file[at + 9] & 0xFF : 0;
            if (length < 2) return 0;
            at += 2 + length;
        }
        return 0;
    }

    /** EXIF's orientation, 1 to 8; 1 where there is none. */
    static int orientation(byte[] file) {
        for (int at = 2; at + 4 <= file.length; ) {
            int marker = marker(file, at);
            if (marker < 0 || marker == 0xDA) return 1;
            int length = big(file, at + 2);
            if (length < 2) return 1;
            int end = Math.min(file.length, at + 2 + length);
            if (marker == 0xE1 && at + 10 <= end && file[at + 4] == 'E' && file[at + 5] == 'x' && file[at + 6] == 'i'
                    && file[at + 7] == 'f' && file[at + 8] == 0 && file[at + 9] == 0) {
                return tiff(file, at + 10, end);
            }
            at += 2 + length;
        }
        return 1;
    }

    private static int tiff(byte[] file, int start, int end) {
        if (end - start < 8) return 1;
        boolean little = file[start] == 'I';
        int directory = number(file, start + 4, 4, little);
        if (directory < 8 || directory > end - start - 2) return 1;
        int count = number(file, start + directory, 2, little);
        for (int i = 0; i < count; i++) {
            int entry = start + directory + 2 + i * 12;
            if (entry > end - 12) return 1;
            if (number(file, entry, 2, little) == 0x0112) {
                int value = number(file, entry + 8, 2, little);
                return value >= 1 && value <= 8 ? value : 1;
            }
        }
        return 1;
    }

    private static int marker(byte[] file, int at) {
        return (file[at] & 0xFF) == 0xFF ? file[at + 1] & 0xFF : -1;
    }

    private static int big(byte[] file, int at) {
        return number(file, at, 2, false);
    }

    private static int number(byte[] file, int at, int bytes, boolean little) {
        int value = 0;
        for (int i = 0; i < bytes; i++) {
            value |= (file[at + i] & 0xFF) << 8 * (little ? i : bytes - 1 - i);
        }
        return value;
    }
}
