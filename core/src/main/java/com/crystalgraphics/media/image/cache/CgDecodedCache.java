package com.crystalgraphics.media.image.cache;

import com.crystalgraphics.media.image.frames.CgImageFrames;
import com.crystalgraphics.platform.io.CgAtomicFile;
import com.crystalgraphics.platform.service.CgCacheDirectory;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Animations already decoded, kept on disk so a pack's or a page's don't decode again next session: keyed by the file's
 * contents and the size decoded at. {@code CgImages} reads and writes it; nothing else need.
 *
 * <pre>{@code
 * CgDecodedCache cache = CgDecodedCache.shared();            // null where caching is off
 * String key = cache.key(file, 64, 64);
 * CgImageFrames frames = cache.load(key);                    // null: decode, then
 * cache.offer(key, decoded, nanosDecodingTook);              // kept only where reading it back is quicker
 * }</pre>
 *
 * <ul>
 *   <li>Any thread but the frame's. A file that will not read back is deleted and answers null.</li>
 *   <li>Under {@code <cache>/images/decoded}, bounded by {@link CgCacheDirectory#prune}.</li>
 * </ul>
 */
public final class CgDecodedCache {

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    /** "CGIF", and the format's version. */
    private static final int MAGIC = 0x43474946, VERSION = 1;
    private static final int HEADER = 24;

    // Reading one back, measured: a file open, then reading and inflating at about this rate
    private static final long OPEN_NANOS = 2_000_000;
    private static final long BYTES_PER_SECOND = 200L << 20;

    private final Path directory;

    public CgDecodedCache(Path directory) {
        this.directory = directory;
    }

    /** The one under the engine's cache directory, or null where it keeps nothing. */
    @Nullable
    public static CgDecodedCache shared() {
        Path images = CgCacheDirectory.of("images");
        return images == null ? null : new CgDecodedCache(images.resolve("decoded"));
    }

    /** {@code file}'s SHA-256, in hex. */
    static String sha256(byte[] file) {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required of every JVM", impossible);
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte b : sha.digest(file)) hex.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
        return hex.toString();
    }

    /** What {@code file} decoded at {@code width x height} is kept under. */
    public String key(byte[] file, int width, int height) {
        StringBuilder key = new StringBuilder(80).append(sha256(file));
        return key.append('-').append(width).append('x').append(height).toString();
    }

    /** What reading {@code bytes} of decoded pixels back costs, about. */
    public static long readBackNanos(long bytes) {
        return OPEN_NANOS + bytes * 1_000_000_000L / BYTES_PER_SECOND;
    }

    @Nullable
    public CgImageFrames load(String key) {
        Path file = directory.resolve(key);
        try {
            CgImageFrames frames = read(Files.readAllBytes(file));
            if (key.endsWith("-" + frames.width() + "x" + frames.height())) {
                CgCacheDirectory.used(file);
                return frames;
            }
            LOG.warn("Decoded picture cache: {} holds another size", file);
        } catch (NoSuchFileException absent) {
            return null;
        } catch (IOException | DataFormatException | IllegalArgumentException broken) {
            LOG.warn("Decoded picture cache: {} will not read back ({})", file, broken.toString());
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // Written over at the next decode
        }
        return null;
    }

    /** Keeps {@code frames} where decoding them took longer than reading them back would. */
    public void offer(String key, CgImageFrames frames, long decodeNanos) {
        long bytes = 4L * frames.width() * frames.height() * frames.count();
        if (decodeNanos <= readBackNanos(bytes)) return;
        try {
            CgAtomicFile.write(directory.resolve(key), write(frames));
        } catch (IOException e) {
            LOG.warn("Decoded picture cache: {} not kept ({})", key, e.toString());
        }
    }

    /** Header, then each frame's duration, deflated length and deflated RGBA. */
    private static byte[] write(CgImageFrames frames) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteBuffer header = ByteBuffer.allocate(HEADER);
        header.putInt(MAGIC).putInt(VERSION).putInt(frames.width()).putInt(frames.height())
                .putInt(frames.loopCount()).putInt(frames.count());
        out.write(header.array(), 0, HEADER);
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        byte[] pixels = new byte[frames.width() * frames.height() * 4];
        byte[] packed = new byte[pixels.length + pixels.length / 1000 + 64];
        for (int i = 0; i < frames.count(); i++) {
            frames.pixels(i).get(pixels);
            deflater.reset();
            deflater.setInput(pixels);
            deflater.finish();
            int length = 0;
            while (!deflater.finished()) {
                if (length == packed.length) packed = Arrays.copyOf(packed, packed.length * 2);
                length += deflater.deflate(packed, length, packed.length - length);
            }
            ByteBuffer frame = ByteBuffer.allocate(8).putInt(frames.durationMs(i)).putInt(length);
            out.write(frame.array(), 0, 8);
            out.write(packed, 0, length);
        }
        deflater.end();
        return out.toByteArray();
    }

    private static CgImageFrames read(byte[] file) throws IOException, DataFormatException {
        ByteBuffer in = ByteBuffer.wrap(file);
        if (file.length < HEADER || in.getInt() != MAGIC || in.getInt() != VERSION) throw new IOException("not one of ours");
        int width = in.getInt(), height = in.getInt(), loops = in.getInt(), count = in.getInt();
        long size = 4L * width * height;
        // Deflate packs 1032 to 1 at most: a header claiming more is lying, and is not allocated for
        if (width <= 0 || width > 1 << 16 || height <= 0 || height > 1 << 16 || count <= 0 || count > file.length / 8
                || size > Integer.MAX_VALUE || size > file.length * 1032L || size * count > file.length * 1032L) {
            throw new IOException(count + " frames of " + width + "x" + height + " in " + file.length + " bytes");
        }
        List<ByteBuffer> frames = new ArrayList<>(count);
        int[] durations = new int[count];
        Inflater inflater = new Inflater();
        try {
            byte[] pixels = new byte[(int) size];
            for (int i = 0; i < count; i++) {
                if (in.remaining() < 8) throw new IOException("cut short");
                durations[i] = in.getInt();
                int length = in.getInt();
                if (length < 0 || length > in.remaining()) throw new IOException("cut short");
                inflater.reset();
                inflater.setInput(file, in.position(), length);
                int filled = 0;
                while (filled < pixels.length) {
                    int n = inflater.inflate(pixels, filled, pixels.length - filled);
                    if (n == 0) break;
                    filled += n;
                }
                if (filled != pixels.length) throw new IOException("frame " + i + " is short");
                in.position(in.position() + length);
                ByteBuffer frame = ByteBuffer.allocateDirect(pixels.length).order(ByteOrder.nativeOrder());
                frame.put(pixels).flip();
                frames.add(frame);
            }
        } finally {
            inflater.end();
        }
        return new CgImageFrames(width, height, loops, frames, durations);
    }
}
