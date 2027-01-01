package com.crystalgraphics.media.video;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * What is drawn over a frame, its subtitles: a few premultiplied RGBA rectangles that do not overlap, placed on a
 * canvas that may be larger than the frame, so they stay sharp where it is shown larger. Whoever fills it says with
 * {@code content} which picture it is, so one already uploaded is not uploaded again.
 *
 * <pre>{@code
 * overlay.pixels(w * h * 4).put(rgba).flip();                 // each rectangle's rows after the one before
 * overlay.set(renderer, revision, 1280, 720, 0, new int[] {1, x, y, w, h}, content);
 * }</pre>
 */
public final class CgVideoOverlay {

    /** The most rectangles. */
    public static final int MOST = 4;

    private ByteBuffer pixels = ByteBuffer.allocateDirect(0);
    private final int[] boxes = new int[1 + 4 * MOST];
    private int canvasWidth, canvasHeight;
    private float lift;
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

    /**
     * @param lift    how far up its bottom lines were drawn, of the canvas's height
     * @param boxes   the count of rectangles, then each one's x, y, width and height on the canvas; copied
     * @param content 0 for nothing drawn, else different for every different picture
     */
    public void set(@Nullable Object source, long revision, int canvasWidth, int canvasHeight, float lift, int[] boxes,
                    long content) {
        this.lift = lift;
        this.source = source;
        this.revision = revision;
        this.canvasWidth = canvasWidth;
        this.canvasHeight = canvasHeight;
        System.arraycopy(boxes, 0, this.boxes, 0, this.boxes.length);
        this.content = content;
    }

    public void clear() {
        source = null;
        revision = content = 0;
        canvasWidth = canvasHeight = boxes[0] = 0;
        lift = 0;
    }

    public float lift() {
        return lift;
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

    /** The size the rectangles are placed on; 0 where nothing filled it. */
    public int canvasWidth() {
        return canvasWidth;
    }

    public int canvasHeight() {
        return canvasHeight;
    }

    /** How many rectangles. */
    public int count() {
        return boxes[0];
    }

    public int x(int i) {
        return boxes[1 + 4 * i];
    }

    public int y(int i) {
        return boxes[2 + 4 * i];
    }

    public int width(int i) {
        return boxes[3 + 4 * i];
    }

    public int height(int i) {
        return boxes[4 + 4 * i];
    }
}
