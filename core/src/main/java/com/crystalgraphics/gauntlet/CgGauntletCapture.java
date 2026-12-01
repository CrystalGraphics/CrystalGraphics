package com.crystalgraphics.gauntlet;

import com.crystalgraphics.render.host.CgHostFrame;
import com.crystalgraphics.render.host.CgStageHost;
import com.crystalgraphics.render.view.CgView;
import com.crystalgraphics.platform.rhi.resource.CgTextureView;
import com.crystalgraphics.platform.rhi.CgExternalTarget;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import javax.imageio.ImageIO;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.crystalgraphics.gpu.resource.CgReadback;
import com.crystalgraphics.platform.io.CgAtomicFile;
import com.crystalgraphics.render.stage.CgRenderStage;

/**
 * Photographs the host's frame as the player sees it, into a PNG: Unreal's {@code FScreenshotRequest} for a run. The
 * engine reads the host's own target back at the frame's end, once the host's GUI has drawn too, so every version and
 * device takes it the same way and no host takes a screenshot of its own.
 *
 * <pre>{@code
 * CgGauntletCapture.Shot shot = CgGauntletCapture.request(Path.of("run/title.png"));
 * // ...frames later:
 * if (shot.done()) log(shot.written() ? "photographed" : shot.failure());
 * }</pre>
 *
 * <p>Or part of it into memory, for a test that compares pictures:</p>
 *
 * <pre>{@code
 * CgGauntletCapture.pixels(0, 0, 200, 100, pixels -> {
 *     same = Arrays.equals(last, pixels);
 *     last = pixels;                                      // CgGauntletCapture.png(last, 200, 100) is its file
 * });
 * }</pre>
 *
 * <ul>
 *   <li>A controller calls {@code capture(name)} instead, which names the file in the run's folder.</li>
 *   <li>It is taken at the host's frame end, from the target its stages drew into that frame: whatever drew that
 *       frame, ours or the host's, is in it. A frame no stage fired in takes none; the next one does.</li>
 *   <li>The read lands frames after it is asked for: a hosted Vulkan device refuses a read that waits. The run waits
 *       for every shot before it quits.</li>
 * </ul>
 */
public final class CgGauntletCapture {

    private static final Logger LOGGER = LogManager.getLogger("CgGauntlet");

    /** Where a part of the frame goes: render thread. */
    @FunctionalInterface
    public interface PixelSink {

        /** The pixels, {@code 0xFFRRGGBB}, rows top first; the receiver's to keep. */
        void accept(int[] pixels);

        /** They will never arrive, and why. */
        default void failed(String reason) {
        }
    }

    /** Part of a frame asked for, from its top-left. */
    private record Part(int x, int y, int width, int height, PixelSink sink) {
    }

    /** Shots asked for and not yet read. */
    private static final Queue<Shot> WANTED = new ConcurrentLinkedQueue<>();
    private static final Queue<Part> PARTS = new ConcurrentLinkedQueue<>();
    /** Shots read or waiting on the GPU. */
    private static final AtomicInteger PENDING = new AtomicInteger();
    private static boolean installed;
    /** This frame's picture, as its stages last saw the host: render thread. */
    private static int width, height;
    /** The target the stages noted last: what a shot reads. */
    private static CgExternalTarget target;
    private static boolean seen, gui;

    private CgGauntletCapture() {
    }

    /** One photograph on its way. */
    public static final class Shot {
        private final Path file;
        private volatile boolean done, written;
        private volatile String failure = "";

        Shot(Path file) {
            this.file = file;
        }

        /** Where it is written. */
        public Path file() {
            return file;
        }

        /** Whether it has finished, written or failed. */
        public boolean done() {
            return done;
        }

        /** Whether the PNG is on disk. */
        public boolean written() {
            return written;
        }

        /** Why it was not written; empty when it was. */
        public String failure() {
            return failure;
        }

        void finish(boolean ok, String why) {
            written = ok;
            failure = why;
            done = true;
            PENDING.decrementAndGet();
        }
    }

    /** Asks for the next frame's picture to be written to {@code file}. Any thread. */
    public static Shot request(Path file) {
        install();
        Shot shot = new Shot(file);
        PENDING.incrementAndGet();
        WANTED.add(shot);
        return shot;
    }

    /**
     * Asks for part of the next frame, in pixels from its top-left; one that isn't wholly on it fails. Any thread; its
     * sink hears on the render thread, frames later.
     */
    public static void pixels(int x, int y, int width, int height, PixelSink sink) {
        install();
        PARTS.add(new Part(x, y, width, height, sink));
    }

    /** The last frame's width in pixels; 0 before one was drawn since the first request. Render thread. */
    public static int width() {
        install();
        return width;
    }

    /** The last frame's height in pixels, as {@link #width}. Render thread. */
    public static int height() {
        install();
        return height;
    }

    /** Shots asked for and not finished: the run waits for none before it quits. */
    public static int pending() {
        return PENDING.get();
    }

    private static synchronized void install() {
        if (installed) return;
        installed = true;
        // The stages only note the target; the frame end reads it. A host batches its GUI and draws it after the stage
        // fires, so a read at the stage misses it (1.20.1's title buttons).
        CgRenderStage.OVERLAY.register(Integer.MAX_VALUE, frame -> {
            if (frame.view() == CgView.main()) note(CgStageHost.frame(CgStageHost.WORLD_OPAQUE), false);
        });
        CgRenderStage.HUD.register(Integer.MAX_VALUE, frame -> note(CgStageHost.frame(CgRenderStage.HUD), true));
        CgRenderStage.SCREEN.register(Integer.MAX_VALUE, frame -> note(CgStageHost.frame(CgRenderStage.SCREEN), true));
    }

    private static void note(CgHostFrame host, boolean withGui) {
        target = host.target();
        width = host.width();
        height = host.height();
        gui |= withGui;
        seen = true;
    }

    /** The host's frame end, inside its device section: every shot asked for is read from this frame's picture. */
    static void frameEnd() {
        boolean drawn = seen;
        seen = false;
        boolean withGui = gui;
        gui = false;
        if (!drawn || WANTED.isEmpty() && PARTS.isEmpty()) return;
        int w = width, h = height;
        while (!PARTS.isEmpty()) {
            CgTextureView color = target.color();
            if (color == null) return;
            readPart(PARTS.poll(), color, w, h);
        }
        for (Shot shot; (shot = WANTED.poll()) != null; ) {
            CgTextureView color = target.color();
            if (color == null) return;
            CgReadback.texture(color.texture(), CgReadback.region(color, 0, 0, w, h), writer(shot, w, h, withGui));
        }
    }

    private static void readPart(Part part, CgTextureView color, int w, int h) {
        if (part.x < 0 || part.y < 0 || part.width <= 0 || part.height <= 0 || part.x + part.width > w
                || part.y + part.height > h) {
            part.sink.failed(part + " is not on the " + w + "x" + h + " frame");
            return;
        }
        // The texture's rows are bottom first
        int bottom = h - part.y - part.height;
        CgReadback.texture(color.texture(), CgReadback.region(color, part.x, bottom, part.width, part.height),
                new CgReadback.Sink() {
                    @Override
                    public void accept(ByteBuffer data) {
                        part.sink.accept(argb(data, part.width, part.height));
                    }

                    @Override
                    public void failed(String reason) {
                        part.sink.failed(reason);
                    }
                });
    }

    private static CgReadback.Sink writer(Shot shot, int w, int h, boolean gui) {
        return new CgReadback.Sink() {
            @Override
            public void accept(ByteBuffer pixels) {
                try {
                    CgAtomicFile.write(shot.file, png(argb(pixels, w, h), w, h));
                    LOGGER.info("gauntlet wrote {}x{} capture to {} ({})", w, h, shot.file.toAbsolutePath(),
                            gui ? "with the GUI" : "the world, the GUI hidden");
                    shot.finish(true, "");
                } catch (IOException | RuntimeException e) {
                    LOGGER.warn("gauntlet could not write {}", shot.file, e);
                    shot.finish(false, e.toString());
                }
            }

            @Override
            public void failed(String reason) {
                LOGGER.warn("gauntlet capture {} was never read: {}", shot.file, reason);
                shot.finish(false, reason);
            }
        };
    }

    /** Rows bottom first, RGBA, as {@code 0xFFRRGGBB}, rows top first. */
    private static int[] argb(ByteBuffer pixels, int w, int h) {
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int at = ((h - 1 - y) * w + x) * 4;
                out[y * w + x] = 0xFF000000 | (pixels.get(at) & 0xFF) << 16 | (pixels.get(at + 1) & 0xFF) << 8
                        | (pixels.get(at + 2) & 0xFF);
            }
        }
        return out;
    }

    /** A PNG of {@code pixels}, rows top first, their alpha ignored. Any thread. */
    public static byte[] png(int[] pixels, int w, int h) throws IOException {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, w, h, pixels, 0, w);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
