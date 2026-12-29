package com.crystalgraphics.media.image.codec.gif;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgFrameCanvas;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageFormat;
import com.crystalgraphics.media.image.codec.CgImageInfo;

import javax.annotation.Nullable;

/** A GIF's frames: decompressed, put in row order, coloured and composited. */
final class CgGifReader implements CgFrameReader {

    /** An interlaced frame's rows come in four passes: first row and step. */
    private static final int[][] PASSES = {{0, 8}, {4, 8}, {2, 4}, {1, 2}};

    private final CgGifBlocks blocks;
    private final CgImageInfo info;
    private final CgDecodeRequest request;
    private final CgFrameCanvas canvas;
    private final CgLzwDecoder lzw = new CgLzwDecoder();
    private int shown;
    private int duration;
    private boolean done;
    @Nullable private String problem;

    CgGifReader(CgGifBlocks blocks, CgImageInfo info, CgDecodeRequest request) {
        this.blocks = blocks;
        this.info = info;
        this.request = request;
        this.canvas = new CgFrameCanvas(info.width(), info.height());
    }

    @Override
    public CgImageInfo info() {
        return info;
    }

    @Override
    public boolean next() throws CgImageException {
        if (done) return false;
        long deadline = request.deadline();
        if (!blocks.nextImage()) return stop(blocks.problem);
        int width = blocks.frameWidth, height = blocks.frameHeight;
        // The screen's size is within the caps; a frame has its own, and its own memory
        if (4L * width * height > request.caps().maxDecodedBytes()) {
            return stop("a frame of " + width + "x" + height + " is over the caps");
        }
        byte[] indices = new byte[width * height];
        int filled = lzw.decode(blocks.file, blocks.data, blocks.minCodeSize, indices);
        request.checkpoint(CgImageFormat.GIF, deadline);
        if (filled < indices.length) {
            // A first frame shows what arrived of it; a later one is dropped whole
            if (shown > 0 || filled == 0) return stop("a frame's data ends early");
            done = true;
            problem = "a frame's data ends early";
        }
        CgFrameCanvas.Disposal then = blocks.disposal == 2 ? CgFrameCanvas.Disposal.BACKGROUND
                : blocks.disposal == 3 ? CgFrameCanvas.Disposal.PREVIOUS : CgFrameCanvas.Disposal.NONE;
        canvas.draw(colour(indices, filled, deadline), blocks.x, blocks.y, width, height, CgFrameCanvas.Blend.OVER,
                then);
        duration = info.animated() ? millis(blocks.delayCentis) : 0;
        shown++;
        return true;
    }

    /** A delay of 10 ms or less plays as 100 ms, as browsers play it. */
    static int millis(int centis) {
        return centis <= 1 ? 100 : centis * 10;
    }

    /** The frame as RGBA8; a transparent, missing or unreached index leaves the canvas showing. */
    private byte[] colour(byte[] indices, int filled, long deadline) throws CgImageException {
        int width = blocks.frameWidth, height = blocks.frameHeight;
        byte[] rgba = new byte[indices.length * 4];
        int from = 0;
        int[][] passes = blocks.interlaced ? PASSES : new int[][]{{0, 1}};
        for (int[] pass : passes) {
            for (int y = pass[0]; y < height; y += pass[1]) {
                request.checkpoint(CgImageFormat.GIF, deadline);
                for (int x = 0; x < width; x++, from++) {
                    if (from >= filled) return rgba;
                    int index = indices[from] & 0xFF;
                    if (index == blocks.transparent || index >= blocks.colours) continue;
                    int o = (y * width + x) * 4, c = blocks.table + index * 3;
                    rgba[o] = blocks.file[c];
                    rgba[o + 1] = blocks.file[c + 1];
                    rgba[o + 2] = blocks.file[c + 2];
                    rgba[o + 3] = (byte) 0xFF;
                }
            }
        }
        return rgba;
    }

    private boolean stop(@Nullable String reason) {
        done = true;
        problem = reason;
        if (reason == null && shown < info.frames()) problem = shown + " of its " + info.frames() + " frames";
        return false;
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
    }
}
