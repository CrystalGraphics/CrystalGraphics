package com.crystalgraphics.render.ui.effect;

import com.crystalgraphics.api.canvas.CgPictureField;
import com.crystalgraphics.api.font.CgGlyphPlacement;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.api.texture.CgTextures;
import com.crystalgraphics.compute.CgCompute;
import com.crystalgraphics.compute.CgKernel;
import com.crystalgraphics.gpu.resource.CgTextureManager;
import com.crystalgraphics.media.image.gpu.CgImageTexture;
import com.crystalgraphics.gpu.resource.CgReadback;
import com.crystalgraphics.gpu.resource.CgTexture2D;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.render.CgRenderer;
import com.crystalgraphics.render.graph.CgBufferDesc;
import com.crystalgraphics.render.graph.CgBufferUsage;
import com.crystalgraphics.render.graph.CgComputePass;
import com.crystalgraphics.render.graph.CgGraphBuffer;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgRecording;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

/**
 * Every picture's silhouette, built on the GPU from the texture it is drawn from: a file's, an item's icon, a picture
 * Minecraft draws, an icon the canvas drew. Jump flooding ({@code shaders/ui/picture_field.compute}) stored straight
 * into a page of the field atlas; {@link CgAlphaDistanceField} is the same field on the CPU, the reference it is
 * checked against.
 *
 * <pre>{@code
 * CgAlphaDistanceField.Size size = CgAlphaDistanceField.Size.of(w, h, 96, 48f);   // its long side 96 texels
 * CgComputePass run = recording.compute("fields");
 * CgPictureFieldKernels.record(run, CgPictureFieldKernels.Source.of(texture, 0, 0, 1, 1, w, h), size, 48f,
 *         atlasPage, layer, placement.atlasLeft(), placement.atlasTop());
 * run.end();
 * }</pre>
 *
 * <ul>
 *   <li>The kernels compile once: {@link #precache} at load, {@link #ready} before the first build.</li>
 *   <li>{@code target} is a 2D texture, or one layer of an array (an atlas's page): rgba8, written only where the field
 *       lands.</li>
 *   <li>Where two seeds are equally near, the flood may pick the other one; the field differs from the CPU's by at most a
 *       texel there ({@link #check}).</li>
 * </ul>
 */
public final class CgPictureFieldKernels {

    private static final String FILE = "crystalgraphics:shaders/ui/picture_field.compute";
    private static final String SHADOW_FILE = "crystalgraphics:shaders/ui/picture_shadow.compute";
    private static final String[] SHADOW_KERNELS = {"Mask", "BlurX", "BlurY", "Store"};

    private CgPictureFieldKernels() {
    }

    /**
     * Where a picture is in its texture: the texture, the picture over white where it is a matted pair, its first pixel
     * (its top-left as shown) and the step to the next column and row, each 1 or -1, its size in pixels, and whether it
     * is sampled bilinearly, as a smooth picture draws, or by its nearest pixel, as pixel art does.
     *
     * <pre>{@code
     * Source.of(page, 32, 63, 1, -1, 16, 16);             // a 16x16 cell of a bottom-up page, its top row at row 63
     * Source.of(sheet, 0, 0, 1, 1, 16, 16).nearest();     // pixel art: its field keeps the pixels' square steps
     * }</pre>
     */
    public record Source(CgTexture texture, @Nullable CgTexture white, int x, int y, int stepX, int stepY, int width,
                         int height, boolean smooth, int layer) {

        public Source {
            if (Math.abs(stepX) != 1 || Math.abs(stepY) != 1) {
                throw new IllegalArgumentException("a picture's steps are 1 or -1, not " + stepX + ", " + stepY);
            }
            if (width <= 0 || height <= 0) throw new IllegalArgumentException("a " + width + "x" + height + " picture");
        }

        public static Source of(CgTexture texture, int x, int y, int stepX, int stepY, int width, int height) {
            return new Source(texture, null, x, y, stepX, stepY, width, height, true, -1);
        }

        /**
         * The region a picture shows of a {@code tw} by {@code th} texture, from its corners as shown: {@code (u0, v0)}
         * its top left, {@code (u1, v1)} its bottom right, v counted from the texture's row 0. Null for an empty region.
         *
         * <pre>{@code
         * Source.region(page, 256, 256, 0f, 1f, 1f, 0f);   // a bottom-up page whole: its top row is row 255
         * }</pre>
         */
        @Nullable
        public static Source region(CgTexture texture, int tw, int th, float u0, float v0, float u1, float v1) {
            int w = Math.round(Math.abs(u1 - u0) * tw), h = Math.round(Math.abs(v1 - v0) * th);
            if (w <= 0 || h <= 0) return null;
            int sx = u1 >= u0 ? 1 : -1, sy = v1 >= v0 ? 1 : -1;
            // A corner's coordinate is an edge: the first pixel is after it going forward, before it going back
            int x = Math.round(u0 * tw) - (sx < 0 ? 1 : 0), y = Math.round(v0 * th) - (sy < 0 ? 1 : 0);
            return of(texture, x, y, sx, sy, w, h);
        }

        /** The same region of a pair drawn over black ({@link #texture}) and over white: alpha from the difference. */
        public Source matted(CgTexture overWhite) {
            return new Source(texture, overWhite, x, y, stepX, stepY, width, height, smooth, layer);
        }

        /** The same region sampled by its nearest pixel: what a picture drawn with a nearest sampler shows. */
        public Source nearest() {
            return new Source(texture, white, x, y, stepX, stepY, width, height, false, layer);
        }

        /** The same region of one layer of a 2D array: an animated picture's frame. */
        public Source layer(int layer) {
            return new Source(texture, white, x, y, stepX, stepY, width, height, smooth, layer);
        }
    }

    /** Starts every kernel's program: a collector's {@code kernels(...)}. */
    public static void precache() {
        kernel("Cover").precache();
        kernel("Flood").precache();
        kernel("Resolve").precache();
        for (String k : SHADOW_KERNELS) shadowKernel(k).precache();
    }

    /** Whether every kernel is built, so a build records now rather than compiling at its dispatch. */
    public static boolean ready() {
        if (!kernel("Cover").isReady() || !kernel("Flood").isReady() || !kernel("Resolve").isReady()) return false;
        for (String k : SHADOW_KERNELS) if (!shadowKernel(k).isReady()) return false;
        return true;
    }

    /**
     * Records {@code source}'s field into {@code run}: its coverage, the floods, then the field stored into
     * {@code target}'s {@code layer} (-1 for a 2D texture) with its top-left texel at {@code (x, y)}, rows from row 0.
     */
    public static void record(CgComputePass run, Source source, CgAlphaDistanceField.Size size, float range,
                              CgGraphTexture target, int layer, int x, int y) {
        int n = size.width() * size.height();
        CgGraphBuffer cover = CgGraphBuffer.transientBuffer("pictureField.cover",
                CgBufferDesc.elements(n, 4, CgBufferUsage.STORAGE));
        CgGraphBuffer a = CgGraphBuffer.transientBuffer("pictureField.seedsA",
                CgBufferDesc.elements(n, 16, CgBufferUsage.STORAGE));
        CgGraphBuffer b = CgGraphBuffer.transientBuffer("pictureField.seedsB",
                CgBufferDesc.elements(n, 16, CgBufferUsage.STORAGE));
        float fw = size.width(), fh = size.height();
        boolean array = source.layer() >= 0;
        var first = run.dispatch(kernel("Cover"), n).bind("COVER", cover).bind("SEEDS_TO", a)
                .texture("_Source", array ? CgTextureManager.get().getFallback() : source.texture())
                .texture("_Frames", array ? source.texture() : CgImageTexture.clear())
                .set("_Layer", source.layer()).set("_Matted", source.white() != null ? 1 : 0)
                .set("_Smooth", source.smooth() ? 1 : 0).set("_Field", fw, fh, size.pad(), 0f)
                .set("_Region", source.x(), source.y(), source.stepX(), source.stepY())
                .set("_Size", source.width(), source.height());
        if (source.white() != null) first.texture("_White", source.white());
        // Jump flooding at steps halving to 1, then two more at 1 (JFA+2), which mend the rare texel the halving misses
        int step = Integer.highestOneBit(Math.max(1, Math.max(size.width(), size.height()) - 1));
        for (int extra = 0; step >= 1 && extra < 3; ) {
            run.dispatch(kernel("Flood"), n).bind("SEEDS_FROM", a).bind("SEEDS_TO", b).set("_Field", fw, fh, size.pad(),
                    0f).set("_Step", step);
            CgGraphBuffer t = a;
            a = b;
            b = t;
            if (step > 1) step /= 2;
            else extra++;
        }
        run.dispatch(kernel("Resolve"), n).bind("COVER", cover).bind("SEEDS_FROM", a).image("FIELD", target, 0, layer)
                .set("_Field", fw, fh, size.pad(), 0f).set("_Target", x, y, range, 0f);
    }

    /**
     * A blurred shadow's or glow's shape, in field texels: whether it is cast inside, its spread, its Gaussian sigma, an
     * inset one's offset (an outer one is moved where it is drawn), and how far inside the edge an inset one is cut: an
     * outline's inner part, which it sits within.
     */
    public record Shadow(boolean inset, float spread, float sigma, float offsetX, float offsetY, float clip,
                         boolean knockout) {

        /** One the shape does not erase. */
        public Shadow(boolean inset, float spread, float sigma, float offsetX, float offsetY, float clip) {
            this(inset, spread, sigma, offsetX, offsetY, clip, false);
        }
    }

    /**
     * Records {@code shadow}'s cell from {@code field} into {@code rec}, as {@code shaders/ui/picture_shadow.compute}
     * builds it: the mask from the field's texels in {@code page}, then the Gaussian across and down, stored at
     * {@code cell}, which is the field's size and {@code margin} texels round it. Two passes, so the page the mask
     * reads is ordered before the store that writes it.
     *
     * <pre>{@code
     * CgPictureFieldKernels.recordShadow(rec, page, field, new Shadow(false, 2f, 6f, 0f, 0f, 0f), margin, cell);
     * CgRenderer.executeNow(rec);
     * }</pre>
     */
    public static void recordShadow(CgRecording rec, CgGraphTexture page, CgPictureField field, Shadow shadow, int margin,
                                    CgGlyphPlacement cell) {
        int cw = field.width() + 2 * margin, ch = field.height() + 2 * margin, n = cw * ch;
        CgGraphBuffer a = CgGraphBuffer.transientBuffer("pictureShadow.a", CgBufferDesc.elements(n, 4, CgBufferUsage.STORAGE));
        CgGraphBuffer b = CgGraphBuffer.transientBuffer("pictureShadow.b", CgBufferDesc.elements(n, 4, CgBufferUsage.STORAGE));
        CgGraphBuffer clip = CgGraphBuffer.transientBuffer("pictureShadow.clip",
                CgBufferDesc.elements(n, 4, CgBufferUsage.STORAGE));
        CgGlyphPlacement f = field.placement();
        float inset = shadow.inset() ? 1f : 0f;
        CgComputePass mask = rec.compute("crystalgraphics.pictureShadows.mask");
        mask.dispatch(shadowKernel("Mask"), n).bind("TO", a).bind("CLIP", clip)
                .image("FIELD_IN", page, 0, f.atlasPageIndex())
                .set("_Cell", cw, ch, margin, margin).set("_Field", f.atlasLeft(), f.atlasTop(), field.width(), field.height())
                .set("_Shape", f.pxRange(), shadow.spread(), inset, shadow.sigma())
                .set("_Offset", shadow.offsetX(), shadow.offsetY(), shadow.clip(), shadow.knockout() ? 1f : 0f);
        mask.end();
        CgComputePass blur = rec.compute("crystalgraphics.pictureShadows.blur");
        blur.dispatch(shadowKernel("BlurX"), n).bind("FROM", a).bind("TO", b)
                .set("_Cell", cw, ch, margin, margin).set("_Shape", f.pxRange(), shadow.spread(), inset, shadow.sigma());
        blur.dispatch(shadowKernel("BlurY"), n).bind("FROM", b).bind("TO", a)
                .set("_Cell", cw, ch, margin, margin).set("_Shape", f.pxRange(), shadow.spread(), inset, shadow.sigma());
        blur.dispatch(shadowKernel("Store"), n).bind("FROM", a).bind("CLIP", clip)
                .image("CELL", page, 0, cell.atlasPageIndex())
                .set("_Cell", cw, ch, margin, margin).set("_Shape", f.pxRange(), shadow.spread(), inset, shadow.sigma())
                .set("_Target", cell.atlasLeft(), cell.atlasTop())
                .set("_Offset", shadow.offsetX(), shadow.offsetY(), shadow.clip(), shadow.knockout() ? 1f : 0f);
        blur.end();
    }

    // Threads: any thread adds, the render thread drains
    private static final ConcurrentLinkedQueue<Consumer<Float>> CHECKS = new ConcurrentLinkedQueue<>();

    /**
     * Builds the field of a set picture on the GPU and on the CPU and compares them, reporting the largest difference
     * in field texels to {@code result}: NaN where the read failed. Asked on any thread; built at a frame's end once the
     * kernels are {@link #ready}, and answered on the render thread frames later (a readback).
     *
     * <pre>{@code
     * CgPictureFieldKernels.check(worst -> LOG.info("GPU field within {} texels of the CPU's", worst));
     * }</pre>
     */
    public static void check(Consumer<Float> result) {
        CHECKS.add(result);
    }

    /** Runs the checks asked for, once the kernels are built. Render thread, from the frame's end. */
    public static void runChecks() {
        if (CHECKS.isEmpty()) return;
        if (!ready()) {
            precache();
            return;
        }
        Consumer<Float> next;
        while ((next = CHECKS.poll()) != null) checkNow(next);
    }

    private static void checkNow(Consumer<Float> result) {
        int w = 200, h = 120, texels = 330;   // drawn larger than its pixels: each texel between two pixels, bilinearly
        byte[] alpha = testPicture(w, h);
        float range = 48f;
        CgAlphaDistanceField cpu = CgAlphaDistanceField.of(alpha, w, h, texels, range, true);
        CgAlphaDistanceField.Size size = CgAlphaDistanceField.Size.of(w, h, texels, range);

        ByteBuffer rgba = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
        for (byte a : alpha) rgba.put((byte) -1).put((byte) -1).put((byte) -1).put(a);
        rgba.flip();
        CgTexture2D picture = CgTextures.of("crystalgraphics.pictureFieldCheck.picture",
                CgTextureDesc.of(w, h, CgFormat.RGBA8_UNORM));
        picture.uploadRegion(0, 0, 0, w, h, rgba);
        CgTexture2D field = CgTextures.of("crystalgraphics.pictureFieldCheck.field",
                CgTextureDesc.of(size.width(), size.height(), CgFormat.RGBA8_UNORM));

        CgRecording rec = new CgRecording();
        CgComputePass run = rec.compute("crystalgraphics.pictureFieldCheck");
        record(run, Source.of(picture, 0, 0, 1, 1, w, h), size, range,
                CgGraphTexture.imported("pictureFieldCheck", CgTextures.target("pictureFieldCheck", field, null)), -1, 0, 0);
        run.end();
        CgRenderer.executeNow(rec);
        CgReadback.texture(field, 0, 0, 0, size.width(), size.height(), new CgReadback.Sink() {
            @Override
            public void accept(ByteBuffer data) {
                byte[] want = cpu.texels();
                float worst = 0f;
                for (int i = 0; i < size.width() * size.height(); i++) {
                    int g = data.get(i * 4) & 0xFF, c = want[i * 4] & 0xFF;
                    if ((g == 0 || g == 255) && g == c) continue;   // both clamped: past the range
                    worst = Math.max(worst, Math.abs(g - c) / 255f * range);
                }
                picture.release();
                field.release();
                result.accept(worst);
            }

            @Override
            public void failed(String reason) {
                picture.release();
                field.release();
                result.accept(Float.NaN);
            }
        });
    }

    /** A soft disc with a hole, a one-pixel line and an antialiased diagonal edge: each case the field treats apart. */
    static byte[] testPicture(int w, int h) {
        byte[] a = new byte[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                float dx = x + 0.5f - 60f, dy = y + 0.5f - 60f;
                float r = (float) Math.sqrt(dx * dx + dy * dy);
                float disc = clamp01(45.5f - r) * clamp01(r - 14.5f);
                float line = x == 130 && y > 10 && y < 110 ? 1f : 0f;
                float wedge = clamp01((x - 150f) - 0.4f * y);
                a[y * w + x] = (byte) Math.round(Math.max(disc, Math.max(line, wedge)) * 255f);
            }
        }
        return a;
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : v > 1f ? 1f : v;
    }

    private static CgKernel kernel(String name) {
        return CgCompute.load(FILE).kernel(name);
    }

    private static CgKernel shadowKernel(String name) {
        return CgCompute.load(SHADOW_FILE).kernel(name);
    }
}
