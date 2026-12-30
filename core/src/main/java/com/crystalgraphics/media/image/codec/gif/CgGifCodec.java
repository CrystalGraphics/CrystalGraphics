package com.crystalgraphics.media.image.codec.gif;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.media.image.codec.CgImageCodec;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageFormat;
import com.crystalgraphics.media.image.codec.CgImageInfo;

/**
 * GIF 87a and 89a: global and local palettes, interlace, transparency, the four disposals, and the Netscape loop count.
 * Frames reaching past the screen are clipped; a delay of 10 ms or less plays as 100 ms.
 *
 * <p>Ported from the {@code gif} crate 0.14.2 ({@code reader/decoder.rs}, the block rules) and the {@code image} crate
 * 0.25.10 ({@code codecs/gif.rs}, the compositing), both MIT or Apache-2.0. Where they differ from browsers, as
 * browsers do: unknown extensions are skipped, and the loop count means repeats after the first play.</p>
 *
 * <p>Use it through {@link com.crystalgraphics.media.image.codec.CgImageCodecs}.</p>
 */
public final class CgGifCodec implements CgImageCodec {

    @Override
    public CgImageFormat format() {
        return CgImageFormat.GIF;
    }

    @Override
    public CgImageInfo info(byte[] file, CgDecodeRequest request) throws CgImageException {
        CgGifBlocks blocks = new CgGifBlocks(file, request);
        int frames = 0, width = blocks.width, height = blocks.height;
        while (frames <= request.caps().maxFrames() && blocks.nextImage()) {
            // A screen of no size takes the first frame's
            if (frames == 0 && (width == 0 || height == 0)) {
                width = blocks.x + blocks.frameWidth;
                height = blocks.y + blocks.frameHeight;
            }
            frames++;
        }
        if (frames == 0) {
            throw new CgImageException(request.name(), CgImageFormat.GIF,
                    blocks.problem == null ? "no image" : blocks.problem);
        }
        if (width == 0 || height == 0) {
            throw new CgImageException(request.name(), CgImageFormat.GIF, "a " + width + "x" + height + " picture");
        }
        return new CgImageInfo(CgImageFormat.GIF, width, height, frames, blocks.plays);
    }

    @Override
    public int[] durations(byte[] file, CgImageInfo info, CgDecodeRequest request) throws CgImageException {
        int[] out = new int[info.frames()];
        CgGifBlocks blocks = new CgGifBlocks(file, request);
        for (int i = 0; i < out.length && blocks.nextImage(); i++) {
            out[i] = info.animated() ? CgGifReader.millis(blocks.delayCentis) : 0;
        }
        return out;
    }

    @Override
    public CgFrameReader open(byte[] file, CgImageInfo info, CgDecodeRequest request) throws CgImageException {
        return new CgGifReader(new CgGifBlocks(file, request), info, request);
    }
}
