package com.crystalgraphics.media.image.codec.png;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageFormat;
import com.crystalgraphics.media.image.codec.CgImageInfo;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;

/**
 * A PNG file taken apart: its header, palette and transparency, and where each frame's compressed bytes lie.
 *
 * <p>A fault before the first frame's data refuses the file. A fault after it stops the walk there, as browsers show
 * what arrived: the frames so far stand, and {@link #problem} says why.</p>
 */
final class CgPngChunks {

    private static final int IHDR = type("IHDR"), PLTE = type("PLTE"), IDAT = type("IDAT"), IEND = type("IEND"),
            TRNS = type("tRNS"), ACTL = type("acTL"), FCTL = type("fcTL"), FDAT = type("fdAT");

    /** One frame: its {@code fcTL}'s account, and its data as (offset, length) pairs. */
    static final class Frame {
        int width, height, x, y, delayNum, delayDen, dispose, blend;
        /** Has no {@code fcTL}: a still, or an animation's default image. */
        boolean plain;
        final List<int[]> data = new ArrayList<>();
        /** The file ended inside its data. */
        boolean cut;
    }

    final byte[] file;
    int width, height, depth, colour;
    boolean interlaced;
    @Nullable byte[] palette;
    @Nullable byte[] transparency;
    boolean animated;
    final List<Frame> frames = new ArrayList<>();
    @Nullable String problem;

    private CgPngChunks(byte[] file) {
        this.file = file;
    }

    static CgImageInfo info(byte[] file, CgDecodeRequest request) throws CgImageException {
        CgPngChunks png = new CgPngChunks(file);
        int at = 8;
        png.header(at, request);
        int frames = 1, plays = 1;
        // acTL stands before the first IDAT, or the file is a still
        while (file.length - at >= 8) {
            int length = png.number(at), type = png.number(at + 4);
            if (type == IDAT || length < 0 || length > file.length - at - 12) break;
            if (type == ACTL && length == 8) {
                int count = png.number(at + 8), num = png.number(at + 12);
                if (count > 0 && num >= 0 && png.crcMatches(at, length)) {
                    frames = count;
                    plays = num;
                }
            }
            at += 12 + length;
        }
        return new CgImageInfo(CgImageFormat.PNG, png.width, png.height, frames, plays);
    }

    static CgPngChunks read(byte[] file, CgImageInfo info, CgDecodeRequest request) throws CgImageException {
        CgPngChunks png = new CgPngChunks(file);
        png.header(8, request);
        png.animated = info.animated();
        png.walk(request, info);
        if (png.frames.isEmpty()) {
            throw png.error(request, png.problem == null ? "no image data" : png.problem);
        }
        return png;
    }

    private void walk(CgDecodeRequest request, CgImageInfo info) throws CgImageException {
        int at = 8 + 25;
        Frame idat = null, current = null;
        int sequence = 0;
        boolean seenData = false, ended = false;
        while (!ended && file.length - at >= 8) {
            int length = number(at), type = number(at + 4);
            if (length < 0) {
                fail(request, "a chunk of " + (length & 0xFFFFFFFFL) + " bytes", seenData);
                return;
            }
            boolean whole = length <= file.length - at - 12;
            if (!whole && type != IDAT && type != FDAT) break;
            int available = Math.min(length, file.length - at - 8);
            boolean critical = (type & 0x20000000) == 0;
            if (whole && !crcMatches(at, length)) {
                if (critical || type == FCTL || type == FDAT) {
                    fail(request, "a chunk's checksum is wrong", seenData);
                    return;
                }
                at += 12 + length;
                continue;
            }
            int data = at + 8;
            if (type == IDAT) {
                if (colour == 3 && palette == null) throw error(request, "a palette picture with no PLTE");
                if (idat == null) {
                    // An fcTL before IDAT makes it the animation's first frame; without one it is the default image
                    idat = current != null ? current : new Frame();
                    idat.plain = current == null;
                    if (idat.plain) {
                        idat.width = width;
                        idat.height = height;
                    }
                    frames.add(idat);
                    current = idat;
                }
                idat.data.add(new int[]{data, available});
                idat.cut = !whole;
                seenData = true;
            } else if (type == PLTE) {
                if (palette != null || length == 0 || length > 768 || length % 3 != 0) {
                    throw error(request, "a PLTE of " + length + " bytes");
                }
                palette = copy(data, length);
            } else if (type == TRNS) {
                transparency(data, length);
            } else if (type == FCTL && animated) {
                if (length != 26 || number(data) != sequence) {
                    fail(request, "an fcTL out of order", seenData);
                    return;
                }
                sequence++;
                if (frames.size() >= info.frames() + (idat != null && idat.plain ? 1 : 0)) {
                    ended = true;   // more frames than acTL counts: the rest is not the animation's
                    continue;
                }
                Frame frame = frame(data);
                boolean first = idat == null;
                if (frame.width <= 0 || frame.height <= 0 || frame.x < 0 || frame.y < 0
                        || frame.width > width - frame.x || frame.height > height - frame.y
                        || frame.dispose > 2 || frame.blend > 1
                        || first && (frame.x != 0 || frame.y != 0 || frame.width != width || frame.height != height)) {
                    fail(request, "an fcTL outside the picture", seenData);
                    return;
                }
                current = frame;
            } else if (type == FDAT && animated) {
                if (length < 4 || current == null || current == idat || available < 4 || number(data) != sequence) {
                    fail(request, "an fdAT out of order", seenData);
                    return;
                }
                sequence++;
                if (current.data.isEmpty()) frames.add(current);
                current.data.add(new int[]{data + 4, available - 4});
                current.cut = !whole;
            } else if (type == IEND) {
                ended = true;
            } else if (critical) {
                fail(request, "an unknown critical chunk", seenData);
                return;
            }
            if (!whole) break;
            at += 12 + length;
        }
        if (!ended && problem == null) problem = "the file is cut short";
        int animationFrames = frames.size() - (!frames.isEmpty() && frames.get(0).plain && animated ? 1 : 0);
        if (animated && problem == null && animationFrames < info.frames()) {
            problem = animationFrames + " of its " + info.frames() + " frames";
        }
    }

    private void fail(CgDecodeRequest request, String reason, boolean seenData) throws CgImageException {
        if (!seenData) throw error(request, reason);
        problem = reason;
    }

    private Frame frame(int data) {
        Frame frame = new Frame();
        frame.width = number(data + 4);
        frame.height = number(data + 8);
        frame.x = number(data + 12);
        frame.y = number(data + 16);
        frame.delayNum = (file[data + 20] & 0xFF) << 8 | file[data + 21] & 0xFF;
        frame.delayDen = (file[data + 22] & 0xFF) << 8 | file[data + 23] & 0xFF;
        frame.dispose = file[data + 24] & 0xFF;
        frame.blend = file[data + 25] & 0xFF;
        return frame;
    }

    /** A {@code tRNS} that does not fit its colour type is ignored, as browsers ignore it. */
    private void transparency(int data, int length) {
        if (transparency != null) return;
        if (colour == 0 && length >= 2 || colour == 2 && length >= 6) {
            transparency = copy(data, colour == 0 ? 2 : 6);
        } else if (colour == 3 && palette != null && length <= 256) {
            transparency = copy(data, length);
        }
    }

    private void header(int at, CgDecodeRequest request) throws CgImageException {
        if (file.length < at + 25 || number(at) != 13 || number(at + 4) != IHDR || !crcMatches(at, 13)) {
            throw error(request, "no IHDR");
        }
        width = number(at + 8);
        height = number(at + 12);
        depth = file[at + 16] & 0xFF;
        colour = file[at + 17] & 0xFF;
        int compression = file[at + 18] & 0xFF, filter = file[at + 19] & 0xFF, interlace = file[at + 20] & 0xFF;
        if (width <= 0 || height <= 0) {
            throw error(request, "a " + (width & 0xFFFFFFFFL) + "x" + (height & 0xFFFFFFFFL) + " picture");
        }
        boolean fits = colour == 0 ? depth == 1 || depth == 2 || depth == 4 || depth == 8 || depth == 16
                : colour == 3 ? depth == 1 || depth == 2 || depth == 4 || depth == 8
                : (colour == 2 || colour == 4 || colour == 6) && (depth == 8 || depth == 16);
        if (!fits || compression != 0 || filter != 0 || interlace > 1) {
            throw error(request, "an IHDR of colour type " + colour + ", depth " + depth);
        }
        interlaced = interlace == 1;
    }

    private CgImageException error(CgDecodeRequest request, String reason) {
        return new CgImageException(request.name(), CgImageFormat.PNG, reason);
    }

    private boolean crcMatches(int at, int length) {
        CRC32 crc = new CRC32();
        crc.update(file, at + 4, length + 4);
        return (int) crc.getValue() == number(at + 8 + length);
    }

    private byte[] copy(int from, int length) {
        byte[] bytes = new byte[length];
        System.arraycopy(file, from, bytes, 0, length);
        return bytes;
    }

    private int number(int at) {
        return (file[at] & 0xFF) << 24 | (file[at + 1] & 0xFF) << 16 | (file[at + 2] & 0xFF) << 8 | file[at + 3] & 0xFF;
    }

    private static int type(String name) {
        return name.charAt(0) << 24 | name.charAt(1) << 16 | name.charAt(2) << 8 | name.charAt(3);
    }
}
