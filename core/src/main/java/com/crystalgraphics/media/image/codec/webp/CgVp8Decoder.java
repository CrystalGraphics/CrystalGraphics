package com.crystalgraphics.media.image.codec.webp;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageFormat;

import java.util.Arrays;

/**
 * A lossy WebP picture: one VP8 key frame (RFC 6386) into Y, U and V planes.
 *
 * <p>Ported from the {@code image-webp} crate 0.2.4's {@code vp8.rs}, MIT or Apache-2.0. As libwebp does and the crate
 * does not, the colour space bit is ignored.</p>
 *
 * <p>One instance decodes one frame. The planes are whole macroblocks: {@link #stride} luma pixels to a row, half that
 * for chroma.</p>
 */
final class CgVp8Decoder {

    /** Subblock modes standing for the whole-block modes DC, V, H and TM, as the blocks beside them see them. */
    private static final int[] AS_SUBBLOCK = {0, 2, 3, 1};
    private static final int WHOLE_DC = 0, SUBBLOCKS = 4;

    private final byte[] data;
    private final CgDecodeRequest request;
    private final long deadline;

    int width, height;
    /** Luma pixels to a row. */
    int stride;
    byte[] y, u, v;

    private int columns, rows;
    private CgVp8Bool header;
    private CgVp8Bool[] partitions;

    private boolean segmented, updateMap;
    private boolean segmentDeltas;
    private final int[] segmentQuant = new int[4];
    private final int[] segmentLevel = new int[4];
    private final int[] segmentProbs = {255, 255, 255};
    private boolean simpleFilter;
    private int filterLevel, sharpness;
    private boolean adjustFilter;
    private int refDelta, modeDelta;
    /** Per segment: the luma, second order and chroma steps, DC then AC. */
    private final int[][] steps = new int[4][6];
    private final int[] probs = CgVp8Tables.COEFF_PROBS.clone();
    private int skipProb = -1;

    // What the macroblocks above (per column) and to the left left behind
    private byte[] aboveModes;
    private final byte[] leftModes = new byte[4];
    private byte[] aboveNonZero;
    private final byte[] leftNonZero = new byte[9];
    // The current macroblock
    private int segment, lumaMode, chromaMode;
    private boolean skipped, coded;
    private final byte[] subModes = new byte[16];
    private final int[] residue = new int[384];
    private final int[] second = new int[16];
    private final int[] luma = new int[17 * 21];
    private final int[] blue = new int[9 * 9];
    private final int[] red = new int[9 * 9];
    // What the loop filter needs of each macroblock
    private byte[] level, interior, hev, filterInner;

    CgVp8Decoder(byte[] data, CgDecodeRequest request, long deadline) {
        this.data = data;
        this.request = request;
        this.deadline = deadline;
    }

    /** The key frame's {@code {width, height}} from its first ten bytes. */
    static int[] header(byte[] data, int from, int to) throws CgVp8lBits.Broken {
        if (to - from < 10 || (data[from] & 1) != 0) throw new CgVp8lBits.Broken("not a key frame");
        if ((data[from + 3] & 0xFF) != 0x9D || data[from + 4] != 1 || data[from + 5] != 0x2A) {
            throw new CgVp8lBits.Broken("no start code");
        }
        int width = (data[from + 6] & 0xFF | (data[from + 7] & 0xFF) << 8) & 0x3FFF;
        int height = (data[from + 8] & 0xFF | (data[from + 9] & 0xFF) << 8) & 0x3FFF;
        if (width == 0 || height == 0) throw new CgVp8lBits.Broken("a frame of no size");
        return new int[]{width, height};
    }

    /** Decodes {@code data[from..to]}, whose header must say {@code width} by {@code height}. */
    void decode(int from, int to, int width, int height) throws CgImageException, CgVp8lBits.Broken {
        int[] size = header(data, from, to);
        if (size[0] != width || size[1] != height) throw new CgVp8lBits.Broken("a frame of " + size[0] + "x" + size[1]);
        this.width = width;
        this.height = height;
        columns = width + 15 >> 4;
        rows = height + 15 >> 4;
        stride = columns * 16;
        readHeader(from, to);

        y = new byte[stride * rows * 16];
        u = new byte[stride * rows * 4];
        v = new byte[stride * rows * 4];
        aboveModes = new byte[columns * 4];
        aboveNonZero = new byte[columns * 9];
        level = new byte[columns * rows];
        interior = new byte[columns * rows];
        hev = new byte[columns * rows];
        filterInner = new byte[columns * rows];

        for (int row = 0; row < rows; row++) {
            request.checkpoint(CgImageFormat.WEBP, deadline);
            CgVp8Bool tokens = partitions[row % partitions.length];
            Arrays.fill(leftModes, (byte) 0);
            Arrays.fill(leftNonZero, (byte) 0);
            for (int column = 0; column < columns; column++) {
                readModes(column);
                Arrays.fill(residue, 0);
                coded = false;
                if (!skipped) {
                    readResidue(tokens, column);
                } else {
                    // A skipped macroblock without a second order block leaves that context alone
                    int keep = lumaMode == SUBBLOCKS ? 1 : 0;
                    for (int i = keep; i < 9; i++) leftNonZero[i] = aboveNonZero[column * 9 + i] = 0;
                }
                predictLuma(column, row);
                predictChroma(column, row);
                measureFilter(row * columns + column);
            }
            if (header.overran() || tokens.overran()) throw new CgVp8lBits.Broken("the frame ends early");
        }
        if (filterLevel != 0) filter();
    }

    private void readHeader(int from, int to) throws CgVp8lBits.Broken {
        int first = (data[from] & 0xFF | (data[from + 1] & 0xFF) << 8 | (data[from + 2] & 0xFF) << 16) >>> 5;
        int start = from + 10;
        if (first > to - start) throw new CgVp8lBits.Broken("the first partition runs past the frame");
        header = new CgVp8Bool(data, start, start + first);
        header.flag();  // colour space
        header.flag();  // clamping
        segmented = header.flag();
        if (segmented) readSegments();
        simpleFilter = header.flag();
        filterLevel = header.literal(6);
        sharpness = header.literal(3);
        adjustFilter = header.flag();
        if (adjustFilter && header.flag()) {
            for (int i = 0; i < 4; i++) {
                int delta = header.signed(6);
                if (i == 0) refDelta = delta;
            }
            for (int i = 0; i < 4; i++) {
                int delta = header.signed(6);
                if (i == 0) modeDelta = delta;
            }
        }
        readPartitions(start + first, to, 1 << header.literal(2));
        readQuantisers();
        header.flag();  // whether the probabilities outlast the frame
        for (int i = 0; i < probs.length; i++) {
            if (header.bool(CgVp8Tables.COEFF_UPDATE_PROBS[i])) probs[i] = header.literal(8);
        }
        if (header.flag()) skipProb = header.literal(8);
        if (header.overran()) throw new CgVp8lBits.Broken("the frame header ends early");
    }

    private void readSegments() {
        updateMap = header.flag();
        if (header.flag()) {
            segmentDeltas = !header.flag();
            for (int i = 0; i < 4; i++) segmentQuant[i] = header.signed(7);
            for (int i = 0; i < 4; i++) segmentLevel[i] = header.signed(6);
        }
        if (updateMap) {
            for (int i = 0; i < 3; i++) segmentProbs[i] = header.flag() ? header.literal(8) : 255;
        }
    }

    /** The coefficient partitions: three-byte sizes for all but the last, then the data. */
    private void readPartitions(int from, int to, int count) throws CgVp8lBits.Broken {
        partitions = new CgVp8Bool[count];
        int at = from + 3 * (count - 1);
        if (at > to) throw new CgVp8lBits.Broken("no partition sizes");
        for (int i = 0; i < count; i++) {
            int end = to;
            if (i < count - 1) {
                int s = from + 3 * i;
                int size = data[s] & 0xFF | (data[s + 1] & 0xFF) << 8 | (data[s + 2] & 0xFF) << 16;
                if (size > to - at) throw new CgVp8lBits.Broken("a partition runs past the frame");
                end = at + size;
            }
            partitions[i] = new CgVp8Bool(data, at, end);
            at = end;
        }
    }

    private void readQuantisers() {
        int base = header.literal(7);
        int[] deltas = new int[5];
        for (int i = 0; i < 5; i++) deltas[i] = header.signed(4);
        for (int s = 0; s < (segmented ? 4 : 1); s++) {
            int q = !segmented ? base : segmentDeltas ? base + segmentQuant[s] : segmentQuant[s];
            int[] step = steps[s];
            step[0] = dc(q + deltas[0]);
            step[1] = ac(q);
            step[2] = dc(q + deltas[1]) * 2;
            step[3] = Math.max(8, ac(q + deltas[2]) * 155 / 100);
            step[4] = Math.min(132, dc(q + deltas[3]));
            step[5] = ac(q + deltas[4]);
        }
    }

    private static int dc(int index) {
        return CgVp8Tables.DC_QUANT[Math.max(0, Math.min(127, index))];
    }

    private static int ac(int index) {
        return CgVp8Tables.AC_QUANT[Math.max(0, Math.min(127, index))];
    }

    private void readModes(int column) {
        segment = 0;
        if (segmented && updateMap) segment = header.tree(CgVp8Tables.SEGMENT_TREE, segmentProbs, 0, 0);
        skipped = skipProb >= 0 && header.bool(skipProb);
        lumaMode = header.tree(CgVp8Tables.YMODE_TREE, CgVp8Tables.YMODE_PROBS, 0, 0);
        if (lumaMode == SUBBLOCKS) {
            for (int sy = 0; sy < 4; sy++) {
                for (int sx = 0; sx < 4; sx++) {
                    int above = aboveModes[column * 4 + sx], left = leftModes[sy];
                    byte mode = (byte) header.tree(CgVp8Tables.BPRED_TREE, CgVp8Tables.BPRED_PROBS,
                            above * 90 + left * 9, 0);
                    subModes[sy * 4 + sx] = aboveModes[column * 4 + sx] = leftModes[sy] = mode;
                }
            }
        } else {
            byte as = (byte) AS_SUBBLOCK[lumaMode];
            for (int i = 0; i < 4; i++) aboveModes[column * 4 + i] = leftModes[i] = as;
        }
        chromaMode = header.tree(CgVp8Tables.UVMODE_TREE, CgVp8Tables.UVMODE_PROBS, 0, 0);
    }

    private void readResidue(CgVp8Bool tokens, int column) {
        int[] step = steps[segment];
        int above = column * 9;
        int plane = 3;
        if (lumaMode != SUBBLOCKS) {
            Arrays.fill(second, 0);
            int context = aboveNonZero[above] + leftNonZero[0];
            boolean some = coefficients(tokens, second, 0, 1, context, step[2], step[3]);
            leftNonZero[0] = aboveNonZero[above] = (byte) (some ? 1 : 0);
            CgVp8Predict.iwht(second);
            for (int k = 0; k < 16; k++) residue[16 * k] = second[k];
            plane = 0;
        }
        for (int sy = 0; sy < 4; sy++) {
            for (int sx = 0; sx < 4; sx++) {
                block(tokens, (sy * 4 + sx) * 16, plane, above + 1 + sx, 1 + sy, step[0], step[1]);
            }
        }
        // U's four blocks, then V's
        for (int channel = 0; channel < 2; channel++) {
            int context = 5 + 2 * channel;
            for (int sy = 0; sy < 2; sy++) {
                for (int sx = 0; sx < 2; sx++) {
                    block(tokens, (16 + channel * 4 + sy * 2 + sx) * 16, 2, above + context + sx, context + sy,
                            step[4], step[5]);
                }
            }
        }
    }

    private void block(CgVp8Bool tokens, int from, int plane, int above, int left, int dc, int ac) {
        int context = aboveNonZero[above] + leftNonZero[left];
        boolean some = coefficients(tokens, residue, from, plane, context, dc, ac);
        if (some || residue[from] != 0) {
            coded = true;
            CgVp8Predict.idct(residue, from);
        }
        leftNonZero[left] = aboveNonZero[above] = (byte) (some ? 1 : 0);
    }

    /**
     * One 4x4 block's tokens, dequantised into place. {@code plane} is 0 for luma after a second order block (which
     * skips the first coefficient), 1 for that block, 2 for chroma and 3 for luma without it.
     */
    private boolean coefficients(CgVp8Bool tokens, int[] into, int from, int plane, int context, int dc, int ac) {
        boolean some = false, afterZero = false;
        for (int i = plane == 0 ? 1 : 0; i < 16; i++) {
            int at = plane * 264 + CgVp8Tables.BANDS[i] * 33 + context * 11;
            // After a zero the end of block cannot follow, so the tree is entered past it
            int token = tokens.tree(CgVp8Tables.TOKEN_TREE, probs, at, afterZero ? 2 : 0);
            if (token == 11) break;
            if (token == 0) {
                afterZero = true;
                some = true;
                context = 0;
                continue;
            }
            int value = token;
            if (token > 4) {
                int extra = 0;
                for (int p : CgVp8Tables.CATEGORY_PROBS[token - 5]) {
                    extra = extra << 1 | (tokens.bool(p) ? 1 : 0);
                }
                value = CgVp8Tables.CATEGORY_BASE[token - 5] + extra;
            }
            afterZero = false;
            context = value == 1 ? 1 : 2;
            if (tokens.flag()) value = -value;
            int zigzag = CgVp8Tables.ZIGZAG[i];
            into[from + zigzag] = value * (zigzag > 0 ? ac : dc);
            some = true;
        }
        return some;
    }

    private void predictLuma(int column, int row) {
        int s = 21;
        int[] area = luma;
        // The row above, four past it, the left column and the corner; the frame's edges are 127 above and 129 left
        if (row == 0) {
            Arrays.fill(area, 0, s, 127);
        } else {
            int above = (row * 16 - 1) * stride + column * 16;
            for (int x = 0; x < 16; x++) area[1 + x] = y[above + x] & 0xFF;
            for (int x = 16; x < 20; x++) {
                area[1 + x] = y[above + (column == columns - 1 ? 15 : x)] & 0xFF;
            }
            area[0] = column == 0 ? 129 : y[above - 1] & 0xFF;
        }
        // Subblocks of the right column below the first row reuse the pixels above the macroblock
        for (int r = 4; r <= 12; r += 4) System.arraycopy(area, 17, area, r * s + 17, 4);
        for (int line = 0; line < 16; line++) {
            area[(line + 1) * s] = column == 0 ? 129 : y[(row * 16 + line) * stride + column * 16 - 1] & 0xFF;
        }
        if (lumaMode == SUBBLOCKS) {
            for (int sy = 0; sy < 4; sy++) {
                for (int sx = 0; sx < 4; sx++) {
                    int i = sy * 4 + sx, x0 = sx * 4 + 1, y0 = sy * 4 + 1;
                    CgVp8Predict.subblock(area, s, subModes[i], x0, y0);
                    CgVp8Predict.add(area, y0 * s + x0, s, residue, i * 16);
                }
            }
        } else {
            CgVp8Predict.block(area, s, 16, lumaMode, row != 0, column != 0);
            for (int i = 0; i < 16; i++) {
                CgVp8Predict.add(area, (i / 4 * 4 + 1) * s + i % 4 * 4 + 1, s, residue, i * 16);
            }
        }
        for (int line = 0; line < 16; line++) {
            int to = (row * 16 + line) * stride + column * 16;
            for (int x = 0; x < 16; x++) y[to + x] = (byte) area[(line + 1) * s + 1 + x];
        }
    }

    private void predictChroma(int column, int row) {
        predictChroma(u, blue, column, row, 16 * 16);
        predictChroma(v, red, column, row, 20 * 16);
    }

    private void predictChroma(byte[] plane, int[] area, int column, int row, int from) {
        int s = 9, chroma = stride / 2;
        if (row == 0) {
            Arrays.fill(area, 0, s, 127);
        } else {
            int above = (row * 8 - 1) * chroma + column * 8;
            for (int x = 0; x < 8; x++) area[1 + x] = plane[above + x] & 0xFF;
            area[0] = column == 0 ? 129 : plane[above - 1] & 0xFF;
        }
        for (int line = 0; line < 8; line++) {
            area[(line + 1) * s] = column == 0 ? 129 : plane[(row * 8 + line) * chroma + column * 8 - 1] & 0xFF;
        }
        CgVp8Predict.block(area, s, 8, chromaMode, row != 0, column != 0);
        for (int i = 0; i < 4; i++) {
            CgVp8Predict.add(area, (i / 2 * 4 + 1) * s + i % 2 * 4 + 1, s, residue, from + i * 16);
        }
        for (int line = 0; line < 8; line++) {
            int to = (row * 8 + line) * chroma + column * 8;
            for (int x = 0; x < 8; x++) plane[to + x] = (byte) area[(line + 1) * s + 1 + x];
        }
    }

    private void measureFilter(int mb) {
        if (filterLevel == 0) return;
        int strength = filterLevel;
        if (segmented) strength = segmentDeltas ? strength + segmentLevel[segment] : segmentLevel[segment];
        strength = Math.max(0, Math.min(63, strength));
        if (adjustFilter) {
            strength += refDelta;
            if (lumaMode == SUBBLOCKS) strength += modeDelta;
        }
        strength = Math.max(0, Math.min(63, strength));
        int limit = strength;
        if (sharpness > 0) {
            limit >>= sharpness > 4 ? 2 : 1;
            limit = Math.min(limit, 9 - sharpness);
        }
        level[mb] = (byte) strength;
        interior[mb] = (byte) Math.max(1, limit);
        hev[mb] = (byte) (strength >= 40 ? 2 : strength >= 15 ? 1 : 0);
        filterInner[mb] = (byte) (lumaMode == SUBBLOCKS || !skipped && coded ? 1 : 0);
    }

    /** Smooths the block edges, macroblock by macroblock: left, inner vertical, top, inner horizontal. */
    private void filter() throws CgImageException {
        int chroma = stride / 2;
        for (int row = 0; row < rows; row++) {
            request.checkpoint(CgImageFormat.WEBP, deadline);
            for (int column = 0; column < columns; column++) {
                int mb = row * columns + column;
                int strength = level[mb];
                if (strength == 0) continue;
                int inner = interior[mb];
                int edge = (strength + 2) * 2 + inner, within = strength * 2 + inner;
                int at = row * 16 * stride + column * 16;
                int atChroma = row * 8 * chroma + column * 8;
                if (column > 0) {
                    edge(true, mb, edge, y, at, 1, stride, 16);
                    if (!simpleFilter) {
                        edge(true, mb, edge, u, atChroma, 1, chroma, 8);
                        edge(true, mb, edge, v, atChroma, 1, chroma, 8);
                    }
                }
                if (filterInner[mb] != 0) {
                    for (int x = 4; x < 16; x += 4) edge(false, mb, within, y, at + x, 1, stride, 16);
                    if (!simpleFilter) {
                        edge(false, mb, within, u, atChroma + 4, 1, chroma, 8);
                        edge(false, mb, within, v, atChroma + 4, 1, chroma, 8);
                    }
                }
                if (row > 0) {
                    edge(true, mb, edge, y, at, stride, 1, 16);
                    if (!simpleFilter) {
                        edge(true, mb, edge, u, atChroma, chroma, 1, 8);
                        edge(true, mb, edge, v, atChroma, chroma, 1, 8);
                    }
                }
                if (filterInner[mb] != 0) {
                    for (int line = 4; line < 16; line += 4) {
                        edge(false, mb, within, y, at + line * stride, stride, 1, 16);
                    }
                    if (!simpleFilter) {
                        edge(false, mb, within, u, atChroma + 4 * chroma, chroma, 1, 8);
                        edge(false, mb, within, v, atChroma + 4 * chroma, chroma, 1, 8);
                    }
                }
            }
        }
    }

    /** One edge: {@code length} pixels {@code along} it, each filtered {@code across} it. */
    private void edge(boolean between, int mb, int limit, byte[] plane, int at, int across, int along, int length) {
        for (int i = 0; i < length; i++, at += along) {
            if (simpleFilter) CgVp8LoopFilter.simple(limit, plane, at, across);
            else if (between) CgVp8LoopFilter.outer(hev[mb], interior[mb], limit, plane, at, across);
            else CgVp8LoopFilter.inner(hev[mb], interior[mb], limit, plane, at, across);
        }
    }
}
