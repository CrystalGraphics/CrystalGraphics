package com.crystalgraphics.media.video;

import java.nio.ByteBuffer;

/**
 * A frame's planes kept on the GPU by its decoder, in place of bytes in {@link CgVideoFrame#pixels()}: the same planes,
 * sizes and sample layout.
 *
 * <pre>{@code
 * // a decoder, where it kept the picture on the card
 * frame.surface(surface);
 *
 * // whoever draws it, on the device thread
 * if (!surface.copy(lumaName, chromaName)) surface.read(frame.pixels(frame.bytes()));
 * }</pre>
 */
public interface CgVideoSurface {

    /** Copies the planes into the device textures of these names; false where the driver will not. Device thread. */
    boolean copy(int lumaName, int chromaName);

    /** The planes into {@code into}, tight, one after another; false where they cannot be read. Any thread. */
    boolean read(ByteBuffer into);

    /** Gives it back to the card, once what draws it has run. Any thread. */
    void release();
}
