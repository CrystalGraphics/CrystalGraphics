package com.crystalgraphics.media.image.codec.png;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.media.image.codec.CgImageCodec;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageFormat;
import com.crystalgraphics.media.image.codec.CgImageInfo;

/**
 * PNG and animated PNG: every colour type and depth, {@code PLTE} and {@code tRNS}, Adam7, and APNG's {@code acTL},
 * {@code fcTL} and {@code fdAT}. Sixteen-bit samples keep their high byte; gamma and colour profiles are ignored.
 *
 * <p>Ported from the {@code png} crate 0.18.1 (MIT or Apache-2.0): {@code decoder/stream.rs} for the chunk rules,
 * {@code filter/} and {@code adam7.rs} for the rows; the animation's compositing from the {@code image} crate 0.25.10
 * (MIT or Apache-2.0), {@code codecs/png.rs}. Inflating is {@code java.util.zip}'s.</p>
 *
 * <p>Use it through {@link com.crystalgraphics.media.image.codec.CgImageCodecs}.</p>
 */
public final class CgPngCodec implements CgImageCodec {

    @Override
    public CgImageFormat format() {
        return CgImageFormat.PNG;
    }

    @Override
    public CgImageInfo info(byte[] file, CgDecodeRequest request) throws CgImageException {
        return CgPngChunks.info(file, request);
    }

    @Override
    public int[] durations(byte[] file, CgImageInfo info, CgDecodeRequest request) throws CgImageException {
        int[] out = new int[info.frames()];
        if (!info.animated()) return out;
        int at = 0;
        for (CgPngChunks.Frame each : CgPngChunks.read(file, info, request).frames) {
            // An animation's default image is not one of its frames
            if (!each.plain && at < out.length) out[at++] = CgPngReader.millis(each.delayNum, each.delayDen);
        }
        return out;
    }

    @Override
    public CgFrameReader open(byte[] file, CgImageInfo info, CgDecodeRequest request) throws CgImageException {
        return new CgPngReader(CgPngChunks.read(file, info, request), info, request);
    }
}
