package com.crystalgraphics.media.image.codec;

import com.crystalgraphics.media.image.frames.CgImageFrames;
import com.crystalgraphics.media.image.codec.avif.CgAvifCodec;
import com.crystalgraphics.media.image.codec.ico.CgIcoCodec;
import com.crystalgraphics.media.image.codec.jxl.CgJxlCodec;
import com.crystalgraphics.media.image.codec.gif.CgGifCodec;
import com.crystalgraphics.media.image.codec.jpeg.CgImageIoCodec;
import com.crystalgraphics.media.image.codec.png.CgPngCodec;
import com.crystalgraphics.media.image.codec.webp.CgWebpCodec;
import com.crystalgraphics.util.io.CgTextureIO;
import com.crystalgraphics.util.io.CgTextureIO.CgImageData;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Decodes a picture file, whatever it is: the format sniffed from its bytes, the caps held from its header on.
 * Runs on any thread and on a dedicated server; call it off the frame thread.
 *
 * <pre>{@code
 * byte[] file = ...;                                                  // a whole file
 * CgImageInfo info = CgImageCodecs.info(file, CgDecodeRequest.of("a.png"));        // no pixels
 * CgDecodedImage all = CgImageCodecs.decode(file, CgDecodeRequest.of("a.png"));    // every frame
 * CgDecodedImage icon = CgImageCodecs.decode(file, CgDecodeRequest.of("a.png").size(32, 32));
 * try (CgFrameReader frames = CgImageCodecs.open(file, CgDecodeRequest.of("a.png"))) { ... }   // one at a time
 * }</pre>
 *
 * <p>PNG and animated PNG, GIF, WebP, AVIF, JPEG, JPEG XL, BMP, ICO and CUR are read. Anything else, a broken header or a picture over its caps is a
 * {@link CgImageException}.</p>
 */
public final class CgImageCodecs {

    private static final CgImageCodec PNG = new CgPngCodec();
    private static final CgImageCodec JPEG = new CgImageIoCodec(CgImageFormat.JPEG);
    private static final CgImageCodec BMP = new CgImageIoCodec(CgImageFormat.BMP);
    private static final CgImageCodec GIF = new CgGifCodec();
    private static final CgImageCodec WEBP = new CgWebpCodec();
    private static final CgImageCodec AVIF = new CgAvifCodec();
    private static final CgImageCodec ICO = new CgIcoCodec();
    private static final CgImageCodec JXL = new CgJxlCodec();

    private CgImageCodecs() {
    }

    /** The file's header, checked against the caps. */
    public static CgImageInfo info(byte[] file, CgDecodeRequest request) throws CgImageException {
        return info(codec(file, request), file, request);
    }

    /**
     * How long each frame shows, without decoding one.
     *
     * <pre>{@code
     * CgImageTimeline times = CgImageTimeline.of(CgImageCodecs.durations(file, request), info.loopCount());
     * }</pre>
     */
    public static int[] durations(byte[] file, CgDecodeRequest request) throws CgImageException {
        CgImageCodec codec = codec(file, request);
        return codec.durations(file, info(codec, file, request), request);
    }

    /** The file's frames, one at a time. */
    public static CgFrameReader open(byte[] file, CgDecodeRequest request) throws CgImageException {
        CgImageCodec codec = codec(file, request);
        return codec.open(file, info(codec, file, request), request);
    }

    /** Every frame, at the size asked for. */
    public static CgDecodedImage decode(byte[] file, CgDecodeRequest request) throws CgImageException {
        CgImageCodec codec = codec(file, request);
        CgImageInfo info = info(codec, file, request);
        int width = request.width() == 0 ? info.width() : request.width();
        int height = request.height() == 0 ? info.height() : request.height();
        long bytes = 4L * width * height;
        long most = request.caps().maxDecodedBytes();
        if (width > request.caps().maxSide() || height > request.caps().maxSide()
                || bytes > most / info.frames()) {
            throw new CgImageException(request.name(), info.format(),
                    info.frames() + " frames of " + width + "x" + height + " are over " + most + " decoded bytes");
        }
        List<ByteBuffer> frames = new ArrayList<>();
        int[] durations = new int[16];
        try (CgFrameReader reader = codec.open(file, info, request)) {
            boolean scaled = (width < info.width() || height < info.height()) && reader.scale(width, height);
            int from = scaled ? width : info.width(), fromHeight = scaled ? height : info.height();
            while (reader.next()) {
                // The header's count is what was checked: a file that holds more is held to the same caps
                if (frames.size() >= request.caps().maxFrames() || (frames.size() + 1) * bytes > most) {
                    throw new CgImageException(request.name(), info.format(), "more frames than its caps allow");
                }
                if (frames.size() == durations.length) durations = grow(durations);
                durations[frames.size()] = reader.durationMs();
                frames.add(copy(reader.pixels(), from, fromHeight, width, height));
            }
            if (frames.isEmpty()) {
                String problem = reader.problem();
                throw new CgImageException(request.name(), info.format(), problem == null ? "no frames" : problem);
            }
            int[] exact = new int[frames.size()];
            System.arraycopy(durations, 0, exact, 0, exact.length);
            return new CgDecodedImage(info, new CgImageFrames(width, height, info.loopCount(), frames, exact),
                    reader.problem());
        }
    }

    private static CgImageCodec codec(byte[] file, CgDecodeRequest request) throws CgImageException {
        if (file.length > request.caps().maxEncodedBytes()) {
            throw new CgImageException(request.name(), null,
                    file.length + " bytes, over " + request.caps().maxEncodedBytes());
        }
        CgImageFormat format = CgImageFormat.sniff(ByteBuffer.wrap(file));
        if (format == null) throw new CgImageException(request.name(), null, "not a picture");
        switch (format) {
            case PNG:
                return PNG;
            case JPEG:
                return JPEG;
            case BMP:
                return BMP;
            case GIF:
                return GIF;
            case WEBP:
                return WEBP;
            case AVIF:
                return AVIF;
            case ICO:
                return ICO;
            case JXL:
                return JXL;
            default:
                throw new CgImageException(request.name(), format, "not read yet");
        }
    }

    private static CgImageInfo info(CgImageCodec codec, byte[] file, CgDecodeRequest request)
            throws CgImageException {
        CgImageInfo info = codec.info(file, request);
        request.caps().check(request.name(), info);
        return info;
    }

    private static ByteBuffer copy(byte[] canvas, int sw, int sh, int width, int height) {
        ByteBuffer source = ByteBuffer.allocateDirect(canvas.length).order(ByteOrder.nativeOrder());
        source.put(canvas).flip();
        if (width == sw && height == sh) return source;
        return CgTextureIO.resize(new CgImageData(source, sw, sh, 4), width, height, false).pixels();
    }

    private static int[] grow(int[] values) {
        int[] more = new int[values.length * 2];
        System.arraycopy(values, 0, more, 0, values.length);
        return more;
    }
}
