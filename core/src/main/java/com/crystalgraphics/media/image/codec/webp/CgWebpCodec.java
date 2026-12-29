package com.crystalgraphics.media.image.codec.webp;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.media.image.codec.CgImageCodec;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageFormat;
import com.crystalgraphics.media.image.codec.CgImageInfo;

/**
 * WebP: lossy and lossless, with alpha, still or animated. Delays are played as written.
 *
 * <p>Ported from the {@code image-webp} crate 0.2.4, MIT or Apache-2.0; the animation's blending and disposal follow
 * libwebp's {@code anim_decode.c} (BSD-3-Clause), as browsers do: a disposed frame clears to transparent, whatever
 * background colour the file names.</p>
 *
 * <p>Use it through {@link com.crystalgraphics.media.image.codec.CgImageCodecs}.</p>
 */
public final class CgWebpCodec implements CgImageCodec {

    @Override
    public CgImageFormat format() {
        return CgImageFormat.WEBP;
    }

    @Override
    public CgImageInfo info(byte[] file, CgDecodeRequest request) throws CgImageException {
        CgWebpContainer container = walk(file, request);
        return new CgImageInfo(CgImageFormat.WEBP, container.width, container.height, container.parts.size(),
                container.plays);
    }

    @Override
    public int[] durations(byte[] file, CgImageInfo info, CgDecodeRequest request) throws CgImageException {
        CgWebpContainer container = walk(file, request);
        int[] out = new int[info.frames()];
        for (int i = 0; i < out.length && i < container.parts.size(); i++) out[i] = container.parts.get(i).duration;
        return out;
    }

    @Override
    public CgFrameReader open(byte[] file, CgImageInfo info, CgDecodeRequest request) throws CgImageException {
        return new CgWebpReader(file, walk(file, request), info, request);
    }

    private static CgWebpContainer walk(byte[] file, CgDecodeRequest request) throws CgImageException {
        try {
            return new CgWebpContainer(file, request.caps().maxFrames());
        } catch (CgVp8lBits.Broken e) {
            throw new CgImageException(request.name(), CgImageFormat.WEBP, e.getMessage());
        }
    }
}
