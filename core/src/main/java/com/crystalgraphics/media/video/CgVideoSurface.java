package com.crystalgraphics.media.video;

import com.crystalgraphics.platform.rhi.resource.CgGpuTexture;

import java.nio.ByteBuffer;

/**
 * A frame's planes kept on the GPU by its decoder, in place of bytes in {@link CgVideoFrame#pixels()}: the same planes,
 * sizes and sample layout.
 *
 * <pre>{@code
 * // a decoder, where it kept the picture on the card
 * frame.surface(surface);
 *
 * // whoever draws it
 * surface.hold();                                       // as it takes the frame
 * device.run(() -> {                                    // on the device thread
 *     if (!surface.copy(luma, chroma)) surface.read(frame.pixels(frame.bytes()));
 *     rhi.whenRetired(rhi.frameIndex(), surface::letGo);
 * });
 * }</pre>
 *
 * <p>A decoder does not fill a surface that is {@link #held}: the card may still be copying from it.</p>
 */
public interface CgVideoSurface {

    /** Keeps the picture as it is until {@link #letGo}. Any thread. */
    void hold();

    /** Ends one {@link #hold}. Any thread. */
    void letGo();

    /** Whether a copy from it may still be on its way. Any thread. */
    boolean held();

    /** Records a copy of the planes into {@code luma} and {@code chroma}; false where the driver will not. Device thread. */
    boolean copy(CgGpuTexture luma, CgGpuTexture chroma);

    /** The planes into {@code into}, tight, one after another; false where they cannot be read. Any thread. */
    boolean read(ByteBuffer into);

    /** Gives it back to the card, once what draws it has run. Any thread. */
    void release();
}
