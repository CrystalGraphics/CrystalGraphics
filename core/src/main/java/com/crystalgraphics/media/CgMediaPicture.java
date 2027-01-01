package com.crystalgraphics.media;

import com.crystalgraphics.media.image.codec.png.CgPngEncoder;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * One picture of a video, on the CPU: {@code width x height} RGBA rows, the top one first. From
 * {@link CgMediaPlayer#snapshot()}.
 *
 * <pre>{@code
 * player.snapshot().then(picture -> CgClipboard.write(Collections.singletonMap(CgClipboard.BITMAP, picture.bitmap())));
 * player.snapshot().then(picture -> save(picture.png()));                                       // save frame
 * }</pre>
 */
public record CgMediaPicture(int width, int height, byte[] rgba) {

    /** This no larger than {@code side} either way, each pixel the average of those it covers; itself where it fits. */
    public CgMediaPicture fitted(int side) {
        if (width <= side && height <= side) return this;
        float scale = side / (float) Math.max(width, height);
        int w = Math.max(1, Math.round(width * scale)), h = Math.max(1, Math.round(height * scale));
        byte[] out = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            int top = y * height / h, bottom = Math.max(top + 1, (y + 1) * height / h);
            for (int x = 0; x < w; x++) {
                int left = x * width / w, right = Math.max(left + 1, (x + 1) * width / w);
                int r = 0, g = 0, b = 0, a = 0, count = (bottom - top) * (right - left);
                for (int from = top; from < bottom; from++) {
                    for (int at = (from * width + left) * 4, end = (from * width + right) * 4; at < end; at += 4) {
                        r += rgba[at] & 255;
                        g += rgba[at + 1] & 255;
                        b += rgba[at + 2] & 255;
                        a += rgba[at + 3] & 255;
                    }
                }
                int to = (y * w + x) * 4;
                out[to] = (byte) (r / count);
                out[to + 1] = (byte) (g / count);
                out[to + 2] = (byte) (b / count);
                out[to + 3] = (byte) (a / count);
            }
        }
        return new CgMediaPicture(w, h, out);
    }

    /** A PNG file of it. Compresses on the calling thread. */
    public byte[] png() {
        return CgPngEncoder.encode(rgba, width, height);
    }

    /** As the clipboard's {@code image/x-cg-bitmap} holds a picture. */
    public byte[] bitmap() {
        return ByteBuffer.allocate(8 + rgba.length).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(width).putInt(height).put(rgba).array();
    }
}
