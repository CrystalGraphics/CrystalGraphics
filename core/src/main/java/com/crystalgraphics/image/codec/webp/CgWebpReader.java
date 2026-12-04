package com.crystalgraphics.image.codec.webp;

import com.crystalgraphics.image.codec.CgDecodeRequest;
import com.crystalgraphics.image.codec.CgFrameCanvas;
import com.crystalgraphics.image.codec.CgFrameReader;
import com.crystalgraphics.image.codec.CgImageException;
import com.crystalgraphics.image.codec.CgImageInfo;

import javax.annotation.Nullable;

/** A WebP's pictures, decoded and composited in order. */
final class CgWebpReader implements CgFrameReader {

    private final byte[] file;
    private final CgWebpContainer container;
    private final CgImageInfo info;
    private final CgDecodeRequest request;
    private final CgFrameCanvas canvas;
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
