package com.crystalgraphics.media.image.codec.png;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgFrameCanvas;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageFormat;
import com.crystalgraphics.media.image.codec.CgImageInfo;

import javax.annotation.Nullable;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** A PNG's frames: inflated, unfiltered, widened to RGBA8 and composited. */
final class CgPngReader implements CgFrameReader {

    /** Adam7: each pass's first column, first row, column step and row step. */
    private static final int[][] PASSES = {
            {0, 0, 8, 8}, {4, 0, 8, 8}, {0, 4, 4, 8}, {2, 0, 4, 4}, {0, 2, 2, 4}, {1, 0, 2, 2}, {0, 1, 1, 2}};
    private static final int[][] WHOLE = {{0, 0, 1, 1}};

    private final CgPngChunks png;
    private final CgImageInfo info;
    private final CgDecodeRequest request;
    private final Inflater inflater = new Inflater();
    private final CgFrameCanvas canvas;
    private int next;
    private int shown;
    private int duration;
    @Nullable private String problem;

    CgPngReader(CgPngChunks png, CgImageInfo info, CgDecodeRequest request) {
        this.png = png;
        this.info = info;
        this.request = request;
        this.canvas = new CgFrameCanvas(png.width, png.height);
        // An animation's default image is not one of its frames
        if (png.animated && png.frames.get(0).plain) next = 1;
    }

    @Override
    public CgImageInfo info() {
        return info;
    }

    @Override
    public boolean next() throws CgImageException {
        if (next >= png.frames.size()) {
            if (problem == null) problem = png.problem;
            return false;
        }
        CgPngChunks.Frame frame = png.frames.get(next);
        byte[] rgba = new byte[frame.width * frame.height * 4];
        String fault = decode(frame, rgba, request.deadline());
        if (fault != null) {
            // A first frame shows what arrived of it; a later one is dropped whole
            problem = fault;
            next = png.frames.size();
            if (shown > 0) return false;
        } else {
            next++;
        }
        shown++;
        CgFrameCanvas.Disposal then = frame.dispose == 1 ? CgFrameCanvas.Disposal.BACKGROUND
                : frame.dispose == 2 ? CgFrameCanvas.Disposal.PREVIOUS : CgFrameCanvas.Disposal.NONE;
        canvas.draw(rgba, frame.x, frame.y, frame.width, frame.height,
                frame.blend == 1 ? CgFrameCanvas.Blend.OVER : CgFrameCanvas.Blend.SOURCE, then);
        duration = png.animated ? millis(frame.delayNum, frame.delayDen) : 0;
        return true;
    }

    /** A delay of 10 ms or less plays as 100 ms, as browsers play it. */
    static int millis(int num, int den) {
        int ms = (int) Math.round(num * 1000.0 / (den == 0 ? 100 : den));
        return ms <= 10 ? 100 : ms;
    }

    /** Fills {@code rgba} from the frame's data; what stopped it early, or null. */
    @Nullable
    private String decode(CgPngChunks.Frame frame, byte[] rgba, long deadline) throws CgImageException {
        inflater.reset();
        int channels = png.colour == 2 ? 3 : png.colour == 4 ? 2 : png.colour == 6 ? 4 : 1;
        int bits = channels * png.depth;
        int step = Math.max(1, bits / 8);
        int longest = (int) (((long) frame.width * bits + 7) / 8);
        byte[] row = new byte[longest + 1];
        byte[] previous = new byte[longest + 1];
        int[] slice = {0};
        for (int[] pass : png.interlaced ? PASSES : WHOLE) {
            int columns = (frame.width - pass[0] + pass[2] - 1) / pass[2];
            int rows = (frame.height - pass[1] + pass[3] - 1) / pass[3];
            if (columns <= 0 || rows <= 0) continue;
            int length = (columns * bits + 7) / 8;
            Arrays.fill(previous, (byte) 0);
            for (int r = 0; r < rows; r++) {
                request.checkpoint(CgImageFormat.PNG, deadline);
                String fault = inflate(frame, slice, row, length + 1);
                if (fault != null) return fault;
                if (!unfilter(row, previous, length, step)) return "a row of filter type " + (row[0] & 0xFF);
                widen(row, columns, rgba, (pass[1] + r * pass[3]) * frame.width + pass[0], pass[2]);
                byte[] swap = previous;
                previous = row;
                row = swap;
            }
        }
        return null;
    }

    @Nullable
    private String inflate(CgPngChunks.Frame frame, int[] slice, byte[] into, int length) {
        int filled = 0;
        try {
            while (filled < length) {
                int got = inflater.inflate(into, filled, length - filled);
                filled += got;
                if (got > 0) continue;
                if (inflater.needsDictionary()) return "its data wants a dictionary";
                if (inflater.finished() || !inflater.needsInput() || slice[0] >= frame.data.size()) {
                    return "its data ends early";
                }
                int[] next = frame.data.get(slice[0]++);
                inflater.setInput(png.file, next[0], next[1]);
            }
        } catch (DataFormatException e) {
            return "its data does not inflate: " + e.getMessage();
        }
        return null;
    }

    /** Undoes the row's filter in place; bytes 1 to {@code length} are the row. */
    private static boolean unfilter(byte[] row, byte[] previous, int length, int step) {
        int filter = row[0] & 0xFF;
        if (filter > 4) return false;
        if (filter == 0) return true;
        for (int i = 1; i <= length; i++) {
            int a = i > step ? row[i - step] & 0xFF : 0;
            int b = previous[i] & 0xFF;
            int c = i > step ? previous[i - step] & 0xFF : 0;
            int predicted = filter == 1 ? a : filter == 2 ? b : filter == 3 ? (a + b) >> 1 : paeth(a, b, c);
            row[i] = (byte) (row[i] + predicted);
        }
        return true;
    }

    private static int paeth(int a, int b, int c) {
        int p = a + b - c;
        int pa = Math.abs(p - a), pb = Math.abs(p - b), pc = Math.abs(p - c);
        return pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
    }

    /** Writes the row's {@code columns} pixels to {@code rgba}, from pixel {@code at}, {@code stride} apart. */
    private void widen(byte[] row, int columns, byte[] rgba, int at, int stride) {
        int depth = png.depth;
        byte[] key = png.transparency;
        for (int x = 0; x < columns; x++) {
            int o = (at + x * stride) * 4;
            int r, g, b, a = 255;
            if (png.colour == 3) {
                int index = sample(row, x);
                byte[] palette = png.palette;
                // An index past the palette is opaque black
                if (index * 3 + 2 < palette.length) {
                    r = palette[index * 3];
                    g = palette[index * 3 + 1];
                    b = palette[index * 3 + 2];
                } else {
                    r = g = b = 0;
                }
                if (key != null && index < key.length) a = key[index];
            } else if (png.colour == 0) {
                int value = sample(row, x);
                r = g = b = depth == 16 ? value >> 8 : value * (255 / ((1 << depth) - 1));
                if (key != null && value == key(key, 0)) a = 0;
            } else if (png.colour == 4) {
                int wide = depth / 8, p = 1 + x * 2 * wide;
                r = g = b = row[p];
                a = row[p + wide];
            } else {
                int wide = depth / 8, count = png.colour == 6 ? 4 : 3, p = 1 + x * count * wide;
                r = row[p];
                g = row[p + wide];
                b = row[p + 2 * wide];
                if (count == 4) {
                    a = row[p + 3 * wide];
                } else if (key != null && full(row, p, wide) == key(key, 0) && full(row, p + wide, wide) == key(key, 1)
                        && full(row, p + 2 * wide, wide) == key(key, 2)) {
                    a = 0;
                }
            }
            rgba[o] = (byte) r;
            rgba[o + 1] = (byte) g;
            rgba[o + 2] = (byte) b;
            rgba[o + 3] = (byte) a;
        }
    }

    /** A one-channel sample, at the file's depth. */
    private int sample(byte[] row, int x) {
        int depth = png.depth;
        if (depth == 16) return (row[1 + x * 2] & 0xFF) << 8 | row[2 + x * 2] & 0xFF;
        if (depth == 8) return row[1 + x] & 0xFF;
        int bit = x * depth;
        return (row[1 + bit / 8] >> (8 - depth - bit % 8)) & ((1 << depth) - 1);
    }

    private static int full(byte[] row, int at, int wide) {
        return wide == 2 ? (row[at] & 0xFF) << 8 | row[at + 1] & 0xFF : row[at] & 0xFF;
    }

    /** {@code tRNS}'s {@code k}th sample; below 16 bits only its low byte counts. */
    private int key(byte[] key, int k) {
        int low = key[k * 2 + 1] & 0xFF;
        return png.depth == 16 ? (key[k * 2] & 0xFF) << 8 | low : low;
    }

    @Override
    public byte[] pixels() {
        return canvas.pixels();
    }

    @Override
    public int durationMs() {
        return duration;
    }

    @Override
    @Nullable
    public String problem() {
        return problem;
    }

    @Override
    public void close() {
        inflater.end();
    }
}
