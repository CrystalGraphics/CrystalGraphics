package com.crystalgraphics.media.image.codec.webp;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgFrameCanvas;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageInfo;

import javax.annotation.Nullable;

/** A WebP's pictures, decoded and composited in order. */
final class CgWebpReader implements CgFrameReader {

    private final byte[] file;
    private final CgWebpContainer container;
    private final CgImageInfo info;
    private final CgDecodeRequest request;
    private CgFrameCanvas canvas;
    private int next;
    private int duration;
    @Nullable private String problem;

    CgWebpReader(byte[] file, CgWebpContainer container, CgImageInfo info, CgDecodeRequest request) {
        this.file = file;
        this.container = container;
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
        if (next >= container.parts.size()) {
            if (problem == null) problem = container.problem;
            return false;
        }
        CgWebpContainer.Part part = container.parts.get(next);
        try {
            byte[] rgba = CgWebpPixels.decode(file, part, request, request.deadline());
            canvas.draw(rgba, part.x, part.y, part.width, part.height,
                    // The first frame lands on nothing: libwebp copies it
                    part.blend && next > 0 ? CgFrameCanvas.Blend.OVER_WEBP : CgFrameCanvas.Blend.SOURCE,
                    part.dispose ? CgFrameCanvas.Disposal.BACKGROUND : CgFrameCanvas.Disposal.NONE);
        } catch (CgVp8lBits.Broken e) {
            problem = e.getMessage();
            next = container.parts.size();
            return false;
        }
        duration = info.animated() ? part.duration : 0;
        next++;
        return true;
    }

    @Override
    public int seek(int frame) {
        int from = Math.min(frame, container.parts.size() - 1);
        while (from > 0 && !alone(container.parts.get(from))) from--;
        // Nearer as it stands: nothing between here and there starts afresh
        if (next > from && next <= frame) return next;
        next = from;
        canvas = new CgFrameCanvas(info.width(), info.height());
        problem = null;
        return from;
    }

    /** Whether a frame needs none before it: it covers the canvas and replaces what is there. */
    private boolean alone(CgWebpContainer.Part part) {
        return !part.blend && part.x == 0 && part.y == 0 && part.width == info.width() && part.height == info.height();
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
