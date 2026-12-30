package com.crystalgraphics.media.video;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * What is drawn over a frame, as one premultiplied RGBA rectangle of it: its subtitles. Whoever fills it says with
 * {@code content} which picture it is, so one already uploaded is not uploaded again.
 *
 * <pre>{@code
 * overlay.pixels(w * h * 4).put(rgba).flip();
 * overlay.set(renderer, revision, x, y, w, h, content);
 * }</pre>
 */
public final class CgVideoOverlay {

    private ByteBuffer pixels = ByteBuffer.allocateDirect(0);
    private int x, y, width, height;
    private long content, revision;
    @Nullable
    private Object source;

    /** At least {@code bytes} long, position 0. */
    public ByteBuffer pixels(int bytes) {
        if (pixels.capacity() < bytes) pixels = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        pixels.clear();
        return pixels;
    }

    public ByteBuffer pixels() {
        return pixels;
    }

    /** @param content 0 for nothing drawn, else different for every different picture */
    public void set(@Nullable Object source, long revision, int x, int y, int width, int height, long content) {
        this.source = source;
        this.revision = revision;
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.content = content;
    }

    public void clear() {
        set(null, 0, 0, 0, 0, 0, 0);
    }

    /** What filled it, and how far that had got: whether to fill it again. */
    @Nullable
    public Object source() {
        return source;
    }

    public long revision() {
        return revision;
    }

    public long content() {
        return content;
    }

    public int x() {
        return x;
    }

    public int y() {
        return y;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }
}
