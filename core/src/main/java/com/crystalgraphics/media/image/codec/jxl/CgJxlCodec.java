package com.crystalgraphics.media.image.codec.jxl;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgDecodeThreads;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.media.image.codec.CgImageCaps;
import com.crystalgraphics.media.image.codec.CgImageCodec;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageFormat;
import com.crystalgraphics.media.image.codec.CgImageInfo;
import com.crystalgraphics.media.jxl.JxlDecoder;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * JPEG XL: still or animated, with alpha, decoded to 8 bits. Read by libjxl, from the {@code media} natives; a
 * platform without them refuses the picture and says so.
 *
 * <p>Use it through {@link com.crystalgraphics.media.image.codec.CgImageCodecs}.</p>
 *
 * <ul>
 *   <li>Delays of 10 ms or less play as 100 ms, as in the other formats.</li>
 *   <li>A native decode cannot be stopped: a cancel or an overdue frame is seen when it returns.</li>
 * </ul>
 */
public final class CgJxlCodec implements CgImageCodec {

    /** What libjxl may hold for each pixel of a picture, over a floor: its planes are floats, and it keeps frames. */
    private static final long BYTES_A_PIXEL = 128, MEMORY_FLOOR = 64L << 20;

    @Override
    public CgImageFormat format() {
        return CgImageFormat.JXL;
    }

    @Override
    public CgImageInfo info(byte[] file, CgDecodeRequest request) throws CgImageException {
        try (JxlDecoder jxl = decoder(file, request, 1)) {
            return new CgImageInfo(CgImageFormat.JXL, jxl.width(), jxl.height(), jxl.frames(), jxl.loopCount());
        }
    }

    @Override
    public int[] durations(byte[] file, CgImageInfo info, CgDecodeRequest request) throws CgImageException {
        int[] out = new int[info.frames()];
        try (JxlDecoder jxl = decoder(file, request, 1)) {
            for (int i = 0; i < out.length && i < jxl.frames(); i++) out[i] = played(jxl, i);
        }
        return out;
    }

    @Override
    public CgFrameReader open(byte[] file, CgImageInfo info, CgDecodeRequest request) throws CgImageException {
        int threads = CgDecodeThreads.take();
        boolean opened = false;
        try {
            Reader reader = new Reader(decoder(file, request, threads), threads, info, request);
            opened = true;
            return reader;
        } finally {
            if (!opened) CgDecodeThreads.give(threads);
        }
    }

    private static JxlDecoder decoder(byte[] file, CgDecodeRequest request, int threads) throws CgImageException {
        CgImageCaps caps = request.caps();
        // 2^28 pixels is libavif's limit too, and keeps a frame's bytes inside one buffer
        int maxPixels = (int) Math.max(1, Math.min(caps.maxDecodedBytes() / 4, 1 << 28));
        try {
            return JxlDecoder.open(file, threads, maxPixels, caps.maxFrames(),
                    MEMORY_FLOOR + Math.min(maxPixels, 1 << 26) * BYTES_A_PIXEL);
        } catch (IOException e) {
            throw failure(request, e.getMessage());
        } catch (UnsatisfiedLinkError e) {
            throw failure(request, "no JPEG XL decoder here: " + e.getMessage());
        }
    }

    private static int played(JxlDecoder jxl, int frame) {
        if (jxl.frames() == 1) return 0;
        int ms = jxl.durationMs(frame);
        return ms <= 10 ? 100 : ms;
    }

    private static CgImageException failure(CgDecodeRequest request, String reason) {
        return new CgImageException(request.name(), CgImageFormat.JXL, reason);
    }

    private static final class Reader implements CgFrameReader {

        private final JxlDecoder jxl;
        private final int threads;
        private final CgImageInfo info;
        private final CgDecodeRequest request;
        private ByteBuffer decoded;
        private byte[] canvas;
        private int next;
        private int duration;
        private boolean closed;
        @Nullable
        private String problem;

        Reader(JxlDecoder jxl, int threads, CgImageInfo info, CgDecodeRequest request) {
            this.jxl = jxl;
            this.threads = threads;
            this.info = info;
            this.request = request;
        }

        @Override
        public CgImageInfo info() {
            return info;
        }

        @Override
        public boolean next() throws CgImageException {
            if (problem != null || next >= jxl.frames()) return false;
            long deadline = request.deadline();
            request.checkpoint(CgImageFormat.JXL, deadline);
            if (canvas == null) {
                decoded = ByteBuffer.allocateDirect(jxl.width() * jxl.height() * 4);
                canvas = new byte[decoded.capacity()];
            }
            try {
                duration = played(jxl, next);
                jxl.decode(next, decoded);
            } catch (IOException e) {
                problem = e.getMessage();
                return false;
            }
            decoded.clear();
            decoded.get(canvas);
            next++;
            request.checkpoint(CgImageFormat.JXL, deadline);
            return true;
        }

        @Override
        public int seek(int frame) {
            // The decoder skips to it, and rewinds by itself to go back
            next = frame;
            return next;
        }

        @Override
        public byte[] pixels() {
            return canvas;
        }

        @Override
        public int durationMs() {
            return duration;
        }

        @Nullable
        @Override
        public String problem() {
            return problem;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            CgDecodeThreads.give(threads);
            jxl.close();
        }
    }
}
