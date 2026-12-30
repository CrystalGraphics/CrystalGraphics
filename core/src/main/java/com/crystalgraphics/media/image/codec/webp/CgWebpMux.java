package com.crystalgraphics.media.image.codec.webp;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageFormat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

/**
 * Builds a lossless animated WebP from whole frames. Each is stored as the rectangle that changed since the one before,
 * blended over it or replacing it, whichever is smaller (libwebp's {@code anim_encode} choice); a frame that changes
 * nothing lengthens the one before.
 *
 * <pre>{@code
 * CgWebpMux mux = new CgWebpMux(128, 128);
 * mux.add(first, 40);                  // a whole canvas, RGBA8 with straight alpha, and its delay in ms
 * mux.add(second, 40);
 * byte[] file = mux.finish(0);         // total plays, 0 forever
 * }</pre>
 *
 * <p>Any picture this engine reads, converted: a GIF becomes a smaller WebP that plays the same.</p>
 *
 * <pre>{@code
 * byte[] webp = CgWebpMux.convert(gif, CgDecodeRequest.of("party.gif"));
 * }</pre>
 *
 * <ul>
 *   <li>Delays are kept as given: a GIF's are the ones browsers play (10 ms or less as 100).</li>
 *   <li>One frame gives a still WebP.</li>
 *   <li>One instance builds one file; not on the game's thread.</li>
 * </ul>
 */
public final class CgWebpMux {

    private static final int MAX_DURATION = 0xFFFFFF;

    /** One frame as it will be written; its duration still grows while the canvas stays the same. */
    private static final class Frame {
        int x, y, width, height;
        int duration;
        boolean blend;
        byte[] data;
    }

    private final int width, height;
    private final List<Frame> frames = new ArrayList<>();
    private byte[] previous;
    private boolean alpha;
    private boolean finished;

    public CgWebpMux(int width, int height) {
        if (width < 1 || height < 1 || width > CgWebpEncoder.MAX_SIDE || height > CgWebpEncoder.MAX_SIDE) {
            throw new IllegalArgumentException("a WebP of " + width + "x" + height);
        }
        this.width = width;
        this.height = height;
    }

    /**
     * Adds the canvas as it looks for the next {@code durationMs}. {@code canvas} is copied; a duration past
     * 16777215 ms is held at that.
     */
    public CgWebpMux add(byte[] canvas, int durationMs) {
        if (finished) throw new IllegalStateException("already finished");
        CgWebpEncoder.check(canvas, width, height);
        if (durationMs < 0) throw new IllegalArgumentException("a delay of " + durationMs);
        durationMs = Math.min(durationMs, MAX_DURATION);
        byte[] now = new byte[width * height * 4];
        for (int i = 0; i < now.length; i += 4) {
            if (canvas[i + 3] != 0) System.arraycopy(canvas, i, now, i, 4);
            if (canvas[i + 3] != -1) alpha = true;
        }
        Frame frame = new Frame();
        if (previous == null) {
            frame.width = width;
            frame.height = height;
            frame.data = CgVp8lEncoder.encode(CgWebpEncoder.argb(now, width, 0, 0, width, height), width, height);
        } else if (!changed(now, frame)) {
            Frame last = frames.get(frames.size() - 1);
            if ((long) last.duration + durationMs <= MAX_DURATION) {
                last.duration += durationMs;
                return this;
            }
            frame.width = frame.height = 1;
            frame.data = CgVp8lEncoder.encode(CgWebpEncoder.argb(now, width, 0, 0, 1, 1), 1, 1);
        } else {
            encode(now, frame);
        }
        frame.duration = durationMs;
        frames.add(frame);
        previous = now;
        return this;
    }

    /** The rectangle holding every changed pixel, its corner on even coordinates as the container stores them. */
    private boolean changed(byte[] now, Frame frame) {
        int left = width, top = height, right = -1, bottom = -1;
        for (int y = 0, i = 0; y < height; y++) {
            for (int x = 0; x < width; x++, i += 4) {
                if (same(now, i)) continue;
                if (x < left) left = x;
                if (x > right) right = x;
                if (y < top) top = y;
                bottom = y;
            }
        }
        if (right < 0) return false;
        frame.x = left & ~1;
        frame.y = top & ~1;
        frame.width = right + 1 - frame.x;
        frame.height = bottom + 1 - frame.y;
        return true;
    }

    private boolean same(byte[] now, int i) {
        return now[i] == previous[i] && now[i + 1] == previous[i + 1] && now[i + 2] == previous[i + 2]
                && now[i + 3] == previous[i + 3];
    }

    private void encode(byte[] now, Frame frame) {
        int[] replace = CgWebpEncoder.argb(now, width, frame.x, frame.y, frame.width, frame.height);
        frame.data = CgVp8lEncoder.encode(replace, frame.width, frame.height);
        // Blending can leave the unchanged pixels transparent, when no changed one needs what is under it removed
        int[] blend = replace.clone();
        boolean any = false;
        for (int row = 0, k = 0; row < frame.height; row++) {
            int i = ((frame.y + row) * width + frame.x) * 4;
            for (int column = 0; column < frame.width; column++, k++, i += 4) {
                if (same(now, i)) {
                    blend[k] = 0;
                    any = true;
                } else if (now[i + 3] != -1) {
                    return;
                }
            }
        }
        if (!any) return;
        byte[] data = CgVp8lEncoder.encode(blend, frame.width, frame.height);
        if (data.length < frame.data.length) {
            frame.data = data;
            frame.blend = true;
            alpha = true;
        }
    }

    /** The file. {@code plays} is the total number of times it runs, 0 forever. */
    public byte[] finish(int plays) {
        if (finished) throw new IllegalStateException("already finished");
        if (frames.isEmpty()) throw new IllegalStateException("no frames");
        if (plays < 0 || plays > 0xFFFF) plays = 0;
        finished = true;
        if (frames.size() == 1) return riff(chunk("VP8L", frames.get(0).data));

        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] extended = new byte[10];
        extended[0] = (byte) (0x02 | (alpha ? 0x10 : 0));
        three(extended, 4, width - 1);
        three(extended, 7, height - 1);
        append(body, chunk("VP8X", extended));
        byte[] animation = new byte[6];  // a transparent background, then the loop count
        animation[4] = (byte) plays;
        animation[5] = (byte) (plays >> 8);
        append(body, chunk("ANIM", animation));
        for (Frame frame : frames) {
            byte[] image = chunk("VP8L", frame.data);
            byte[] payload = new byte[16 + image.length];
            three(payload, 0, frame.x / 2);
            three(payload, 3, frame.y / 2);
            three(payload, 6, frame.width - 1);
            three(payload, 9, frame.height - 1);
            three(payload, 12, frame.duration);
            payload[15] = (byte) (frame.blend ? 0 : 0x02);  // never disposed
            System.arraycopy(image, 0, payload, 16, image.length);
            append(body, chunk("ANMF", payload));
        }
        return riff(body.toByteArray());
    }

    /**
     * Any picture this engine reads, as a lossless WebP that looks and plays the same. A cut file gives the frames
     * that arrived.
     *
     * @throws CgImageException where it cannot be read within the request's caps
     */
    public static byte[] convert(byte[] file, CgDecodeRequest request) throws CgImageException {
        try (CgFrameReader reader = CgImageCodecs.open(file, request)) {
            int width = reader.info().width(), height = reader.info().height();
            if (width > CgWebpEncoder.MAX_SIDE || height > CgWebpEncoder.MAX_SIDE) {
                throw new CgImageException(request.name(), CgImageFormat.WEBP, width + "x" + height + " is too large");
            }
            CgWebpMux mux = new CgWebpMux(width, height);
            int count = 0;
            while (reader.next()) {
                if (++count > request.caps().maxFrames()) {
                    throw new CgImageException(request.name(), reader.info().format(), "more frames than its caps allow");
                }
                mux.add(reader.pixels(), reader.durationMs());
                // The reader times its own decoding; encoding stops only when cancelled
                if (request.cancelled().getAsBoolean()) throw new CancellationException(request.name());
            }
            if (count == 0) {
                String problem = reader.problem();
                throw new CgImageException(request.name(), reader.info().format(),
                        problem == null ? "no frames" : problem);
            }
            return mux.finish(reader.info().loopCount());
        }
    }

    static byte[] riff(byte[] chunks) {
        byte[] file = new byte[12 + chunks.length];
        fourcc(file, 0, "RIFF");
        four(file, 4, 4 + chunks.length);
        fourcc(file, 8, "WEBP");
        System.arraycopy(chunks, 0, file, 12, chunks.length);
        return file;
    }

    /** A chunk, padded to an even length. */
    static byte[] chunk(String name, byte[] data) {
        byte[] chunk = new byte[8 + data.length + (data.length & 1)];
        fourcc(chunk, 0, name);
        four(chunk, 4, data.length);
        System.arraycopy(data, 0, chunk, 8, data.length);
        return chunk;
    }

    private static void append(ByteArrayOutputStream to, byte[] bytes) {
        to.write(bytes, 0, bytes.length);
    }

    private static void fourcc(byte[] to, int at, String name) {
        byte[] bytes = name.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes, 0, to, at, 4);
    }

    private static void three(byte[] to, int at, int value) {
        to[at] = (byte) value;
        to[at + 1] = (byte) (value >> 8);
        to[at + 2] = (byte) (value >> 16);
    }

    private static void four(byte[] to, int at, int value) {
        three(to, at, value);
        to[at + 3] = (byte) (value >>> 24);
    }
}
