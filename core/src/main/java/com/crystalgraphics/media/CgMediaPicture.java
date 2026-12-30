package com.crystalgraphics.media;

import com.crystalgraphics.media.image.codec.png.CgPngEncoder;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * One picture of a video, on the CPU: {@code width x height} RGBA rows, the top one first. From
 * {@link CgMediaPlayer#snapshot()}.
 *
 * <pre>{@code
 * player.snapshot().then(picture -> CgClipboard.write(CgClipboard.BITMAP, picture.bitmap()));   // copy frame
 * player.snapshot().then(picture -> save(picture.png()));                                       // save frame
 * }</pre>
 */
public record CgMediaPicture(int width, int height, byte[] rgba) {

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
