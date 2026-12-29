package com.crystalgraphics.media.image.codec.gif;

/**
 * GIF's variable-width LZW: codes least significant bit first, 12 bits at most, over a frame's data sub-blocks.
 *
 * <p>Follows the {@code weezl} crate 0.1.12 ({@code decode.rs}) as GIF uses it: the code width grows when the table
 * reaches it, a full table stops growing until a clear code, and a code past the next one is an error.</p>
 */
final class CgLzwDecoder {

    private final short[] prefix = new short[4096];
    private final byte[] suffix = new byte[4096];
    private final byte[] first = new byte[4096];
    private final short[] length = new short[4096];

    private byte[] file;
    private int at;
    private int left;
    private int bits;
    private int held;

    /**
     * Fills {@code into} from the sub-blocks starting at {@code at} (the first block's length byte), and returns how
     * many indices it wrote. Fewer than {@code into.length} means the data ended or broke.
     */
    int decode(byte[] file, int at, int minSize, byte[] into) {
        this.file = file;
        this.at = at;
        left = bits = held = 0;
        int clear = 1 << minSize, end = clear + 1;
        for (int i = 0; i < clear; i++) {
            suffix[i] = first[i] = (byte) i;
            length[i] = 1;
        }
        int size = minSize + 1, next = end + 1, previous = -1, filled = 0;
        while (filled < into.length) {
            int code = read(size);
            if (code < 0 || code == end) break;
            if (code == clear) {
                size = minSize + 1;
                next = end + 1;
                previous = -1;
                continue;
            }
            if (previous < 0) {
                if (code >= clear) break;
                into[filled++] = suffix[code];
                previous = code;
                continue;
            }
            if (code > next || code == next && next == 4096) break;
            if (next < 4096) {
                prefix[next] = (short) previous;
                first[next] = first[previous];
                // The code being read may be the one being added: its last index is then its first
                suffix[next] = first[code == next ? previous : code];
                length[next] = (short) (length[previous] + 1);
                next++;
                if (next == 1 << size && size < 12) size++;
            }
            int count = length[code], walk = code;
            for (int i = count - 1; i >= 0; i--) {
                if (filled + i < into.length) into[filled + i] = suffix[walk];
                walk = prefix[walk];
            }
            filled = Math.min(into.length, filled + count);
            previous = code;
        }
        return filled;
    }

    /** The next {@code size}-bit code, or -1 where the data ends. */
    private int read(int size) {
        while (bits < size) {
            if (left == 0) {
                if (at >= file.length) return -1;
                left = file[at++] & 0xFF;
                if (left == 0) return -1;
            }
            if (at >= file.length) return -1;
            held |= (file[at++] & 0xFF) << bits;
            bits += 8;
            left--;
        }
        int code = held & ((1 << size) - 1);
        held >>>= size;
        bits -= size;
        return code;
    }
}
