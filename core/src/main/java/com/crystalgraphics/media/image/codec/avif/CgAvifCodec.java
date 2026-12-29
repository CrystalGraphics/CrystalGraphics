package com.crystalgraphics.media.image.codec.avif;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.media.image.codec.CgImageCaps;
import com.crystalgraphics.media.image.codec.CgImageCodec;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageFormat;
import com.crystalgraphics.media.image.codec.CgImageInfo;
import com.crystalgraphics.media.avif.AvifDecoder;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * AVIF: still or animated, with alpha and grids, 8 to 12 bits, decoded to 8. Read by libavif and dav1d, from the
 * {@code media} natives; a platform without them refuses the picture and says so.
 *
 * <p>Use it through {@link com.crystalgraphics.media.image.codec.CgImageCodecs}.</p>
 *
 * <ul>
 *   <li>Delays of 10 ms or less play as 100 ms, as in browsers.</li>
 *   <li>Rotation and mirroring stored in the file are not applied.</li>
 *   <li>A native decode cannot be stopped: a cancel or an overdue frame is seen when it returns.</li>
 * </ul>
 */
public final class CgAvifCodec implements CgImageCodec {

    private static final int CORES = Runtime.getRuntime().availableProcessors();
    // The most one picture takes
    private static final int THREADS = Math.max(1, Math.min(4, CORES / 2));
    // What open readers hold between them: a page of animations shares the machine, one thread each past that
    private static final AtomicInteger HELD = new AtomicInteger();

    @Override
    public CgImageFormat format() {
        return CgImageFormat.AVIF;
    }

    @Override
    public CgImageInfo info(byte[] file, CgDecodeRequest request) throws CgImageException {
        try (AvifDecoder avif = decoder(file, request)) {
            return new CgImageInfo(CgImageFormat.AVIF, avif.width(), avif.height(), avif.frames(), avif.loopCount());
        }
    }

    @Override
    public int[] durations(byte[] file, CgImageInfo info, CgDecodeRequest request) throws CgImageException {
        int[] out = new int[info.frames()];
        try (AvifDecoder avif = decoder(file, request)) {
            for (int i = 0; i < out.length && i < avif.frames(); i++) out[i] = played(avif, i);
        } catch (IOException e) {
            throw failure(request, e.getMessage());
        }
        return out;
    }

    @Override
    public CgFrameReader open(byte[] file, CgImageInfo info, CgDecodeRequest request) throws CgImageException {
        int threads = Math.max(1, Math.min(THREADS, CORES - HELD.get()));
        AvifDecoder avif = decoder(file, request, threads);
        HELD.addAndGet(threads);
        return new Reader(avif, threads, info, request);
    }

    /** For the header and timings: nothing is decoded, so no threads. */
    private static AvifDecoder decoder(byte[] file, CgDecodeRequest request) throws CgImageException {
        return decoder(file, request, 1);
    }

    private static AvifDecoder decoder(byte[] file, CgDecodeRequest request, int threads) throws CgImageException {
        CgImageCaps caps = request.caps();
        int maxPixels = (int) Math.max(1, Math.min(caps.maxDecodedBytes() / 4, Integer.MAX_VALUE));
        try {
            return AvifDecoder.open(file, threads, maxPixels, caps.maxFrames());
        } catch (IOException e) {
            throw failure(request, e.getMessage());
        } catch (UnsatisfiedLinkError e) {
            throw failure(request, "no AVIF decoder here: " + e.getMessage());
        }
    }

    private static int played(AvifDecoder avif, int frame) throws IOException {
        if (avif.frames() == 1) return 0;
        int ms = avif.durationMs(frame);
        return ms <= 10 ? 100 : ms;
    }

    private static CgImageException failure(CgDecodeRequest request, String reason) {
        return new CgImageException(request.name(), CgImageFormat.AVIF, reason);
    }

    private static final class Reader implements CgFrameReader {

        private final AvifDecoder avif;
        private final int threads;
        private boolean closed;
        private final CgImageInfo info;
        private final CgDecodeRequest request;
        private ByteBuffer decoded;
        private byte[] canvas;
        private int next;
        private int duration;
        private String problem;
        /** What {@link #pixels} are: the file's, or a smaller {@link #scale}. */
        private int width, height;

        Reader(AvifDecoder avif, int threads, CgImageInfo info, CgDecodeRequest request) {
            this.avif = avif;
            this.threads = threads;
            this.info = info;
            this.request = request;
            width = info.width();
            height = info.height();
        }

        @Override
        public boolean scale(int width, int height) {
            // libyuv filters alpha apart from colour, which fringes a soft edge
            if (avif.hasAlpha() || width > info.width() || height > info.height()) return false;
            this.width = width;
            this.height = height;
            canvas = null;
            return true;
        }

        @Override
        public CgImageInfo info() {
            return info;
        }

        @Override
        public boolean next() throws CgImageException {
            if (problem != null || next >= avif.frames()) return false;
            long deadline = request.deadline();
            request.checkpoint(CgImageFormat.AVIF, deadline);
            if (canvas == null) {
                decoded = ByteBuffer.allocateDirect(width * height * 4);
                canvas = new byte[decoded.capacity()];
            }
            try {
                duration = played(avif, next);
                avif.decode(next, decoded, width, height);
            } catch (IOException e) {
                problem = e.getMessage();
                return false;
            }
            decoded.clear();
            decoded.get(canvas);
            next++;
            request.checkpoint(CgImageFormat.AVIF, deadline);
            return true;
        }

        @Override
        public int seek(int frame) {
            int keyframe = avif.keyframeAt(frame);
            // Between the keyframe and the frame, carrying on is shorter than going back to it
            if (next < keyframe || next > frame) next = keyframe;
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
            HELD.addAndGet(-threads);
            avif.close();
        }
    }
}
