package com.crystalgraphics.media.image.codec.png;

import java.io.ByteArrayOutputStream;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * A PNG file from pixels.
 *
 * <pre>{@code
 * byte[] file = CgPngEncoder.encode(rgba, width, height);   // RGBA8, straight alpha, rows top first
 * }</pre>
 *
 * <ul>
 *   <li>Deflate at its fastest level: the file is larger than an optimiser's, for a copy or a save that is waited on.</li>
 *   <li>A large picture takes tens of milliseconds: encode off the frame.</li>
 * </ul>
 */
public final class CgPngEncoder {

    private CgPngEncoder() {
    }

    public static byte[] encode(byte[] rgba, int width, int height) {
        if (width < 1 || height < 1 || rgba.length < (long) width * height * 4 || (long) width * height > 1 << 28) {
            throw new IllegalArgumentException(rgba.length + " bytes as " + width + "x" + height + " RGBA8");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(rgba.length / 3 + 64);
        out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}, 0, 8);

        byte[] header = new byte[13];
        putInt(header, 0, width);
        putInt(header, 4, height);
        header[8] = 8;   // bits a channel
        header[9] = 6;   // RGB and alpha
        chunk(out, "IHDR", header, header.length);

        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        try {
            int stride = width * 4;
            byte[] row = new byte[stride + 1];
            byte[] buffer = new byte[1 << 16];
            for (int y = 0; y < height; y++) {
                // Sub filter: each byte less the one a pixel to its left
                row[0] = 1;
                int at = y * stride;
                System.arraycopy(rgba, at, row, 1, 4);
                for (int x = 4; x < stride; x++) row[x + 1] = (byte) (rgba[at + x] - rgba[at + x - 4]);
                deflater.setInput(row);
                if (y == height - 1) deflater.finish();
                while (y == height - 1 ? !deflater.finished() : !deflater.needsInput()) {
                    int n = deflater.deflate(buffer);
                    if (n > 0) chunk(out, "IDAT", buffer, n);
                }
            }
        } finally {
            deflater.end();
        }
        chunk(out, "IEND", new byte[0], 0);
        return out.toByteArray();
    }

    private static void chunk(ByteArrayOutputStream out, String type, byte[] data, int length) {
        byte[] head = new byte[8];
        putInt(head, 0, length);
        for (int i = 0; i < 4; i++) head[4 + i] = (byte) type.charAt(i);
        CRC32 crc = new CRC32();
        crc.update(head, 4, 4);
        crc.update(data, 0, length);
        out.write(head, 0, 8);
        out.write(data, 0, length);
        byte[] tail = new byte[4];
        putInt(tail, 0, (int) crc.getValue());
        out.write(tail, 0, 4);
    }

    private static void putInt(byte[] to, int at, int value) {
        to[at] = (byte) (value >>> 24);
        to[at + 1] = (byte) (value >>> 16);
        to[at + 2] = (byte) (value >>> 8);
        to[at + 3] = (byte) value;
    }
}
