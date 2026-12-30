package com.crystalgraphics.media.image.codec.webp;

import java.util.ArrayList;
import java.util.List;

/**
 * A WebP file's RIFF chunks: the canvas, the loop count and where each picture's data lies. A file cut short keeps the
 * pictures whole up to the cut, and {@link #problem} says so.
 */
final class CgWebpContainer {

    /** One picture: its rectangle on the canvas, its timing, and its data's ranges (-1 where there is none). */
    static final class Part {
        int x, y, width, height;
        int duration;
        boolean blend, dispose;
        /** A lossless still whose header says it has no alpha, whatever its pixels hold. */
        boolean opaque;
        int lossy = -1, lossyEnd, lossless = -1, losslessEnd, alpha = -1, alphaEnd;
    }

    int width, height;
    /** Total plays, 0 forever. */
    int plays = 1;
    boolean animated;
    final List<Part> parts = new ArrayList<>();
    String problem;

    private final byte[] file;

    /** Reads up to {@code most + 1} pictures, so a count over the caps shows as one. */
    CgWebpContainer(byte[] file, int most) throws CgVp8lBits.Broken {
        this.file = file;
        if (file.length < 20 || !is(0, "RIFF") || !is(8, "WEBP")) throw new CgVp8lBits.Broken("not a WebP");
        long riff = size(4) + 8;
        if (riff > file.length) problem = "the file is cut short";
        int end = (int) Math.min(file.length, riff);
        if (is(12, "VP8X")) extended(end, most);
        else simple(end);
        if (parts.isEmpty()) throw new CgVp8lBits.Broken(problem == null ? "no picture" : problem);
    }

    private boolean is(int at, String fourcc) {
        for (int i = 0; i < 4; i++) {
            if (file[at + i] != (byte) fourcc.charAt(i)) return false;
        }
        return true;
    }

    private long size(int at) {
        return (file[at] & 0xFFL) | (file[at + 1] & 0xFFL) << 8 | (file[at + 2] & 0xFFL) << 16
                | (file[at + 3] & 0xFFL) << 24;
    }

    private int three(int at) {
        return file[at] & 0xFF | (file[at + 1] & 0xFF) << 8 | (file[at + 2] & 0xFF) << 16;
    }

    /** Where the chunk at {@code at} ends its data, within {@code limit}. */
    private int dataEnd(int at, int limit) {
        long end = at + 8 + size(at + 4);
        if (end > limit) {
            if (problem == null) problem = "the file is cut short";
            return limit;
        }
        return (int) end;
    }

    private int after(int at, int limit) {
        long size = size(at + 4);
        return (int) Math.min(limit, at + 8 + size + (size & 1));
    }

    private void simple(int end) throws CgVp8lBits.Broken {
        Part part = new Part();
        if (is(12, "VP8 ")) {
            part.lossy = 20;
            part.lossyEnd = dataEnd(12, end);
            int[] size = CgVp8Decoder.header(file, part.lossy, part.lossyEnd);
            part.width = size[0];
            part.height = size[1];
        } else if (is(12, "VP8L")) {
            part.lossless = 20;
            part.losslessEnd = dataEnd(12, end);
            int[] size = CgVp8lDecoder.header(file, part.lossless, part.losslessEnd);
            part.width = size[0];
            part.height = size[1];
            part.opaque = opaque(part);
        } else {
            throw new CgVp8lBits.Broken("an unknown first chunk");
        }
        width = part.width;
        height = part.height;
        parts.add(part);
    }

    private void extended(int end, int most) throws CgVp8lBits.Broken {
        if (end < 30 || size(16) < 10) throw new CgVp8lBits.Broken("no canvas size");
        animated = (file[20] & 0x02) != 0;
        width = three(24) + 1;
        height = three(27) + 1;
        Part still = new Part();
        still.width = width;
        still.height = height;
        for (int at = after(12, end); at + 8 <= end && parts.size() <= most; at = after(at, end)) {
            if (animated && is(at, "ANIM")) {
                if (dataEnd(at, end) - at - 8 >= 6) plays = file[at + 12] & 0xFF | (file[at + 13] & 0xFF) << 8;
            } else if (animated && is(at, "ANMF")) {
                if (!frame(at + 8, dataEnd(at, end))) return;
            } else if (!animated) {
                picture(still, at, end);
                if (still.lossy >= 0 || still.lossless >= 0) {
                    still.opaque = still.lossless >= 0 && opaque(still);
                    parts.add(still);
                    return;
                }
            }
        }
    }

    private boolean opaque(Part part) {
        return part.losslessEnd - part.lossless >= 5 && (file[part.lossless + 4] & 0x10) == 0;
    }

    /** One ANMF chunk's data; false when it cannot be a frame, which ends the animation there. */
    private boolean frame(int from, int to) {
        if (to - from < 24) {
            problem = "a frame is cut short";
            return false;
        }
        Part part = new Part();
        part.x = three(from) * 2;
        part.y = three(from + 3) * 2;
        part.width = three(from + 6) + 1;
        part.height = three(from + 9) + 1;
        part.duration = three(from + 12);
        part.blend = (file[from + 15] & 0x02) == 0;
        part.dispose = (file[from + 15] & 0x01) != 0;
        if ((long) part.x + part.width > width || (long) part.y + part.height > height) {
            problem = "a frame outside the canvas";
            return false;
        }
        for (int at = from + 16; at + 8 <= to; at = after(at, to)) picture(part, at, to);
        if (part.lossy < 0 && part.lossless < 0) {
            if (problem == null) problem = "a frame with no picture";
            return false;
        }
        parts.add(part);
        return true;
    }

    private void picture(Part part, int at, int limit) {
        if (is(at, "ALPH")) {
            part.alpha = at + 8;
            part.alphaEnd = dataEnd(at, limit);
        } else if (is(at, "VP8 ")) {
            part.lossy = at + 8;
            part.lossyEnd = dataEnd(at, limit);
        } else if (is(at, "VP8L")) {
            part.lossless = at + 8;
            part.losslessEnd = dataEnd(at, limit);
        }
    }
}
