package com.crystalgraphics.media.image.codec;

import javax.annotation.Nullable;
import java.util.Arrays;

/**
 * The running canvas an animation composites onto: each frame blends a rectangle, and says what becomes of it before
 * the next one. GIF, APNG and WebP share it.
 *
 * <pre>{@code
 * CgFrameCanvas canvas = new CgFrameCanvas(width, height);      // transparent
 * canvas.draw(rgba, x, y, w, h, Blend.OVER, Disposal.BACKGROUND);
 * show(canvas.pixels());                                        // the frame
 * canvas.draw(...);                                             // first clears x,y,w,h, as asked above
 * }</pre>
 *
 * <p>A frame reaching past the canvas is clipped. A frame's disposal happens at the next {@link #draw}, so
 * {@link #pixels()} shows the frame until then.</p>
 */
public final class CgFrameCanvas {

    /**
     * How a frame's pixels land: replacing what is there, or composited over it. {@code OVER_WEBP} is "over" in
     * libwebp's rounding, which a WebP's reference frames hold.
     */
    public enum Blend {
        SOURCE, OVER, OVER_WEBP
    }

    /** What becomes of a frame's rectangle once it has shown: kept, cleared to transparent, or restored. */
    public enum Disposal {
        NONE, BACKGROUND, PREVIOUS
    }

    private final int width;
    private final int height;
    private final byte[] canvas;
    @Nullable
    private byte[] saved;
    private Disposal disposal = Disposal.NONE;
    private int x0, y0, x1, y1;

    public CgFrameCanvas(int width, int height) {
        this.width = width;
        this.height = height;
        this.canvas = new byte[width * height * 4];
    }

    /** RGBA8, rows top first. The canvas itself: a later draw changes it. */
    public byte[] pixels() {
        return canvas;
    }

    /** Composites a {@code w}x{@code h} frame of RGBA8 {@code rgba} at {@code x}, {@code y}. */
    public void draw(byte[] rgba, int x, int y, int w, int h, Blend blend, Disposal then) {
        // The rectangle this clears: libwebp copies there instead of blending
        boolean cleared = disposal == Disposal.BACKGROUND;
        int clearedX0 = x0, clearedY0 = y0, clearedX1 = x1, clearedY1 = y1;
        dispose();
        // Within the canvas even when the frame is wholly outside it: a copy of nothing still needs a valid start
        x0 = Math.min(width, Math.max(0, x));
        y0 = Math.min(height, Math.max(0, y));
        x1 = Math.max(x0, (int) Math.min(width, (long) x + w));
        y1 = Math.max(y0, (int) Math.min(height, (long) y + h));
        disposal = then;
        if (then == Disposal.PREVIOUS) {
            if (saved == null) saved = new byte[canvas.length];
            System.arraycopy(canvas, 0, saved, 0, canvas.length);
        }
        for (int cy = y0; cy < y1; cy++) {
            int from = ((cy - y) * w + (x0 - x)) * 4;
            int to = (cy * width + x0) * 4;
            int length = (x1 - x0) * 4;
            if (blend == Blend.SOURCE) {
                System.arraycopy(rgba, from, canvas, to, length);
            } else if (blend == Blend.OVER) {
                for (int i = 0; i < length; i += 4) over(rgba, from + i, canvas, to + i);
            } else {
                boolean row = cleared && cy >= clearedY0 && cy < clearedY1;
                for (int i = 0, cx = x0; i < length; i += 4, cx++) {
                    if (row && cx >= clearedX0 && cx < clearedX1) System.arraycopy(rgba, from + i, canvas, to + i, 4);
                    else overWebp(rgba, from + i, canvas, to + i);
                }
            }
        }
    }

    private void dispose() {
        if (disposal == Disposal.NONE) return;
        for (int cy = y0; cy < y1; cy++) {
            int from = (cy * width + x0) * 4, length = (x1 - x0) * 4;
            if (disposal == Disposal.BACKGROUND) Arrays.fill(canvas, from, from + length, (byte) 0);
            else System.arraycopy(saved, from, canvas, from, length);
        }
        disposal = Disposal.NONE;
    }

    /**
     * libwebp's {@code BlendPixelNonPremult} ({@code anim_decode.c}, BSD-3-Clause), which it runs only on pixels that
     * are not opaque: its fixed point would take 1 from an opaque one.
     */
    private static void overWebp(byte[] source, int s, byte[] target, int t) {
        int sa = source[s + 3] & 0xFF;
        if (sa == 0) return;
        if (sa == 255) {
            System.arraycopy(source, s, target, t, 4);
            return;
        }
        int da = (target[t + 3] & 0xFF) * (256 - sa) >> 8;
        int total = sa + da;
        int scale = (1 << 24) / total;
        for (int k = 0; k < 3; k++) {
            int mixed = (source[s + k] & 0xFF) * sa + (target[t + k] & 0xFF) * da;
            target[t + k] = (byte) (mixed * scale >>> 24);
        }
        target[t + 3] = (byte) total;
    }

    /** Straight-alpha "over", in the APNG specification's integers. */
    private static void over(byte[] source, int s, byte[] target, int t) {
        int sa = source[s + 3] & 0xFF;
        if (sa == 0) return;
        int da = target[t + 3] & 0xFF;
        if (sa == 255 || da == 0) {
            System.arraycopy(source, s, target, t, 4);
            return;
        }
        int u = sa * 255, v = (255 - sa) * da, total = u + v;
        for (int k = 0; k < 3; k++) {
            target[t + k] = (byte) (((source[s + k] & 0xFF) * u + (target[t + k] & 0xFF) * v) / total);
        }
        target[t + 3] = (byte) (total / 255);
    }
}
