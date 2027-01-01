package com.crystalgraphics.media.video;

import com.crystalgraphics.gpu.CgUploadLease;
import com.crystalgraphics.gpu.CgUploads;
import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A decoded picture as its planes, one after another with tight rows, top first. Pooled: a decoder fills it again
 * and again, and nothing is allocated once it is big enough.
 *
 * <pre>{@code
 * // a decoder filling one
 * frame.describe(time, duration, 1920, 1080, 8);
 * frame.colour(1, false, 1, 1, 1);
 * frame.plane(0, 1920, 1080, 1920 * 1080);
 * frame.plane(1, 960, 540, 960 * 540);
 * frame.plane(2, 960, 540, 960 * 540);
 * native.copy(frame.pixels(frame.bytes()));
 * }</pre>
 *
 * <ul>
 *   <li>Times are microseconds.</li>
 *   <li>Above 8 bits a sample is two bytes in the low bits, or the high bits where {@link #semiPlanar()}.</li>
 *   <li>Colour values are ISO/IEC 23091's, 2 where the file does not say.</li>
 * </ul>
 */
public final class CgVideoFrame {

    public static final int PLANES = 4;

    private static final AtomicLong SERIALS = new AtomicLong();

    private long serial, time, duration;
    private int width, height, planes, bitDepth, matrix, primaries, transfer, chromaLocation;
    private boolean semiPlanar, fullRange, interlaced;
    private int rotation;
    private double pixelAspect = 1;
    private final int[] planeWidth = new int[PLANES], planeHeight = new int[PLANES], planeBytes = new int[PLANES];
    private ByteBuffer pixels = ByteBuffer.allocateDirect(0);
    private final CgUploadLease[] staged = new CgUploadLease[PLANES];

    private final CgVideoOverlay overlay = new CgVideoOverlay();

    /** Kept across pictures for its decoder to fill again; {@code onGpu} says this picture is in it. */
    @Nullable
    private CgVideoSurface surface;
    private boolean onGpu;

    /** What is drawn over it. Not cleared by {@link #describe}: whoever draws it says what it holds. */
    public CgVideoOverlay overlay() {
        return overlay;
    }

    /** Starts it again with no planes. */
    public void describe(long time, long duration, int width, int height, int bitDepth) {
        unstage();
        serial = SERIALS.incrementAndGet();
        this.time = time;
        this.duration = duration;
        this.width = width;
        this.height = height;
        this.bitDepth = bitDepth;
        planes = 0;
        semiPlanar = false;
        onGpu = false;
        shape(0, 1, false);
        colour(2, false, 2, 2, 0);
    }

    public void colour(int matrix, boolean fullRange, int primaries, int transfer, int chromaLocation) {
        this.matrix = matrix;
        this.fullRange = fullRange;
        this.primaries = primaries;
        this.transfer = transfer;
        this.chromaLocation = chromaLocation;
    }

    /**
     * How the stored picture is shown: turned clockwise by {@code rotation} degrees (0, 90, 180 or 270), each pixel
     * {@code pixelAspect} times as wide as it is tall, and whether it is two fields woven together. After
     * {@link #describe}.
     */
    public void shape(int rotation, double pixelAspect, boolean interlaced) {
        this.rotation = rotation;
        this.pixelAspect = pixelAspect > 0 ? pixelAspect : 1;
        this.interlaced = interlaced;
    }

    public int rotation() {
        return rotation;
    }

    public boolean interlaced() {
        return interlaced;
    }

    /** As wide as it is shown: {@link #width} with the pixels' shape and the turn applied. */
    public int displayWidth() {
        return displayWidth(width, height, rotation, pixelAspect);
    }

    public int displayHeight() {
        return displayHeight(width, height, rotation, pixelAspect);
    }

    public static int displayWidth(int width, int height, int rotation, double pixelAspect) {
        return rotation % 180 == 0 ? (int) Math.round(width * pixelAspect) : height;
    }

    public static int displayHeight(int width, int height, int rotation, double pixelAspect) {
        return rotation % 180 == 0 ? height : (int) Math.round(width * pixelAspect);
    }

    /** The planes in order; a semi-planar frame's second holds U and V in turn. */
    public void plane(int plane, int width, int height, int bytes) {
        planeWidth[plane] = width;
        planeHeight[plane] = height;
        planeBytes[plane] = bytes;
        planes = plane + 1;
    }

    public void semiPlanar(boolean interleaved) {
        semiPlanar = interleaved;
    }

    /** The picture is in {@code surface}, not in {@link #pixels()}. After the planes are said. */
    public void surface(CgVideoSurface surface) {
        this.surface = surface;
        onGpu = true;
    }

    /** Where this picture is on the card, or null where its planes are in {@link #pixels()}. */
    @Nullable
    public CgVideoSurface surface() {
        return onGpu ? surface : null;
    }

    /** The surface it last held, for a decoder to fill again. */
    @Nullable
    public CgVideoSurface kept() {
        return surface;
    }

    /** The buffer the planes go in, at least {@code bytes} long, position 0. */
    public ByteBuffer pixels(int bytes) {
        if (pixels.capacity() < bytes) pixels = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        pixels.clear();
        return pixels;
    }

    /** A frame of its own holding the same picture. */
    public CgVideoFrame copy() {
        CgVideoFrame copy = new CgVideoFrame();
        copy.describe(time, duration, width, height, bitDepth);
        copy.colour(matrix, fullRange, primaries, transfer, chromaLocation);
        copy.semiPlanar = semiPlanar;
        copy.shape(rotation, pixelAspect, interlaced);
        for (int i = 0; i < planes; i++) copy.plane(i, planeWidth[i], planeHeight[i], planeBytes[i]);
        ByteBuffer to = copy.pixels(bytes());
        if (onGpu) {
            surface.read(to);
        } else {
            pixels.limit(bytes()).position(0);
            to.put(pixels).flip();
            pixels.clear();
        }
        return copy;
    }

    /** Gives its buffer and surface back until it is filled again. */
    public void discard() {
        unstage();
        if (surface != null) surface.release();
        surface = null;
        onGpu = false;
        if (pixels.capacity() > 0) pixels = ByteBuffer.allocateDirect(0);
    }

    public ByteBuffer pixels() {
        return pixels;
    }

    /**
     * Copies the filled planes into upload leases, on the thread that filled them, so whoever draws only hands them on.
     * Each is taken once by {@link #takeStaged}; what is not taken goes back at the next {@link #describe}.
     */
    public void stage() {
        for (int i = 0; !onGpu && i < planes; i++) {
            int from = planeOffset(i);
            pixels.limit(from + planeBytes[i]).position(from);
            staged[i] = CgUploads.copyOf(pixels, false);
        }
        pixels.clear();
    }

    /** The lease {@link #stage} made of a plane, the caller's to write or release; null if there is none. */
    @Nullable
    public CgUploadLease takeStaged(int plane) {
        CgUploadLease lease = staged[plane];
        staged[plane] = null;
        return lease;
    }

    public void unstage() {
        for (int i = 0; i < PLANES; i++) {
            if (staged[i] != null) staged[i].release();
            staged[i] = null;
        }
    }

    /** Different for every picture it has held. */
    public long serial() {
        return serial;
    }

    public long time() {
        return time;
    }

    public long duration() {
        return duration;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int bitDepth() {
        return bitDepth;
    }

    public int planes() {
        return planes;
    }

    public int planeWidth(int plane) {
        return planeWidth[plane];
    }

    public int planeHeight(int plane) {
        return planeHeight[plane];
    }

    /** Where a plane starts in {@link #pixels()}. */
    public int planeOffset(int plane) {
        int at = 0;
        for (int i = 0; i < plane; i++) at += planeBytes[i];
        return at;
    }

    public int planeBytes(int plane) {
        return planeBytes[plane];
    }

    /** Every plane's bytes. */
    public int bytes() {
        return planeOffset(planes);
    }

    public boolean semiPlanar() {
        return semiPlanar;
    }

    public boolean fullRange() {
        return fullRange;
    }

    public int matrix() {
        return matrix;
    }

    public int primaries() {
        return primaries;
    }

    public int transfer() {
        return transfer;
    }

    public int chromaLocation() {
        return chromaLocation;
    }
}
