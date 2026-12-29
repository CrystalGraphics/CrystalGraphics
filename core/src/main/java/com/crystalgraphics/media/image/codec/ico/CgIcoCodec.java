package com.crystalgraphics.media.image.codec.ico;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.media.image.codec.CgImageCodec;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageFormat;
import com.crystalgraphics.media.image.codec.CgImageInfo;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Windows icons and cursors, {@code .ico} and {@code .cur}: the largest picture in the file, the deepest of those, as a
 * browser shows. Each is a PNG or a bitmap of 1, 4, 8, 16, 24 or 32 bits with its transparency mask.
 *
 * <p>Use it through {@link CgImageCodecs}. A cursor's hotspot is {@link CgImageInfo#hotspotX()}.</p>
 *
 * <pre>{@code
 * CgImageInfo info = CgImageCodecs.info(bytes, CgDecodeRequest.of("hand.cur"));
 * info.hotspotX();    // -1 for an icon
 * }</pre>
 */
public final class CgIcoCodec implements CgImageCodec {

    private static final int DIRECTORY = 6, ENTRY = 16, MOST_ENTRIES = 256, BITFIELDS = 3;

    @Override
    public CgImageFormat format() {
        return CgImageFormat.ICO;
    }

    @Override
    public CgImageInfo info(byte[] file, CgDecodeRequest request) throws CgImageException {
        Picture best = best(file, request);
        return new CgImageInfo(CgImageFormat.ICO, best.width, best.height, 1, 1, best.hotspotX, best.hotspotY);
    }

    @Override
    public CgFrameReader open(byte[] file, CgImageInfo info, CgDecodeRequest request) throws CgImageException {
        Picture best = best(file, request);
        if (best.png) {
            return new Reader(info, CgImageCodecs.open(Arrays.copyOfRange(file, best.offset, best.offset + best.length),
                    request), null);
        }
        return new Reader(info, null, bitmap(file, best, request));
    }

    /** One picture of the file, as its own header says it is. */
    private static final class Picture {
        int offset, length, width, height, bits, hotspotX = -1, hotspotY = -1;
        boolean png;
    }

    private static Picture best(byte[] file, CgDecodeRequest request) throws CgImageException {
        if (file.length < DIRECTORY) throw failure(request, "cut short");
        int type = u16(file, 2), count = u16(file, 4);
        if (u16(file, 0) != 0 || (type != 1 && type != 2) || count == 0) throw failure(request, "not an icon");
        Picture best = null;
        for (int i = 0; i < Math.min(count, MOST_ENTRIES); i++) {
            int at = DIRECTORY + i * ENTRY;
            if (at + ENTRY > file.length) break;
            long length = u32(file, at + 8), offset = u32(file, at + 12);
            // One broken entry leaves the others
            if (offset > file.length || length > file.length - offset || length < 26) continue;
            Picture picture = new Picture();
            picture.offset = (int) offset;
            picture.length = (int) length;
            if (!read(file, picture)) continue;
            if (type == 2) {
                picture.hotspotX = u16(file, at + 4);
                picture.hotspotY = u16(file, at + 6);
            }
            if (best == null || larger(picture, best)) best = picture;
        }
        if (best == null) throw failure(request, "no picture in it can be read");
        return best;
    }

    private static boolean larger(Picture a, Picture b) {
        long more = (long) a.width * a.height - (long) b.width * b.height;
        return more > 0 || more == 0 && a.bits > b.bits;
    }

    private static boolean read(byte[] file, Picture picture) {
        int at = picture.offset;
        if (CgImageFormat.sniff(ByteBuffer.wrap(file, at, picture.length).slice()) == CgImageFormat.PNG) {
            picture.png = true;
            picture.width = (int) u32be(file, at + 16);
            picture.height = (int) u32be(file, at + 20);
            picture.bits = 32;
        } else {
            if (picture.length < 40 || u32(file, at) < 40) return false;
            picture.width = (int) u32(file, at + 4);
            // The height counts the mask under the picture
            picture.height = (int) u32(file, at + 8) / 2;
            picture.bits = u16(file, at + 14);
        }
        return picture.width > 0 && picture.height > 0;
    }

    private static byte[] bitmap(byte[] file, Picture picture, CgDecodeRequest request) throws CgImageException {
        int at = picture.offset, end = at + picture.length, width = picture.width, height = picture.height;
        int bits = picture.bits;
        long header = u32(file, at), compression = u32(file, at + 16), used = u32(file, at + 32);
        if (bits != 1 && bits != 4 && bits != 8 && bits != 16 && bits != 24 && bits != 32) {
            throw failure(request, bits + " bits a pixel");
        }
        if (compression != 0 && !(compression == BITFIELDS && bits == 32)) {
            throw failure(request, "a compressed bitmap");
        }
        int colours = bits > 8 ? 0 : used == 0 || used > 1 << bits ? 1 << bits : (int) used;
        long palette = at + header + (compression == BITFIELDS && header == 40 ? 12 : 0);
        long pixels = palette + colours * 4L;
        long stride = ((long) width * bits + 31) / 32 * 4, maskStride = (width + 31L) / 32 * 4;
        if (header > picture.length || pixels + stride * height > end) throw failure(request, "cut short");
        long mask = pixels + stride * height;
        boolean masked = mask + maskStride * height <= end;
        byte[] out = new byte[width * height * 4];
        long deadline = request.deadline();
        boolean alpha = false;
        for (int y = 0; y < height; y++) {
            request.checkpoint(CgImageFormat.ICO, deadline);
            int row = (int) (pixels + stride * (height - 1 - y));
            for (int x = 0, o = y * width * 4; x < width; x++, o += 4) {
                int b, g, r, a = 255;
                if (bits <= 8) {
                    int index = (file[row + x * bits / 8] >> (8 - bits - x * bits % 8)) & ((1 << bits) - 1);
                    int entry = (int) palette + Math.min(index, colours - 1) * 4;
                    b = file[entry];
                    g = file[entry + 1];
                    r = file[entry + 2];
                } else if (bits == 16) {
                    int v = u16(file, row + x * 2);
                    r = five(v >> 10);
                    g = five(v >> 5);
                    b = five(v);
                } else {
                    int p = row + x * bits / 8;
                    b = file[p];
                    g = file[p + 1];
                    r = file[p + 2];
                    if (bits == 32) {
                        a = file[p + 3];
                        alpha |= a != 0;
                    }
                }
                out[o] = (byte) r;
                out[o + 1] = (byte) g;
                out[o + 2] = (byte) b;
                out[o + 3] = (byte) a;
            }
        }
        // A 32-bit picture carries its own alpha, unless it left the channel empty
        if (bits == 32 && alpha) return out;
        for (int y = 0; y < height; y++) {
            int row = (int) (mask + maskStride * (height - 1 - y));
            for (int x = 0, o = y * width * 4 + 3; x < width; x++, o += 4) {
                boolean clear = masked && (file[row + x / 8] >> (7 - x % 8) & 1) != 0;
                out[o] = (byte) (clear ? 0 : 255);
            }
        }
        return out;
    }

    private static int five(int v) {
        return (v & 31) << 3 | (v & 31) >> 2;
    }

    private static int u16(byte[] file, int at) {
        return (file[at] & 0xFF) | (file[at + 1] & 0xFF) << 8;
    }

    private static long u32(byte[] file, int at) {
        return u16(file, at) | (long) u16(file, at + 2) << 16;
    }

    private static long u32be(byte[] file, int at) {
        return (long) (file[at] & 0xFF) << 24 | (file[at + 1] & 0xFF) << 16 | (file[at + 2] & 0xFF) << 8 | (file[at + 3] & 0xFF);
    }

    private static CgImageException failure(CgDecodeRequest request, String reason) {
        return new CgImageException(request.name(), CgImageFormat.ICO, reason);
    }

    private static final class Reader implements CgFrameReader {

        private final CgImageInfo info;
        @Nullable
        private final CgFrameReader png;
        @Nullable
        private final byte[] bitmap;
        private boolean read;

        Reader(CgImageInfo info, @Nullable CgFrameReader png, @Nullable byte[] bitmap) {
            this.info = info;
            this.png = png;
            this.bitmap = bitmap;
        }

        @Override
        public CgImageInfo info() {
            return info;
        }

        @Override
        public boolean next() throws CgImageException {
            if (read) return false;
            read = png == null || png.next();
            return read;
        }

        @Override
        public byte[] pixels() {
            return png == null ? bitmap : png.pixels();
        }

        @Override
        public int durationMs() {
            return 0;
        }

        @Nullable
        @Override
        public String problem() {
            return png == null ? null : png.problem();
        }

        @Override
        public void close() {
            if (png != null) png.close();
        }
    }
}
